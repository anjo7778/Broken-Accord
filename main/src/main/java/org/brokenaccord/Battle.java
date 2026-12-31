package org.brokenaccord;

import java.util.*;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

final class Battle {
    static final int STEP = 5;
    private static final double RANGE = 30;
    private static final TicketType<ChunkPos> FRONT = TicketType.create("brokenaccord", Comparator.comparingLong(ChunkPos::toLong));
    // Battles are constructed on the server thread. Never reuse an ID on replay.
    private static long nextMatchId;
    private final long matchId = ++nextMatchId;
    final ServerLevel level;
    final Round round;
    final Weapons weapons;
    final Targeting targeting;
    final Set<Arrow> arrows = new HashSet<>();
    final Map<UUID, Side> players = new HashMap<>();
    final Rifleman rifleman = new Rifleman();
    final Set<UUID> watchers = new HashSet<>();
    private UUID following;
    private final List<Sector> sectors;
    private final List<Slot> slots = new ArrayList<>();
    private ChunkPos held;
    private int ticks;
    int deaths, hits, spawns, replacements, playerDeaths, playerCombatDeaths;
    private int remainingArrows, remainingSoldiers;
    int natoDeployed, edcDeployed, natoOnPoint, edcOnPoint, contestedSeconds;
    int natoKills, edcKills;
    long ordersIssued, fallbackScans, localTargets, providerTargets;
    private int natoPlayerSeconds, edcPlayerSeconds, spectatorSeconds, watcherSeconds;
    private int generation;
    boolean closed;

    private static final class Slot {
        final Side side;
        final int number;
        Soldier soldier;
        int due;
        int lastGeneration = -1;
        boolean reached;
        Slot(Side side, int number) { this.side = side; this.number = number; }
    }

    Battle(ServerLevel level, List<Sector> sectors, int bots, int tickets, int seconds) {
        this.level = level;
        weapons = new Weapons(level.registryAccess());
        this.sectors = List.copyOf(sectors);
        round = new Round(sectors.size(), tickets, seconds);
        targeting = new Targeting(level);
        for (int i = 0; i < bots; i++) for (Side side : Side.values()) slots.add(new Slot(side, i));
        hold();
    }

    Map<String, Long> profileCounters() {
        return Map.of(
                "matchId", matchId, "botsPerSide", (long) slots.size() / Side.values().length,
                "orders", ordersIssued, "fallbackScans", fallbackScans,
                "providerTargets", providerTargets, "localTargets", localTargets,
                "natoPlayerSeconds", (long) natoPlayerSeconds, "edcPlayerSeconds", (long) edcPlayerSeconds,
                "spectatorSeconds", (long) spectatorSeconds, "watcherSeconds", (long) watcherSeconds);
    }

    BrokenAccord.RoundSummary summary() {
        if (!closed) throw new IllegalStateException("Round still running");
        var winner = round.winner() == null ? BattleMenu.Role.NONE
                : round.winner() == Side.NATO ? BattleMenu.Role.NATO : BattleMenu.Role.EDC;
        return new BrokenAccord.RoundSummary(matchId, winner, natoDeployed, edcDeployed,
                playerDeaths, playerCombatDeaths, remainingSoldiers, remainingArrows,
                weapons.fallbacks, weapons.arrows, weapons.shots, targeting.failures,
                natoPlayerSeconds, edcPlayerSeconds, spectatorSeconds, watcherSeconds);
    }

    int elapsedSeconds() { return ticks / 20; }
    Sector front() { return sectors.get(round.index()); }

    private void hold() {
        generation++;
        held = new ChunkPos(front().center());
        level.getChunkSource().addRegionTicket(FRONT, held, 4, held, true);
    }

    private void release() {
        for (Slot slot : slots) {
            if (slot.soldier != null && slot.soldier.isAlive()) {
                slot.soldier.discard();
                if (!slot.soldier.isRemoved()) remainingSoldiers++;
            }
            slot.soldier = null;
            slot.due = ticks + 20;
        }
        for (Arrow arrow : arrows) {
            arrow.discard();
            if (!arrow.isRemoved()) remainingArrows++;
        }
        arrows.clear();
        level.getChunkSource().removeRegionTicket(FRONT, held, 4, held, true);
    }

    Side team(Entity entity) {
        if (entity instanceof Soldier soldier && soldier.battle == this) return soldier.side;
        return entity instanceof ServerPlayer ? players.get(entity.getUUID()) : null;
    }

    void leave(UUID uuid) {
        rifleman.leave(uuid);
        players.remove(uuid);
        watchers.remove(uuid);
        if (uuid.equals(following)) following = null;
    }

