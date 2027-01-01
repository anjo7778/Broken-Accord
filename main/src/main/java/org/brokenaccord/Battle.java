package org.brokenaccord;

import java.util.*;
import java.util.function.BiFunction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.brokenaccord.squadruntime.SquadRuntime;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.lanesampling.*;

final class Battle {
    static final int STEP = 5;
    private static final double RANGE = 30;
    private static final TicketType<ChunkPos> FRONT = TicketType.create("brokenaccord", Comparator.comparingLong(ChunkPos::toLong));
    // Battles are constructed on the server thread. Never reuse an ID on replay.
    private static long nextMatchId;
    private final long matchId = ++nextMatchId;
    long matchId() { return matchId; }
    final ServerLevel level;
    final Round round;
    final Weapons weapons;
    final Targeting targeting;
    // Only timed profile jobs request these counters. They belong to the current match across sectors.
    static final class Activity {
        long spawnCollisionChecks, spawnEntityQueries, navigationRequests;
        final boolean localTiming = Boolean.getBoolean("brokenaccord.localTiming");
        long localDistances, localPredicates, localSearchNanos, localSetupNanos;
    }
    final Activity activity = Boolean.getBoolean("brokenaccord.activity") ? new Activity() : null;
    // Optional squad orders install one controller per battle before the first tick.
    SquadRuntime squads;

    // Optional hosted comparison. Observe exactly the counts used for scoring before any sector release.
    interface ScoreObserver {
        void sample(int tick, int sector, int nato, int edc, int edcAlive, int edcPending,
                    int nextEdcIn, int edcReturns, int points);
    }
    ScoreObserver scoreObserver;
    private int edcReturns;
    // Only the opt-in lane trials install this for now. No cross-match state.
    Lanes lanes;

    // Only a hosted comparison attaches an observer. No aiming or targeting authority.
    interface ShotProbe {
        void spawned(Soldier soldier, int slot, boolean replacement);
        void before(Soldier shooter);
        // A hosted observer can correlate this attack with the order already given to navigation.
        default void orderedAttempt(Soldier shooter, Vec3 destination, boolean cover, boolean repath,
                                    boolean requested, boolean accepted) {
            before(shooter);
        }
        void sampled(Soldier shooter, Sampling sample, LaneDecision decision, long nanos);
        void after(Soldier shooter);
        void friendlyContact();
    }
    ShotProbe shotProbe;

