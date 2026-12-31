package org.brokenaccord;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.level.Level;

/** One-way integrated-server publication. No game objects are followed across threads. */
public final class SoldierRoster {
    public static final boolean ENABLED = Boolean.getBoolean("brokenaccord.gait");
    private record Snapshot(long match, int spawns, WeakReference<MinecraftServer> server,
                            ResourceKey<Level> dimension, Map<UUID, Integer> ids) {}
    private static volatile Snapshot current;

    private SoldierRoster() {}

    // Only Battle.roster calls this, before adding players. A replacement always increments spawns.
    static void update(long match, ServerLevel level, int spawns, List<LivingEntity> live) {
        Snapshot previous = current;
        if (previous != null && previous.match == match && previous.spawns == spawns
                && previous.ids.size() == live.size()) return;
        var ids = new HashMap<UUID, Integer>();
        for (var actor : live) ids.put(actor.getUUID(), actor.getId());
        current = new Snapshot(match, spawns, new WeakReference<>(level.getServer()),
                level.dimension(), Map.copyOf(ids));
    }

    static void clear(long match) {
        Snapshot previous = current;
        if (previous != null && previous.match == match) current = null;
    }

    public static boolean contains(MinecraftServer local, Pillager actor) {
        Snapshot snapshot = current;
        if (local == null || snapshot == null || !snapshot.server.refersTo(local)
                || !snapshot.dimension.equals(actor.level().dimension()) || actor.isRemoved()) return false;
        Integer id = snapshot.ids.get(actor.getUUID());
        return id != null && id == actor.getId();
    }
}