    void spectate(ServerPlayer player) {
        if (!player.isSpectator() || player.level() != level) return;
        leave(player.getUUID());
        following = player.getUUID();
        watchers.add(following);
        overview(player);
    }

    private void overview(ServerPlayer player) {
        if (!player.getUUID().equals(following) || !player.isSpectator() || player.level() != level) return;
        var sector = front();
        var position = Vec3.atBottomCenterOf(sector.center().relative(sector.forward().getClockWise(), 15));
        var aim = Vec3.atBottomCenterOf(sector.center()).subtract(position);
        float yaw = (float) Math.toDegrees(Math.atan2(-aim.x, aim.z));
        player.setCamera(player);
        player.teleportTo(level, position.x, position.y + 11, position.z, yaw, 38f);
    }

    private boolean audience(ServerPlayer p) {
        return team(p) != null || watchers.contains(p.getUUID());
    }

    boolean deploy(ServerPlayer player) {
        Side side = team(player);
        if (side == null || !player.isAlive() || player.isSpectator() || player.level() != level) return false;
        Vec3 pos = front().spawn(level, side, 2);
        if (pos == null) return false;
        Vec3 aim = Vec3.atBottomCenterOf(front().center()).subtract(pos);
        float yaw = (float)Math.toDegrees(Math.atan2(-aim.x, aim.z));
        player.teleportTo(level, pos.x, pos.y, pos.z, yaw, 0f);
        return true;
    }

    String supply(ServerPlayer player, boolean override) {
        UUID id = player.getUUID();
        Side side = team(player);
        if (side == null || player.level() != level || player.isSpectator() || player.isCreative() || !player.isAlive())
            return "Join in Survival or Adventure in the battle dimension.";
        if (!override && !rifleman.pending(id)) return "No pending rifleman kit.";
        var inventory = player.getInventory();
        boolean[] empty = new boolean[inventory.items.size()];
        for (int i = 0; i < empty.length; i++) empty[i] = inventory.getItem(i).isEmpty();
        Rifleman.Slots slots = Rifleman.slots(inventory.selected, empty);
        if (slots == null) return "Free two inventory slots, then use " + (override ? "/ba kit." : "/ba supply.");
        Weapons.Kit kit = weapons.kit(side);
        if (kit.supply().getCount() > kit.supply().getMaxStackSize())
            return "The ammo stack exceeds the installed pack limit. No items changed.";
        inventory.setItem(slots.weapon(), kit.weapon());
        inventory.setItem(slots.ammunition(), kit.supply());
        inventory.setChanged();
        player.containerMenu.broadcastChanges();
        rifleman.issued(id);
        String weapon = kit.rifle() ? (side == Side.NATO ? "M4A1" : "AK-47") : "Bow";
        String location = slots.weapon() < 9 ? "hotbar slot " + (slots.weapon() + 1) : "your inventory";
        return weapon + " in " + location + " with " + kit.supply().getCount() + (kit.rifle() ? " spare rounds." : " arrows.");
    }

    private void spawn(Slot slot) {
        Vec3 point = front().spawn(level, slot.side, slot.number);
        slot.due = ticks + 40;
        if (point == null) return;
        Soldier bot = new Soldier(this, slot.side);
        bot.moveTo(point.x, point.y, point.z, 0, 0);
        if (!level.addFreshEntity(bot)) return;
        slot.soldier = bot;
        weapons.equip(bot);
        if (slot.lastGeneration == -1) {
            if (slot.side == Side.NATO) natoDeployed++;
            else edcDeployed++;
        }
        if (slot.lastGeneration == generation) replacements++;
        slot.lastGeneration = generation;
        spawns++;
    }

    private List<LivingEntity> roster() {
        List<LivingEntity> actors = new ArrayList<>();
        for (Slot slot : slots) {
            Soldier bot = slot.soldier;
            if (bot != null && !bot.isAlive()) {
                if (bot.isDeadOrDying()) {
                    round.death(slot.side);
                    deaths++;
                }
                slot.soldier = null;
                slot.due = ticks + (slot.side == Side.NATO ? 80 : 140);
            }
            if (slot.soldier == null && ticks >= slot.due && round.winner() == null) spawn(slot);
            if (slot.soldier != null) actors.add(slot.soldier);
        }
        for (ServerPlayer p : level.players()) {
            if (team(p) != null && p.isAlive() && !p.isSpectator() && !p.isCreative()) actors.add(p);
        }
        return actors;
    }

    private boolean enemy(LivingEntity from, LivingEntity to) {
        return from instanceof Soldier && from.isAlive() && to.isAlive() && from.level() == level
                && to.level() == level && team(from) != null && team(to) != null && team(from) != team(to)
                && from.distanceToSqr(to) <= RANGE * RANGE && from.hasLineOfSight(to);
    }

