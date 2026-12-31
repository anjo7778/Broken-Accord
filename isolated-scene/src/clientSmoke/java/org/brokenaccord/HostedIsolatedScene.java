package org.brokenaccord;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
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
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.smoke.ragdoll.HostedRagdollChecks;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.Logger;

/** Additional provenance and visibility gates around the unchanged replay sampler. One use per VM. */
public final class HostedIsolatedScene implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long MS = 1_000_000L;
    private final HostedRagdollChecks replay = new HostedRagdollChecks();
    private Session session;
    private boolean used, armed, captured;

    public void begin(Minecraft mc, View view, long match) throws IOException {
        require(!used && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.expectCompat")
                && ModList.get().isLoaded("tacz") && ModList.get().isLoaded("activeragdoll"), "Hosted mods only");
        var server = mc.getSingleplayerServer();
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        Path frames = home.resolve("frames");
        require(server != null && mc.player != null && mc.level != null
                && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && home.resolve("saves/Broken Accord Demo").equals(server.getWorldPath(LevelResource.ROOT).toRealPath())
                && Files.isDirectory(frames, LinkOption.NOFOLLOW_LINKS), "Expected fresh isolated home");
        try (var files = Files.list(frames)) {
            require(files.findAny().isEmpty(), "Frames already exist");
        }
        require(match == 1 && view.stage() == Stage.ACTIVE && view.role() == Role.SPECTATE
                && view.spectatorCamera() && view.ragdoll() && view.settings().equals(new Settings(1, 30, 30))
                && view.objective() != null && view.objective().sector() == 1 && view.result() == null
                && view.route().size() == 2, "Expected first 1v1 spectator battle");
        used = true;
        Session next = new Session(mc, server, view, frames);
        next.checkClient(mc);
        NeoForge.EVENT_BUS.register(next);
        session = next;
        LOG.info("BA_CLIENT ISOLATED begin match=1 sector=1 bots=1 tickets=30 seconds=30 limitMs=12000");
    }

    public boolean captured() { return captured; }

    /** True while sampling. False ends observation, including a terminal inconclusive result. */
    public boolean tick(Minecraft mc) throws IOException {
        Session s = session;
        if (s == null) return false;
        boolean waiting = false;
        try {
            s.checkClient(mc);
            s.checkEvidence();
            if (System.nanoTime() - s.start >= 12_000 * MS) throw new Insufficient("timeout");
            if (!armed) {
                if (s.before == null) {
                    waiting = true;
                    return true;
                }
                replay.begin(mc, s.view, 1);
                armed = true;
            }
            try {
                if (replay.tick(mc)) {
                    waiting = true;
                    return true;
                }
            } catch (IllegalStateException problem) {
                // Only known evidence limits become inconclusive. Never mask a driver or privacy failure.
                String message = problem.getMessage();
                if (message != null && (message.equals("RAGDOLL Readback limit reached")
                        || message.equals("RAGDOLL Post-death sequence stalled")
                        || message.equals("RAGDOLL Client did not lose the live soldier")
                        || message.equals("RAGDOLL Missed death transition"))) throw new Insufficient(message);
                throw problem;
            }
            s.checkEvidence();
            Death death = s.first;
            if (death == null || !s.confirmed || s.cleanThrough < s.beforeTime)
                throw new Insufficient("unverified_baseline_or_first_death");
            s.saveBefore();
            LOG.info("BA_CLIENT ISOLATED first={} id={} side={} deathTick={} source={} shots={} checkedRenders={} minGap={}",
                    death.victim.uuid, death.victim.id, death.victim.side, death.tick, death.source,
                    s.shots, s.checked, s.minGap);
            captured = true;
            LOG.info("BA_CLIENT ISOLATED CAPTURE frames=9 review=pending");
        } catch (Insufficient reason) {
            s.saveBefore();
            LOG.warn("BA_CLIENT ISOLATED INCONCLUSIVE reason={} battleTick={} shots={} checkedRenders={} first={} confirmed={}",
                    reason.getMessage(), s.tick, s.shots, s.checked, s.first, s.confirmed);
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
            replay.close();
        } finally {
            try {
                NeoForge.EVENT_BUS.unregister(s);
            } finally {
                if (s.before != null) s.before.close();
            }
        }
    }

    private static final class Insufficient extends RuntimeException {
        Insufficient(String reason) { super(reason); }
    }
    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("ISOLATED " + reason);
    }
    private static void evidence(boolean ok, String reason) {
        if (!ok) throw new Insufficient(reason);
    }

    private record Actor(UUID uuid, int id, Side side) {
        Actor(Soldier bot) { this(bot.getUUID(), bot.getId(), bot.side); }
    }
    private record Pair(Actor nato, Actor edc) {
        Actor forSide(Side side) { return side == Side.NATO ? nato : edc; }
    }
    private record Death(Actor victim, int tick, Vec3 center, String source) {}
    private record Pixel(int x, int y) {}

    /** Keep live entities on their own threads. Only immutable observations cross the boundary. */
    public static final class Session {
        private final MinecraftServer server;
        private final UUID owner;
        private final ClientLevel level;
        private final LocalPlayer viewer;
        private final View view;
        private final Path output;
        private final long start = System.nanoTime();
        private volatile RuntimeException failure;
        private volatile Pair pair;
        private volatile Death first;
        private volatile boolean confirmed;
        private volatile long cleanThrough = Long.MIN_VALUE;
        private volatile int tick, shots;
        private Soldier victim; // server thread only

        // Render thread only. The sampler owns the other eight images.
        private final Set<UUID> rendered = new HashSet<>();
        private NativeImage before;
        private long beforeTime;
        private int beforeTick, checked, minGap = Integer.MAX_VALUE;
        private Vec3 eye;
        private Matrix4f transform;

        private Session(Minecraft mc, MinecraftServer server, View view, Path output) {
            this.server = server;
            this.viewer = mc.player;
            this.owner = viewer.getUUID();
            this.level = mc.level;
            this.view = view;
            this.output = output;
        }

        private void checkClient(Minecraft mc) {
            require(mc.getSingleplayerServer() == server && mc.player == viewer && mc.level == level
                    && viewer.isSpectator() && mc.getCameraEntity() == viewer && mc.options.getCameraType().isFirstPerson()
                    && mc.screen == null && mc.getOverlay() == null && !mc.isPaused(), "Lost spectator view");
        }

        private void checkEvidence() {
            if (failure != null) throw failure;
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void dying(LivingDeathEvent event) {
            if (!server.isSameThread() || failure != null || !(event.getEntity() instanceof Soldier dead)
                    || dead.level() != server.overworld()) return;
            var source = event.getSource();
            String type = source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
            if (pair == null || first != null || !new Actor(dead).equals(pair.forSide(dead.side))
                    || !(source.getEntity() instanceof Soldier shooter) || shooter.side == dead.side
                    || !new Actor(shooter).equals(pair.forSide(shooter.side))
                    || !(type.equals("tacz:bullet") || type.equals("tacz:bullet_ignore_armor"))) {
                failure = new Insufficient("ambiguous_casualty_" + type);
                return;
            }
            victim = dead;
            first = new Death(new Actor(dead), server.getTickCount(), dead.getBoundingBox().getCenter(), type);
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void afterTick(ServerTickEvent.Post event) {
            if (event.getServer() != server || failure != null) return;
            try {
                var world = server.overworld();
                var player = server.getPlayerList().getPlayer(owner);
                require(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                        && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                        && world.getChunkSource().getGenerator() instanceof FlatLevelSource
                        && player != null && server.isSingleplayerOwner(player.getGameProfile())
                        && player.level() == world && player.isSpectator(), "Expected private flat spectator demo");
                Battle b = BrokenAccord.battle;
                var counters = BrokenAccord.profileCounters(world);
                require(b != null && b.level == world && b.watchers.contains(owner) && b.players.isEmpty()
                        && counters.getOrDefault("matchId", -1L) == 1 && counters.getOrDefault("sector", -1L) == 1
                        && counters.getOrDefault("botsPerSide", -1L) == 1, "Changed battle");
                tick = counters.get("battleTick").intValue();
                shots = b.weapons.shots;
                evidence(b.weapons.available() && b.weapons.fallbacks == 0 && b.weapons.arrows == 0
                        && b.replacements == 0 && b.spawns <= 2 && counters.get("spawnRetries") == 0,
                        "fallback_or_changed_roster");
                if (pair == null) {
                    evidence(shots == 0 && b.deaths == 0 && b.hits == 0, "late_start");
                    if (b.spawns < 2) return;
                    Pair originals = initialPair(b);
                    LOG.info("BA_CLIENT ISOLATED pair nato={} natoId={} edc={} edcId={} battleTick={}",
                            originals.nato.uuid, originals.nato.id, originals.edc.uuid, originals.edc.id, tick);
                    pair = originals;
                }
                if (first == null) {
                    evidence(b.deaths == 0 && counters.get("liveSoldiers") == 2, "prior_loss");
                    if (shots == 0 && b.hits == 0) cleanThrough = System.nanoTime();
                } else {
                    evidence(shots > 0 && b.deaths <= 1 && counters.get("liveSoldiers") == 1,
                            "ambiguous_roster_loss");
                    if (b.deaths == 1 && victim.isDeadOrDying() && victim.getHealth() <= 0 && victim.deathTime > 0
                            && counters.get("pendingReplacements") == 1) confirmed = true;
                    evidence(confirmed || server.getTickCount() - first.tick <= Battle.STEP, "unconfirmed_death");
                }
            } catch (RuntimeException problem) {
                failure = problem;
            }
        }

        private Pair initialPair(Battle b) {
            var front = b.front();
            var lane = front.center().relative(front.forward().getClockWise(), -4);
            var a = lane.relative(front.forward(), -13);
            var z = lane.relative(front.forward(), 13);
            var world = b.level;
            Actor nato = null, edc = null;
            for (var actor : world.getEntitiesOfClass(LivingEntity.class,
                    new AABB(Vec3.atBottomCenterOf(a), Vec3.atBottomCenterOf(z)).inflate(5))) {
                if (!(actor instanceof Soldier bot) || bot.battle != b || !bot.isAlive() || !bot.rifle
                        || bot.isNoAi() || bot.hurtTime != 0 || bot.getHealth() != bot.getMaxHealth())
                    throw new Insufficient("occupied_or_damaged_lane");
                if (bot.side == Side.NATO) nato = new Actor(bot);
                else edc = new Actor(bot);
            }
            evidence(nato != null && edc != null && b.natoDeployed == 1 && b.edcDeployed == 1, "missing_pair");
            for (int i = -14; i <= 14; i++) {
                for (int j = -1; j <= 5; j++) {
                    BlockPos p = lane.relative(front.forward(), i).relative(front.forward().getClockWise(), j);
                    evidence(world.hasChunkAt(p) && world.getBlockState(p.below()).is(Blocks.GRASS_BLOCK)
                            && world.isEmptyBlock(p) && world.isEmptyBlock(p.above()), "uneven_or_obstructed_lane");
                }
            }
            return new Pair(nato, edc);
        }

        @SubscribeEvent
        public void rendered(RenderLivingEvent.Post<?, ?> event) {
            if (event.getEntity().level() == level) rendered.add(event.getEntity().getUUID());
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void scene(RenderLevelStageEvent event) {
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) rendered.clear();
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || pair == null || failure != null) return;
            try {
                var mc = Minecraft.getInstance();
                checkClient(mc);
                var buffer = mc.getMainRenderTarget();
                require(buffer.width == 1280 && buffer.height == 720, "Changed framebuffer");
                Vec3 position = event.getCamera().getPosition();
                Matrix4f matrix = new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
                if (before == null) {
                    evidence(shots == 0 && first == null, "no_pre_fire_render");
                    if (!rendered.contains(pair.nato.uuid) || !rendered.contains(pair.edc.uuid)) return;
                    eye = position;
                    transform = matrix;
                }
                evidence(eye.distanceToSqr(position) < 0.0001 && transform.equals(matrix, 0.0001f), "camera_drift");
                float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
                Death death = first;
                Pixel a = locate(pair.nato, partial, death);
                Pixel b = locate(pair.edc, partial, death);
                int gap = Math.abs(a.x - b.x);
                evidence(gap >= 48, "subject_overlap");
                minGap = Math.min(minGap, gap);
                for (var entity : level.entitiesForRendering()) {
                    if (!(entity instanceof LivingEntity other) || other == viewer
                            || other.getUUID().equals(pair.nato.uuid) || other.getUUID().equals(pair.edc.uuid)) continue;
                    Pixel p = project(other.getPosition(partial).add(0, other.getBbHeight() / 2, 0));
                    evidence(p == null || !near(a, p) && !near(b, p), "crossing_figure");
                }
                checked++;
                if (before == null) {
                    beforeTick = tick;
                    before = Screenshot.takeScreenshot(buffer);
                    beforeTime = System.nanoTime();
                    LOG.info("BA_CLIENT ISOLATED baseline battleTick={} natoX={} natoY={} edcX={} edcY={}",
                            beforeTick, a.x, a.y, b.x, b.y);
                }
            } catch (RuntimeException problem) {
                failure = problem;
            }
        }

        private Pixel locate(Actor actor, float partial, Death death) {
            boolean casualty = death != null && actor.equals(death.victim);
            var current = level.getEntity(actor.id);
            Vec3 center;
            if (casualty) {
                evidence(current == null || current.getUUID().equals(actor.uuid), "reused_id");
                center = death.center;
            } else {
                if (!(current instanceof Pillager bot) || !bot.getUUID().equals(actor.uuid) || !bot.isAlive()
                        || bot.isInvisible() || !rendered.contains(actor.uuid) || bot.getCustomName() == null
                        || !bot.getCustomName().getString().equals(actor.side.name()))
                    throw new Insufficient("lost_original_" + actor.side);
                evidence(before != null || bot.hurtTime == 0, "prior_tint");
                center = bot.getPosition(partial).add(0, bot.getBbHeight() / 2, 0);
            }
            Pixel point = project(center);
            evidence(point != null && point.x >= 96 && point.x <= 1184 && point.y >= 96 && point.y <= 624
                    && center.distanceToSqr(eye) <= 900 && clear(center) && clear(center.add(0, 0.6, 0))
                    && clear(center.add(0, -0.6, 0)), "blocked_or_unframed_" + actor.side);
            return point;
        }

        private boolean clear(Vec3 target) {
            return level.clip(new ClipContext(eye, target, ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, viewer)).getType() == HitResult.Type.MISS;
        }

        private Pixel project(Vec3 point) {
            Vec3 d = point.subtract(eye);
            var v = transform.transform(new Vector4f((float) d.x, (float) d.y, (float) d.z, 1));
            if (!(v.w > 0 && Math.abs(v.z) < v.w)) return null;
            return new Pixel(Math.round((1 + v.x / v.w) * 640), Math.round((1 - v.y / v.w) * 360));
        }

        private static boolean near(Pixel a, Pixel b) {
            return Math.abs(a.x - b.x) < 128 && Math.abs(a.y - b.y) < 128;
        }

        // Delay PNG encoding until the time-sensitive readbacks have ended.
        private void saveBefore() throws IOException {
            if (before == null) return;
            Path file = Files.createFile(output.resolve("isolated-before.png"));
            before.writeToFile(file);
            try {
                String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
                LOG.info("BA_CLIENT ISOLATED before battleTick={} preFire={} sha256={}",
                        beforeTick, cleanThrough >= beforeTime, hash);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
