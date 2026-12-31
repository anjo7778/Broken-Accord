package org.brokenaccord;

import java.lang.reflect.Method;
import java.util.*;
import java.util.function.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.fml.ModList;

/** Optional API v1. Only server-thread callbacks touch entities. */
final class Targeting {
    private final UUID id = UUID.randomUUID();
    private final ServerLevel level;
    private Method submit, drain, cancel, localFactory;
    private boolean enabled;
    int accepted, applied, failures;

    Targeting(ServerLevel level) {
        this.level = level;
        if (!ModList.get().isLoaded("brokenaccord_performance")) return;
        try {
            Class<?> api = Class.forName("dev.brokenaccord.performance.TargetingApi");
            submit = api.getMethod("submit", ServerLevel.class, UUID.class, List.class, int[].class, double.class);
            drain = api.getMethod("drain", ServerLevel.class, UUID.class, BiPredicate.class, BiConsumer.class);
            cancel = api.getMethod("cancel", ServerLevel.class, UUID.class);
            enabled = true;
        } catch (ReflectiveOperationException | LinkageError error) { disable(error); }
        if (!enabled || !Boolean.getBoolean("brokenaccord.localSearch")) return;
        try {
            localFactory = Class.forName("dev.brokenaccord.performance.TargetingApi").getMethod(
                    "localSearch", ServerLevel.class, List.class, int[].class, double.class, BiPredicate.class);
        } catch (NoSuchMethodException absent) {
            // Older v1 jars can still service the ordinary targeting queue.
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            disableLocal(error);
        }
    }

    boolean hasLocalFactory() { return enabled && localFactory != null; }

    /** Borrow a synchronous lookup for this pass only. Null requests the direct loop. */
    @SuppressWarnings("unchecked")
    BiFunction<LivingEntity, Integer, LivingEntity> localSearch(List<LivingEntity> actors, int[] teams,
            double range, BiPredicate<LivingEntity, LivingEntity> enemy) {
        try {
            return (BiFunction<LivingEntity, Integer, LivingEntity>)
                    localFactory.invoke(null, level, actors, teams, range, enemy);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            disableLocal(error);
            return null;
        }
    }

    void disableLocal(Throwable error) {
        localFactory = null;
        failures++;
        BrokenAccord.LOG.warn("Using direct roster scan for remaining fallback searches", error);
    }

    void update(List<LivingEntity> roster, int[] teams, double range,
                BiPredicate<LivingEntity, LivingEntity> valid, BiConsumer<LivingEntity, LivingEntity> apply) {
        if (!enabled) return;
        try {
            applied += (int) drain.invoke(null, level, id, valid, apply);
            if (roster.size() >= 2 && (boolean) submit.invoke(null, level, id, roster, teams, range)) accepted++;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) { disable(error); }
    }

    void close() {
        if (cancel == null) return;
        try { cancel.invoke(null, level, id); }
        catch (ReflectiveOperationException | LinkageError | RuntimeException error) { disable(error); }
    }

    private void disable(Throwable error) {
        failures++;
        enabled = false;
        BrokenAccord.LOG.warn("Using local targeting", error);
    }
    String status() { return enabled ? "API submits=" + accepted + " applied=" + applied : "local targeting"; }
}