    static final class Lanes {
        int waits, clears, rechecks, rifleChecks, bowChecks;
        final EnumMap<Sampling.Issue, Integer> refusals = new EnumMap<>(Sampling.Issue.class);
        LaneDecision last;
        // Only the controlled bow comparison opts into this second check.
        boolean guardExpandedBow, checkedFirstStep;
        LaneDecision unextended;
    }
    final Set<Arrow> arrows = new HashSet<>();
    final Map<UUID, Side> players = new HashMap<>();
    final Rifleman rifleman = new Rifleman();
    final Set<UUID> watchers = new HashSet<>();
    private UUID following;
    // Integrated pacing smoke only. Inspect on the server thread, never retain the old player.
    record PacingDeployment(UUID owner, int generation, int serverTick, long nanos, Vec3 position) {}
    PacingDeployment lastPacingDeployment;
    private UUID traceRespawnId;
    private int traceRespawnTick;
    private final List<Sector> sectors;
    private final List<Slot> slots = new ArrayList<>();
    private ChunkPos held;
    private static final int REDEPLOY_DELAY = 20;
    private int ticks, lastAdvanceTick, rosterRestoredTick;
    int deaths, hits, spawns, replacements, playerDeaths, playerCombatDeaths;
    int natoSpawnRetries, edcSpawnRetries;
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
        boolean reached, casualty, retry;
        SoldierRoster.Fallen appearance;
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
        long liveSoldiers = 0, unprocessedDeaths = 0, pendingReplacements = 0, spawnRetries = 0;
        long nextReplacementTick = 0, lastReplacementTick = 0;
        for (Slot slot : slots) {
            if (slot.soldier != null) {
                if (slot.soldier.isAlive()) liveSoldiers++;
                else if (slot.soldier.isDeadOrDying()) unprocessedDeaths++;
            } else if (slot.retry) {
                spawnRetries++;
            } else if (slot.casualty) {
                pendingReplacements++;
                if (nextReplacementTick == 0 || slot.due < nextReplacementTick) nextReplacementTick = slot.due;
                lastReplacementTick = Math.max(lastReplacementTick, slot.due);
            }
        }
        Map<String, Long> snapshot = Map.ofEntries(
                Map.entry("matchId", matchId), Map.entry("botsPerSide", (long) slots.size() / Side.values().length),
                Map.entry("orders", ordersIssued), Map.entry("fallbackScans", fallbackScans),
                Map.entry("providerTargets", providerTargets), Map.entry("localTargets", localTargets),
                Map.entry("natoPlayerSeconds", (long) natoPlayerSeconds), Map.entry("edcPlayerSeconds", (long) edcPlayerSeconds),
                Map.entry("spectatorSeconds", (long) spectatorSeconds), Map.entry("watcherSeconds", (long) watcherSeconds),
                Map.entry("battleTick", (long) ticks), Map.entry("sector", round.index() + 1L),
                Map.entry("lastAdvanceTick", (long) lastAdvanceTick),
                Map.entry("redeployDueTick", lastAdvanceTick == 0 ? 0L : (long) lastAdvanceTick + REDEPLOY_DELAY),
                Map.entry("rosterRestoredTick", (long) rosterRestoredTick), Map.entry("liveSoldiers", liveSoldiers),
                Map.entry("pendingReplacements", pendingReplacements), Map.entry("unprocessedDeaths", unprocessedDeaths),
                Map.entry("nextReplacementTick", nextReplacementTick), Map.entry("lastReplacementTick", lastReplacementTick),
                Map.entry("spawnRetries", spawnRetries), Map.entry("soldierDeaths", (long) deaths));
        if (activity == null) return snapshot;
        var extended = new HashMap<>(snapshot);
        extended.put("soldierReplacements", (long) replacements);
        extended.put("rifleShots", (long) weapons.shots);
        extended.put("spawnCollisionChecks", activity.spawnCollisionChecks);
        extended.put("spawnEntityQueries", activity.spawnEntityQueries);
        extended.put("navigationRequests", activity.navigationRequests);
        if (activity.localTiming) {
            extended.put("localDistances", activity.localDistances);
            extended.put("localPredicates", activity.localPredicates);
            extended.put("localSearchNanos", activity.localSearchNanos);
            extended.put("localSetupNanos", activity.localSetupNanos);
        }
        return Map.copyOf(extended);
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
        if (SoldierRoster.PUBLISH) SoldierRoster.clear(matchId);
        for (Slot slot : slots) {
            if (slot.soldier != null && slot.soldier.isAlive()) {
                slot.soldier.discard();
                if (!slot.soldier.isRemoved()) remainingSoldiers++;
            }
            slot.soldier = null;
            slot.appearance = null;
            slot.casualty = slot.retry = false;
            slot.due = ticks + REDEPLOY_DELAY;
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
        refreshViewer();
    }