    private void orders(List<LivingEntity> actors) {
        Map<LivingEntity, LivingEntity> decisions = new IdentityHashMap<>();
        Set<LivingEntity> present = new HashSet<>(actors);
        int[] teams = actors.stream().mapToInt(actor -> team(actor).ordinal()).toArray();
        targeting.update(actors, teams, RANGE, (a,b) -> present.contains(a) && present.contains(b) && enemy(a,b), decisions::put);
        for (Slot slot : slots) {
            Soldier bot = slot.soldier;
            if (bot == null) continue;
            if (!slot.reached && front().contains(bot)) {
                slot.reached = true;
                if (slot.side == Side.NATO) natoOnPoint++;
                else edcOnPoint++;
            }
            LivingEntity target = decisions.get(bot);
            if (target == null) {
                // One scan per seeker without a usable decision, even if no enemy is visible.
                fallbackScans++;
                double best = Double.MAX_VALUE;
                for (LivingEntity candidate : actors) {
                    double distance = bot.distanceToSqr(candidate);
                    if (distance < best && enemy(bot, candidate)) {
                        target = candidate;
                        best = distance;
                    }
                }
                if (target != null) localTargets++;
            } else {
                providerTargets++;
            }
            ordersIssued++;
            Vec3 point = Vec3.atBottomCenterOf(front().center().relative(front().forward().getClockWise(), slot.number % 3 - 1));
            bot.order(point, target, weapons);
        }
    }

    void tick() {
        if (closed || ++ticks % STEP != 0) return;
        arrows.removeIf(arrow -> {
            if (arrow.tickCount > 100) arrow.discard();
            return arrow.isRemoved();
        });
        List<LivingEntity> actors = roster();
        if (round.winner() == null) orders(actors);
        if (round.winner() == null && ticks % 20 == 0) {
            int nato = 0, edc = 0;
            for (LivingEntity actor : actors) if (front().contains(actor)) {
                if (team(actor) == Side.NATO) nato++; else edc++;
            }
            if (nato > 0 && edc > 0) contestedSeconds++;
            int before = round.index();
            round.advance(nato, edc);
            if (round.index() != before) {
                release();
                hold();
                message("NATO secured the sector (+5 tickets). Next objective at " + front().center().toShortString()
                        + ". Move on foot or use /ba deploy.");
                for (ServerPlayer player : List.copyOf(level.players())) {
                    if (player.getUUID().equals(following)) overview(player);
                }
            }
            mark();
            for (ServerPlayer player : level.players()) if (audience(player)) {
                if (player.isAlive()) {
                    if (player.isSpectator()) spectatorSeconds++;
                    else if (team(player) == null) watcherSeconds++;
                    else if (!player.isCreative()) {
                        if (team(player) == Side.NATO) natoPlayerSeconds++;
                        else edcPlayerSeconds++;
                    }
                }
            }
        }
        if (round.winner() != null) close(round.status());
    }

    private void mark() {
        Vec3 center = Vec3.atBottomCenterOf(front().center());
        for (int i = 0; i < 32; i++) {
            double theta = Math.PI * i / 16;
            level.sendParticles(ParticleTypes.END_ROD, center.x + Math.cos(theta) * front().radius(),
                    center.y + 0.4, center.z + Math.sin(theta) * front().radius(), 1, 0, 0.15, 0, 0);
        }
    }

    void message(String text) {
        for (ServerPlayer p : level.players()) if (audience(p)) p.sendSystemMessage(Component.literal(text));
    }

    String evidence() {
        return "NATO/EDC slots=" + natoDeployed + "/" + edcDeployed
                + " reached=" + natoOnPoint + "/" + edcOnPoint + " botKills=" + natoKills + "/" + edcKills
                + " contestedSeconds=" + contestedSeconds
                + " orders=" + ordersIssued + " fallbackScans=" + fallbackScans
                + " localTargets=" + localTargets + " providerTargets=" + providerTargets
                + " natoPlayerSeconds=" + natoPlayerSeconds + " edcPlayerSeconds=" + edcPlayerSeconds
                + " spectatorSeconds=" + spectatorSeconds + " watcherSeconds=" + watcherSeconds;
    }

    String status() {
        return round.status() + " @ " + front().center().toShortString() + " | spawns=" + spawns + " replacements=" + replacements + " deaths=" + deaths
                + " hits=" + hits + " " + weapons.status() + " " + targeting.status();
    }

    void close(String reason) {
        if (closed) return;
        closed = true;
        message(reason);
        targeting.close();
        release();
        BrokenAccord.LOG.info("Broken Accord ended [{}] {} {}", reason, status(), evidence());
        players.clear();
        watchers.clear();
        following = null;
    }
}
