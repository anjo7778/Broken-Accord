package org.brokenaccord.smoke.late;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BrokenAccord;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.Logger;

/** Passive continuation of the isolated scene. Main retains the only driver and all input. */
public final class HostedLateObservation implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long MS = 1_000_000L;
    private Session session;

    public void begin(Minecraft mc) throws IOException {
        if (!"true".equals(System.getenv("BA_LATE_OBSERVATION"))) return;
        require(session == null && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.expectCompat")
                && ModList.get().isLoaded("tacz") && ModList.get().isLoaded("activeragdoll"), "Hosted isolated mods only");
        var server = mc.getSingleplayerServer();
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        Path frames = home.resolve("frames");
        require(server != null && mc.player != null && mc.level != null
                && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && home.resolve("saves/Broken Accord Demo").equals(server.getWorldPath(LevelResource.ROOT).toRealPath())
                && Files.isDirectory(frames, LinkOption.NOFOLLOW_LINKS), "Expected isolated demo");
        session = new Session(server, mc.player, mc.level, Files.createDirectory(frames.resolve("late")));
        NeoForge.EVENT_BUS.register(session);
        LOG.info("BA_CLIENT LATE begin match=1 sector=1 limitMs=12000");
    }

    /** Enter only after the existing sampler has finished. Never extend an inconclusive early run. */
    public boolean tick(Minecraft mc, boolean captured) throws IOException {
        Session s = session;
        if (s == null) return false;
        boolean waiting = false;
        try {
            if (s.failure != null) throw s.failure;
            s.checkClient(mc);
            if (!captured) s.stop("early_inconclusive");
            if (s.death == null || s.eye == null) s.stop("missing_origin");
            if (s.frames.size() < LateReview.COUNT && s.limit == null) {
                long now = System.nanoTime();
                if (now - s.start >= 12_000 * MS || now - s.death.time >= LateReview.endMs(s.frames.size()) * MS)
                    s.stop("missed_window_" + s.frames.size());
                else {
                    waiting = true;
                    return true;
                }
            }
            s.save();
        } finally {
            if (!waiting) close();
        }
        return false;
    }

    @Override public void close() {
        Session s = session;
        if (s == null) return;
        session = null;
        try {
            NeoForge.EVENT_BUS.unregister(s);
        } finally {
            for (Frame f : s.frames) f.image.close();
            s.frames.clear();
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException("LATE " + message);
    }

    private record Death(UUID uuid, int id, String side, int tick, long time, Vec3 center) {}
    private record Pixel(int x, int y) {}
    private record Frame(NativeImage image, long renderUs, long readUs, long endUs, int tick,
                         String state, int nearby, int blocked, int render) {}

    public static final class Session {
        private final MinecraftServer server;
        private final UUID owner;
        private final long start = System.nanoTime();
        private volatile Death death;
        private volatile RuntimeException failure;
        private volatile String limit;
        private volatile int rosterTick = -1;

        // Only the render thread reads client state or owns native buffers.
        private final LocalPlayer viewer;
        private final ClientLevel level;
        private final Path output;
        private final List<Frame> frames = new ArrayList<>(LateReview.COUNT);
        private Vec3 eye;
        private Matrix4f transform;
        private Pixel anchor;
        private long renderStart;
        private int checked;
        private boolean nato, edc;

        private Session(MinecraftServer server, LocalPlayer viewer, ClientLevel level, Path output) {
            this.server = server;
            this.viewer = viewer;
            this.owner = viewer.getUUID();
            this.level = level;
            this.output = output;
        }

        private void stop(String reason) {
            if (limit == null) limit = reason;
        }

        private void checkClient(Minecraft mc) {
            require(mc.getSingleplayerServer() == server && mc.player == viewer && mc.level == level
                    && viewer.isSpectator() && mc.getCameraEntity() == viewer && mc.options.getCameraType().isFirstPerson()
                    && mc.screen == null && mc.getOverlay() == null && !mc.isPaused(), "Lost spectator");
        }

        // Independent timestamp on the same server event. The two original reviewers establish
        // the firing pair, lethal source and confirmation. LateReview joins on all four keys.
        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void dying(LivingDeathEvent event) {
            if (!server.isSameThread() || !(event.getEntity() instanceof Pillager bot)
                    || bot.level() != server.overworld() || !bot.getClass().getName().equals("org.brokenaccord.Soldier"))
                return;
            if (death != null || bot.getCustomName() == null) {
                stop("ambiguous_death");
                return;
            }
            death = new Death(bot.getUUID(), bot.getId(), bot.getCustomName().getString(),
                    server.getTickCount(), System.nanoTime(), bot.getBoundingBox().getCenter());
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void afterTick(ServerTickEvent.Post event) {
            if (event.getServer() != server || failure != null || limit != null) return;
            try {
                var player = server.getPlayerList().getPlayer(owner);
                require(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                        && player != null && server.isSingleplayerOwner(player.getGameProfile())
                        && player.level() == server.overworld() && player.isSpectator(), "Lost private spectator");
                var counters = BrokenAccord.profileCounters(server.overworld());
                require(counters.getOrDefault("matchId", -1L) == 1 && counters.getOrDefault("sector", -1L) == 1
                        && counters.getOrDefault("botsPerSide", -1L) == 1, "Changed battle");
                if (death == null) return;
                int tick = server.getTickCount();
                if (counters.get("soldierDeaths") == 1 && counters.get("liveSoldiers") == 1
                        && counters.get("pendingReplacements") == 1 && counters.get("spawnRetries") == 0)
                    rosterTick = tick;
                else if (rosterTick >= 0 || tick - death.tick > 5) stop("roster_changed");
            } catch (RuntimeException e) {
                failure = e;
            }
        }

        @SubscribeEvent
        public void rendered(RenderLivingEvent.Post<?, ?> event) {
            if (eye != null || !(event.getEntity() instanceof Pillager bot) || bot.level() != level
                    || bot.getCustomName() == null || !bot.isAlive()) return;
            String side = bot.getCustomName().getString();
            nato |= side.equals("NATO");
            edc |= side.equals("EDC");
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void scene(RenderLevelStageEvent event) {
            if (failure != null || limit != null || frames.size() == LateReview.COUNT) return;
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
                renderStart = System.nanoTime();
                nato = edc = false;
                return;
            }
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
            try {
                Minecraft mc = Minecraft.getInstance();
                checkClient(mc);
                var target = mc.getMainRenderTarget();
                require(target.width == 1280 && target.height == 720, "Changed framebuffer");
                var position = event.getCamera().getPosition();
                var matrix = new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
                if (eye == null) {
                    if (death != null) {
                        stop("no_live_camera_reference");
                        return;
                    }
                    if (!nato || !edc) return;
                    eye = position;
                    transform = matrix;
                }
                if (eye.distanceToSqr(position) >= 0.0001 || !transform.equals(matrix, 0.0001f)) {
                    stop("camera_drift");
                    return;
                }
                checked++;
                Death d = death;
                if (d == null) return;
                if (anchor == null) {
                    anchor = project(d.center);
                    if (anchor == null || anchor.x < 96 || anchor.x > 1184 || anchor.y < 96 || anchor.y > 624) {
                        stop("off_screen");
                        return;
                    }
                }
                var current = level.getEntity(d.id);
                if (current != null && (!current.getUUID().equals(d.uuid) || !(current instanceof Pillager))) {
                    stop("reused_id");
                    return;
                }
                int index = frames.size();
                if (renderStart - d.time < LateReview.targetMs(index) * MS) return;
                if (current != null && current.isAlive()) {
                    stop("still_alive");
                    return;
                }
                sample(mc, d, current == null ? "absent" : "dead",
                        event.getPartialTick().getGameTimeDeltaPartialTick(false));
            } catch (RuntimeException e) {
                failure = e;
            }
        }

        private Pixel project(Vec3 point) {
            var delta = point.subtract(eye);
            var v = transform.transform(new Vector4f((float) delta.x, (float) delta.y, (float) delta.z, 1));
            if (!(v.w > 0 && Math.abs(v.z) < v.w)) return null;
            return new Pixel(Math.round((1 + v.x / v.w) * 640), Math.round((1 - v.y / v.w) * 360));
        }

        private void sample(Minecraft mc, Death d, String state, float partial) {
            // Neither a clear ray nor an empty entity list rules out particles or a detached body.
            int nearby = 0, blocked = 0;
            for (var entity : level.entitiesForRendering()) {
                if (!(entity instanceof LivingEntity other) || other == viewer || other.getUUID().equals(d.uuid)) continue;
                Pixel p = project(other.getPosition(partial).add(0, other.getBbHeight() / 2, 0));
                if (p != null && Math.abs(p.x - anchor.x) < 128 && Math.abs(p.y - anchor.y) < 128) nearby++;
            }
            for (double y : new double[] {-0.6, 0, 0.6}) {
                if (level.clip(new ClipContext(eye, d.center.add(0, y, 0), ClipContext.Block.VISUAL,
                        ClipContext.Fluid.NONE, viewer)).getType() != HitResult.Type.MISS) blocked++;
            }
            int tick = rosterTick;
            if (tick <= d.tick) return;
            long read = System.nanoTime();
            long upper = LateReview.endMs(frames.size()) * MS;
            if (read - d.time >= upper || read - start >= 12_000 * MS) {
                stop("missed_window_" + frames.size());
                return;
            }
            NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            long end = System.nanoTime();
            frames.add(new Frame(image, (renderStart - d.time) / 1000, (read - d.time) / 1000,
                    (end - d.time) / 1000, tick, state, nearby, blocked, checked));
            if (end - d.time >= upper || end - start >= 12_000 * MS) stop("late_readback");
        }

        private void save() throws IOException {
            if (!frames.isEmpty()) {
                LOG.info("BA_CLIENT LATE subject={} id={} side={} match=1 deathTick={} x={} y={} fixed=true checkedRenders={} particles=unmeasured",
                        death.uuid, death.id, death.side, death.tick, anchor.x, anchor.y, checked);
                int index = 0;
                for (Frame f : frames) {
                    Path path = Files.createFile(output.resolve("late-" + index + ".png"));
                    f.image.writeToFile(path);
                    LOG.info("BA_CLIENT LATE frame={} subject={} targetMs={} renderUs={} readUs={} dtUs={} tick={} state={} nearby={} blockedRays={} render={} sha256={}",
                            index, death.uuid, LateReview.targetMs(index), f.renderUs, f.readUs, f.endUs, f.tick,
                            f.state, f.nearby, f.blocked, f.render, LateReview.digest(Files.readAllBytes(path)));
                    index++;
                }
            }
            if (failure != null) throw failure;
            if (limit != null) LOG.warn("BA_CLIENT LATE INCONCLUSIVE reason={} frames={}", limit, frames.size());
            else LOG.info("BA_CLIENT LATE CAPTURE frames=4 review=pending");
        }
    }
}
