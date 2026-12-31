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
    final ServerLevel level;
    final Round round;
    final Weapons weapons = new Weapons();
    final Targeting targeting;
    final Set<Arrow> arrows = new HashSet<>();
    final Map<UUID, Side> players = new HashMap<>();
    private final List<Sector> sectors;
    private final List<Slot> slots = new ArrayList<>();
    private ChunkPos held;
    private int ticks;
    int deaths, hits, spawns;
    boolean closed;

    private static final class Slot {
        final Side side;
        final int number;
        Soldier soldier;
        int due;
        Slot(Side side, int number) { this.side = side; this.number = number; }
    }

    Battle(ServerLevel level, List<Sector> sectors, int bots, int tickets, int seconds) {
        this.level = level;
        this.sectors = List.copyOf(sectors);
        round = new Round(sectors.size(), tickets, seconds);
        targeting = new Targeting(level);
        for (int i = 0; i < bots; i++) for (Side side : Side.values()) slots.add(new Slot(side, i));
        hold();
    }

    Sector front() { return sectors.get(round.index()); }

    private void hold() {
        held = new ChunkPos(front().center());
        level.getChunkSource().addRegionTicket(FRONT, held, 4, held, true);
    }

    private void release() {
        for (Slot slot : slots) {
            if (slot.soldier != null && slot.soldier.isAlive()) slot.soldier.discard();
            slot.soldier = null;
            slot.due = ticks + 20;
        }
        arrows.forEach(Arrow::discard);
        arrows.clear();
        level.getChunkSource().removeRegionTicket(FRONT, held, 4, held, true);
    }

    Side team(Entity entity) {
        if (entity instanceof Soldier soldier && soldier.battle == this) return soldier.side;
        return entity instanceof ServerPlayer ? players.get(entity.getUUID()) : null;
    }

    boolean deploy(ServerPlayer player) {
        Side side = team(player);
        if (side == null || !player.isAlive() || player.isSpectator() || player.level() != level) return false;
        Vec3 pos = front().spawn(level, side, 2);
        if (pos == null) return false;
        player.teleportTo(pos.x, pos.y, pos.z);
        return true;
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
            LivingEntity target = decisions.get(bot);
            if (target == null) {
                double best = Double.MAX_VALUE;
                for (LivingEntity candidate : actors) {
                    double distance = bot.distanceToSqr(candidate);
                    if (distance < best && enemy(bot, candidate)) {
                        target = candidate;
                        best = distance;
                    }
                }
            }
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
            int before = round.index();
            round.advance(nato, edc);
            if (round.index() != before) {
                release();
                hold();
                message("Sector secured! +5 tickets. Advance to " + front().center().toShortString());
                level.players().forEach(this::deploy);
            }
            mark();
            for (ServerPlayer player : level.players()) if (team(player) != null)
                player.displayClientMessage(Component.literal(round.status() + " | " + front().center().toShortString()), true);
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
        for (ServerPlayer p : level.players()) if (team(p) != null) p.sendSystemMessage(Component.literal(text));
    }

    String status() {
        return round.status() + " @ " + front().center().toShortString() + " | spawns=" + spawns + " deaths=" + deaths
                + " hits=" + hits + " " + weapons.status() + " " + targeting.status();
    }

    void close(String reason) {
        if (closed) return;
        closed = true;
        message(reason);
        targeting.close();
        release();
        BrokenAccord.LOG.info("Broken Accord ended [{}] {}", reason, status());
        players.clear();
    }
}
