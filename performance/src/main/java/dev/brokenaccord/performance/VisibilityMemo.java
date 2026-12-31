package dev.brokenaccord.performance;

import java.util.*;
import java.util.function.BiPredicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/** One server-thread order pass. Never stores a positive visibility decision. */
public final class VisibilityMemo implements BiPredicate<LivingEntity,LivingEntity> {
    private record Eyes(UUID id, int entityId, Vec3 eye, Vec3 position) {
        Eyes(LivingEntity e) { this(e.getUUID(), e.getId(), e.getEyePosition(), e.position()); }
    }
    private record Pair(Eyes source, Eyes target) {}
    private final Thread owner;
    private final int tick;
    private final String dimension;
    private final Set<Pair> hidden = new HashSet<>();

    public VisibilityMemo(ServerLevel level) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Wrong thread");
        owner = Thread.currentThread();
        tick = level.getServer().getTickCount();
        dimension = level.dimension().location().toString();
    }

    @Override public boolean test(LivingEntity source, LivingEntity target) {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong thread");
        if (!(source.level() instanceof ServerLevel level) || level != target.level()
                || !source.isAlive() || !target.isAlive() || source.isSpectator() || target.isSpectator()) return false;
        if (level.getServer().getTickCount() != tick || !level.dimension().location().toString().equals(dimension))
            return source.hasLineOfSight(target);
        var pair = new Pair(new Eyes(source), new Eyes(target));
        if (hidden.contains(pair)) return false;
        boolean visible = source.hasLineOfSight(target);
        if (!visible && hidden.size() < 512) hidden.add(pair);
        return visible;
    }

    public void invalidate() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong thread");
        hidden.clear();
    }
}
