package dev.brokenaccord.performance;

import java.util.*;
import java.util.function.BiConsumer;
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
        bus.addListener(TargetingApi::tick);
        bus.addListener(TargetingApi::unload);
        bus.addListener(TargetingApi::stop);
        bus.addListener(TargetingApi::stopped);
    }

    private static void start(ServerStartedEvent event) {
        var server = event.getServer();
        int count = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 1, MAX_THREADS);
        int workers = Math.clamp(Integer.getInteger("brokenaccord.workers", count), 0, MAX_THREADS);
        if (workers > 0) {
            synchronized (engines) {
                engines.computeIfAbsent(server, ignored -> new TargetingEngine(workers));
            }
        }
    }

    private static TargetingEngine engine(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Call targeting on the server thread");
        synchronized (engines) {
            return engines.get(server);
        }
    }

    private static void tick(ServerTickEvent.Post event) {
        var server = event.getServer();
        var engine = engine(server);
        if (engine != null) engine.expire(server.getTickCount());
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

        var roster = new ArrayList<Soldier>(teams.length);
        int index = 0;
        for (var entity : soldiers) {
            if (entity == null || !valid(level, entity) || level.getEntity(entity.getUUID()) != entity)
                return false;
            double x = entity.getX(), y = entity.getY(), z = entity.getZ();
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return false;
            roster.add(new Soldier(entity.getUUID(), entity.getId(), teams[index++], x, y, z));
        }
        return engine.submit(key, tick, roster, range);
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
        int[] applied = {0};
        engine.drain(new Key(dimension(level), match), server.getTickCount(), decision -> {
            var source = resolve(level, decision.seeker());
            var target = resolve(level, decision.target());
            if (source != null && target != null && source.distanceToSqr(target) <= decision.rangeSquared()
                    && stillEnemies.test(source, target)) {
                apply.accept(source, target);
                applied[0]++;
            }
        });
        return applied[0];
    }

    public static void cancel(ServerLevel level, UUID match) {
        var engine = engine(level.getServer());
        if (engine != null) engine.cancel(new Key(dimension(level), match));
    }

    /** Immutable diagnostic counters. Empty when workers are disabled or the server is stopped. */
    public static Map<String, Long> stats(ServerLevel level) {
        var engine = engine(level.getServer());
        if (engine == null) return Map.of();
        var s = engine.stats();
        return Map.of("workers", (long) s.workers(), "queued", (long) s.queued(),
                "pending", (long) s.pending(), "accepted", s.accepted(), "rejected", s.rejected(),
                "expired", s.expired(), "failed", s.failed(), "completed", s.completed());
    }
}
