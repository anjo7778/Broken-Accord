package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.brokenaccord.MovementControls.Button;
import org.brokenaccord.MovementObserver.Sample;
import org.brokenaccord.client.BattleClient;
import org.brokenaccord.smoke.gunplay.MovementRifle;
import org.lwjgl.glfw.GLFW;

import static org.brokenaccord.MovementControls.Button.*;

/** The smoke driver owns Quick demo, deployment and the normal End confirmation. */
public final class HostedPlayerMovement {
    // Each non-pulse phase requires its own fully rendered image. Releasing a held key
    // and a second press to leave a toggle are distinct observations.
    private enum Phase {
        STAND(6), BODY(4), WALK(12, FORWARD), SPRINT(14, FORWARD, Button.SPRINT),
        RUN(44, FORWARD, Button.SPRINT), STOP(12),
        C_FIRST(20, CRAWL), C_FIRST_WALK(20, CRAWL, FORWARD), C_FIRST_RELEASE(20),
        DUCK(10, CROUCH), DUCK_VIEW(4, CROUCH),
        RISE(12), DUCK_TAP(2, CROUCH), UPRIGHT(10), ADS(16, AIM), LEAN_L(12, AIM, LEFT), LEFT_BODY(5, AIM, LEFT),
        L_RELEASE(12, AIM), L_TAP(2, AIM, LEFT), L_CENTER(12, AIM),
        LEAN_R(12, AIM, RIGHT), RIGHT_BODY(5, AIM, RIGHT),
        R_RELEASE(12, AIM), R_TAP(2, AIM, RIGHT), R_CENTER(12, AIM),
        TRIGGER(2, AIM, FIRE), SHOT(5, AIM), RECOVER(16), AIM_TAP(2, AIM), REST(16),
        DOWN(14, PRONE), DOWN_BODY(4, PRONE), LOW_WALK(16, PRONE, FORWARD),
        UP(14), STAND_TAP(2, PRONE), UP_AGAIN(14),
        TACZ(14, CRAWL), TACZ_WALK(16, CRAWL, FORWARD), C_RELEASE(14),
        C_TAP(2, CRAWL), RECOVERED(16), FINAL(8);

        final int ticks;
        final Button[] buttons;
        Phase(int ticks, Button... buttons) { this.ticks = ticks; this.buttons = buttons; }
        boolean pulse() { return ticks == 2; }
        CameraType camera() {
            return switch (this) {
                case BODY, WALK, SPRINT, DUCK, LEFT_BODY, RIGHT_BODY, DOWN_BODY, LOW_WALK, TACZ_WALK,
                        RECOVERED -> CameraType.THIRD_PERSON_BACK;
                default -> CameraType.FIRST_PERSON;
            };
        }
    }

    private final String profile = System.getenv("BA_PLAYER_MOVEMENT");
    private final boolean movement = "movement".equals(profile);
    private final MinecraftServer server;
    private final LocalPlayer player;
    private final MovementRifle rifle;
    private final MovementControls keys;
    private final MovementObserver observer;
    private final Path frames;
    private final long start = System.nanoTime();
    private Phase phase;
    private Sample first;
    private Vec3 clientStart;
    private int ticks, deliveryWait, files, renders, angles, requested = -1, requestedAngle;
    private boolean registered, closed, turned;
    private float roll, neutralRoll, leftRoll, rightRoll;
    private boolean prone, crawl, nativeLow, nativeCrawl;
    private double walkSpeed;
    private int cPress, cRelease, cHeld, cMapped, cRender;
    private Sample beforeC, settledC, movedC;
    private double cTravel, localCTravel;
    private String firstResult;