    void spectate(ServerPlayer player) {
        if (!player.isSpectator() || player.level() != level) return;
        leave(player.getUUID());
        following = player.getUUID();
        watchers.add(following);
        refreshViewer();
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

    // Relative offsets only. The hosted client compares these with its independent
    // server-side player observation after the vanilla Respawn button is pressed.
    void traceRespawn(String phase, ServerPlayer player, String outcome) {
        if (!Boolean.getBoolean("brokenaccord.clientSmoke")) return;
        Side side = team(player);
        var direction = front().forward();
        var offset = player.position().subtract(Vec3.atBottomCenterOf(front().center()));
        double projected = offset.x * direction.getStepX() + offset.z * direction.getStepZ();
        int expected = (side == Side.NATO ? -1 : 1) * (front().radius() + 7);
        BrokenAccord.LOG.info("BA_CLIENT RESPAWN phase={} role={} attached={} sameLevel={} facing={} projected={} expected={} deploy={}",
                phase, side, player.connection != null && player.connection.player == player, player.level() == level,
                direction.getName(), projected, expected, outcome);
        if ("deferred".equals(phase)) {
            traceRespawnId = player.getUUID();
            traceRespawnTick = level.getServer().getTickCount();
        }
    }

    private ReplacementSearch.Decision lastReplacement;
    ReplacementSearch.Decision lastReplacement() { return lastReplacement; }

    boolean deploy(ServerPlayer player) { return deploy(player, false); }

    boolean deployReplacement(ServerPlayer player) { return deploy(player, true); }

    private boolean deploy(ServerPlayer player, boolean replacement) {
        if (replacement) lastReplacement = null;
        Side side = team(player);
        if (side == null || !player.isAlive() || player.isSpectator() || player.level() != level
                || rifleman.arriving(player.getUUID()) || player.connection == null || player.connection.player != player) return false;
        Vec3 pos;
        if (replacement) {
            List<Soldier> enemies = new ArrayList<>();
            for (var slot : slots) {
                var enemy = slot.soldier;
                if (slot.side != side && enemy != null && enemy.isAlive() && enemy.level() == level)
                    enemies.add(enemy);
            }
            var search = new ReplacementSearch(level, enemies, player.getEyeHeight());
            pos = front().replacement(level, side, slots.size() / 2, activity, search);
            lastReplacement = search.decision();
        } else {
            pos = front().spawnOwner(level, side, slots.size() / 2, activity);
        }
        if (pos == null) return false;
        Vec3 aim = Vec3.atBottomCenterOf(front().center()).subtract(pos);
        float yaw = (float)Math.toDegrees(Math.atan2(-aim.x, aim.z));
        player.teleportTo(level, pos.x, pos.y, pos.z, yaw, 0f);
        boolean arrived = player.level() == level && player.position().distanceToSqr(pos) < 0.01;
        if (arrived) refreshViewer();
        if (arrived && Boolean.getBoolean("brokenaccord.clientSmoke") && System.getenv("BA_PLAYER_PACING") != null) {
            int generation = lastPacingDeployment == null ? 1 : lastPacingDeployment.generation() + 1;
            lastPacingDeployment = new PacingDeployment(player.getUUID(), generation,
                    level.getServer().getTickCount(), System.nanoTime(), player.position());
        }
        return arrived;
    }

    record Supply(boolean issued, String message) {}

    Supply supply(ServerPlayer player, boolean override) {
        UUID id = player.getUUID();
        Side side = team(player);
        if (side == null || player.level() != level || player.isSpectator() || player.isCreative() || !player.isAlive())
            return new Supply(false, "Join in Survival or Adventure in the battle dimension.");
        if (rifleman.arriving(id)) return new Supply(false, BattleMenu.RESPAWN_PENDING);
        if (!override && !rifleman.pending(id)) return new Supply(false, "No pending rifleman kit.");
        var inventory = player.getInventory();
        boolean[] empty = new boolean[inventory.items.size()];
        for (int i = 0; i < empty.length; i++) empty[i] = inventory.getItem(i).isEmpty();
        Rifleman.Slots slots = Rifleman.slots(inventory.selected, empty);
        if (slots == null) return new Supply(false, "Free two inventory slots, then use " + (override ? "/ba kit." : "/ba supply."));
        Weapons.Kit kit = weapons.kit(side);
        if (kit.supply().getCount() > kit.supply().getMaxStackSize())
            return new Supply(false, "The ammo stack exceeds the installed pack limit. No items changed.");
        inventory.setItem(slots.weapon(), kit.weapon());
        inventory.setItem(slots.ammunition(), kit.supply());
        inventory.setChanged();
        player.containerMenu.broadcastChanges();
        rifleman.issued(id);
        String weapon = kit.rifle() ? (side == Side.NATO ? "M4A1" : "AK-47") : "Bow";
        String location = slots.weapon() < 9 ? "hotbar slot " + (slots.weapon() + 1) : "your inventory";
        return new Supply(true, weapon + " in " + location + " with " + kit.supply().getCount()
                + (kit.rifle() ? " spare rounds." : " arrows."));
    }

    private void spawn(Slot slot) {
        Vec3 point = front().spawnBot(level, slot.side, slot.number, slots.size() / 2, activity);
        slot.appearance = null;
        slot.casualty = false;
        slot.retry = true;
        slot.due = ticks + 40;
        if (point == null) {
            countFailedAttempt(slot.side);
            return;
        }
        Soldier bot = new Soldier(this, slot.side);
        bot.moveTo(point.x, point.y, point.z, 0, 0);
        if (!level.addFreshEntity(bot)) {
            countFailedAttempt(slot.side);
            return;
        }
        slot.retry = false;
        slot.soldier = bot;
        weapons.equip(bot);
        if (slot.lastGeneration == -1) {
            if (slot.side == Side.NATO) natoDeployed++;
            else edcDeployed++;
        }
        if (shotProbe != null) shotProbe.spawned(bot, slot.number, slot.lastGeneration == generation);
        if (slot.lastGeneration == generation) {
            replacements++;
            if (slot.side == Side.EDC) edcReturns++;
        }
        slot.lastGeneration = generation;
        spawns++;
    }

    private void countFailedAttempt(Side side) {
        if (side == Side.NATO) natoSpawnRetries++;
        else edcSpawnRetries++;
    }

    private SoldierRoster.Viewer labelViewer() {
        var server = level.getServer();
        if (!SoldierRoster.LABELS || server.isPublished() || !server.isSingleplayer()) return null;
        for (ServerPlayer p : level.players()) {
            UUID id = p.getUUID();
            if (server.getPlayerList().getPlayer(id) != p || !server.isSingleplayerOwner(p.getGameProfile())
                    || p.level() != level || p.isRemoved() || p.isCreative()) continue;
            Side team = team(p);
            boolean connected = p.connection != null && p.connection.player == p;
            if (p.isSpectator()) {
                if (team == null && watchers.contains(id) && connected && p.isAlive() && !rifleman.arriving(id))
                    return new SoldierRoster.Viewer(id, p.getId(), BattleMenu.Role.SPECTATE, false);
            } else if (team != null && !watchers.contains(id)) {
                boolean pending = !connected || !p.isAlive() || rifleman.arriving(id);
                return new SoldierRoster.Viewer(id, p.getId(),
                        team == Side.NATO ? BattleMenu.Role.NATO : BattleMenu.Role.EDC, pending);
            }
        }
        return null;
    }

    private void refreshViewer() {
        if (SoldierRoster.LABELS && !closed && BrokenAccord.battle == this)
            SoldierRoster.refreshViewer(matchId, level, labelViewer());
    }

    // The player-list connection may still point at the retired body. Publish no live authority here.
    void pendingViewer(ServerPlayer player) {
        if (!SoldierRoster.LABELS || closed || BrokenAccord.battle != this) return;
        var server = level.getServer();
        Side team = team(player);
        if (team == null || player.level() != level || player.isSpectator() || player.isCreative()
                || watchers.contains(player.getUUID()) || server.isPublished() || !server.isSingleplayer()
                || !server.isSingleplayerOwner(player.getGameProfile())) return;
        SoldierRoster.refreshViewer(matchId, level, new SoldierRoster.Viewer(player.getUUID(), player.getId(),
                team == Side.NATO ? BattleMenu.Role.NATO : BattleMenu.Role.EDC, true));
    }

    private List<LivingEntity> roster() {
        List<LivingEntity> actors = new ArrayList<>();
        List<SoldierRoster.Fallen> casualties = SoldierRoster.SKINS ? new ArrayList<>() : List.of();
        boolean natoAlive = false, edcAlive = false;
        for (Slot slot : slots) {
            Soldier bot = slot.soldier;
            if (bot != null && !bot.isAlive()) {
                slot.casualty = bot.isDeadOrDying();
                if (slot.casualty) {
                    if (SoldierRoster.SKINS)
                        slot.appearance = new SoldierRoster.Fallen(bot.getUUID(), bot.getId(), slot.side);
                    round.death(slot.side);
                    deaths++;
                }
                slot.soldier = null;
                slot.due = ticks + (slot.side == Side.NATO ? 80 : 140);
            }
            if (slot.soldier == null && ticks >= slot.due && round.winner() == null) spawn(slot);
            if (slot.appearance != null) casualties.add(slot.appearance);
            if (slot.soldier != null && slot.soldier.isAlive()) {
                actors.add(slot.soldier);
                if (slot.side == Side.NATO) natoAlive = true;
                else edcAlive = true;
            }
        }
        if (SoldierRoster.PUBLISH && BrokenAccord.battle == this)
            SoldierRoster.update(matchId, generation, level, spawns, actors, casualties, labelViewer());
        // Record actual recovery even when terrain or failed spawns delay it past the deadline.
        if (lastAdvanceTick != 0 && rosterRestoredTick == 0 && natoAlive && edcAlive)
            rosterRestoredTick = ticks;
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

    // Read the entire same-side roster on the server thread. Resolve players anew after respawn.
    boolean holdFire(Soldier shooter, LivingEntity target, boolean rifle) {
        if (lanes == null) return false;
        long start = shotProbe == null ? 0L : System.nanoTime();
        String side = shooter.side.name();
        List<UUID> members = new ArrayList<>();
        Map<UUID, AllySnapshot> snapshots = new HashMap<>();
        for (Slot slot : slots) if (slot.side == shooter.side && slot.soldier != null) {
            UUID id = slot.soldier.getUUID();
            members.add(id);
            snapshots.put(id, EntitySnapshots.bot(slot.soldier, side));
        }
        players.forEach((id, team) -> {
            if (team == shooter.side) {
                members.add(id);
                snapshots.put(id, EntitySnapshots.player(level, id, side));
            }
        });
        var roster = new LaneRoster(shooter.getUUID(), side, EntitySnapshots.world(level), level.getGameTime(), members);
        var aim = EntitySnapshots.point(target.getBoundingBox().getCenter());
        Sampling sample = rifle ? FriendlyLaneSampler.rifle(roster, snapshots::get, aim)
                : FriendlyLaneSampler.bow(roster, snapshots::get, aim);
        if (rifle) lanes.rifleChecks++;
        else lanes.bowChecks++;
        lanes.last = sample.check(level.getGameTime());
        if (!rifle && lanes.guardExpandedBow) {
            lanes.unextended = lanes.last;
            // Vanilla arrow muzzle, also measured at frame zero by the hosted trial.
            lanes.checkedFirstStep = lanes.last.mayFire() && target.getBoundingBox().inflate(0.3)
                    .contains(shooter.getX(), shooter.getEyeY() - 0.1, shooter.getZ());
            if (lanes.checkedFirstStep) {
                sample = FriendlyLaneSampler.bowFirstStep(roster, snapshots::get, aim);
                lanes.last = sample.check(level.getGameTime());
            }
        }
        if (shotProbe != null) shotProbe.sampled(shooter, sample, lanes.last, System.nanoTime() - start);
        switch (lanes.last.action()) {
            case CLEAR -> lanes.clears++;
            case WAIT -> lanes.waits++;
            case RECHECK -> {
                lanes.rechecks++;
                lanes.refusals.merge(sample.issue(), 1, Integer::sum);
            }
        }
        if (lanes.last.mayFire()) return false;
        shooter.cooldown = STEP; // Retry on the next regular order, using a fresh sample.
        return true;
    }

    private void orders(List<LivingEntity> actors) {
        List<SquadRuntime.Input<Soldier>> inputs = squads == null ? null : new ArrayList<>();
        Map<LivingEntity, LivingEntity> decisions = new IdentityHashMap<>();
        Set<LivingEntity> present = new HashSet<>(actors);
        int[] teams = actors.stream().mapToInt(actor -> team(actor).ordinal()).toArray();
        targeting.update(actors, teams, RANGE, (a,b) -> present.contains(a) && present.contains(b) && enemy(a,b), decisions::put);
        boolean measure = activity != null && activity.localTiming;
        BiFunction<LivingEntity, Integer, LivingEntity> search = null;
        if (targeting.hasLocalFactory()) {
            long start = measure ? System.nanoTime() : 0L;
            search = targeting.localSearch(actors, teams, RANGE, this::enemy);
            if (measure) activity.localSetupNanos += System.nanoTime() - start;
        }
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
                long start = measure ? System.nanoTime() : 0L;
                if (search != null) {
                    try {
                        target = search.apply(bot, slot.side.ordinal());
                        if (target != null && !present.contains(target)) {
                            throw new IllegalStateException("Local target outside this roster");
                        }
                    } catch (RuntimeException | LinkageError error) {
                        targeting.disableLocal(error);
                        search = null;
                        target = null;
                    }
                }
                // An active lookup returning no enemy has already completed its scan.
                if (search == null) {
                    double best = Double.MAX_VALUE;
                    for (LivingEntity candidate : actors) {
                        double distance = bot.distanceToSqr(candidate);
                        if (measure) activity.localDistances++;
                        if (distance < best) {
                            if (measure) activity.localPredicates++;
                            if (enemy(bot, candidate)) {
                                target = candidate;
                                best = distance;
                            }
                        }
                    }
                }
                if (measure) activity.localSearchNanos += System.nanoTime() - start;
                if (target != null) localTargets++;
            } else {
                providerTargets++;
            }
            ordersIssued++;
            Vec3 point = Vec3.atBottomCenterOf(front().center().relative(front().forward().getClockWise(), slot.number % 3 - 1));
            if (inputs == null) bot.order(point, target, weapons);
            else inputs.add(new SquadRuntime.Input<>(bot, slot.side == Side.NATO, slot.number,
                    point, front().contains(bot), target));
        }
        // Empty passes also retire history after a wipe. Never select a second target here.
        if (inputs != null) {
            squads.orders(ticks, round.index(), front().center(), front().radius(), round.state(),
                    round.seconds(), round.tickets(), inputs,
                    (bot, destination, target, cover, repath) -> bot.order(destination,
                            target != null && present.contains(target) && enemy(bot, target) ? target : null,
                            weapons, cover, repath));
        }
    }

