package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Reply;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.LabelScene.Pose;
import org.brokenaccord.LabelScene.Sample;
import org.brokenaccord.client.BattleClient;
import org.brokenaccord.client.ui.BattleUi;

/** Isolated Actions-only first-person trial. Main forwards each production name decision to label(). */
public final class HostedEnemyLabels implements AutoCloseable {
    private final Minecraft mc;
    private final MinecraftServer server;
    private final LocalPlayer initial;
    private final UUID owner;
    private final Role role;
    private final Path frames;
    private final LabelScene scene;
    private final long started = System.nanoTime();
    private volatile Pose requested = Pose.BEFORE;
    private volatile Sample latest;
    private volatile RuntimeException failure;
    private volatile boolean stagedDone, verified, closed;
    // Render thread only
    private LabelEvidence frame;
    private int serial, files, accepted, returnFrames, settled;
    private int life = 1;
    private boolean inWorld, rendered, clicked, submitted, complete;
    private LocalPlayer replacement;
    private DeathScreen deathFrame;
    private UUID oldRevision;
    private CompletableFuture<Reply> stop;

    public HostedEnemyLabels(Minecraft mc, Role role) throws IOException {
        this.mc = mc;
        this.role = role;
        server = mc.getSingleplayerServer();
        initial = mc.player;
        require(Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.expectCompat")
                && !Boolean.getBoolean("brokenaccord.gait") && !Boolean.getBoolean("brokenaccord.skins")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "Linux".equals(System.getenv("RUNNER_OS")) && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "anjo7778/Broken-Accord".equals(System.getenv("GITHUB_REPOSITORY"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE")) && System.getenv("BA_PLAYER_PACING") == null
                && System.getenv("BA_MATCH_PAUSE") == null && role != Role.NONE && role.name().equals(System.getenv("BA_ENEMY_LABELS"))
                && mc.isSameThread() && mc.isPaused() && initial != null && initial.isAlive() && mc.level != null
                && initial.isSpectator() == (role == Role.SPECTATE) && !initial.isCreative()
                && server != null && server.isSingleplayer() && !server.isPublished(), "hosted demo only");
        var mods = ModList.get();
        boolean tacz = mods.isLoaded("tacz");
        boolean gore = mods.isLoaded("activeragdoll");
        boolean ragdollified = mods.isLoaded("ragdollified");
        require("refs/heads/test/client-hud-enemy-labels-cc9fe22-provider1".equals(System.getenv("GITHUB_REF"))
                && "push".equals(System.getenv("GITHUB_EVENT_NAME")), "isolated provider1 push only");
        require(tacz && !gore && ragdollified
                && !mods.isLoaded("entityculling") && !mods.isLoaded("brokenaccord_trauma")
                && !mods.isLoaded("brokenaccord_performance"), "expected only TaCZ and Ragdollified for labels");
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        frames = home.resolve("frames");
        require(home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && mc.gameDirectory.toPath().toRealPath().equals(home)
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo"))
                && Files.isDirectory(frames, LinkOption.NOFOLLOW_LINKS) && frames.toRealPath().equals(frames), "private paths");
        owner = initial.getUUID();
        scene = new LabelScene(server, owner, role);
        NeoForge.EVENT_BUS.register(this);
        BrokenAccord.LOG.info("BA_CLIENT LABELS START role={} owner={} gait=false skins=false tacz={} activeragdoll={} ragdollified={}",
                role, owner, tacz, gore, ragdollified);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void serverTick(ServerTickEvent.Post event) {
        if (event.getServer() != server || closed || failure != null || verified) return;
        try {
            if (stagedDone && BrokenAccord.battle == null) {
                scene.restore();
                scene.verify();
                verified = true;
                return;
            }
            var step = requested;
            latest = scene.observe(step);
            if (step == Pose.FINISH) stagedDone = true;
        } catch (RuntimeException e) {
            failure = e;
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void death(LivingDeathEvent event) {
        if (closed || failure != null || !server.isSameThread()) return;
        try { scene.death(event); } catch (RuntimeException e) { failure = e; }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void respawn(PlayerEvent.PlayerRespawnEvent event) {
        if (closed || failure != null || !server.isSameThread() || !(event.getEntity() instanceof ServerPlayer p)) return;
        try { scene.respawn(p, event.isEndConquered()); } catch (RuntimeException e) { failure = e; }
    }

    @SubscribeEvent
    public void begin(RenderFrameEvent.Pre event) {
        serial++;
        frame = null;
        inWorld = rendered = false;
        boundary("PRE");
    }

    // Temporary diagnostics only. Never open the sampling interval from a probe.
    private void boundary(String stage) {
        if (serial > 0 && serial <= 48) {
            BrokenAccord.LOG.info("BA_CLIENT LABEL_CAMERA role={} serial={} stage={} inWorld={} rendered={} hideGui={}",
                    role, serial, stage, inWorld, rendered, mc.options.hideGui);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void hand(net.neoforged.neoforge.client.event.RenderHandEvent event) {
        boundary("HAND_" + event.getHand());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void hud(net.neoforged.neoforge.client.event.RenderGuiEvent.Pre event) {
        boundary("GUI_PRE");
    }

    private void cameraTrace(RenderLevelStageEvent event) {
        if (serial <= 0 || serial > 48 || mc.level == null || mc.player == null) return;
        var camera = event.getCamera();
        var s = frame == null ? null : frame.sample;
        BrokenAccord.LOG.info("BA_CLIENT LABEL_CAMERA role={} serial={} stage=ENTITIES inWorld={} eye={} yaw={} pitch={} viewer={} viewerId={} firstPerson={} tick={}",
                role, serial, inWorld, camera.getPosition(), camera.getYRot(), camera.getXRot(), mc.player.getUUID(),
                mc.player.getId(), mc.options.getCameraType().isFirstPerson(), s == null ? -1 : s.tick());
        if (s == null) return;
        for (var expected : s.actors()) {
            var entity = mc.level.getEntity(expected.id());
            if (!(entity instanceof Pillager actor)) {
                BrokenAccord.LOG.info("BA_CLIENT LABEL_CAMERA role={} serial={} missing={}", role, serial, expected);
                continue;
            }
            var box = actor.getBoundingBox();
            BrokenAccord.LOG.info("BA_CLIENT LABEL_CAMERA role={} serial={} expected={} actor={} uuid={} box={} inFrustum={} renderer={}",
                    role, serial, expected, actor.getId(), actor.getUUID(), box, event.getFrustum().isVisible(box),
                    mc.getEntityRenderDispatcher().getRenderer(actor).getClass().getName());
        }
    }

    private boolean playable() {
        return mc.level != null && mc.player != null && mc.player.isAlive() && !mc.isPaused() && mc.screen == null
                && mc.getOverlay() == null && mc.options.getCameraType().isFirstPerson() && !mc.options.hideGui
                && mc.getCameraEntity() == mc.player && mc.player.isSpectator() == (role == Role.SPECTATE)
                && owner.equals(mc.player.getUUID()) && mc.getSingleplayerServer() == server;
    }

    @SubscribeEvent
    public void world(RenderLevelStageEvent event) {
        if (closed || failure != null || requested == Pose.FINISH) return;
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY && playable()) {
            var sample = latest;
            boolean returning = clicked && mc.player != initial && life == 1;
            if (!returning && (sample == null || sample.pose() != requested || sample.life() != life)) return;
            frame = new LabelEvidence(mc, sample, serial);
            inWorld = true;
            boundary("AFTER_SKY");
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            cameraTrace(event);
        } else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL && inWorld) {
            inWorld = false;
            rendered = true;
            boundary("AFTER_LEVEL");
        }
    }

    /** Invoke on the render thread at the real nameplate branch with the actual world-space anchor.
     * Pass VANILLA, DEPTH_ONLY or SUPPRESSED once per decision, including non-roster names. */
    public void label(Pillager actor, UUID viewer, int viewerId, Role viewing, Role subject,
                      Vec3 anchor, float partial, String outcome) {
        if (serial > 0 && serial <= 48) {
            BrokenAccord.LOG.info("BA_CLIENT LABEL_CAMERA role={} serial={} stage=CALLBACK actor={} uuid={} inWorld={} rendered={} closed={} failure={}",
                    role, serial, actor.getId(), actor.getUUID(), inWorld, rendered, closed, failure != null);
        }
        if (!inWorld || closed || failure != null) return;
        try {
            frame.record(actor, viewer, viewerId, viewing, subject, anchor, partial, outcome);
        } catch (RuntimeException e) {
            failure = e;
        }
    }

    private boolean fresh() {
        var view = BattleUi.shownView();
        return view.stage() == Stage.ACTIVE && view.role() == role && view.objective() != null
                && view.spectatorCamera() == (role == Role.SPECTATE) && view.revision() != null
                && !view.revision().equals(oldRevision) && view.settings().equals(new BattleMenu.Settings(1, 30, 120))
                && view.route().size() == 2 && mc.level.dimension().location().toString().equals(view.dimension());
    }

    private boolean aligned(Sample s) {
        if (s == null || s.viewer().id() != mc.player.getId() || !s.viewer().uuid().equals(mc.player.getUUID())
                || !s.dimension().equals(mc.level.dimension().location().toString())
                || s.viewer().feet().distanceToSqr(mc.player.position()) > .01
                || mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(mc.player.getEyePosition()) > .01) return false;
        for (var cell : s.wall()) if (!mc.level.getBlockState(cell).is(net.minecraft.world.level.block.Blocks.STONE)) return false;
        for (var actor : s.actors()) {
            if (!(mc.level.getEntity(actor.id()) instanceof Pillager p) || !p.getUUID().equals(actor.uuid())
                    || !p.isAlive() || !p.isCustomNameVisible() || p.position().distanceToSqr(actor.feet()) > .01
                    || p.getPosition(0).distanceToSqr(actor.feet()) > .01) return false;
        }
        return true;
    }

    private void save(String tag, boolean world) throws IOException {
        require(++files <= 180, "frame cap");
        String name = role + "-" + serial + "-" + tag + ".png";
        Path destination = frames.resolve(name);
        require(Files.notExists(destination, LinkOption.NOFOLLOW_LINKS), "duplicate frame");
        try (var pixels = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(pixels.getWidth() == 1280 && pixels.getHeight() == 720, "frame dimensions");
            pixels.writeToFile(destination);
        }
        BrokenAccord.LOG.info("BA_CLIENT LABELS FRAME role={} serial={} file={} tag={} elapsedNs={} hud={} sample={}",
                role, serial, name, tag, System.nanoTime() - started, world && fresh(), world ? frame.sample : null);
        if (world) frame.log(destination);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void post(RenderFrameEvent.Post event) {
        boundary("POST");
        if (closed || failure != null || requested == Pose.FINISH) return;
        try {
            if (mc.screen instanceof DeathScreen screen && requested == Pose.COMBAT && deathFrame == null) {
                save("DEATH", false);
                deathFrame = screen;
                return;
            }
            if (!rendered || !playable() || frame == null || frame.serial != serial) return;
            var s = frame.sample;
            if (clicked && mc.player != initial && life == 1) {
                if (replacement == null) replacement = mc.player;
                require(mc.player == replacement, "extra replacement");
                save("RETURN-" + (++returnFrames), true);
                if (s == null || s.pose() != Pose.RETURN || s.life() != 2 || !aligned(s)) return;
                frame.verify();
                if (!fresh()) return;
                BrokenAccord.LOG.info("BA_CLIENT LABELS RETURN_VERIFIED role={} serial={} frames={} visualReview=pending",
                        role, serial, returnFrames);
                life = 2;
                requested = Pose.BEFORE;
                settled = 0;
                return;
            }
            if (s == null || s.life() != life || s.pose() != requested) return;
            require(mc.player == (life == 1 ? initial : replacement), "client body changed");
            if (!aligned(s) || !fresh()) {
                if (life == 2 && s.pose() == Pose.BEFORE) save("REACQUIRE-" + (++returnFrames), true);
                settled = 0;
                return;
            }
            if (++settled < 3) {
                if (life == 2 && s.pose() == Pose.BEFORE) save("REACQUIRE-" + (++returnFrames), true);
                if (s.pose() == Pose.ENTER || s.pose() == Pose.EXIT) {
                    save("L" + life + "-" + requested + "-EDGE" + settled, true);
                    frame.verify();
                }
                return;
            }
            save("L" + life + "-" + requested, true);
            frame.verify();
            accepted++;
            settled = 0;
            requested = switch (requested) {
                case BEFORE -> Pose.ENTER;
                case ENTER -> Pose.COVER;
                case COVER -> Pose.HOLD;
                case HOLD -> Pose.EXIT;
                case EXIT -> Pose.AFTER;
                case AFTER -> life == 1 && role != Role.SPECTATE ? Pose.COMBAT : Pose.FINISH;
                default -> throw new IllegalStateException("unexpected capture " + requested);
            };
        } catch (IOException | RuntimeException e) {
            failure = new IllegalStateException("label frame " + serial + " at " + requested, e);
        }
    }

    private void clickRespawn(DeathScreen screen) {
        require(role != Role.SPECTATE && mc.player == initial && initial.isDeadOrDying(), "unexpected death");
        for (var child : screen.children()) {
            if (child instanceof AbstractButton b && b.active && b.visible
                    && b.getMessage().getString().equals(Component.translatable("deathScreen.respawn").getString())) {
                oldRevision = BattleUi.shownView().revision();
                require(oldRevision != null, "missing pre-respawn revision");
                clicked = true;
                require(screen.mouseClicked(b.getX() + b.getWidth() / 2.0, b.getY() + b.getHeight() / 2.0, 0), "respawn click");
                return;
            }
        }
    }

    /** True only after normal END, fixture restoration and server summary. Never waits on a running future. */
    public boolean tick(Minecraft client) {
        require(client == mc && client.isSameThread() && !closed && mc.getSingleplayerServer() == server, "client context");
        if (failure != null) throw failure;
        if (System.nanoTime() - started >= 120_000_000_000L)
            throw new IllegalStateException("Enemy labels timeout " + requested + " latest=" + latest);
        if (deathFrame != null && mc.screen == deathFrame && !clicked) clickRespawn(deathFrame);
        if (!stagedDone) return false;
        if (stop == null) {
            if (!BattleClient.pending()) stop = BattleClient.read();
            return false;
        }
        if (!stop.isDone()) return false;
        var response = stop.join();
        require(response.accepted(), "stop response " + response.message());
        var view = response.view();
        if (!submitted) {
            require(view.stage() == Stage.ACTIVE && view.role() == role && view.allows(Action.END)
                    && view.settings().equals(new BattleMenu.Settings(1, 30, 120)) && view.route().size() == 2, "stop view");
            submitted = true;
            stop = BattleClient.submit(view, Action.END, view.settings());
            return false;
        }
        require(view.role() == Role.NONE && view.objective() == null
                && (view.stage() == Stage.RESULT || view.stage() == Stage.SETUP), "stop failed");
        if (!verified) return false;
        require(role == Role.SPECTATE ? accepted == 6 && !clicked : accepted == 12 && clicked && life == 2 && returnFrames > 0,
                "capture inventory");
        if (!complete) BrokenAccord.LOG.info("BA_CLIENT LABELS OBSERVED role={} accepted={} files={} visualReview=pending",
                role, accepted, files);
        complete = true;
        return true;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        NeoForge.EVENT_BUS.unregister(this);
        if (!verified && server.isRunning()) server.execute(() -> {
            try { scene.restore(); }
            catch (RuntimeException e) { BrokenAccord.LOG.error("BA_CLIENT LABELS CLEANUP_FAILED", e); }
        });
        BrokenAccord.LOG.info("BA_CLIENT LABELS CLOSED role={} verified={} complete={}", role, verified, complete);
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("Enemy labels " + reason);
    }
}
