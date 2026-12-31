package org.brokenaccord.trauma;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.SplittableRandom;
import java.util.function.Supplier;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.brokenaccord.trauma.Trauma.Impact;
import org.brokenaccord.trauma.Trauma.Scene;

final class Spray {
    private static final ResourceLocation SPRITE = ResourceLocation.withDefaultNamespace("block/white_concrete");
    private final Supplier<Scene> current;
    private final ArrayList<Drop> active = new ArrayList<>();
    private Scene scene;
    private ClientLevel level;
    private int peak;

    Spray(Supplier<Scene> current) { this.current = current; }

    void logout(ClientPlayerNetworkEvent.LoggingOut event) { clear(); }

    private void clear() {
        for (var drop : active) {
            drop.remove();
            if (TraumaTrace.ENABLED) drop.burst.retire("clear");
        }
        active.clear();
        if (scene != null && TraumaTrace.ENABLED)
            TraumaTrace.mark("RELEASE match=" + scene.match + " active=0 peak=" + peak);
        peak = 0;
        level = null;
        scene = null;
    }

    void tick(ClientTickEvent.Post event) {
        var next = current.get();
        if (scene == null && next == null) return;
        var mc = Minecraft.getInstance();
        var server = mc.getSingleplayerServer();
        if (scene != next || level != mc.level) clear();
        if (next == null || next.closed || server == null || !next.server.refersTo(server)
                || server.isPublished() || mc.level == null || mc.player == null
                || !next.dimension.equals(mc.level.dimension())) {
            clear();
            return;
        }
        scene = next;
        level = mc.level;
        if (mc.isPaused()) return;
        int before = active.size();
        active.removeIf(drop -> {
            if (!drop.retired()) return false;
            if (TraumaTrace.ENABLED) drop.burst.retire("expiry");
            return true;
        });
        if (TraumaTrace.ENABLED && before != active.size()) {
            TraumaTrace.mark("RETIRE match=" + scene.match + " tick=" + scene.tick + " active=" + active.size());
        }

        int spawned = 0;
        // Drain a bounded snapshot only. Never save overflow for a delayed second burst.
        int waiting = scene.pending.size();
        for (int i = 0; i < waiting && !scene.closed; i++) {
            var hit = scene.pending.poll();
            if (hit == null) break;
            int delay = scene.tick - hit.tick();
            int count = ImpactBudget.visibleCount(scene.limits, hit.count(), delay, spawned, active.size());
            if (mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(hit.origin()) > 48 * 48) count = 0;
            if (count > 0) {
                var sprite = mc.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(SPRITE);
                var rng = new SplittableRandom(hit.projectile().getLeastSignificantBits() ^ hit.victim());
                var burst = TraumaTrace.ENABLED ? new Burst(hit.key(scene.match), count) : null;
                for (int n = 0; n < count; n++) {
                    var drop = new Drop(level, scene, hit, sprite, rng, scene.limits.lifetime() - delay, burst);
                    active.add(drop);
                    mc.particleEngine.add(drop);
                }
                spawned += count;
                peak = Math.max(peak, active.size());
            }
            if (TraumaTrace.ENABLED) TraumaTrace.mark((count > 0 ? "START" : "SKIP") + hit.key(scene.match)
                    + " delay=" + delay + " count=" + count + " active=" + active.size() + " peak=" + peak);
        }
    }

    // Render-thread diagnostic shared by all droplets of one burst, including if its first fleck is culled.
    private static final class Burst {
        private final String key;
        private int remaining;
        private boolean drawn;

        Burst(String key, int count) {
            this.key = key;
            remaining = count;
        }

        void retire(String reason) {
            if (--remaining == 0) TraumaTrace.mark("EXPIRE" + key + " reason=" + reason + " drawn=" + drawn);
        }
    }

    /** Short, gravity-driven flecks. Vanilla handles depth testing, world lighting and terrain collisions. */
    private static final class Drop extends TextureSheetParticle {
        private final Scene scene;
        private final Impact hit;
        private final Burst burst;

        Drop(ClientLevel level, Scene scene, Impact hit, TextureAtlasSprite sprite,
             SplittableRandom rng, int remaining, Burst burst) {
            super(level, hit.origin().x, hit.origin().y, hit.origin().z);
            this.scene = scene;
            this.hit = hit;
            this.burst = burst;
            setSprite(sprite);
            setSize(0.035f, 0.035f);
            setLifetime(remaining);
            quadSize = (float) rng.nextDouble(0.025, 0.061);
            setColor((float) rng.nextDouble(0.52, 0.91), 0.025f, 0.045f);
            gravity = 0.66f;
            friction = 0.92f;
            hasPhysics = true;
            double angle = rng.nextDouble(Math.PI * 2);
            double side = rng.nextDouble(0.072, 0.18) * Math.cos(angle);
            double back = rng.nextDouble(0.04, 0.13);
            var d = hit.travel();
            setParticleSpeed(side * d.z - back * d.x, 0.068 + 0.14 * Math.sin(angle), -side * d.x - back * d.z);
        }

        @Override public ParticleRenderType getRenderType() { return ParticleRenderType.TERRAIN_SHEET; }

        @Override public float getQuadSize(float partial) {
            return quadSize * Math.clamp((lifetime - age - partial) / 4f, 0f, 1f);
        }

        boolean retired() {
            if (scene.closed || scene.tick - hit.tick() >= scene.limits.lifetime() || age >= lifetime) remove();
            return !isAlive();
        }

        @Override public void tick() {
            if (!retired()) super.tick();
        }

        @Override public void render(VertexConsumer vertices, Camera camera, float partial) {
            if (retired()) return;
            super.render(vertices, camera, partial);
            if (burst != null && !burst.drawn) {
                burst.drawn = true;
                TraumaTrace.mark("DRAW" + burst.key + " age=" + age);
            }
        }
    }
}