    // The isolated spectator fixture always has one batch of eight interleaved pairs.
    // Normal starts and sector redeployment still use roster() on the usual cadence.
    private BattleOpening opening;
    private SquadRuntime initialOrders;

    void bind(BattleOpening attempt) {
        opening = attempt;
        if (preparing()) initialOrders = squads;
    }

    boolean preparing() { return opening != null && opening.waiting(); }

    private void prepareSpectators() throws ReflectiveOperationException {
        if (!opening.valid(this, following) || round.index() != 0 || generation != 1
                || ticks != 0 || squads != initialOrders || ordersIssued != 0 || hits != 0 || weapons.shots != 0
                || deaths != 0 || playerDeaths != 0 || !arrows.isEmpty() || round.winner() != null
                || round.tickets() != 250 || round.seconds() != 300 || slots.size() != 16)
            throw new IllegalStateException("Spectator deployment cancelled or changed");
        if (spawns == 0) {
            opening.terrainReady();
            for (Slot slot : slots) {
                spawn(slot);
                Soldier bot = slot.soldier;
                if (bot == null) throw new IllegalStateException("Missing initial soldier");
                bot.setNoAi(true);
                bot.setInvulnerable(true);
            }
            var nato = slots.get(0).soldier;
            var edc = slots.get(1).soldier;
            if (nato.side != Side.NATO || edc.side != Side.EDC)
                throw new IllegalStateException("Missing faction representative");
            opening.awaitView(spawns, nato, edc);
            return;
        }
        if (spawns != slots.size() || natoDeployed != 8 || edcDeployed != 8 || replacements != 0)
            throw new IllegalStateException("Initial roster changed");
        for (Slot slot : slots) {
            Soldier bot = slot.soldier;
            if (bot == null || bot.battle != this || bot.side != slot.side || bot.level() != level
                    || !bot.isAlive() || bot.isRemoved() || !bot.isNoAi() || !bot.isInvulnerable()
                    || bot.getMainHandItem().isEmpty() || level.getEntity(bot.getUUID()) != bot
                    || !level.hasChunkAt(bot.blockPosition()))
                throw new IllegalStateException("Staged soldier changed");
        }
        if (!opening.ready()) return;
        for (Slot slot : slots) {
            slot.soldier.setInvulnerable(false);
            slot.soldier.setNoAi(false);
        }
        initialOrders = null;
    }

