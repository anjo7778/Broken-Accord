package org.brokenaccord.smoke.ragdoll;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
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
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.Logger;

/** One passive observation during the stationary spectator replay. Capture never certifies motion. */
public final class HostedRagdollChecks implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int[] AFTER_MS = {0, 85, 175, 325, 600, 1150};
    private static final int WIDTH = 1280, HEIGHT = 720;
    private static final long MS = 1_000_000L;
    private Session session;

    public void begin(Minecraft mc, View view, long match) throws IOException {
        require(session == null && Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.expectCompat")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && ModList.get().isLoaded("tacz") && ModList.get().isLoaded("activeragdoll"), "Hosted mods only");
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        Path frames = home.resolve("frames");
        var server = mc.getSingleplayerServer();
        require(server != null && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-")
                && home.resolve("saves").equals(server.getWorldPath(LevelResource.ROOT).toRealPath().getParent())
                && Files.isDirectory(frames, LinkOption.NOFOLLOW_LINKS), "Outside disposable client");
        require(match > 0 && view.stage() == Stage.ACTIVE && view.ragdoll()
                && view.role() == Role.SPECTATE && view.spectatorCamera()
                && view.objective() != null && view.objective().sector() == 1
                && mc.player != null && mc.level != null, "Expected active spectator replay");
        Session next = new Session(server, match, frames, mc.level, mc.player);
        next.checkClient(mc);
        session = next;
        NeoForge.EVENT_BUS.register(session);
        LOG.info("BA_CLIENT RAGDOLL begin match={} sector=1 tacz=true activeragdoll=true", match);
    }

    /** Called before the driver waits for the replay result. No input or server mutation. */
    public boolean tick(Minecraft mc) throws IOException {
        if (session == null) return false;
        try {
            Session s = session;
            if (s.failure != null) throw s.failure;
            s.checkClient(mc);
            if (s.frames.size() < 8 || s.death == null) return true;
            s.save();
            close();
            return false;
        } catch (IOException | RuntimeException e) {
            if (session != null) session.reportFailure();
            close();
            throw e;
        }
    }

    @Override public void close() {
        Session s = session;
        if (s == null) return;
        session = null;
        try {
            NeoForge.EVENT_BUS.unregister(s);
        } finally {
            s.frames.forEach(f -> f.image.close());
            s.frames.clear();
        }
    }

    private record Subject(UUID uuid, int id, String side) {}
    private record Death(Subject subject, Vec3 center, long time, int tick) {}
    private record Pending(Pillager bot, Death death) {}
    private record Confirmation(Death death, long time) {}
    private record Pixel(int x, int y) {}
    private record Seen(Vec3 center, Pixel pixel, boolean hurt, boolean separated) {}
    private record Neighbor(int id, Pixel pixel, boolean alive) {}
    private record Blocker(int id, int dx, int dy, boolean alive) {
        int distanceSquared() { return dx * dx + dy * dy; }
    }
    private record Exclusion(Rejection reason, Blocker blocker) {
        Exclusion(Rejection reason) { this(reason, null); }
    }
    private record OverlapSample(int id, int deathTick, int pre, int tick, long dtUs, Exclusion exclusion) {}
    private record Frame(NativeImage image, long time, int tick, Map<Subject, Seen> visible, Map<UUID, Exclusion> excluded,
                         String state, int renders) {}
    private record Choice(Death death, Pixel anchor, Frame previous, Frame latest,
                          boolean separated, boolean hurt) {
        int rank() { return (separated ? 2 : 0) + (hurt ? 0 : 1); }
    }
    private enum Rejection {
        EVENT_AGE, OFF_SCREEN, BLOCKED, NO_PAIR, STALE_PAIR, POSITION, PROJECTION,
        PRE_NOT_RENDERED, PRE_MARGIN, PRE_STATE, PRE_BLOCKED, PRE_OVERLAP, PRE_IDENTITY
    }
    private record Observation(int tick, long match, long sector, long battleTick, long lastRound,
                               Role winner, boolean spectator, int confirmed, int expired, int pending) {}

    /** Registered only while armed. Server callbacks publish immutable facts, never entities. */
    public static final class Session {
        private final MinecraftServer server;
        private final UUID owner;
        private final long match;
        private final long start = System.nanoTime();
        private final List<Pending> pending = new ArrayList<>(); // server thread
        private final ArrayBlockingQueue<Confirmation> confirmed = new ArrayBlockingQueue<>(32);
        private volatile RuntimeException failure;
        private volatile int verifiedTick = -1;
        private volatile Observation observation;
        private int confirmations, expired; // server thread

        // The render thread owns everything below.
        private final Path output;
        private final ClientLevel level;
        private final LocalPlayer camera;
        private final ArrayDeque<Frame> frames = new ArrayDeque<>();
        private final Map<UUID, Integer> rendered = new HashMap<>();
        private Vec3 eye;
        private Matrix4f transform;
        private Death death;
        private Pixel anchor;
        private boolean separated, preHurt;
        private int reads, deaths, visibleFrames;
        private int renderedSamples, projectedSamples, clearSamples, isolatedSamples, eligible;
        private final Map<Rejection, Integer> rejected = new EnumMap<>(Rejection.class);
        private final List<OverlapSample> overlapSamples = new ArrayList<>();
        private long lastRead;
        private long lastRender, selectionGap, confirmedAt, selectedAt, preGap, latestPre;
        private int attempts, liveWaits, spacingWaits;
        private long lastGap, lastLive, firstNonLive, lastSpacing, readStart, readEnd;
        private String firstState = "unseen";

        private Session(MinecraftServer server, long match, Path output, ClientLevel level, LocalPlayer camera) {
            this.server = server;
            this.owner = camera.getUUID();
            this.match = match;
            this.output = output;
            this.level = level;
            this.camera = camera;
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void dying(LivingDeathEvent event) {
            if (!(event.getEntity() instanceof Pillager bot) || bot.level().isClientSide()
                    || !server.isSameThread() || bot.level() != server.overworld()
                    || !bot.getClass().getName().equals("org.brokenaccord.Soldier")
                    || bot.getCustomName() == null || verifiedTick < 0) return;
            String side = bot.getCustomName().getString();
            if (!side.equals("NATO") && !side.equals("EDC")) return;
            if (pending.size() >= 32) {
                failure = new IllegalStateException("RAGDOLL death burst exceeded limit");
                return;
            }
            Subject key = new Subject(bot.getUUID(), bot.getId(), side);
            pending.add(new Pending(bot, new Death(key, bot.getBoundingBox().getCenter(),
                    System.nanoTime(), server.getTickCount())));
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void afterTick(ServerTickEvent.Post event) {
            if (event.getServer() != server || failure != null) return;
            try {
                var viewer = server.getPlayerList().getPlayer(owner);
                var counters = BrokenAccord.profileCounters(server.overworld());
                long observed = counters.getOrDefault("matchId", -1L);
                long sector = counters.getOrDefault("sector", -1L);
                boolean spectator = viewer != null && viewer.isSpectator();
                var last = BrokenAccord.lastRound(server.overworld()).orElse(null);
                int tick = server.getTickCount();
                observation = new Observation(tick, observed, sector, counters.getOrDefault("battleTick", -1L),
                        last == null ? -1L : last.matchId(), last == null ? Role.NONE : last.winner(),
                        spectator, confirmations, expired, pending.size());
                require(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                        && "Broken Accord Demo".equals(server.getWorldData().getLevelName()), "Lost private demo");
                require(viewer != null && server.isSingleplayerOwner(viewer.getGameProfile()), "Lost replay owner");
                require(spectator && viewer.level() == server.overworld(), "Lost overworld spectator");
                require(observed == match, last != null && last.matchId() == match
                        ? "Replay ended before capture completed" : "Missing or changed match");
                require(sector == 1L, "First front changed or unavailable");
                verifiedTick = tick;
                // A death callback alone can precede cancellation. Check the actual victim after simulation.
                pending.removeIf(p -> {
                    if (p.bot.isDeadOrDying() && p.bot.getHealth() <= 0 && p.bot.deathTime > 0) {
                        require(confirmed.offer(new Confirmation(p.death, System.nanoTime())), "Death queue overflow");
                        confirmations++;
                        return true;
                    }
                    // A lethal hit after the victim's tick will not advance deathTime until the next tick.
                    if (tick - p.death.tick < 2) return false;
                    expired++;
                    return true;
                });
            } catch (RuntimeException e) {
                failure = e;
            }
        }

        // Failure only. Keep render counters on the client and publish an immutable server
        // snapshot from the start of Post, including deaths still awaiting confirmation.
        private void reportFailure() {
            LOG.warn("BA_CLIENT RAGDOLL failure expectedMatch={} expectedSector=1 lastVerifiedTick={} observed={} elapsedMs={}",
                    match, verifiedTick, observation, (System.nanoTime() - start) / MS);
            LOG.warn("BA_CLIENT RAGDOLL sampling reads={} visibleFrames={} rendered={} projected={} clear={} isolated={} "
                            + "confirmedPolled={} eligible={} rejected={} selected={} deathTick={} postFrames={}",
                    reads, visibleFrames, renderedSamples, projectedSamples, clearSamples, isolatedSamples,
                    deaths, eligible, rejected, death == null ? "none" : death.subject.uuid,
                    death == null ? -1 : death.tick, death == null ? 0 : frames.size() - 2);
            if (death != null) LOG.warn("BA_CLIENT RAGDOLL transition id={} {}", death.subject.id, timing());
            reportOverlaps();
        }

        // Outside the capture loop and the reviewer's eleven RAGDOLL rows. Keep no
        // image or entity references beyond the ordinary rolling window.
        private void reportOverlaps() {
            for (var sample : overlapSamples) {
                var exclusion = sample.exclusion;
                Blocker blocker = exclusion == null ? null : exclusion.blocker;
                LOG.info("BA_CLIENT REPLAY_OVERLAP id={} deathTick={} pre={} tick={} dtUs={} status={} neighbor={} dx={} dy={} neighborState={}",
                        sample.id, sample.deathTick, sample.pre, sample.tick, sample.dtUs,
                        exclusion == null ? "VISIBLE" : exclusion.reason,
                        blocker == null ? -1 : blocker.id, blocker == null ? 0 : blocker.dx, blocker == null ? 0 : blocker.dy,
                        blocker == null ? "none" : blocker.alive ? "live" : "dead");
            }
            overlapSamples.clear();
        }

        // Format only after sampling. Ages refer to the original server callback, never
        // queue delivery or the first frame on which the client lost the soldier.
        private long ageUs(long time) {
            return time == 0 ? -1 : Math.floorDiv(time - death.time, 1000L);
        }

        private String timing() {
            return "confirmUs=" + ageUs(confirmedAt) + " selectedUs=" + ageUs(selectedAt)
                    + " latestPreUs=" + ageUs(latestPre) + " preGapUs=" + preGap / 1000
                    + " selectionGapUs=" + selectionGap / 1000
                    + " attempts=" + attempts + " lastRenderUs=" + ageUs(lastRender) + " lastGapUs=" + lastGap / 1000
                    + " liveWaits=" + liveWaits + " lastLiveUs=" + ageUs(lastLive)
                    + " spacingWaits=" + spacingWaits + " lastSpacingUs=" + ageUs(lastSpacing)
                    + " firstNonLiveUs=" + ageUs(firstNonLive) + " firstState=" + firstState
                    + " readStartUs=" + ageUs(readStart) + " readEndUs=" + ageUs(readEnd);
        }

        private void checkClient(Minecraft mc) {
            require(mc.getSingleplayerServer() == server && mc.level == level && mc.player == camera
                    && camera.isSpectator() && mc.getCameraEntity() == camera && mc.options.getCameraType().isFirstPerson()
                    && !mc.isPaused() && mc.screen == null && mc.getOverlay() == null
                    && System.nanoTime() - start < 12_000 * MS,
                    "Replay interrupted or timed out, reads=" + reads + " visibleFrames=" + visibleFrames
                            + " confirmed=" + deaths + " selected=" + (death != null));
        }

        @SubscribeEvent
        public void rendered(RenderLivingEvent.Post<?, ?> event) {
            if (event.getEntity() instanceof Pillager bot && bot.level() == level)
                rendered.merge(bot.getUUID(), 1, Integer::sum);
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void scene(RenderLevelStageEvent event) {
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) rendered.clear();
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || verifiedTick < 0
                    || failure != null || frames.size() == 8) return;
            try {
                Minecraft mc = Minecraft.getInstance();
                checkClient(mc);
                var target = mc.getMainRenderTarget();
                Vec3 position = event.getCamera().getPosition();
                Matrix4f matrix = new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
                if (eye == null) {
                    eye = position;
                    transform = matrix;
                }
                require(target.width == WIDTH && target.height == HEIGHT && eye.distanceToSqr(position) < 0.0001
                        && transform.equals(matrix, 0.0001f), "Camera, projection or framebuffer changed");
                sample(mc, event.getPartialTick().getGameTimeDeltaPartialTick(false));
            } catch (RuntimeException e) {
                failure = e;
            }
        }

        private void select(float partial) {
            // Compare every eligible casualty available at this render. Never wait for a
            // better one at the cost of losing the first post-event pose.
            Choice best = null;
            Confirmation next;
            while ((next = confirmed.poll()) != null) {
                deaths++;
                if (death != null) continue;
                // A confirmation may arrive while another candidate is being assessed.
                Choice choice = assess(next.death, System.nanoTime(), partial);
                if (choice != null && (best == null || choice.rank() > best.rank())) {
                    best = choice;
                    confirmedAt = next.time;
                }
            }
            if (best != null) {
                selectedAt = System.nanoTime();
                selectionGap = lastGap;
                preGap = best.latest.time - best.previous.time;
                latestPre = best.latest.time;
                while (frames.peekFirst() != best.previous) frames.removeFirst().image.close();
                while (frames.peekLast() != best.latest) frames.removeLast().image.close();
                anchor = best.anchor;
                death = best.death;
                separated = best.separated;
                preHurt = best.hurt;
                lastRead = best.latest.time;
            }
        }

        private void sample(Minecraft mc, float partial) {
            if (death == null || frames.size() == 2) {
                long now = System.nanoTime();
                lastGap = lastRender == 0 ? 0 : now - lastRender;
                lastRender = now;
            }
            select(partial);
            if (death == null) {
                if (reads != 0 && System.nanoTime() - lastRead < 50 * MS) return;
                Map<UUID, Exclusion> excluded = new HashMap<>();
                Map<Subject, Seen> visible = visibleSoldiers(partial, excluded);
                // The server can confirm during projection and visibility rays. Before
                // evicting a baseline or spending this render on another rolling read,
                // give that confirmation the same chance at the current framebuffer.
                select(partial);
                if (death == null) {
                    if (!visible.isEmpty()) visibleFrames++;
                    if (frames.size() == 6) frames.removeFirst().image.close();
                    capture(mc, visible, excluded, "alive", 1);
                    return;
                }
            }

            int index = frames.size() - 2;
            if (index == 0) attempts++;
            var entity = level.getEntity(death.subject.id);
            require(entity == null || entity.getUUID().equals(death.subject.uuid), "Reused casualty ID");
            boolean alive = entity instanceof Pillager bot && bot.isAlive();
            String state = entity == null ? "absent" : "dead";
            // Selection, projection and closing discarded images can consume the
            // remaining spacing interval. Decide against the clock here, not at entry.
            long now = System.nanoTime();
            long elapsed = now - death.time;
            if (index == 0) {
                if (alive) lastLive = now;
                else if (firstNonLive == 0) {
                    firstNonLive = now;
                    firstState = state;
                }
            }
            require(elapsed < 1800 * MS, "Post-death sequence stalled");
            if (elapsed < AFTER_MS[index] * MS) return;
            if (now - lastRead < 40 * MS) {
                if (index == 0) {
                    spacingWaits++;
                    lastSpacing = now;
                }
                return;
            }
            if (alive) {
                require(index == 0 && elapsed < 300 * MS, "Client did not lose the live soldier");
                liveWaits++;
                return;
            }
            require(index != 0 || elapsed < 350 * MS, "Missed death transition");
            capture(mc, Map.of(), Map.of(), state, rendered.getOrDefault(death.subject.uuid, 0));
        }

        private void capture(Minecraft mc, Map<Subject, Seen> visible, Map<UUID, Exclusion> excluded,
                             String state, int renders) {
            require(++reads <= 192, "Readback limit reached");
            int tick = verifiedTick;
            boolean first = death != null && frames.size() == 2;
            if (first) readStart = System.nanoTime();
            NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            lastRead = System.nanoTime();
            if (first) {
                readEnd = lastRead;
                if (readEnd - death.time >= 350 * MS) {
                    image.close();
                    throw new IllegalStateException("RAGDOLL First readback missed death transition");
                }
            }
            frames.addLast(new Frame(image, lastRead, tick, visible, excluded, state, renders));
        }

        private Choice reject(Rejection reason) {
            rejected.merge(reason, 1, Integer::sum);
            return null;
        }

        private static Exclusion exclusion(Frame frame, Subject who) {
            if (frame.visible.containsKey(who)) return null;
            Exclusion excluded = frame.excluded.get(who.uuid);
            if (excluded != null) return excluded;
            return new Exclusion(frame.visible.keySet().stream().anyMatch(key -> key.uuid.equals(who.uuid))
                    ? Rejection.PRE_IDENTITY : Rejection.PRE_NOT_RENDERED);
        }

        private void recordOverlap(Death candidate, Frame frame, int pre) {
            overlapSamples.add(new OverlapSample(candidate.subject.id, candidate.tick, pre,
                    frame.tick, Math.floorDiv(frame.time - candidate.time, 1000L), exclusion(frame, candidate.subject)));
        }

        // Keep only two adjacent pre-event frames. The client may learn about a kill one
        // frame later, so a still-live render after the server event is never a baseline.
        private Choice assess(Death candidate, long now, float partial) {
            if (now < candidate.time || now - candidate.time >= 300 * MS) return reject(Rejection.EVENT_AGE);
            Pixel pixel = project(candidate.center);
            if (pixel == null) return reject(Rejection.OFF_SCREEN);
            if (!clear(candidate.center)) return reject(Rejection.BLOCKED);
            Frame previous = null;
            Frame latest = null;
            for (Frame frame : frames) {
                if (frame.time >= candidate.time) break;
                previous = latest;
                latest = frame;
            }
            if (previous == null) return reject(Rejection.NO_PAIR);
            if (candidate.time - previous.time > 350 * MS
                    || candidate.time - latest.time > 200 * MS) return reject(Rejection.STALE_PAIR);
            boolean isolated = true, hurt = false;
            for (Frame frame : List.of(previous, latest)) {
                Seen seen = frame.visible.get(candidate.subject);
                if (seen == null) {
                    Rejection reason = exclusion(frame, candidate.subject).reason;
                    if (reason == Rejection.PRE_OVERLAP && overlapSamples.size() < 64) {
                        recordOverlap(candidate, previous, 0);
                        recordOverlap(candidate, latest, 1);
                    }
                    return reject(reason);
                }
                if (seen.center.distanceToSqr(candidate.center) > 2.5 * 2.5) return reject(Rejection.POSITION);
                if (Math.hypot(seen.pixel.x - pixel.x, seen.pixel.y - pixel.y) > 70)
                    return reject(Rejection.PROJECTION);
                isolated &= seen.separated;
                hurt |= seen.hurt;
            }
            for (var entity : level.entitiesForRendering()) {
                if (entity instanceof Pillager bot && !bot.getUUID().equals(candidate.subject.uuid)
                        && rendered.containsKey(bot.getUUID())) {
                    Pixel other = project(bot.getPosition(partial).add(0, bot.getBbHeight() * 0.5, 0));
                    if (other != null && nearby(pixel, other)) isolated = false;
                }
            }
            eligible++;
            return new Choice(candidate, pixel, previous, latest, isolated, hurt);
        }

        private static boolean nearby(Pixel a, Pixel b) {
            return Math.abs(b.x - a.x) < 48 && Math.abs(b.y - a.y) < 64;
        }

        private Map<Subject, Seen> visibleSoldiers(float partial, Map<UUID, Exclusion> excluded) {
            Map<Subject, Seen> visible = new HashMap<>();
            List<Neighbor> others = new ArrayList<>();
            for (var entity : level.entitiesForRendering()) {
                if (!(entity instanceof Pillager bot) || !rendered.containsKey(bot.getUUID())) continue;
                renderedSamples++;
                Vec3 center = bot.getPosition(partial).add(0, bot.getBbHeight() * 0.5, 0);
                Pixel pixel = project(center);
                if (pixel == null) {
                    excluded.put(bot.getUUID(), new Exclusion(Rejection.PRE_MARGIN));
                    continue;
                }
                projectedSamples++;
                others.add(new Neighbor(bot.getId(), pixel, bot.isAlive()));
                if (!bot.isAlive() || bot.isInvisible() || bot.getCustomName() == null
                        || rendered.get(bot.getUUID()) != 1) {
                    excluded.put(bot.getUUID(), new Exclusion(Rejection.PRE_STATE));
                    continue;
                }
                if (!clear(center) || !clear(center.add(0, 0.6, 0)) || !clear(center.add(0, -0.6, 0))) {
                    excluded.put(bot.getUUID(), new Exclusion(Rejection.PRE_BLOCKED));
                    continue;
                }
                String side = bot.getCustomName().getString();
                visible.put(new Subject(bot.getUUID(), bot.getId(), side), new Seen(center, pixel, bot.hurtTime > 0, false));
            }
            // Ignore overlapping silhouettes even if both entities were submitted to the renderer.
            clearSamples += visible.size();
            visible.entrySet().removeIf(entry -> {
                Pixel a = entry.getValue().pixel;
                Blocker nearest = null;
                for (Neighbor other : others) {
                    // Distinct entities can project to identical coordinates. Only
                    // skip the subject's own Pixel instance, never an equal position.
                    if (other.pixel == a) continue;
                    int dx = other.pixel.x - a.x, dy = other.pixel.y - a.y;
                    if (Math.abs(dx) >= 22 || Math.abs(dy) >= 38) continue;
                    Blocker blocker = new Blocker(other.id, dx, dy, other.alive);
                    if (nearest == null || blocker.distanceSquared() < nearest.distanceSquared()
                            || blocker.distanceSquared() == nearest.distanceSquared() && blocker.id < nearest.id)
                        nearest = blocker;
                }
                if (nearest == null) return false;
                excluded.put(entry.getKey().uuid, new Exclusion(Rejection.PRE_OVERLAP, nearest));
                return true;
            });
            isolatedSamples += visible.size();
            visible.replaceAll((key, a) -> new Seen(a.center, a.pixel, a.hurt,
                    others.stream().noneMatch(b -> b.pixel != a.pixel && nearby(a.pixel, b.pixel))));
            return visible;
        }

        private boolean clear(Vec3 point) {
            return level.clip(new ClipContext(eye, point, ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, camera)).getType() == HitResult.Type.MISS;
        }

        private Pixel project(Vec3 center) {
            Vec3 d = center.subtract(eye);
            Vector4f v = transform.transform(new Vector4f((float) d.x, (float) d.y, (float) d.z, 1));
            if (!(v.w > 0 && Math.abs(v.z) < v.w && d.lengthSqr() <= 30 * 30)) return null;
            int x = Math.round((1 + v.x / v.w) * WIDTH / 2);
            int y = Math.round((1 - v.y / v.w) * HEIGHT / 2);
            return x >= 96 && x <= WIDTH - 96 && y >= 96 && y <= HEIGHT - 96 ? new Pixel(x, y) : null;
        }

        private void save() throws IOException {
            reportOverlaps();
            Subject who = death.subject;
            LOG.info("BA_CLIENT RAGDOLL subject={} id={} side={} match={} deathTick={} x={} y={} reads={} candidates={} separatedAtSelection={} preHurt={} {}",
                    who.uuid, who.id, who.side, match, death.tick, anchor.x, anchor.y, reads, deaths, separated, preHurt, timing());
            int i = 0;
            for (Frame frame : frames) {
                Path path = Files.createFile(output.resolve("ragdoll-" + i + ".png"));
                frame.image.writeToFile(path);
                Seen seen = frame.visible.get(who);
                LOG.info("BA_CLIENT RAGDOLL frame={} subject={} dtUs={} tick={} state={} renders={} x={} y={} sha256={}",
                        i++, who.uuid, Math.floorDiv(frame.time - death.time, 1000L), frame.tick,
                        frame.state, frame.renders, seen == null ? anchor.x : seen.pixel.x,
                        seen == null ? anchor.y : seen.pixel.y, RagdollReview.digest(path));
            }
            LOG.info("BA_CLIENT RAGDOLL CAPTURE frames=8 review=pending");
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("RAGDOLL " + reason);
    }
}
