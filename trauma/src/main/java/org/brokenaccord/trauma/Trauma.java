package org.brokenaccord.trauma;

import java.lang.ref.WeakReference;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleEffects;

@Mod(value = "brokenaccord_trauma", dist = Dist.CLIENT)
public final class Trauma {
    record Impact(int tick, UUID projectile, int victim, Vec3 origin, Vec3 travel, int count) {
        String key(long match) {
            return " match=" + match + " tick=" + tick + " shot=" + projectile + " victim=" + victim;
        }
    }

    // Only immutable values cross from the integrated server. Never look up an actor on the client.
    static final class Scene {
        final WeakReference<MinecraftServer> server;
        final ResourceKey<Level> dimension;
        final long match;
        final ImpactBudget.Limits limits;
        final ArrayBlockingQueue<Impact> pending = new ArrayBlockingQueue<>(64);
        volatile int tick;
        volatile boolean closed;

        Scene(ServerLevel level, long match, ImpactBudget.Limits limits, int now) {
            server = new WeakReference<>(level.getServer());
            dimension = level.dimension();
            this.match = match;
            this.limits = limits;
            tick = now;
        }
    }

    private volatile Scene scene;
    // Server thread only.
    private ServerLevel field;
    private ImpactBudget budget;
    private int lastHit;

    public Trauma(ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, TraumaConfig.SPEC);
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(EventPriority.LOWEST, this::damage);
        bus.addListener(EventPriority.LOWEST, this::afterTick);
        bus.addListener(this::stop);
        var visuals = new Spray(() -> scene);
        bus.addListener(visuals::tick);
        bus.addListener(visuals::logout);
    }

    private static boolean local(MinecraftServer server) {
        return server.isSameThread() && server.isRunning() && server.isSingleplayer()
                && !server.isPublished() && server.getPlayerCount() == 1;
    }

    private void damage(LivingDamageEvent.Post event) {
        var victim = event.getEntity();
        if (!(victim.level() instanceof ServerLevel level) || !local(level.getServer())) return;
        var source = event.getSource();
        var attacker = source.getEntity();
        if (attacker == null || !(source.getDirectEntity() instanceof Projectile shot)
                || shot.level() != level || shot.getOwner() != attacker) return;
        String kind = BuiltInRegistries.ENTITY_TYPE.getKey(shot.getType()).toString();
        String type = source.typeHolder().unwrapKey().map(key -> key.location().toString()).orElse("");
        if (!ImpactBudget.supports(kind, type) || (kind.equals("minecraft:arrow") && !(shot instanceof Arrow))) return;
        boolean opposing = BattleEffects.opposing(attacker, victim);
        long id = BattleEffects.matchId(level);
        float amount = event.getNewDamage();
        int now = level.getServer().getTickCount();
        var limits = TraumaConfig.read();
        if (TraumaTrace.ENABLED) TraumaTrace.mark("POST tick=" + now + " shooter=" + attacker.getId()
                + " shot=" + shot.getUUID() + " victim=" + victim.getId() + " type=" + type + " amount=" + amount
                + " opposing=" + opposing + " enabled=" + limits.enabled() + " match=" + id);
        if (id <= 0 || !ImpactBudget.eligible(amount, opposing, limits)) return;

        // A stop and a replay can share the same server tick.
        if (field != level || scene == null || scene.match != id || !scene.limits.equals(limits)) {
            clear("replace");
            field = level;
            budget = new ImpactBudget();
            scene = new Scene(level, id, limits, now);
            if (TraumaTrace.ENABLED) TraumaTrace.mark("OPEN match=" + id + " limits=" + limits);
        }
        lastHit = now;
        scene.tick = now;
        var hit = new ImpactBudget.Hit(shot.getUUID(), victim.getUUID());
        var result = budget.admit(now, hit, limits);
        boolean queued = false;
        if (result.count() > 0) {
            // Post has no contact coordinates. Offset the center toward the shooter, never infer a body part.
            Vec3 center = victim.getBoundingBox().getCenter();
            Vec3 travel = center.subtract(attacker.getEyePosition()).normalize();
            Vec3 origin = center.subtract(travel.scale(victim.getBbWidth() * 0.45));
            queued = scene.pending.offer(new Impact(now, shot.getUUID(), victim.getId(), origin, travel, result.count()));
        }
        if (TraumaTrace.ENABLED) TraumaTrace.mark("HIT match=" + scene.match + " tick=" + now + " shot="
                + shot.getUUID() + " victim=" + victim.getId() + " decision=" + result.decision()
                + " count=" + result.count() + " queued=" + queued + " origin=estimated");
    }

    private void afterTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (scene == null || !scene.server.refersTo(server)) return;
        int now = server.getTickCount();
        if (!local(server) || !scene.limits.equals(TraumaConfig.read()) || server.getLevel(scene.dimension) != field
                || BattleEffects.matchId(field) != scene.match) {
            clear("end");
        } else if (now - lastHit > 32) {
            clear("idle");
        } else {
            scene.tick = now;
            budget.advance(now);
        }
    }

    private void stop(ServerStoppingEvent event) {
        if (scene != null && scene.server.refersTo(event.getServer())) clear("stop");
    }

    private void clear(String reason) {
        if (scene == null) return;
        var old = scene;
        old.closed = true;
        scene = null;
        old.pending.clear();
        budget = null;
        field = null;
        if (TraumaTrace.ENABLED) TraumaTrace.mark("CLEAR match=" + old.match + " reason=" + reason + " queued=0");
    }
}
