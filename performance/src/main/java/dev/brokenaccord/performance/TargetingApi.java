package dev.brokenaccord.performance;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.*;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import static dev.brokenaccord.performance.TargetingEngine.*;

/** Optional API. The logical server owns all Minecraft references and callbacks. */
@Mod("brokenaccord_performance")
public final class TargetingApi {
    private static final Map<MinecraftServer, TargetingEngine> engines = new IdentityHashMap<>();

    public TargetingApi() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(TargetingApi::start);
        bus.addListener(TargetingApi::beforeTick);
        bus.addListener(TargetingApi::tick);
        bus.addListener(TargetingApi::unload);
        bus.addListener(TargetingApi::stop);
        bus.addListener(TargetingApi::stopped);
    }

    private static void start(ServerStartedEvent event) {
        var server = event.getServer();
        var policy = PerformancePolicy.configured();
        if (policy.workers() > 0) {
            synchronized (engines) {
                engines.computeIfAbsent(server, ignored -> new TargetingEngine(policy,
                        Boolean.getBoolean("brokenaccord.timing")));
            }
        }
    }

    private static TargetingEngine engine(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Call targeting on the server thread");
        synchronized (engines) {
            return engines.get(server);
        }
    }

    private static void beforeTick(ServerTickEvent.Pre event) {
        var engine = engine(event.getServer());
        if (engine != null) engine.startTick();
    }

    private static void tick(ServerTickEvent.Post event) {
        var server = event.getServer();
        var engine = engine(server);
        if (engine != null) {
            engine.endTick();
            engine.expire(server.getTickCount());
        }
    }

    private static String dimension(ServerLevel level) {
        return level.dimension().location().toString();
    }

    private static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            var engine = engine(level.getServer());
            if (engine != null) engine.unload(dimension(level));
        }
    }

    private static void stop(ServerStoppingEvent event) { close(event.getServer()); }
    private static void stopped(ServerStoppedEvent event) { close(event.getServer()); }

    private static void close(MinecraftServer server) {
        TargetingEngine engine;
        synchronized (engines) {
            engine = engines.remove(server);
        }
        if (engine != null) engine.close();
    }

    public static boolean submit(ServerLevel level, UUID match, List<? extends LivingEntity> soldiers,
                                 int[] teams, double range) {
        var server = level.getServer();
        var engine = engine(server);
        if (engine == null || match == null || soldiers == null || teams == null
                || !validSizeAndRange(teams.length, range) || soldiers.size() != teams.length
                || server.getLevel(level.dimension()) != level) return false;
        var key = new Key(dimension(level), match);
        int tick = server.getTickCount();
        if (!engine.available(key, tick)) return false;

        long began = engine.measuring() ? System.nanoTime() : 0;
        var roster = new ArrayList<Soldier>(teams.length);
        int index = 0;
        for (var entity : soldiers) {
            if (entity == null || !valid(level, entity) || level.getEntity(entity.getUUID()) != entity)
                return false;
            double x = entity.getX(), y = entity.getY(), z = entity.getZ();
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return false;
            roster.add(new Soldier(entity.getUUID(), entity.getId(), teams[index++], x, y, z));
        }
        return engine.submit(key, tick, roster, range, engine.measuring() ? System.nanoTime() - began : 0);
    }

    private static boolean valid(ServerLevel level, LivingEntity entity) {
        return entity.level() == level && entity.isAlive() && !entity.isRemoved() && !entity.isSpectator();
    }

    private static LivingEntity resolve(ServerLevel level, Soldier soldier) {
        return level.getEntity(soldier.id()) instanceof LivingEntity live
                && live.getId() == soldier.entityId() && valid(level, live) ? live : null;
    }

    public static int drain(ServerLevel level, UUID match,
                            BiPredicate<LivingEntity, LivingEntity> stillEnemies,
                            BiConsumer<LivingEntity, LivingEntity> apply) {
        var server = level.getServer();
        var engine = engine(server);
        if (engine == null || server.getLevel(level.dimension()) != level) return 0;
        Objects.requireNonNull(stillEnemies);
        Objects.requireNonNull(apply);
        // Search groups ranked candidates by seeker. Accept only its first live, valid pair.
        class Attempts implements java.util.function.Consumer<Decision> {
            private int applied;
            private UUID previous;
            private boolean finished;

            @Override public void accept(Decision decision) {
                UUID id = decision.seeker().id();
                boolean alternate = id.equals(previous);
                if (alternate && finished) return;
                previous = id;
                finished = false;
                var source = resolve(level, decision.seeker());
                if (source == null) {
                    // Adjacent proposals share this seeker. No callback can change its
                    // validity before the next proposal in this synchronous drain.
                    finished = true;
                    engine.recordValidation(Validation.INVALID_SEEKER);
                    return;
                }
                var target = resolve(level, decision.target());
                if (target == null) {
                    engine.recordValidation(Validation.INVALID_TARGET);
                } else if (!(source.distanceToSqr(target) <= decision.rangeSquared())) {
                    engine.recordValidation(Validation.OUTSIDE_RANGE);
                } else if (!stillEnemies.test(source, target)) {
                    engine.recordValidation(Validation.VETO);
                } else {
                    apply.accept(source, target);
                    finished = true;
                    applied++;
                    engine.recordValidation(alternate ? Validation.ALTERNATE : Validation.FIRST);
                }
            }
        }
        var attempts = new Attempts();
        engine.drain(new Key(dimension(level), match), server.getTickCount(), attempts);
        return attempts.applied;
    }

    /**
     * Optional fallback inside one synchronous order pass. Null factory result
     * requests the ordinary loop. A valid search can itself return no enemy.
     * Roster order, membership and assigned sides must stay stable for this pass.
     */
    public static BiFunction<LivingEntity, Integer, LivingEntity> localSearch(
            ServerLevel level, List<? extends LivingEntity> actors, int[] teams, double range,
            BiPredicate<LivingEntity, LivingEntity> enemy) {
        var server = level.getServer();
        var engine = engine(server);
        if (engine == null || enemy == null || !(range > 0 && range <= 256)) return null;
        return prepareLocal(level, engine, actors, teams, range * range, enemy, false);
    }

    /** Resolve once for the match. Only the returned pass borrows the current roster. */
    public static BiFunction<List<? extends LivingEntity>, int[], BiFunction<LivingEntity, Integer, LivingEntity>>
    bindLocalSearch(ServerLevel level, double range, BiPredicate<LivingEntity, LivingEntity> enemy) {
        var engine = engine(level.getServer());
        if (engine == null || enemy == null || !(range > 0 && range <= 256)) return null;
        engine.localSearch().recordBinding();
        double limit = range * range;
        return (actors, teams) -> prepareLocal(level, engine, actors, teams, limit, enemy, true);
    }

    private static BiFunction<LivingEntity, Integer, LivingEntity> prepareLocal(
            ServerLevel level, TargetingEngine engine, List<? extends LivingEntity> actors,
            int[] teams, double limit, BiPredicate<LivingEntity, LivingEntity> enemy, boolean bound) {
        var scratch = engine.localSearch(); // Checks owner and shutdown before touching the borrowed roster.
        var server = level.getServer();
        if (!(actors instanceof RandomAccess) || teams == null || actors.size() != teams.length
                || server.getLevel(level.dimension()) != level) return null;
        long pass = scratch.begin(teams, bound);
        if (pass == 0) return null;
        int tick = server.getTickCount();
        return (source, team) -> {
            if (!server.isSameThread() || tick != server.getTickCount() || source.level() != level)
                throw new IllegalStateException("Local targeting outside current level or tick");
            return scratch.find(pass, actors, source, team, limit, LivingEntity::distanceToSqr, enemy);
        };
    }

    /** Optional cumulative counts for a matched live fallback comparison. */
    public static Map<String, Long> localStats(ServerLevel level) {
        var engine = engine(level.getServer());
        return engine == null ? Map.of() : engine.localSearch().stats();
    }

    /** Optional per-order visibility memo. Recreate for every pass, never use for final fire checks. */
    public static BiPredicate<LivingEntity, LivingEntity> visibilityForPass(ServerLevel level) {
        return new VisibilityMemo(level);
    }

    /** Optional planning extension. One low-priority squad request at a time. */
    public static boolean plan(ServerLevel level, UUID match, TacticalPlan.Input input) {
        var server = level.getServer();
        var engine = engine(server);
        return engine != null && server.getLevel(level.dimension()) == level
                && engine.plan(new Key(dimension(level), match), server.getTickCount(), input);
    }

    public static Optional<TacticalPlan.Advice> takePlan(ServerLevel level, UUID match, long revision) {
        var server = level.getServer();
        var engine = engine(server);
        if (engine == null || server.getLevel(level.dimension()) != level) return Optional.empty();
        return engine.takePlan(new Key(dimension(level), match), server.getTickCount(), revision);
    }

    public static void cancel(ServerLevel level, UUID match) {
        var engine = engine(level.getServer());
        if (engine != null) engine.cancel(new Key(dimension(level), match));
    }

    /** Optional cumulative timings for completed batches. Disabled by default. */
    public static Map<String, Long> timings(ServerLevel level) {
        var engine = engine(level.getServer());
        return engine == null ? Map.of() : engine.timings();
    }

    /** Immutable diagnostic counters. Empty when workers are disabled or the server is stopped. */
    public static Map<String, Long> stats(ServerLevel level) {
        var engine = engine(level.getServer());
        if (engine == null) return Map.of();
        var s = engine.stats();
        return Map.ofEntries(
                Map.entry("workers", (long) s.workers()), Map.entry("queued", (long) s.queued()),
                Map.entry("pending", (long) s.pending()), Map.entry("accepted", s.accepted()),
                Map.entry("rejected", s.rejected()), Map.entry("expired", s.expired()),
                Map.entry("failed", s.failed()), Map.entry("completed", s.completed()),
                Map.entry("applied", engine.applied()), Map.entry("invalidated", engine.invalidated()),
                Map.entry("invalidSeeker", engine.count(Validation.INVALID_SEEKER)),
                Map.entry("invalidTarget", engine.count(Validation.INVALID_TARGET)),
                Map.entry("outsideRange", engine.count(Validation.OUTSIDE_RANGE)),
                Map.entry("predicateVeto", engine.count(Validation.VETO)),
                Map.entry("alternateApplied", engine.count(Validation.ALTERNATE)),
                Map.entry("submittedTasks", s.submittedTasks()), Map.entry("splitBatches", s.splitBatches()),
                Map.entry("grid", engine.policy().grid() ? 1L : 0L),
                Map.entry("adaptive", engine.policy().adaptive() ? 1L : 0L),
                Map.entry("candidates", (long)engine.policy().candidates()));
    }
}