    void tick() {
        if (closed) return;
        if (preparing()) {
            try {
                prepareSpectators();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                BrokenAccord.LOG.warn("Aborting staged spectator deployment", failure);
                close("Spectator preparation stopped");
            }
            return; // Even the successful release frame ends with tick zero.
        }
        if (traceRespawnId != null && level.getServer().getTickCount() != traceRespawnTick) {
            ServerPlayer current = level.getServer().getPlayerList().getPlayer(traceRespawnId);
            traceRespawnId = null;
            if (current != null) traceRespawn("next_tick", current, "observed");
        }
        if (++ticks % STEP != 0) {
            refreshViewer();
            return;
        }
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
            if (scoreObserver != null) {
                int alive = 0, pending = 0, next = Integer.MAX_VALUE;
                for (Slot slot : slots) if (slot.side == Side.EDC) {
                    if (slot.soldier != null && slot.soldier.isAlive()) alive++;
                    else if (slot.casualty) {
                        pending++;
                        next = Math.min(next, slot.due - ticks);
                    }
                }
                scoreObserver.sample(ticks, before + 1, nato, edc, alive, pending, pending == 0 ? 0 : next,
                        edcReturns, round.index() == before ? round.progress() : Round.HOLD);
            }
            if (round.index() != before) {
                lastAdvanceTick = ticks;
                rosterRestoredTick = 0;
                release();
                hold();
                String coordinates = front().center().toShortString();
                for (ServerPlayer player : List.copyOf(level.players())) {
                    if (!audience(player)) continue;
                    Side fighter = player.isAlive() && !player.isSpectator() && !player.isCreative() ? team(player) : null;
                    player.sendSystemMessage(Component.literal(round.advanceNotice(fighter, coordinates)));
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

    private void releaseResources() {
        try {
            if (squads != null) squads.close();
        } finally {
            try {
                targeting.close();
            } finally {
                release();
            }
        }
    }

    void close(String reason) {
        if (closed) return;
        closed = true;
        scoreObserver = null;
        shotProbe = null;
        BattleOpening session = opening;
        try (session) {
            initialOrders = null;
            opening = null;
            try {
                message(reason);
            } finally {
                releaseResources();
            }
        }
        BrokenAccord.LOG.info("Broken Accord ended [{}] {} {}", reason, status(), evidence());
        players.clear();
        watchers.clear();
        following = null;
    }
}
