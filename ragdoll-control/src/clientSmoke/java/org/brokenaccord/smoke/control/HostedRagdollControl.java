package org.brokenaccord.smoke.control;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BrokenAccord;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.Logger;

/** Passive hosted comparison. Main owns both subjects, camera, damage, render hooks and cleanup. */
public final class HostedRagdollControl implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long MS = 1_000_000;
    private record Actor(UUID uuid, int id, Vec3 center) {
        Actor(Pillager p) { this(p.getUUID(), p.getId(), p.getBoundingBox().getCenter()); }
    }
    private record Pair(Actor vanilla, Actor soldier) {}
    private record Hit(int id, int tick, long time, String source) {}
    private record Pixel(int x, int y) {}
    private record Frame(NativeImage image, long render, long read, long end, int tick,
                         String vanilla, String soldier) {}

    private MinecraftServer server;
    private UUID owner;
    private volatile boolean active, armed, confirmed;
    private volatile int tick;
    private volatile Pair pair;
    private volatile Hit first, second;
    private volatile String limit;
    private volatile RuntimeException failure;
    // Only the server accesses these entity references.
    private Pillager vanilla, soldier;

    // Client only. Keep originals until after the final timed readback.
    private ClientLevel level;
    private LocalPlayer viewer;
    private Path output;
    private long start, renderStart;
    private boolean captured;
    private Vec3 eye;
    private Matrix4f transform;
    private Pixel vanillaPixel, soldierPixel;
    private int stable;
    private final List<Frame> frames = new ArrayList<>();

    public void begin(Minecraft mc) throws IOException {
        ControlReview.requireHosted();
        require(server == null && Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.expectCompat")
                && ModList.get().isLoaded("activeragdoll") && ModList.get().isLoaded("tacz"), "Hosted mods only");
        server = mc.getSingleplayerServer();
        level = mc.level;
        viewer = mc.player;
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        output = home.resolve("frames");
        require(server != null && level != null && viewer != null
                && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && home.resolve("saves/Broken Accord Demo").equals(server.getWorldPath(LevelResource.ROOT).toRealPath())
                && Files.isDirectory(output, LinkOption.NOFOLLOW_LINKS), "Expected private isolated demo");
        try (var files = Files.list(output)) {
            require(files.findAny().isEmpty(), "Expected empty frames directory");
        }
        checkClient(mc);
        owner = viewer.getUUID();
        start = System.nanoTime();
        active = true;
        NeoForge.EVENT_BUS.register(this);
        LOG.info("BA_CLIENT CONTROL begin tacz=true activeragdoll=true limitMs=12000");
    }

    private void checkClient(Minecraft mc) {
        require(mc.getSingleplayerServer() == server && mc.level == level && mc.player == viewer
                && viewer.isSpectator() && mc.getCameraEntity() == viewer && mc.options.getCameraType().isFirstPerson()
                && mc.screen == null && mc.getOverlay() == null && !mc.isPaused(), "Lost spectator view");
    }

    private void checkServer() {
        var player = server.getPlayerList().getPlayer(owner);
        require(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource
                && player != null && server.isSingleplayerOwner(player.getGameProfile())
                && player.level() == server.overworld() && player.isSpectator(), "Lost private flat demo");
    }

    public void subjects(Pillager vanilla, Pillager soldier) {
        require(active && server.isSameThread() && pair == null, "Expected one server pair");
        checkServer();
        var world = server.overworld();
        require(vanilla.getClass() == Pillager.class && soldier.getClass().getName().equals("org.brokenaccord.Soldier")
                && vanilla.getType() == EntityType.PILLAGER && soldier.getType() == EntityType.PILLAGER
                && world.getEntity(vanilla.getId()) == vanilla && world.getEntity(soldier.getId()) == soldier
                && !vanilla.getUUID().equals(soldier.getUUID()), "Wrong control identities");
        this.vanilla = vanilla;
        this.soldier = soldier;
        pair = new Pair(new Actor(vanilla), new Actor(soldier));
    }

    public boolean ready() { return active && armed && first == null && failure == null && limit == null; }
    public boolean captured() { return captured; }

    private static boolean matched(Pillager a, Pillager b) {
        if (!a.isAlive() || !b.isAlive() || a.hurtTime != 0 || b.hurtTime != 0
                || a.getHealth() != b.getHealth() || a.getMaxHealth() != b.getMaxHealth()
                || a.getPose() != b.getPose() || !a.isNoAi() || !b.isNoAi()
                || !Objects.equals(a.getCustomName(), b.getCustomName())
                || a.isCustomNameVisible() != b.isCustomNameVisible()
                || Math.abs(a.getY() - b.getY()) > 0.05) return false;
        for (var slot : EquipmentSlot.values()) {
            if (!ItemStack.matches(a.getItemBySlot(slot), b.getItemBySlot(slot))) return false;
        }
        return true;
    }

    // Like the replay sampler, require simulation to confirm death after both callbacks.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void dying(LivingDeathEvent event) {
        if (!active || !server.isSameThread() || event.getEntity().level() != server.overworld()) return;
        var victim = event.getEntity();
        if (victim != vanilla && victim != soldier) {
            if (victim instanceof Pillager) stop("other_pillager_death");
            return;
        }
        var source = event.getSource();
        var hit = new Hit(victim.getId(), server.getTickCount(), System.nanoTime(),
                source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("unknown"));
        if (!armed || second != null || !hit.source.equals("minecraft:generic")
                || source.getEntity() != null || source.getDirectEntity() != null) stop("ambiguous_death");
        else if (first == null) first = hit;
        else if (first.id == hit.id || first.tick != hit.tick) stop("unmatched_deaths");
        else second = hit;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void afterTick(ServerTickEvent.Post event) {
        if (!active || event.getServer() != server || failure != null || limit != null) return;
        try {
            checkServer();
            int now = server.getTickCount();
            if (pair == null) return;
            var counters = BrokenAccord.profileCounters(server.overworld());
            require(counters.getOrDefault("matchId", -1L) == 1 && counters.getOrDefault("sector", -1L) == 1
                    && counters.getOrDefault("botsPerSide", -1L) == 0
                    && counters.getOrDefault("liveSoldiers", -1L) == 0, "Changed empty roster");
            if (first == null) {
                if (!matched(vanilla, soldier)) stop("unmatched_server_pair");
                else if (vanilla.getBoundingBox().getCenter().distanceToSqr(pair.vanilla.center) > 0.01
                        || soldier.getBoundingBox().getCenter().distanceToSqr(pair.soldier.center) > 0.01)
                    stop("moved_before_damage");
            } else if (!confirmed) {
                if (second != null && dead(vanilla) && dead(soldier)) confirmed = true;
                else if (now - first.tick > 3) stop("unconfirmed_pair");
            }
            tick = now;
        } catch (RuntimeException problem) {
            failure = problem;
        }
    }

    private static boolean dead(Pillager p) {
        return p.isDeadOrDying() && p.getHealth() <= 0 && p.deathTime > 0;
    }

    /** Forwarded by Main. No second living-render listener and no input or world writes. */
    public void frame(RenderLevelStageEvent event) {
        if (!active || failure != null || limit != null || frames.size() == ControlReview.COUNT) return;
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            renderStart = System.nanoTime();
            return;
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || pair == null || tick == 0
                || renderStart == 0) return;
        try {
            var mc = Minecraft.getInstance();
            checkClient(mc);
            var target = mc.getMainRenderTarget();
            require(target.width == 1280 && target.height == 720, "Changed framebuffer");
            var position = event.getCamera().getPosition();
            var matrix = new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
            Pillager a = tracked(pair.vanilla), b = tracked(pair.soldier);
            if (eye == null) {
                if (a == null || b == null || !matched(a, b) || a.tickCount < 5 || b.tickCount < 5) return;
                if (a.getBoundingBox().getCenter().distanceToSqr(pair.vanilla.center) > 0.01
                        || b.getBoundingBox().getCenter().distanceToSqr(pair.soldier.center) > 0.01) return;
                eye = position;
                transform = matrix;
                vanillaPixel = project(pair.vanilla.center);
                soldierPixel = project(pair.soldier.center);
                if (!inside(vanillaPixel) || !inside(soldierPixel)
                        || Math.abs(vanillaPixel.x - soldierPixel.x) < 220
                        || Math.abs(eye.distanceTo(pair.vanilla.center) - eye.distanceTo(pair.soldier.center)) > 0.5)
                    stop("unmatched_projection");
                return;
            }
            if (eye.distanceToSqr(position) >= 0.0001 || !transform.equals(matrix, 0.0001f)) {
                stop("camera_drift");
                return;
            }
            int index = frames.size();
            if (index == 0) {
                if (a == null || b == null || !matched(a, b)) {
                    stop("lost_baseline");
                    return;
                }
                if (++stable < 3) return;
            } else {
                if (second == null || renderStart - second.time < ControlReview.targetMs(index) * MS) return;
                if ((a != null && a.isAlive()) || (b != null && b.isAlive())) return;
            }
            if (blocked(pair.vanilla) || blocked(pair.soldier)) {
                stop("blocked_view");
                return;
            }
            for (var entity : level.entitiesForRendering()) {
                if (!(entity instanceof LivingEntity other) || other == viewer || other == a || other == b) continue;
                Pixel p = project(other.getBoundingBox().getCenter());
                if (near(p, vanillaPixel) || near(p, soldierPixel)) {
                    stop("other_living_entity");
                    return;
                }
            }
            int observedTick = tick;
            long read = System.nanoTime();
            NativeImage image = Screenshot.takeScreenshot(target);
            long end = System.nanoTime();
            frames.add(new Frame(image, renderStart, read, end, observedTick, state(a), state(b)));
            if (index == 0) armed = true;
            else if (end - second.time >= ControlReview.endMs(index) * MS) stop("late_window_" + index);
        } catch (RuntimeException problem) {
            failure = problem;
        } finally {
            renderStart = 0;
        }
    }

    private Pillager tracked(Actor actor) {
        var current = level.getEntity(actor.id);
        if (current == null) return null;
        require(current instanceof Pillager && current.getUUID().equals(actor.uuid), "Reused subject id");
        return (Pillager) current;
    }

    private static String state(Pillager p) {
        return p == null ? "absent" : p.isAlive() ? "live" : "dead";
    }

    private boolean blocked(Actor actor) {
        for (double dy : new double[] {-0.6, 0, 0.6}) {
            if (level.clip(new ClipContext(eye, actor.center.add(0, dy, 0), ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, viewer)).getType() != HitResult.Type.MISS) return true;
        }
        return false;
    }

    private Pixel project(Vec3 point) {
        Vec3 d = point.subtract(eye);
        var v = transform.transform(new Vector4f((float) d.x, (float) d.y, (float) d.z, 1));
        if (!(v.w > 0 && Math.abs(v.z) < v.w)) return null;
        return new Pixel(Math.round((1 + v.x / v.w) * 640), Math.round((1 - v.y / v.w) * 360));
    }

    private static boolean inside(Pixel p) {
        return p != null && p.x >= 108 && p.x <= 1172 && p.y >= 108 && p.y <= 612;
    }

    private static boolean near(Pixel p, Pixel anchor) {
        return p != null && Math.abs(p.x - anchor.x) < 128 && Math.abs(p.y - anchor.y) < 128;
    }

    public boolean tick(Minecraft mc) throws IOException {
        if (!active) return false;
        checkClient(mc);
        if (failure != null) throw failure;
        if (System.nanoTime() - start >= 12_000 * MS) stop("timeout");
        if (limit == null && (!confirmed || frames.size() < ControlReview.COUNT)) return true;
        try {
            save();
            if (failure != null) throw failure;
            captured = limit == null;
            if (captured) LOG.info("BA_CLIENT CONTROL CAPTURE frames=8 review=pending");
            else LOG.warn("BA_CLIENT CONTROL INCONCLUSIVE reason={} frames={} paired={} confirmed={}",
                    limit, frames.size(), pair != null, confirmed);
        } finally {
            close();
        }
        return false;
    }

    private void save() throws IOException {
        Hit last = second;
        if (last != null && vanillaPixel != null && soldierPixel != null) {
            LOG.info("BA_CLIENT CONTROL pair vanilla={} vid={} vx={} vy={} soldier={} sid={} sx={} sy={} "
                            + "tick={} source={} first={} gapUs={} confirmed={}",
                    pair.vanilla.uuid, pair.vanilla.id, vanillaPixel.x, vanillaPixel.y,
                    pair.soldier.uuid, pair.soldier.id, soldierPixel.x, soldierPixel.y,
                    last.tick, last.source, first.id, (last.time - first.time) / 1000, confirmed);
        }
        for (int i = 0; i < frames.size(); i++) {
            var f = frames.get(i);
            Path path = Files.createFile(output.resolve("control-" + i + ".png"));
            f.image.writeToFile(path);
            if (last != null) {
                LOG.info("BA_CLIENT CONTROL frame={} renderUs={} readUs={} dtUs={} tick={} vanilla={} soldier={} sha256={}",
                        i, (f.render - last.time) / 1000, (f.read - last.time) / 1000, (f.end - last.time) / 1000,
                        f.tick, f.vanilla, f.soldier, ControlReview.digest(Files.readAllBytes(path)));
            }
        }
    }

    private void stop(String reason) { if (limit == null) limit = reason; }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("CONTROL " + reason);
    }

    @Override public void close() {
        if (!active) return;
        active = false;
        try {
            NeoForge.EVENT_BUS.unregister(this);
        } finally {
            frames.forEach(f -> f.image.close());
            frames.clear();
        }
    }
}