    public HostedPlayerMovement(Minecraft mc, BattleMenu.View view) throws IOException {
        server = mc.getSingleplayerServer();
        player = mc.player;
        check(mc.isSameThread() && server != null && player != null && (movement || "base".equals(profile))
                && Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.expectCompat")
                && "true".equals(System.getenv("GITHUB_ACTIONS")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE")), "Hosted movement only");
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        frames = home.resolve("frames");
        check(home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && home.equals(mc.gameDirectory.toPath().toRealPath()) && frames.toRealPath().equals(frames)
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo"))
                && server.isSingleplayer() && !server.isPublished()
                && mc.options.getCameraType().isFirstPerson() && !mc.options.hideGui, "Unexpected demo or view");
        var mods = ModList.get();
        check(mods.isLoaded("tacz") && mods.isLoaded("activeragdoll")
                && mods.isLoaded("tacz_lean_crawl") == movement && mods.isLoaded("playeranimator") == movement,
                "Wrong mod combination");
        MovementObserver.checkView(view);
        rifle = new MovementRifle(mc);
        keys = new MovementControls(mc, rifle, movement);
        observer = new MovementObserver(server, player.getUUID(), rifle, view);
        try {
            keys.prepare();
            NeoForge.EVENT_BUS.register(observer);
            try { NeoForge.EVENT_BUS.register(this); }
            catch (RuntimeException | LinkageError e) {
                NeoForge.EVENT_BUS.unregister(observer);
                throw e;
            }
            registered = true;
            BrokenAccord.LOG.info("BA_CLIENT MOVEMENT START profile={} tacz=true activeragdoll=true tacz_lean_crawl={} playeranimator={} input=xvfb-keys-minecraft-mouse",
                    profile, movement, movement);
        } catch (RuntimeException | LinkageError e) {
            close(mc, true);
            throw e;
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void input(InputEvent.Key event) {
        if (event.getKey() != GLFW.GLFW_KEY_C) return;
        if (event.getAction() == GLFW.GLFW_PRESS) cPress++;
        if (event.getAction() == GLFW.GLFW_RELEASE) cRelease++;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void angles(ViewportEvent.ComputeCameraAngles event) {
        angles++;
        roll = event.getRoll();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void rendered(RenderFrameEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (phase != null && mc.player == player && mc.getCameraEntity() == player && mc.screen == null
                && mc.getOverlay() == null && !mc.options.hideGui && mc.options.getCameraType() == phase.camera())
            renders++;
    }

    public boolean tick(Minecraft mc) throws IOException {
        if (observer.failure != null) throw new IllegalStateException("Movement server " + phase, observer.failure);
        check(!closed && mc.getSingleplayerServer() == server && mc.player == player && player.isAlive()
                && !player.isCreative() && !player.isSpectator() && !player.isPassenger() && !BattleClient.pending()
                && mc.screen == null && !mc.isPaused() && System.nanoTime() - start < 110_000_000_000L,
                "Lost live client or timeout");
        var s = observer.latest;
        boolean focus = mc.mouseHandler.isMouseGrabbed() && mc.isWindowActive() && mc.getOverlay() == null;
        if (phase == null) {
            if (s == null || !focus) return true;
            enter(mc, Phase.STAND, s);
            return true;
        }
        check(focus, "Lost focus");
        if (!keys.delivered()) {
            if (++deliveryWait == 1 || deliveryWait == 40) keys.report(phase.name());
            check(deliveryWait < 40, "GLFW input state did not match requested keys");
            return true;
        }
        ticks++;
        if (phase == Phase.C_FIRST || phase == Phase.C_FIRST_WALK || phase == Phase.TACZ || phase == Phase.TACZ_WALK) {
            cHeld++;
            if (keys.crawlMappingDown()) cMapped++;
        }
        if (ticks == 1 || ticks == phase.ticks || ticks == phase.ticks + 60) keys.report(phase.name());
        check(ticks < phase.ticks + 95, "Stalled or missing response " + s);
        if (ticks < phase.ticks) return true;
        if (!phase.pulse()) {
            if (s.tick() - first.tick() < phase.ticks - 1 || !ready(s)) return true;
            // A catch-up client can have many ticks and no render. Never reuse the previous frame.
            if (requested < 0) {
                requested = renders;
                requestedAngle = angles;
            }
            if (renders <= requested || angles <= requestedAngle) return true;
            // The extra pre-aim sequence measures order dependence. Keep the original
            // 32 screenshots including the full post-Ctrl C sequence in both jobs.
            if (phase != Phase.C_FIRST && phase != Phase.C_FIRST_WALK && phase != Phase.C_FIRST_RELEASE)
                capture(mc, s);
        }
        Phase next = advance(mc, s);
        if (next == null) return false;
        enter(mc, next, s);
        return true;
    }

    private void enter(Minecraft mc, Phase next, Sample s) {
        phase = next;
        ticks = 0;
        deliveryWait = 0;
        first = s;
        clientStart = player.position();
        requested = -1;
        mc.options.setCameraType(phase.camera());
        if (phase == Phase.C_FIRST || phase == Phase.TACZ) {
            keys.verifyReleased();
            check(s.upright() && s.still() >= 3 && s.aim() < 0.05, "Bad native C starting pose");
            beforeC = s;
            cRender = renders;
            cMapped = cHeld = cPress = cRelease = 0;
        }
        keys.hold(phase.buttons);
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT PHASE name={} serverTick={} pos={} held={}",
                phase, s.tick(), s.position(), java.util.Arrays.toString(phase.buttons));
    }

    private boolean ready(Sample s) {
        return switch (phase) {
            case STAND, BODY, STOP, C_FIRST_RELEASE, UPRIGHT, REST, UP_AGAIN, RECOVERED, FINAL ->
                    s.upright() && s.still() >= 3 && s.aim() < 0.05 && player.getPose() == Pose.STANDING;
            case WALK -> s.upright() && !player.isSprinting() && distance(s) > 0.7;
            case SPRINT, RUN -> s.sprint() && player.isSprinting() && distance(s) > 1;
            case DUCK, DUCK_VIEW -> s.crouch() && s.pose() == Pose.CROUCHING && s.height() < 1.7 && player.isCrouching();
            case ADS, LEAN_L, LEAN_R, L_CENTER, R_CENTER -> s.aim() >= 0.85;
            case SHOT -> s.bullets() == 1 && s.rounds() == 29 && rifle.rounds(player.getMainHandItem()) == 29;
            default -> true;
        };
    }

    private double distance(Sample s) { return s.position().subtract(first.position()).horizontalDistance(); }

    private void capture(Minecraft mc, Sample s) throws IOException {
        String name = String.format(Locale.ROOT, "move-%02d-%s.png", ++files, phase.name().toLowerCase(Locale.ROOT));
        Path path = frames.resolve(name);
        check(!Files.exists(path) && mc.options.getCameraType() == phase.camera(), "Stale frame or camera");
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            check(image.getWidth() == 1280 && image.getHeight() == 720, "Frame size");
            image.writeToFile(path);
        }
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT FRAME file={} phase={} view={} render={} tick={} dt={} serverTravel={} clientTravel={} pos={} pose={} clientPose={} height={} eye={} clientEye={} sprint={} crouch={} aim={} roll={} rounds={} bullets={} health={} still={}",
                name, phase, phase.camera(), renders, s.tick(), s.tick() - first.tick(), distance(s),
                player.position().subtract(clientStart).horizontalDistance(), s.position(), s.pose(), player.getPose(),
                s.height(), s.eye(), player.getEyeHeight(), s.sprint(), s.crouch(), s.aim(), roll,
                s.rounds(), s.bullets(), s.health(), s.still());
    }

    private Phase advance(Minecraft mc, Sample s) {
        if (phase != Phase.TRIGGER) {
            int shots = phase.ordinal() < Phase.TRIGGER.ordinal() ? 0 : 1;
            check(s.bullets() == shots && s.rounds() == 30 - shots
                    && rifle.rounds(player.getMainHandItem()) == s.rounds(), "Unexpected shot or stack change");
        }
        switch (phase) {
            case BODY -> {
                // Look behind the deployment to run away from the overlapping firing lanes.
                // Same turn delta as mouse-look. The only source of translation is game input.
                player.turn(1200, 0);
                turned = true;
            }
            case WALK, SPRINT, RUN -> {
                double travel = distance(s);
                double speed = travel / (s.tick() - first.tick());
                double local = player.position().subtract(clientStart).horizontalDistance();
                check(local > 0.7 && travel > 0.7 && speed < 0.6, "No controlled travel");
                if (phase == Phase.WALK) walkSpeed = speed;
                if (phase == Phase.RUN) check(speed > walkSpeed && travel > 8, "No sustained sprint gain");
            }
            case RISE -> { if (s.upright()) return Phase.UPRIGHT; }
            case STOP, UPRIGHT -> keys.verifyReleased();
            case ADS -> neutralRoll = roll;
            case LEAN_L -> leftRoll = roll - neutralRoll;
            case LEAN_R -> rightRoll = roll - neutralRoll;
            case L_RELEASE -> { if (centered()) return Phase.L_CENTER; }
            case R_RELEASE -> { if (centered()) return Phase.R_CENTER; }
            case L_CENTER, R_CENTER -> check(centered(), "Lean stuck after release and second press");
            case RECOVER -> { if (s.aim() < 0.05) return Phase.REST; }
            case REST -> keys.verifyReleased();
            case DOWN -> prone = s.low();
            case LOW_WALK -> crawl = lowTravel(s);
            case UP -> { if (s.upright()) return Phase.UP_AGAIN; }
            case UP_AGAIN -> keys.verifyReleased();
            case C_FIRST, TACZ -> {
                settledC = s;
                if (phase == Phase.TACZ) nativeLow = s.low();
            }
            case C_FIRST_WALK, TACZ_WALK -> {
                movedC = s;
                cTravel = distance(s);
                localCTravel = player.position().subtract(clientStart).horizontalDistance();
                if (phase == Phase.TACZ_WALK) nativeCrawl = lowTravel(s);
            }
            case C_FIRST_RELEASE -> firstResult = nativeResult("first", s);
            case C_RELEASE -> { if (s.upright()) return Phase.RECOVERED; }
            case RECOVERED -> check(nativeResult("second", s).equals(firstResult), "C changed with input order");
            case FINAL -> {
                keys.verifyReleased();
                check(centered() && !player.isSprinting() && !player.isCrouching() && player.onGround()
                        && s.still() >= 8 && s.aim() < 0.05 && s.upright(), "No neutral recovery");
                boolean lean = Math.abs(leftRoll) > 1 && Math.abs(rightRoll) > 1 && leftRoll * rightRoll < 0;
                BrokenAccord.LOG.info("BA_CLIENT MOVEMENT ACTIONS leftDelta={} rightDelta={} opposingRoll={} ctrlLow={} ctrlTravel={} cLow={} cTravel={} visual=REVIEW_REQUIRED",
                        leftRoll, rightRoll, lean, prone, crawl, nativeLow, nativeCrawl);
                if (!nativeLow || !nativeCrawl)
                    BrokenAccord.LOG.info("BA_CLIENT MOVEMENT UNSUPPORTED binding=key.tacz.crawl.desc low={} travel={} trials=2", nativeLow, nativeCrawl);
                if (movement) check(lean && prone && crawl, "Movement controls inconclusive; inspect original frames");
                else check(!lean && !prone && !crawl, "Control unexpectedly responded to unbound inputs");
                close(mc, false);
                keys.verifyReleased();
                check(observer.failure == null, "Late server failure");
                BrokenAccord.LOG.info("BA_CLIENT MOVEMENT OBSERVED profile={} frames={} walk=true sprint=true crouch=true aim=true bullets=1 rounds=29 reserve=30 released=true restored=true visual=REVIEW_REQUIRED",
                        profile, files);
                return null;
            }
            default -> {}
        }
        return Phase.values()[phase.ordinal() + 1];
    }

    private boolean centered() { return Math.abs(roll - neutralRoll) < 1.0; }

    private String nativeResult(String order, Sample end) {
        keys.verifyReleased();
        long total = end.tick() - beforeC.tick();
        int low = end.lowTicks() - beforeC.lowTicks();
        int upright = end.standingTicks() - beforeC.standingTicks();
        int walkLowTicks = movedC.lowTicks() - settledC.lowTicks();
        boolean allLow = walkLowTicks == movedC.tick() - settledC.tick();
        String result = settledC.low() && movedC.low() && allLow && low >= 14 ? "observed"
                : movement && upright == total && low == 0 ? "unsupported" : "inconclusive";
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT NATIVE_C order={} result={} binding=key.tacz.crawl.desc key=key.keyboard.c glfw=true start={} settled={} moved={} end={} renders={} held={} mapped={} presses={} releases={} lowTicks={} standingTicks={} walkLowTicks={} serverTravel={} clientTravel={} released=true",
                order, result, beforeC.tick(), settledC.tick(), movedC.tick(), end.tick(), renders - cRender,
                cHeld, cMapped, cPress, cRelease, low, upright, walkLowTicks, cTravel, localCTravel);
        check(cHeld >= 30 && cPress == 1 && cRelease == 1 && cTravel > 0.12 && localCTravel > 0.12
                && !result.equals("inconclusive"), "Unresolved native C input " + order);
        return result;
    }

    private boolean lowTravel(Sample s) {
        return first.low() && s.low() && distance(s) > 0.12
                && player.position().subtract(clientStart).horizontalDistance() > 0.12;
    }

    private void close(Minecraft mc, boolean failed) {
        if (closed) return;
        closed = true;
        try { keys.close(failed); }
        finally {
            mc.options.setCameraType(CameraType.FIRST_PERSON);
            if (turned && mc.player == player) player.turn(-1200, 0);
            if (registered) {
                NeoForge.EVENT_BUS.unregister(this);
                NeoForge.EVENT_BUS.unregister(observer);
                registered = false;
            }
        }
    }

    public CompletableFuture<Void> abort(Minecraft mc) {
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT ABORT profile={} phase={} ticks={} frames={} sample={}",
                profile, phase, ticks, files, observer.latest);
        try { close(mc, true); }
        catch (RuntimeException | LinkageError e) {
            return server.submit(observer::abort).thenRun(() -> { throw e; });
        }
        return server.submit(observer::abort);
    }

    private void check(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException("Movement " + phase + " " + reason);
    }
}
