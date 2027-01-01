package org.brokenaccord.smoke;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;
import org.brokenaccord.HostedIsolatedScene;
import org.brokenaccord.HostedControlScene;
import org.brokenaccord.HostedCombatScene;
import org.brokenaccord.HostedPlayerCrossing;
import org.brokenaccord.HostedPlayerMovement;
import org.brokenaccord.HostedDeployment;
import org.brokenaccord.HostedDeadline;
import org.brokenaccord.HostedGait;
import org.brokenaccord.smoke.control.HostedCombatObservation;
import org.brokenaccord.smoke.control.HostedRagdollControl;
import org.brokenaccord.smoke.control.HostedRagdollStatus;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.brokenaccord.HostedShotScene;
import org.brokenaccord.client.BattleClient;
import org.brokenaccord.client.BattleMap;
import org.brokenaccord.client.mapview.MapLayout;
import org.brokenaccord.tacmap.LocalPlayer;
import org.brokenaccord.tacmap.TacticalMap;
import org.brokenaccord.smoke.accessibility.HostedMenuChecks;
import org.brokenaccord.smoke.editor.HostedEditorChecks;
import org.brokenaccord.smoke.gunplay.HostedGunplayChecks;
import org.brokenaccord.smoke.late.HostedLateObservation;
import org.brokenaccord.smoke.player.HostedPlayerChecks;
import org.brokenaccord.smoke.projectile.HostedProjectileChecks;
import org.brokenaccord.smoke.ragdoll.HostedRagdollChecks;
import org.brokenaccord.smoke.reload.HostedReloadChecks;
import org.slf4j.Logger;

/** GitHub Actions development client only. Drives real widgets and observes the local server. */
@EventBusSubscriber(modid = "brokenaccord", value = Dist.CLIENT)
public final class HostedClientSmoke {
    private static final Logger LOG = LogUtils.getLogger();
    private enum Step {
        TITLE, PLAY, SEARCH_DEMO, SETUP, SIDE, CONFIRM, ACTIVE, PLAYER_CHECK, REJOINED,
        SHOT_SCENE, GUNPLAY, PROJECTILE, RETIRE_SCENE, RELOAD, PAUSE_LANE, RESTORE_PLAYER, MENU,
        OPTIONS, MOTION_ON, HUD_OFF, HUD_ON, RESTORED, VANILLA_OPTIONS, SETTINGS_BACK, PAUSED_AGAIN, END, STOPPED,
        MODE, OBSERVER_SETUP, SHORT_CLOCK, OBSERVE, CONFIRM_CAMERA, CAMERA, ASCEND, FLIGHT, DEADLINE,
        MOVEMENT_SETUP, MOVEMENT,
        ISOLATED_SWITCH, ISOLATED_SAMPLE, CONTROL_SAMPLE, COMBAT_SETUP, COMBAT_SAMPLE, COMBAT_END, CROSSING, GAIT, CAPACITY_LIMIT, DEPLOYMENT_SETUP, DEPLOYMENT_HUD, SQUAD_BATTLE, CAPACITY_BATTLE,
        RESULT, REPLAY, REPLAY_ACTIVE, REPLAY_RESULT, RETURN,
        QUIT_WORLD, RETURN_TITLE, VANILLA_TITLE, RESTORED_TITLE,
        PACING, PACING_STOP, MATCH_PAUSE, MATCH_PAUSE_STOP, LABEL_SETUP, LABEL_WATCH, LABELS,
        OPEN_FOR_QUIT, START_FOR_QUIT, PAUSE_ACTIVE, QUIT_ACTIVE, REOPEN_AFTER_QUIT,
        LOAD_AFTER_QUIT, CHECK_AFTER_QUIT, QUIT_CLEAN, FINAL_TITLE,
        OPEN_WALK, START_WALK, WALKING, WALK_SUMMARY, WALK_RESULT, WALK_RETURN, WALK_QUIT, WALK_TITLE, DONE
    }
    private static final Role[] ROLES = { Role.NATO, Role.EDC, Role.SPECTATE };
    private static final boolean MODS = Boolean.getBoolean("brokenaccord.expectCompat");
    private static final HostedMenuChecks ACCESS = new HostedMenuChecks();
    private static final HostedEditorChecks EDITOR = new HostedEditorChecks();
    private static final BattleMap MAP = new BattleMap();
    private static int mapDeployments, mapRespawns, mapStops;
    private static final HostedPlayerChecks PLAYER = new HostedPlayerChecks();
    private static final HostedGunplayChecks GUNPLAY = new HostedGunplayChecks();
    private static final HostedProjectileChecks HIT = new HostedProjectileChecks();
    private static final HostedReloadChecks RELOAD = new HostedReloadChecks();
    private static HostedShotScene scene;
    private static boolean laneKeySent;
    private static String laneScreen;
    private static boolean waitingForReturn;
    private static View shotView;
    private static View pausedView;
    private static MinecraftServer exiting;
    private static Path demo;
    private static HostedMidRoundQuit midRound;
    private static HostedAdvance walk;
    private static final HostedRagdollChecks RAGDOLL = new HostedRagdollChecks();
    private static NativeImage replayOpening;
    private record Range(UUID uuid, int id, int tick, boolean soldier, long horizontalCm, long distanceCm) {}
    private static final java.util.Map<UUID, RenderTrace> renderTraces = new java.util.HashMap<>();
    private static final java.util.concurrent.ArrayBlockingQueue<Range> ranges =
            new java.util.concurrent.ArrayBlockingQueue<>(128);
    private static final boolean ISOLATED_MODE = "true".equals(System.getenv("BA_ISOLATED_SCENE"));
    private static final boolean CONTROL_MODE = ISOLATED_MODE && "true".equals(System.getenv("BA_RAGDOLL_CONTROL"));
    private static final boolean COMBAT_MODE = ISOLATED_MODE && System.getenv("BA_RAGDOLL_COMBAT") != null;
    private static final boolean ROSTER_COMBAT = COMBAT_MODE && "roster".equals(System.getenv("BA_RAGDOLL_COMBAT"));
    private static final boolean CROSSING_MODE = ISOLATED_MODE && "true".equals(System.getenv("BA_CROSSING"));
    private static HostedPlayerCrossing crossing;
    private static final String MOVEMENT_PROFILE = System.getenv("BA_PLAYER_MOVEMENT");
    private static final boolean MOVEMENT_MODE = MOVEMENT_PROFILE != null;
    private static final Settings MOVEMENT_SETTINGS = new Settings(1, 30, 120);
    private static HostedPlayerMovement movement;
    private static net.minecraft.client.player.LocalPlayer movementOwner;
    private static volatile boolean movementDeath;
    private static final boolean GAIT_MODE = ISOLATED_MODE && "true".equals(System.getenv("BA_GAIT"));
    private static HostedGait gait;
    private static final boolean SQUAD_MODE = ISOLATED_MODE && "true".equals(System.getenv("BA_SQUAD_DEPLOY"));
    private static final boolean CAPACITY_MODE = ISOLATED_MODE && "true".equals(System.getenv("BA_CAPACITY"));
    private static HostedDeployment deployment;
    private static final boolean DEADLINE_MODE = ISOLATED_MODE && "client".equals(System.getenv("BA_DEADLINE_MODE"));
    private static HostedDeadline deadline;
    private static CompletableFuture<Reply> invalidDeployment;
    private static final HostedCombatObservation COMBAT = new HostedCombatObservation();
    private static volatile HostedCombatScene combatScene;
    private static boolean firing;
    private static int playerShots;
    private static final HostedRagdollControl CONTROL = new HostedRagdollControl();
    private static HostedControlScene controlScene;
    private static final HostedIsolatedScene ISOLATED = new HostedIsolatedScene();
    private static final HostedLateObservation LATE = new HostedLateObservation();
    // Give the existing 12 s observation window room before a first-sector timeout.
    // Only the modded hosted spectator pair needs the extra time.
    private static final Settings OBSERVER = new Settings(8, 30, MODS ? 15 : 10);
    private static final Settings DUEL = new Settings(CONTROL_MODE || (COMBAT_MODE && !ROSTER_COMBAT) ? 0 : 1, 30, 30);
    private static Step step = Step.TITLE;
    private static long started = Util.getMillis();
    private static long visibleSince;
    private static int run;
    private static KeyMapping menu;
    private static CompletableFuture<Reply> reading;
    private static int initialFree;
    private static java.util.List<Point> observerRoute;
    private static java.util.UUID firstResult;
    private static double cameraY;
    private static long previousMatch;
    private static CompletableFuture<BrokenAccord.RoundSummary> summary;

    private HostedClientSmoke() {}

    // Queue exactly one binding click in the same post-tick dispatch as BattleUi's normal listener.
    // No world tick or queued window event can intervene between the click and that listener.
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void laneKey(ClientTickEvent.Post event) {
        if (step != Step.PAUSE_LANE || laneKeySent || scene == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || mc.getOverlay() != null || mc.isPaused() || BattleClient.pending()
                || !scene.sameClient(mc)) return;
        laneKeySent = true;
        LOG.info("BA_CLIENT LANE key role={} presses=1 pending=false screen=none health={}",
                shotView.role(), mc.player.getHealth());
        KeyMapping.click(menu.getDefaultKey());
    }

    private static void requestLanePause() {
        laneKeySent = false;
        laneScreen = null;
        waitingForReturn = false;
        next(Step.PAUSE_LANE);
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!Boolean.getBoolean("brokenaccord.clientSmoke") || !"true".equals(System.getenv("GITHUB_ACTIONS"))
                || step == Step.DONE) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (Util.getMillis() - started > 180_000L) {
                throw new IllegalStateException("Timed out in " + step + " with screen " + mc.screen);
            }
            require(!movementDeath, "Death during movement observation");
            advance(mc, run < ROLES.length ? ROLES[run] : Role.SPECTATE);
        } catch (Exception | LinkageError e) {
            if (COMBAT_MODE) combatInput(mc, "beforeAbort");
            try {
                GUNPLAY.abort(mc);
                if (COMBAT_MODE) firing = false;
            } catch (RuntimeException | LinkageError cleanup) {
                e.addSuppressed(cleanup);
            }
            if (COMBAT_MODE) combatInput(mc, "afterAbort");
            try {
                RELOAD.abort(mc);
            } catch (RuntimeException | LinkageError cleanup) {
                e.addSuppressed(cleanup);
            }
            try {
                HIT.close();
            } catch (RuntimeException | LinkageError cleanup) {
                e.addSuppressed(cleanup);
            }
            try {
                RAGDOLL.close();
            } catch (RuntimeException | LinkageError cleanup) {
                e.addSuppressed(cleanup);
            }
            try {
                ISOLATED.close();
            } catch (RuntimeException | LinkageError cleanup) {
                e.addSuppressed(cleanup);
            }
            try {
                LATE.close();
            } catch (RuntimeException | LinkageError cleanup) {
                e.addSuppressed(cleanup);
            }
            try {
                CONTROL.close();
            } catch (RuntimeException | LinkageError cleanup) {
                e.addSuppressed(cleanup);
            }
            try {
                if (COMBAT_MODE) COMBAT.close();
            } catch (RuntimeException | LinkageError cleanup) {
                e.addSuppressed(cleanup);
            }
            if (step == Step.ASCEND) mc.options.keyJump.setDown(false);
            if (walk != null) mc.options.keyUp.setDown(false);
            if (pauseActive != null) {
                try {
                    flushPauseActive();
                } catch (Exception | LinkageError cleanup) {
                    LOG.error("BA_CLIENT PAUSE_WRITE_FAIL tag=ACTIVE type={}", cleanup.getClass().getSimpleName());
                    e.addSuppressed(cleanup);
                }
            }
            if (labels != null) {
                try { closeLabels(); }
                catch (RuntimeException | LinkageError cleanup) { e.addSuppressed(cleanup); }
            }
            if (matchPause != null && !pauseClosed) {
                try {
                    matchPause.close();
                } catch (Exception | LinkageError cleanup) {
                    e.addSuppressed(cleanup);
                }
            }
            if (pacing != null && !pacingClosed) {
                try {
                    pacing.close();
                } catch (Exception | LinkageError cleanup) {
                    e.addSuppressed(cleanup);
                }
            }
            try {
                saveReplayOpening();
                if (MODS && (step == Step.REPLAY_RESULT || step == Step.ISOLATED_SAMPLE || step == Step.CONTROL_SAMPLE)) visualDefaults(mc);
            } catch (IOException | RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            LOG.error("BA_CLIENT FAIL step={} run={} screen={} reason={}", step, run, mc.screen, e.toString(), e);
            try {
                capture(mc);
            } catch (Exception frameError) {
                LOG.warn("BA_CLIENT failure frame unavailable", frameError);
            }
            step = Step.DONE;
            if (movement != null || deadline != null || scene != null || controlScene != null || combatScene != null
                    || crossing != null || deployment != null || gait != null) {
                try {
                    (movement != null ? movement.abort(mc) : deadline != null ? deadline.abort()
                            : gait != null ? gait.abort(mc) : deployment != null ? deployment.abort() : crossing != null ? crossing.abort(mc)
                            : combatScene != null ? combatScene.closeAsync(false)
                            : controlScene != null ? controlScene.closeAsync() : scene.closeAsync()).orTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                            .whenComplete((unused, problem) -> mc.execute(() -> {
                                if (problem != null) LOG.error("BA_CLIENT FAIL scene cleanup", problem);
                                mc.stop();
                            }));
                    return;
                } catch (RuntimeException | LinkageError cleanup) {
                    LOG.error("BA_CLIENT FAIL scheduling scene cleanup", cleanup);
                }
            }
            mc.stop();
        }
    }

    private static boolean expectedRagdoll() {
        if (LABEL_ROLE != null && "refs/heads/test/client-hud-enemy-labels-cc9fe22-provider1".equals(System.getenv("GITHUB_REF"))) return false;
        return GAIT_MODE ? HostedGait.expectsRagdoll(MODS) : MODS;
    }

    private static boolean combatInput(Minecraft mc, String phase) {
        var shoot = Arrays.stream(mc.options.keyMappings)
                .filter(key -> "key.tacz.shoot.desc".equals(key.getName())).toList();
        boolean attack = mc.options.keyAttack.isDown();
        boolean down = shoot.stream().anyMatch(KeyMapping::isDown);
        LOG.info("BA_CLIENT COMBAT_INPUT phase={} firing={} attack={} shoot={} bindings={} completeShots={}",
                phase, firing, attack, down, shoot.size(), playerShots);
        return !firing && !attack && !down && shoot.size() == 1;
    }

    private static void advance(Minecraft mc, Role normalRole) throws IOException {
        Role role = LABEL_ROLE != null ? Role.valueOf(LABEL_ROLE)
                : MATCH_PAUSE_ROLE != null ? Role.valueOf(MATCH_PAUSE_ROLE)
                : PACING_ROLE == null ? normalRole : Role.valueOf(PACING_ROLE);
        if (!ISOLATED_MODE && run == 0 && EDITOR.tick(mc)) return;
        if (!ISOLATED_MODE && run == 0 && ACCESS.tick(mc, menu)) return;
        if (deadline != null) deadline.requireHealthy();
        switch (step) {
            case TITLE -> {
                if (LABEL_ROLE != null)
                    require(role != Role.NONE && ISOLATED_MODE && MODS && run == 0 && MATCH_PAUSE_ROLE == null
                            && PACING_ROLE == null && !MOVEMENT_MODE && !CONTROL_MODE && !COMBAT_MODE && !GAIT_MODE
                            && !CAPACITY_MODE && !SQUAD_MODE && !DEADLINE_MODE && !CROSSING_MODE
                            && "false".equals(System.getenv("BA_LATE_OBSERVATION"))
                            && "refs/heads/test/client-hud-enemy-labels-cc9fe22-provider1".equals(System.getenv("GITHUB_REF"))
                            && "push".equals(System.getenv("GITHUB_EVENT_NAME")) && System.getenv("BA_RAGDOLLIFIED") == null
                            && ModList.get().isLoaded("ragdollified") && !ModList.get().isLoaded("activeragdoll")
                            && org.brokenaccord.SoldierRoster.LABELS && !org.brokenaccord.SoldierRoster.SKINS
                            && !org.brokenaccord.SoldierRoster.ENABLED, "Expected isolated enemy labels");
                if (MATCH_PAUSE_ROLE != null) matchPauseProfile();
                if (PACING_ROLE != null) pacingProfile();
                if (!visible(mc, "BattleTitleScreen")) return;
                require(mc.gameDirectory.toPath().toRealPath().equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath()),
                        "Refusing to use a world outside the isolated client home");
                require(ModList.get().isLoaded("tacz") == MODS && ModList.get().isLoaded("activeragdoll") == expectedRagdoll(),
                        "Unexpected gameplay mods");
                if (MOVEMENT_MODE) {
                    boolean extra = "movement".equals(MOVEMENT_PROFILE);
                    require((extra || "base".equals(MOVEMENT_PROFILE)) && MODS && ISOLATED_MODE && !DEADLINE_MODE
                            && !GAIT_MODE && !CONTROL_MODE && !COMBAT_MODE && !SQUAD_MODE && !CROSSING_MODE
                            && !CAPACITY_MODE && "false".equals(System.getenv("BA_LATE_OBSERVATION"))
                            && ModList.get().isLoaded("tacz_lean_crawl") == extra
                            && ModList.get().isLoaded("playeranimator") == extra, "Wrong movement profile");
                }
                menu = Arrays.stream(mc.options.keyMappings)
                        .filter(key -> "key.brokenaccord.battle_menu".equals(key.getName())).findFirst().orElseThrow();
                if (ISOLATED_MODE) {
                    Path home = mc.gameDirectory.toPath().toRealPath();
                    require((DEADLINE_MODE ? MODS && !GAIT_MODE && !CONTROL_MODE && !COMBAT_MODE && !SQUAD_MODE && !CROSSING_MODE && !CAPACITY_MODE
                            : GAIT_MODE ? !CONTROL_MODE && !COMBAT_MODE && !SQUAD_MODE && !CROSSING_MODE && !CAPACITY_MODE
                            : CAPACITY_MODE ? !CONTROL_MODE && !COMBAT_MODE && !CROSSING_MODE && !SQUAD_MODE
                            : CROSSING_MODE ? !CONTROL_MODE && !COMBAT_MODE : MODS || MATCH_PAUSE_ROLE != null)
                            && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                            && "Linux".equals(System.getenv("RUNNER_OS"))
                            && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                            && home.getFileName().toString().startsWith("ba-client-isolated-")
                            && home.resolve("saves").equals(mc.getLevelSource().getBaseDir().toRealPath()),
                            "Expected a dedicated isolated home");
                    try (var saves = Files.list(home.resolve("saves"))) {
                        require(saves.findAny().isEmpty(), "Expected no prior saves");
                    }
                } else if (EDITOR.beginTitle(mc) || ACCESS.beginTitle(mc)) return;
                var conflicts = Arrays.stream(mc.options.keyMappings).filter(k -> k != menu && k.same(menu))
                        .map(KeyMapping::getName).toList();
                LOG.info("BA_CLIENT binding={} conflicts={}", menu.getDefaultKey().getName(), conflicts);
                press(mc, "Play Broken Accord", Step.PLAY);
            }
            case PLAY -> {
                if (!visible(mc, "BattlePlayScreen")) return;
                if (CAPACITY_MODE && System.getenv("BA_CAPACITY_SEARCH") != null) {
                    HostedCapacityDemo.create(mc);
                    next(Step.SEARCH_DEMO);
                } else press(mc, "Quick demo world", Step.SETUP);
            }
            case SEARCH_DEMO -> {
                if (mc.player == null || mc.level == null || mc.isPaused() || !visible(mc, "")) return;
                HostedCapacityDemo.setup(mc);
                next(Step.SETUP);
            }
            case SETUP -> {
                if (!visible(mc, "BattleSetupScreen") || !paused(mc)) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.SETUP && view.role() == Role.NONE && view.route().size() == 2
                        && view.settings().equals(Settings.DEFAULT)
                        && view.ragdoll() == (expectedRagdoll() || ModList.get().isLoaded("ragdollified")),
                        "Unexpected setup " + view);
                require(!mc.player.isCreative() && !mc.player.isSpectator(), "Expected Survival");
                if (MOVEMENT_MODE) {
                    var server = mc.getSingleplayerServer();
                    require(server != null && server.isSingleplayer() && !server.isPublished()
                            && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                            && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(
                                    mc.gameDirectory.toPath().toRealPath().resolve("saves/Broken Accord Demo")),
                            "Expected a private movement demo");
                    movementOwner = mc.player;
                    initialFree = view.freeSlots();
                    typeSetting(mc, "Bots per side", 8, MOVEMENT_SETTINGS.botsPerSide());
                    next(Step.MOVEMENT_SETUP);
                    return;
                }
                if (SQUAD_MODE || CAPACITY_MODE) {
                    initialFree = view.freeSlots();
                    deployment = new HostedDeployment(mc, CAPACITY_MODE);
                    if (CAPACITY_MODE) {
                        typeSetting(mc, "Bots per side", 8, 257);
                        invalidDeployment = BattleClient.submit(view, Action.NATO, new Settings(257, 30, 120));
                        next(Step.CAPACITY_LIMIT);
                    } else {
                        typeSetting(mc, "Seconds per sector", 120, HostedDeployment.SETTINGS.secondsPerSector());
                        next(Step.DEPLOYMENT_SETUP);
                    }
                    return;
                }
                if (ISOLATED_MODE) {
                    initialFree = view.freeSlots();
                    if (LABEL_ROLE != null && role != Role.SPECTATE) {
                        typeSetting(mc, "Bots per side", 8, 1);
                        next(Step.LABEL_SETUP);
                        return;
                    }
                    if (MATCH_PAUSE_ROLE != null) {
                        beginMatchPause(mc, role);
                        return;
                    }
                    if (PACING_ROLE != null) {
                        var server = mc.getSingleplayerServer();
                        require(server != null && server.isSingleplayer() && !server.isPublished()
                                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(
                                        mc.gameDirectory.toPath().toRealPath().resolve("saves/Broken Accord Demo")),
                                "Expected private pacing demo");
                        if (!HostedPacingCamp.ready(mc, role, view)) return;
                        if (pacing == null) pacing = new org.brokenaccord.HostedPlayerPacing(mc, role);
                        press(mc, "Choose side", Step.SIDE);
                        return;
                    }
                    press(mc, "Back", Step.ISOLATED_SWITCH);
                    return;
                }
                if (run == 0 && ACCESS.beginSetup(view)) return;
                initialFree = view.freeSlots();
                press(mc, "Choose side", Step.SIDE);
            }
            case CAPACITY_LIMIT -> {
                if (!visible(mc, "BattleSetupScreen") || !paused(mc) || !invalidDeployment.isDone()) return;
                Reply rejected = invalidDeployment.join();
                require(!rejected.accepted() && rejected.view().stage() == Stage.SETUP
                        && rejected.message().equals(new Settings(257, 30, 120).problem())
                        && rejected.view().settings().equals(Settings.DEFAULT) && !BattleClient.pending(),
                        "Server accepted or failed to validate 257");
                var screen = mc.screen;
                var button = screen.children().stream().filter(c -> c instanceof AbstractButton w
                        && w.getMessage().getString().equals("Choose side")).map(AbstractButton.class::cast)
                        .findFirst().orElseThrow();
                deploymentFrame(mc, "limit");
                require(button.getTooltip() != null && screen.mouseClicked(button.getX() + button.getWidth() / 2.0,
                        button.getY() + button.getHeight() / 2.0, 0) && mc.screen == screen, "Limit button");
                LOG.info("BA_CLIENT CAPACITY LIMIT default=8 rejected=257 ui=true server=true");
                typeSetting(mc, "NATO tickets", 30, 1000);
                typeSetting(mc, "Bots per side", 257, 256);
                next(Step.DEPLOYMENT_SETUP);
            }
            case MOVEMENT_SETUP -> {
                if (visible(mc, "BattleSetupScreen") && paused(mc)) press(mc, "Choose side", Step.SIDE);
            }
            case DEPLOYMENT_SETUP -> {
                if (!visible(mc, "BattleSetupScreen") || !paused(mc)) return;
                deploymentFrame(mc, "setup");
                press(mc, "Choose side", Step.SIDE);
            }
            case DEPLOYMENT_HUD -> {
                deployment.tick(mc);
                if (!visible(mc, "", 650) || mc.isPaused() || !mc.player.isAlive()) return;
                deploymentFrame(mc, "hud");
                deployment.sawHud();
                next(CAPACITY_MODE ? Step.CAPACITY_BATTLE : Step.SQUAD_BATTLE);
            }
            case CAPACITY_BATTLE -> {
                if (deployment.tick(mc) != Role.NONE) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.SETUP && view.role() == Role.NONE && view.objective() == null
                        && view.settings().equals(Settings.DEFAULT) && view.result() == null
                        && !BattleClient.pending(), "Capacity reset mismatch");
                deployment.close();
                LOG.info("BA_CLIENT CAPACITY PASS bots=512 defaults=8 respawns={} cleaned=true", deployment.respawns());
                step = Step.DONE;
                mc.stop();
            }
            case SQUAD_BATTLE -> {
                Role winner = deployment.tick(mc);
                if (winner == null || !visible(mc, "BattleResultScreen") || !paused(mc)) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.RESULT && view.settings().equals(HostedDeployment.SETTINGS)
                        && view.result() != null && view.result().winner() == winner && view.result().sectors() == 2
                        && view.result().elapsedSeconds() > 0 && view.result().elapsedSeconds() <= 70
                        && !BattleClient.pending(), "Squad result mismatch");
                deploymentFrame(mc, "result");
                deployment.close();
                LOG.info("BA_CLIENT SQUAD PASS winner={} respawns={} cleaned=true", winner, deployment.respawns());
                step = Step.DONE;
                mc.stop();
            }
            case SIDE -> {
                if (!visible(mc, "BattleDeployScreen") || !paused(mc)) return;
                // Leave NATO selected by default on the first pass.
                if (role == Role.NATO) next(Step.CONFIRM);
                else press(mc, role == Role.EDC ? "EDC rifleman" : "Watch with HUD", Step.CONFIRM);
            }
            case CONFIRM -> {
                if (!visible(mc, "BattleDeployScreen") || !paused(mc)) return;
                if (LABEL_ROLE != null) {
                    if (labels == null) {
                        labelServer = mc.getSingleplayerServer();
                        labels = new org.brokenaccord.HostedEnemyLabels(mc, role);
                        org.brokenaccord.client.RiflemanRenderer.observeNames(labels::label);
                    }
                    press(mc, role == Role.SPECTATE ? "Spectate" : "Deploy", Step.LABELS);
                    return;
                }
                if (matchPause != null) {
                    press(mc, "Deploy", Step.MATCH_PAUSE);
                    if (step == Step.MATCH_PAUSE) matchPauseObservation(mc);
                    return;
                }
                if (pacing != null) {
                    press(mc, "Deploy", Step.PACING);
                    if (step == Step.PACING) pacingObservation(mc);
                    return;
                }
                press(mc, role == Role.SPECTATE ? "Watch with HUD" : "Deploy", Step.ACTIVE);
            }
            case LABEL_SETUP -> {
                if (visible(mc, "BattleSetupScreen") && paused(mc))
                    press(mc, "Choose side", role == Role.SPECTATE ? Step.LABEL_WATCH : Step.SIDE);
            }
            case LABEL_WATCH -> {
                if (visible(mc, "BattleDeployScreen") && paused(mc)) press(mc, "Spectate", Step.CONFIRM);
            }
            case LABELS -> {
                if (!labels.tick(mc)) return;
                closeLabels();
                step = Step.DONE;
                mc.stop();
            }
            case MATCH_PAUSE -> matchPauseObservation(mc);
            case MATCH_PAUSE_STOP -> stopMatchPause(mc, role);
            case PACING -> pacingObservation(mc);
            case PACING_STOP -> stopPacing(mc, role);
            case ACTIVE -> {
                if (deployment != null) deployment.tick(mc);
                boolean rifleman = deployment == null && !MOVEMENT_MODE && (role == Role.NATO || role == Role.EDC);
                if (!visible(mc, "", rifleman || deployment != null || MOVEMENT_MODE ? 0 : 1000)
                        || mc.isPaused() || mc.player == null) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.ACTIVE && view.role() == role && view.objective() != null
                        && !view.spectatorCamera(), "Unexpected deployment " + view);
                int expected = role == Role.SPECTATE ? 0 : 2;
                require(initialFree - view.freeSlots() == expected, "Unexpected issued slots " + view.freeSlots());
                if (expected > 0 && !kitVisible(mc)) return;
                if (MOVEMENT_MODE) {
                    require(role == Role.NATO && view.settings().equals(MOVEMENT_SETTINGS)
                            && view.route().size() == 2 && mc.player == movementOwner && mc.player.isAlive()
                            && !mc.player.isCreative() && !mc.player.isSpectator() && !BattleClient.pending(),
                            "Movement deployment mismatch");
                    LOG.info("BA_CLIENT MOVEMENT ACTIVE profile={} role=NATO slots=2 bots=1 tickets=30 seconds=120 survival=true",
                            MOVEMENT_PROFILE);
                    movement = new HostedPlayerMovement(mc, view);
                    next(Step.MOVEMENT);
                    return;
                }
                if (deployment != null) {
                    var expectedSettings = CAPACITY_MODE ? HostedDeployment.CAPACITY : HostedDeployment.SETTINGS;
                    require(role == Role.NATO && view.settings().equals(expectedSettings)
                            && view.route().size() == 2 && !mc.player.isCreative() && !mc.player.isSpectator(),
                            "Hosted deployment mismatch");
                    LOG.info("BA_CLIENT {} ACTIVE role=NATO slots=2 survival=true", CAPACITY_MODE ? "CAPACITY" : "SQUAD");
                    next(Step.DEPLOYMENT_HUD);
                    return;
                }
                if (rifleman && (activeFrameBody != mc.player || activeFrameRole != role)) return;
                checkMap(mc, view);
                if (run == 0) ACCESS.accepted();
                LOG.info("BA_CLIENT role={} sector={} issuedSlots={} pausedSetup=true", role, view.objective().sector(), expected);
                // Queue the original guarded task before PNG encoding. The target still holds the
                // last completed live frame until this client tick yields to the renderer.
                if (rifleman) PLAYER.begin(mc, view);
                capture(mc);
                if (rifleman) {
                    next(Step.PLAYER_CHECK);
                    return;
                }
                KeyMapping.click(menu.getDefaultKey());
                next(Step.MENU);
            }
            case MOVEMENT -> {
                require(mc.player == movementOwner && mc.player.isAlive() && mc.screen == null
                        && !mc.player.isCreative() && !mc.player.isSpectator(), "Movement player changed");
                if (movement.tick(mc)) return;
                require(releasedMovement(mc) && kitVisible(mc), "Input or kit changed before End");
                KeyMapping.click(menu.getDefaultKey());
                next(Step.MENU);
            }
            case PLAYER_CHECK -> {
                if (PLAYER.tick(mc)) return;
                next(Step.REJOINED);
            }
            case REJOINED -> {
                // The HUD drops its previous view when the local player instance changes.
                if (Util.getMillis() - started < 350 || mc.screen != null || mc.isPaused()) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.ACTIVE && view.role() == role && view.allows(Action.REDEPLOY)
                        && !view.allows(Action.SUPPLY), "Lost the respawned role or kit");
                checkMap(mc, view);
                // Kit checks require untouched stacks. Only fire once those checks finish.
                if (GUNPLAY.applies(role)) {
                    shotView = view;
                    scene = new HostedShotScene(mc, view);
                    next(Step.SHOT_SCENE);
                    return;
                }
                KeyMapping.click(menu.getDefaultKey());
                next(Step.MENU);
            }
            case SHOT_SCENE -> {
                require(Util.getMillis() - started < 10_000, "Shot lane did not settle");
                var target = scene.ready(mc);
                if (target == null) return;
                LOG.info("BA_CLIENT LANE ready role={} distance=4 facingUnchanged=true target={}", role, target);
                if (RELOAD.applies(role)) RELOAD.watch(mc, shotView);
                HIT.begin(mc, shotView, target);
                GUNPLAY.begin(mc, shotView);
                next(Step.GUNPLAY);
            }
            case GUNPLAY -> {
                if (GUNPLAY.tick(mc)) return;
                capture(mc);
                next(Step.PROJECTILE);
            }
            case PROJECTILE -> {
                if (HIT.tick(mc)) return;
                next(Step.RETIRE_SCENE);
            }
            case RETIRE_SCENE -> {
                require(Util.getMillis() - started < 10_000, "Shot target cleanup timed out");
                var retired = scene.retireTargetAsync();
                if (!retired.isDone()) return;
                retired.join();
                if (RELOAD.applies(role)) {
                    RELOAD.begin(mc);
                    next(Step.RELOAD);
                } else requestLanePause();
            }
            case RELOAD -> {
                if (RELOAD.tick(mc)) return;
                capture(mc);
                requestLanePause();
            }
            case PAUSE_LANE -> {
                String screen = mc.screen == null ? "none" : mc.screen.getClass().getSimpleName();
                if (!screen.equals(laneScreen)) {
                    laneScreen = screen;
                    LOG.info("BA_CLIENT LANE screen role={} name={} keySent={} sameLiveClient={} health={} pending={} paused={}",
                            role, screen, laneKeySent, scene.sameClient(mc), mc.player == null ? -1 : mc.player.getHealth(),
                            BattleClient.pending(), paused(mc));
                }
                require(scene.sameClient(mc) && !"DeathScreen".equals(screen), "Lost player before lane pause");
                require(Util.getMillis() - started < 10_000, "Lane pause timed out, keySent=" + laneKeySent
                        + " pending=" + BattleClient.pending() + " screen=" + screen);
                if (!laneKeySent) return;
                require(mc.screen == null || "BattlePauseScreen".equals(screen), "Unexpected menu response " + screen);
                if (!visible(mc, "BattlePauseScreen", 0) || !paused(mc)) return;
                require(!menu.consumeClick() && !BattleClient.pending() && scene.offset(mc, false) < 3,
                        "Unexpected binding, pending action or departure from the lane");
                LOG.info("BA_CLIENT LANE paused role={} screen=BattlePauseScreen consumed=true client=true server=true health={}",
                        role, mc.player.getHealth());
                next(Step.RESTORE_PLAYER);
            }
            case RESTORE_PLAYER -> {
                require(scene.sameClient(mc) && paused(mc) && visible(mc, "BattlePauseScreen", 0),
                        "Lost player or pause during lane cleanup");
                require(Util.getMillis() - started < 10_000, "Lane return timed out, offset=" + scene.offset(mc, true));
                var restored = scene.closeAsync();
                if (!restored.isDone()) return;
                restored.join();
                double offset = scene.offset(mc, true);
                if (offset > 0.1) {
                    if (!waitingForReturn) LOG.info("BA_CLIENT LANE awaitingClient role={} offset={}", role, offset);
                    waitingForReturn = true;
                    return;
                }
                LOG.info("BA_CLIENT LANE restored role={} samePlayer=true paused=true offset={} health={}",
                        role, offset, mc.player.getHealth());
                scene = null;
                shotView = null;
                next(Step.MENU);
            }
            case MENU -> {
                require(mc.player != null && mc.player.isAlive() && mc.player.getHealth() > 0
                        && !(mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen), "Unexpected death at battle menu");
                require(Util.getMillis() - started < 15_000, "Battle menu timed out, pending=" + BattleClient.pending()
                        + " health=" + mc.player.getHealth() + " paused=" + paused(mc));
                if (!visible(mc, "BattlePauseScreen") || !paused(mc)) return;
                if (run != 0) {
                    press(mc, "End battle...", Step.END);
                    return;
                }
                pausedView = read();
                if (pausedView == null) return;
                require(pausedView.stage() == Stage.ACTIVE && pausedView.role() == Role.NATO
                        && pausedView.objective() != null && !BattleClient.pending(), "Missing paused NATO battle");
                if (MOVEMENT_MODE) press(mc, "End battle...", Step.END);
                else press(mc, "Settings", Step.OPTIONS);
            }
            case OPTIONS, MOTION_ON, HUD_OFF, HUD_ON, RESTORED, SETTINGS_BACK -> {
                if (!visible(mc, "BattleOptionsScreen") || !paused(mc)) return;
                var file = preferences(mc);
                if (step == Step.OPTIONS) {
                    require(Files.notExists(file, LinkOption.NOFOLLOW_LINKS), "Expected fresh interface preferences");
                    press(mc, "Reduced motion: Off", Step.MOTION_ON);
                    return;
                }
                checkPreferences(file, step == Step.MOTION_ON || step == Step.HUD_OFF || step == Step.HUD_ON,
                        step != Step.HUD_OFF);
                switch (step) {
                    case MOTION_ON -> press(mc, "Battle HUD: On", Step.HUD_OFF);
                    case HUD_OFF -> press(mc, "Battle HUD: Off", Step.HUD_ON);
                    case HUD_ON -> press(mc, "Reduced motion: On", Step.RESTORED);
                    case RESTORED -> press(mc, "Minecraft settings and controls", Step.VANILLA_OPTIONS);
                    case SETTINGS_BACK -> press(mc, "Back", Step.PAUSED_AGAIN);
                    default -> throw new IllegalStateException("Unexpected settings step");
                }
            }
            case VANILLA_OPTIONS -> {
                if (visible(mc, "OptionsScreen") && paused(mc))
                    press(mc, Component.translatable("gui.done").getString(), Step.SETTINGS_BACK);
            }
            case PAUSED_AGAIN -> {
                if (!visible(mc, "BattlePauseScreen") || !paused(mc)) return;
                View after = read();
                if (after == null) return;
                require(after.stage() == Stage.ACTIVE && after.role() == Role.NATO && !BattleClient.pending()
                        && after.revision().equals(pausedView.revision()) && after.settings().equals(pausedView.settings())
                        && after.route().equals(pausedView.route()) && after.freeSlots() == pausedView.freeSlots()
                        && pausedView.objective().equals(after.objective()), "Battle changed during settings");
                press(mc, "End battle...", Step.END);
                if (step == Step.END)
                    LOG.info("BA_CLIENT SETTINGS PASS saved=4 defaultsRestored=true vanilla=true pausedBattleUnchanged=true");
            }
            case END -> {
                if (visible(mc, "BattleEndScreen") && paused(mc)) press(mc, "End battle", Step.STOPPED);
            }
            case STOPPED -> {
                if (!visible(mc, "") || mc.isPaused()) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.SETUP && view.role() == Role.NONE && view.objective() == null,
                        "Battle did not stop " + view);
                if (MOVEMENT_MODE) {
                    if (!verifiedRound(mc, Role.NONE, 0)) return;
                    require(previousMatch == 1 && !movementDeath && mc.player == movementOwner && mc.player.isAlive()
                            && !mc.player.isCreative() && !mc.player.isSpectator() && releasedMovement(mc)
                            && initialFree - view.freeSlots() == 2 && kitVisible(mc), "Movement teardown failed");
                    LOG.info("BA_CLIENT MOVEMENT END profile={} cleaned=true", MOVEMENT_PROFILE);
                    step = Step.DONE;
                    mc.stop();
                    return;
                }
                if (!verifiedRound(mc, Role.NONE, run < 2 ? 1 : 0)) return;
                if (ISOLATED_MODE) {
                    ISOLATED.close();
                    LATE.close();
                    require(previousMatch == 1 && mc.player != null && mc.player.isSpectator()
                            && view.freeSlots() == initialFree && !BattleClient.pending(), "Isolated teardown failed");
                    step = Step.DONE;
                    visualDefaults(mc);
                    if (CONTROL_MODE) LOG.info("BA_CLIENT CONTROL END captured={} cleaned=true", CONTROL.captured());
                    else LOG.info("BA_CLIENT ISOLATED END captured={} cleaned=true", ISOLATED.captured());
                    mc.stop();
                    return;
                }
                checkMap(mc, view);
                if (++run < ROLES.length) {
                    KeyMapping.click(menu.getDefaultKey());
                    next(Step.SETUP);
                } else {
                    // The isolated demo enables vanilla commands. Never switch a normal player's mode.
                    require(mc.player != null && !mc.player.isSpectator(), "Expected a Survival watcher");
                    initialFree = view.freeSlots();
                    mc.player.connection.sendCommand("gamemode spectator");
                    next(Step.MODE);
                }
            }
            case ISOLATED_SWITCH -> {
                if (!visible(mc, "") || mc.isPaused() || mc.player == null) return;
                var server = mc.getSingleplayerServer();
                require(ISOLATED_MODE && server != null && server.isSingleplayer() && !server.isPublished()
                        && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(
                                mc.gameDirectory.toPath().toRealPath().resolve("saves/Broken Accord Demo")),
                        "Expected the private isolated demo");
                if (GAIT_MODE) {
                    gait = new HostedGait(mc);
                    next(Step.GAIT);
                    return;
                }
                if (CROSSING_MODE) {
                    crossing = new HostedPlayerCrossing(mc);
                    next(Step.CROSSING);
                    return;
                }
                if (COMBAT_MODE) {
                    combatScene = new HostedCombatScene(mc);
                    next(Step.COMBAT_SETUP);
                    return;
                }
                run = ROLES.length;
                mc.player.connection.sendCommand("gamemode spectator");
                next(Step.MODE);
            }
            case GAIT -> {
                require(Util.getMillis() - started < 105_000, "Gait timeout");
                if (!gait.finished(mc)) return;
                gait = null;
                LOG.info("BA_CLIENT GAIT PASS mods={} cleaned=true ragdoll={}",
                        ModList.get().isLoaded("tacz"), ModList.get().isLoaded("activeragdoll"));
                step = Step.DONE;
                mc.stop();
            }
            case CROSSING -> {
                require(Util.getMillis() - started < 50_000, "Crossing timeout");
                if (crossing.tick(mc)) return;
                require(!mc.options.keyUp.isDown() && !mc.options.keyAttack.isDown() && !BattleClient.pending()
                        && !mc.player.isSpectator() && !mc.player.isCreative(), "Invalid crossing teardown");
                LOG.info("BA_CLIENT CROSS END matches=2 released=true cleaned=true");
                step = Step.DONE;
                mc.stop();
            }
            case COMBAT_SETUP -> {
                require(Util.getMillis() - started < 10_000, "Combat deployment timeout");
                if (!combatScene.configured(mc) || !visible(mc, "", 350) || !kitVisible(mc)) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.ACTIVE && view.role() == Role.NATO && GUNPLAY.applies(Role.NATO),
                        "Expected live combat rifleman");
                shotView = view;
                COMBAT.begin(mc);
                combatScene.place(COMBAT);
                next(Step.COMBAT_SAMPLE);
            }
            case COMBAT_SAMPLE -> {
                boolean alive = combatScene.aim(mc);
                if (!COMBAT.tick(mc)) {
                    require(COMBAT.captured() && !firing && playerShots > 0, "Incomplete player combat sequence");
                    COMBAT.close();
                    visualDefaults(mc);
                    next(Step.COMBAT_END);
                    return;
                }
                if (firing) {
                    if (!GUNPLAY.tick(mc)) {
                        playerShots++;
                        firing = false;
                    }
                } else if (alive && COMBAT.ready()) {
                    require(playerShots < 10, "No verified lethal impact in ten player shots");
                    GUNPLAY.begin(mc, shotView);
                    firing = true;
                }
            }
            case COMBAT_END -> {
                require(Util.getMillis() - started < 10_000, "Combat cleanup timeout");
                var cleanup = combatScene.closeAsync(true);
                if (!cleanup.isDone()) return;
                cleanup.join();
                if (!verifiedRound(mc, Role.NONE, 0)) return;
                require(previousMatch == 1 && !mc.player.isSpectator() && mc.player.isAlive()
                        && combatInput(mc, "verify") && !BattleClient.pending(), "Invalid combat teardown");
                LOG.info("BA_CLIENT COMBAT_OBS END captured=true cleaned=true");
                step = Step.DONE;
                mc.stop();
            }
            case MODE -> {
                if (!visible(mc, "") || mc.player == null || !mc.player.isSpectator()) return;
                if (CONTROL_MODE) {
                    controlScene = new HostedControlScene(mc, CONTROL);
                    next(Step.CAMERA);
                } else {
                    KeyMapping.click(menu.getDefaultKey());
                    next(Step.OBSERVER_SETUP);
                }
            }
            case OBSERVER_SETUP -> {
                if (!visible(mc, "BattleSetupScreen") || !paused(mc)) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.SETUP && view.spectatorCamera() && view.allows(Action.SPECTATE)
                        && !view.allows(Action.NATO) && !view.allows(Action.EDC), "Spectator setup mismatch");
                observerRoute = view.route();
                if (LABEL_ROLE != null) {
                    require(role == Role.SPECTATE && view.settings().equals(Settings.DEFAULT), "Expected spectator defaults");
                    typeSetting(mc, "Bots per side", 8, 1);
                    next(Step.LABEL_SETUP);
                    return;
                }
                if (DEADLINE_MODE) deadline = new HostedDeadline(mc, view, org.brokenaccord.client.ui.BattleUi::shownView);
                var selected = DEADLINE_MODE ? HostedDeadline.SETTINGS : ISOLATED_MODE ? DUEL : OBSERVER;
                if (ISOLATED_MODE) typeSetting(mc, "Bots per side", 8, selected.botsPerSide());
                typeSetting(mc, "Seconds per sector", 120, selected.secondsPerSector());
                next(Step.SHORT_CLOCK);
            }
            case SHORT_CLOCK -> {
                if (visible(mc, "BattleSetupScreen") && paused(mc)) press(mc, "Choose side", Step.OBSERVE);
            }
            case OBSERVE -> {
                if (visible(mc, "BattleDeployScreen") && paused(mc)) press(mc, "Spectate", Step.CONFIRM_CAMERA);
            }
            case CONFIRM_CAMERA, REPLAY -> {
                if (!visible(mc, "BattleDeployScreen") || !paused(mc)) return;
                View view = read();
                if (view == null) return;
                boolean replay = step == Step.REPLAY;
                require(view.stage() == (replay ? Stage.RESULT : Stage.SETUP)
                        && (!replay || view.revision().equals(firstResult)), "Premature round start");
                // Both the selector and the footer say Spectate. press chooses the footer last.
                press(mc, "Spectate", DEADLINE_MODE ? Step.DEADLINE : replay ? Step.REPLAY_ACTIVE : Step.CAMERA);
            }
            case DEADLINE -> {
                if (!visible(mc, "BattleResultScreen") || !paused(mc)) return;
                boolean first = firstResult == null;
                if (!deadline.result(mc, !first)) return;
                press(mc, first ? "Replay" : "Return to world", first ? Step.REPLAY : Step.RETURN);
                if (first && step == Step.REPLAY) firstResult = deadline.revision();
            }
            case CAMERA, REPLAY_ACTIVE -> {
                // Arm during the soldiers' initial 20-tick cooldown. A full second of UI
                // dwell plus PNG encoding can otherwise hide the opening exchange.
                boolean observing = MODS && step == Step.REPLAY_ACTIVE;
                if (CONTROL_MODE && !controlScene.configured()) return;
                if (!visible(mc, "", ISOLATED_MODE ? 0 : observing ? 150 : 1000)
                        || mc.isPaused() || mc.player == null) return;
                View view = read();
                if (view == null) return;
                if (CONTROL_MODE) {
                    require(view.route().size() == 1 && view.route().getFirst().radius() == 6, "Unexpected control sector");
                    observerRoute = view.route();
                }
                require(view.stage() == Stage.ACTIVE && view.role() == Role.SPECTATE && view.spectatorCamera()
                        && view.settings().equals(ISOLATED_MODE ? DUEL : OBSERVER)
                        && view.objective() != null
                        && view.objective().sector() == 1 && !view.objective().inside()
                        && view.route().equals(observerRoute) && view.freeSlots() == initialFree && view.result() == null
                        && !view.revision().equals(firstResult) && mc.player.isSpectator() && mc.getCameraEntity() == mc.player,
                        "Spectator did not enter a fresh battle " + view);
                Point anchor = observerRoute.getFirst();
                cameraY = mc.player.getY();
                double distance = Math.hypot(mc.player.getX() - anchor.x() - 0.5, mc.player.getZ() - anchor.z() - 0.5);
                boolean centered = Math.abs(cameraY - anchor.y() - 11.0) < 0.25 && Math.abs(distance - 15.0) < 0.25;
                if (ISOLATED_MODE) {
                    require(step == Step.CAMERA && Util.getMillis() - started < 5_000, "Isolated camera timeout");
                    if (!centered || Math.abs(mc.player.getXRot() - 38) > 0.25) return;
                    if (CONTROL_MODE) {
                        CONTROL.begin(mc);
                        controlScene.place();
                        next(Step.CONTROL_SAMPLE);
                        return;
                    }
                    ISOLATED.begin(mc, view, 1L);
                    LATE.begin(mc);
                    next(Step.ISOLATED_SAMPLE);
                    return;
                }
                if (observing && (!centered || Math.abs(mc.player.getXRot() - 38) > 0.25)) {
                    require(Util.getMillis() - started < 2000, "Replay camera failed to settle");
                    return;
                }
                require(centered, "Camera did not center above the first objective");
                if (observing) {
                    // Seconds round up. Allow for the partial second and a queued view reply.
                    // A capture interrupted by another outcome or a transfer must still fail.
                    require(view.objective().seconds() >= 14 && Util.getMillis() - started < 2000,
                            "Insufficient first-sector time to arm replay");
                    LOG.info("BA_CLIENT REPLAY_WINDOW match={} configured={} remaining={} samplerMs=12000",
                            previousMatch + 1, OBSERVER.secondsPerSector(), view.objective().seconds());
                    LOG.info("BA_CLIENT REPLAY ready match={} menuToCameraMs={} unobstructedMs={}",
                            previousMatch + 1, Util.getMillis() - started, Util.getMillis() - visibleSince);
                    RAGDOLL.begin(mc, view, previousMatch + 1);
                    // Preserve this exact HUD frame. Delay PNG compression until
                    // the sampler has all eight frames, leaving the opening free.
                    long before = System.nanoTime();
                    replayOpening = Screenshot.takeScreenshot(mc.getMainRenderTarget());
                    LOG.info("BA_CLIENT REPLAY openingReadUs={} deferredPng=true", (System.nanoTime() - before) / 1000);
                } else capture(mc);
                if (step == Step.CAMERA) {
                    mc.options.keyJump.setDown(true);
                    next(Step.ASCEND);
                } else {
                    next(Step.REPLAY_RESULT);
                }
            }
            case CONTROL_SAMPLE -> {
                if (controlScene.tick(mc)) return;
                CONTROL.close();
                KeyMapping.click(menu.getDefaultKey());
                next(Step.MENU);
            }
            case ISOLATED_SAMPLE -> {
                if (ISOLATED.tick(mc)) return;
                if (LATE.tick(mc, ISOLATED.captured())) return;
                ISOLATED.close();
                LATE.close();
                KeyMapping.click(menu.getDefaultKey());
                next(Step.MENU);
            }
            case ASCEND -> {
                require(mc.player != null && mc.player.isSpectator() && mc.screen == null,
                        "Lost Spectator mode during flight");
                if (mc.player.getY() < cameraY + 1.0) {
                    require(Util.getMillis() - started < 5000, "No movement from spectator jump input");
                    return;
                }
                mc.options.keyJump.setDown(false);
                next(Step.FLIGHT);
            }
            case FLIGHT -> {
                if (!visible(mc, "") || mc.player == null) return;
                require(mc.player.isSpectator() && mc.player.getY() > cameraY + 0.5, "Spectator ascent was lost");
                LOG.info("BA_CLIENT OBSERVER ascended={} blocks", mc.player.getY() - cameraY);
                capture(mc);
                next(Step.RESULT);
            }
            case RESULT, REPLAY_RESULT -> {
                if (step == Step.REPLAY_RESULT && MODS) {
                    if (RAGDOLL.tick(mc)) return;
                    saveReplayOpening();
                }
                if (!visible(mc, "BattleResultScreen") || !paused(mc)) return;
                View view = read();
                if (view == null) return;
                Result result = view.result();
                require(view.stage() == Stage.RESULT && view.role() == Role.NONE && view.spectatorCamera()
                        && view.freeSlots() == initialFree && view.objective() == null && view.route().equals(observerRoute)
                        && result != null && result.sectors() == 2 && result.elapsedSeconds() > 0
                        && view.settings().equals(OBSERVER)
                        && result.elapsedSeconds() <= OBSERVER.secondsPerSector() * result.sectors()
                        && !result.reason().isBlank()
                        && (result.winner() == Role.NATO && result.sectorsTaken() == 2
                        || result.winner() == Role.EDC && result.sectorsTaken() < 2),
                        "Invalid natural result " + view);
                if (!verifiedRound(mc, result.winner(), 0)) return;
                boolean first = step == Step.RESULT;
                require(first || !view.revision().equals(firstResult), "Replay reused the old result");
                if (first) firstResult = view.revision();
                else if (MODS) visualDefaults(mc);
                LOG.info("BA_CLIENT OBSERVER round={} winner={} sectors={} seconds={} deaths={}",
                        first ? 1 : 2, result.winner(), result.sectorsTaken(), result.elapsedSeconds(), result.botDeaths());
                press(mc, first ? "Replay" : "Return to world", first ? Step.REPLAY : Step.RETURN);
            }
            case RETURN -> {
                if (!visible(mc, "") || mc.isPaused() || mc.player == null) return;
                require(mc.player.isSpectator() && !BattleClient.pending(), "Return changed camera mode or left a write");
                if (deadline != null) {
                    deadline.finish();
                    deadline = null;
                    step = Step.DONE;
                    mc.stop();
                    return;
                }
                LOG.info("BA_CLIENT OBSERVER PASS ascent=true results=2 replay=1 issuedSlots=0");
                mc.pauseGame(false);
                next(Step.QUIT_WORLD);
            }
            case QUIT_WORLD -> {
                if (!visible(mc, "PauseScreen") || !paused(mc)) return;
                exiting = mc.getSingleplayerServer();
                demo = exiting.getWorldPath(LevelResource.ROOT).toRealPath();
                require(demo.getParent().equals(mc.gameDirectory.toPath().toRealPath().resolve("saves"))
                        && "Broken Accord Demo".equals(exiting.getWorldData().getLevelName())
                        && exiting.isSingleplayer() && !exiting.isPublished(), "Wrong save on quit");
                midRound = new HostedMidRoundQuit(demo, mc.player.getUUID(), observerRoute.getFirst(), previousMatch, MODS);
                press(mc, Component.translatable("menu.returnToMenu").getString(), Step.RETURN_TITLE);
            }
            case RETURN_TITLE -> {
                if (!visible(mc, "BattleTitleScreen") || !exiting.isStopped()) return;
                require(mc.level == null && mc.player == null && mc.getSingleplayerServer() == null
                        && !BattleClient.pending() && Files.isRegularFile(demo.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS),
                        "World still attached or save missing");
                press(mc, "Standard title screen", Step.VANILLA_TITLE);
            }
            case VANILLA_TITLE -> {
                if (visible(mc, "TitleScreen")) press(mc, "Broken Accord", Step.RESTORED_TITLE);
            }
            case RESTORED_TITLE -> {
                if (!visible(mc, "BattleTitleScreen")) return;
                require(mc.getSingleplayerServer() == null && mc.level == null && mc.player == null, "World reopened");
                checkPreferences(preferences(mc), false, true);
                capture(mc);
                LOG.info("BA_CLIENT NAVIGATION PASS savedWorld=true stopped=true standardTitle=true restoredTitle=true");
                require(mapDeployments == 3 && mapRespawns == 2 && mapStops == 3, "Incomplete map observations");
                LOG.info("BA_CLIENT MAP PASS deployments=3 respawns=2 stops=3 rendered=false");
                midRound.reopen(mc, exiting);
                next(Step.OPEN_FOR_QUIT);
            }
            case OPEN_FOR_QUIT -> {
                if (midRound.loaded(mc, exiting)) next(Step.START_FOR_QUIT);
            }
            case START_FOR_QUIT -> {
                if (!midRound.poll(midRound::readyToPause)) return;
                require(mc.screen == null && !mc.isPaused(), "Unexpected screen before mid-round pause");
                mc.pauseGame(false);
                next(Step.PAUSE_ACTIVE);
            }
            case PAUSE_ACTIVE -> {
                if (!visible(mc, "PauseScreen", 200) || !paused(mc)) return;
                if (midRound.poll(midRound::rememberPaused)) next(Step.QUIT_ACTIVE);
            }
            case QUIT_ACTIVE, QUIT_CLEAN -> {
                if (!visible(mc, "PauseScreen", 200) || !paused(mc)) return;
                exiting = mc.getSingleplayerServer();
                press(mc, Component.translatable("menu.returnToMenu").getString(),
                        step == Step.QUIT_ACTIVE ? Step.REOPEN_AFTER_QUIT : Step.FINAL_TITLE);
            }
            case REOPEN_AFTER_QUIT -> {
                if (!visible(mc, "BattleTitleScreen") || !exiting.isStopped()) return;
                midRound.reopen(mc, exiting);
                next(Step.LOAD_AFTER_QUIT);
            }
            case LOAD_AFTER_QUIT -> {
                if (midRound.loaded(mc, exiting)) next(Step.CHECK_AFTER_QUIT);
            }
            case CHECK_AFTER_QUIT -> {
                if (!midRound.poll(midRound::cleanAfterReopen)) return;
                require(mc.screen == null && !mc.isPaused() && !BattleClient.pending(), "Unexpected UI on clean reopen");
                mc.pauseGame(false);
                next(Step.QUIT_CLEAN);
            }
            case FINAL_TITLE -> {
                if (!visible(mc, "BattleTitleScreen") || !exiting.isStopped()) return;
                require(mc.level == null && mc.player == null && mc.getSingleplayerServer() == null,
                        "Reopened demo still attached");
                LOG.info("BA_CLIENT MIDROUND PASS role=NATO sameSave=true stopped=true idle=true minSpanTicks=40 staleActors=0");
                midRound.reopen(mc, exiting);
                next(Step.OPEN_WALK);
            }
            case OPEN_WALK -> {
                if (midRound.loaded(mc, exiting)) next(Step.START_WALK);
            }
            case START_WALK -> {
                if (!midRound.poll(midRound::startWalk)) return;
                walk = new HostedAdvance();
                next(Step.WALKING);
            }
            case WALKING -> {
                if (walk.tick(mc)) next(Step.WALK_SUMMARY);
            }
            case WALK_SUMMARY -> {
                if (midRound.poll(midRound::finishedWalk)) next(Step.WALK_RESULT);
            }
            case WALK_RESULT -> {
                if (!visible(mc, "BattleResultScreen") || !paused(mc)) return;
                press(mc, "Return to world", Step.WALK_RETURN);
            }
            case WALK_RETURN -> {
                if (!visible(mc, "") || mc.isPaused() || mc.player == null) return;
                require(!mc.options.keyUp.isDown() && !BattleClient.pending(), "Walk left input or an action pending");
                mc.pauseGame(false);
                next(Step.WALK_QUIT);
            }
            case WALK_QUIT -> {
                if (!visible(mc, "PauseScreen", 200) || !paused(mc)) return;
                exiting = mc.getSingleplayerServer();
                press(mc, Component.translatable("menu.returnToMenu").getString(), Step.WALK_TITLE);
            }
            case WALK_TITLE -> {
                if (!visible(mc, "BattleTitleScreen") || !exiting.isStopped()) return;
                require(mc.level == null && mc.player == null && mc.getSingleplayerServer() == null,
                        "Walk demo still attached");
                step = Step.DONE;
                LOG.info("BA_CLIENT WALK PASS role=NATO botsPerSide=0 syntheticInput=true tickets=31,36 staleRedeploy=blocked regroup=cleared sectors=2 winner=NATO");
                LOG.info("BA_CLIENT PASS compat={} roles=NATO,EDC,HUD stops=3", MODS);
                mc.stop();
            }
            case DONE -> { }
        }
    }

    private static boolean releasedMovement(Minecraft mc) {
        var keys = mc.options;
        return !BattleClient.pending() && !menu.isDown() && !keys.keyUp.isDown() && !keys.keyDown.isDown()
                && !keys.keyLeft.isDown() && !keys.keyRight.isDown() && !keys.keyJump.isDown()
                && !keys.keyShift.isDown() && !keys.keySprint.isDown() && !keys.keyUse.isDown()
                && !keys.keyAttack.isDown() && !keys.keyDrop.isDown() && !keys.keyInventory.isDown()
                && Arrays.stream(keys.keyMappings).noneMatch(k -> k.getName().startsWith("key.tacz") && k.isDown());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void movementCasualty(LivingDeathEvent event) {
        if (!MOVEMENT_MODE || !(event.getEntity().level() instanceof net.minecraft.server.level.ServerLevel level)
                || !level.getServer().isSameThread()) return;
        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer) movementDeath = true;
        else if (event.getEntity() instanceof net.minecraft.world.entity.monster.Pillager)
            LOG.info("BA_CLIENT MOVEMENT AI_LOSS tick={}", level.getServer().getTickCount());
    }

    @SubscribeEvent
    public static void movementStopped(net.neoforged.neoforge.event.server.ServerStoppedEvent event) {
        if (MOVEMENT_MODE && event.getServer().isSingleplayer())
            LOG.info("BA_CLIENT MOVEMENT SERVER_STOPPED profile={} playerDeath={}", MOVEMENT_PROFILE, movementDeath);
    }

    private static void typeSetting(Minecraft mc, String label, int previous, int value) {
        var field = mc.screen.children().stream().filter(c -> c instanceof AbstractWidget w
                && w.getMessage().getString().equals(label + ": " + previous)).findFirst().orElseThrow();
        mc.screen.setFocused(field);
        for (char digit : Integer.toString(value).toCharArray())
            require(mc.screen.charTyped(digit, 0), "Could not type " + label);
        require(((AbstractWidget) field).getMessage().getString().equals(label + ": " + value),
                "Wrong setting for " + label);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void playerDeath(LivingDeathEvent event) {
        if (!Boolean.getBoolean("brokenaccord.clientSmoke") || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !(event.getEntity() instanceof net.minecraft.server.level.ServerPlayer p)) return;
        var server = p.serverLevel().getServer();
        if (server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName()))
            LOG.info("BA_CLIENT DEATH tick={} cause={}", server.getTickCount(), event.getSource().getMsgId());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void controlFrame(RenderLevelStageEvent event) {
        if (step == Step.COMBAT_SAMPLE && (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY
                || event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL)) COMBAT.frame(event);
        if (step == Step.CONTROL_SAMPLE && (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY
                || event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL)) CONTROL.frame(event);
    }

    // A server-side Soldier may appear as a vanilla Pillager on the client. Count the
    // public render events without changing them or identifying any mod as their cause.
    private static final class RenderTrace {
        final int id;
        final boolean exactPillager, pillagerType;
        final String renderer;
        int livePre, liveCanceled, livePost, deadPre, deadCanceled, deadPost;
        int setupPre, setupPost, samplePre, samplePost;
        boolean changed;

        RenderTrace(RenderLivingEvent<?, ?> event) {
            var actor = event.getEntity();
            id = actor.getId();
            exactPillager = actor.getClass() == net.minecraft.world.entity.monster.Pillager.class;
            pillagerType = actor.getType() == net.minecraft.world.entity.EntityType.PILLAGER;
            String name = event.getRenderer().getClass().getSimpleName();
            renderer = name.matches("[A-Za-z0-9_$]{1,96}") ? name : "unknown";
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void beforeRender(RenderLivingEvent.Pre<?, ?> event) {
        renderTrace(event, true, event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void afterRender(RenderLivingEvent.Post<?, ?> event) {
        renderTrace(event, false, false);
    }

    private static void renderTrace(RenderLivingEvent<?, ?> event, boolean pre, boolean canceled) {
        // The real roster is spawned during setup. The two off-roster controls don't
        // exist until COMBAT_SAMPLE. Count the first draws without changing the renderer.
        boolean rosterSetup = ROSTER_COMBAT && step == Step.COMBAT_SETUP;
        if (!MODS || (!rosterSetup && step != Step.REPLAY_RESULT && step != Step.ISOLATED_SAMPLE
                && step != Step.CONTROL_SAMPLE && step != Step.COMBAT_SAMPLE)
                || !(event.getEntity() instanceof net.minecraft.world.entity.monster.Pillager actor)) return;
        UUID id = actor.getUUID();
        RenderTrace trace = renderTraces.get(id);
        if (trace == null) {
            if (renderTraces.size() >= 128) return;
            trace = new RenderTrace(event);
            renderTraces.put(id, trace);
        }
        if (trace.id != actor.getId() || !trace.renderer.equals(event.getRenderer().getClass().getSimpleName()))
            trace.changed = true;
        if (rosterSetup) {
            if (pre) trace.setupPre++; else trace.setupPost++;
        } else if (step == Step.COMBAT_SAMPLE) {
            if (pre) trace.samplePre++; else trace.samplePost++;
        }
        if (actor.isAlive()) {
            if (pre) trace.livePre++;
            else trace.livePost++;
            if (canceled) trace.liveCanceled++;
        } else {
            if (pre) trace.deadPre++;
            else trace.deadPost++;
            if (canceled) trace.deadCanceled++;
        }
    }

    // Server thread only. Probe the first NATO game, well outside the timed spectator replay.
    // Server-wide counts cannot attribute physics to a particular Soldier.
    private static int statusReads;

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void ragdollStatus(ServerTickEvent.Post event) {
        if (!MODS || ISOLATED_MODE || statusReads >= 2 || !Boolean.getBoolean("brokenaccord.clientSmoke")
                || !"true".equals(System.getenv("GITHUB_ACTIONS"))
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !"Linux".equals(System.getenv("RUNNER_OS"))
                || !"false".equals(System.getenv("BA_ISOLATED_SCENE"))) return;
        var server = event.getServer();
        if (!server.isSameThread() || !server.isSingleplayer() || server.isPublished()
                || server.getPlayerCount() != 1 || !"Broken Accord Demo".equals(server.getWorldData().getLevelName())) return;
        var counts = BrokenAccord.profileCounters(server.overworld());
        if (counts.getOrDefault("matchId", -1L) != 1) return;
        long tick = counts.get("battleTick"), deaths = counts.get("soldierDeaths");
        if (tick < 1 || (statusReads == 1 && deaths == 0 && tick < 80)) return;
        String phase = statusReads++ == 0 ? "opening" : "battle";
        String row = HostedRagdollStatus.read(server);
        if (row == null || !row.matches("backend=(ready|failed|disabled|unknown) active=(unknown|[0-9]{1,6}) rigged=(unknown|[0-9]{1,6})"))
            row = "backend=unknown active=unknown rigged=unknown";
        LOG.info("BA_CLIENT PHYSICS phase={} match=1 tick={} live={} deaths={} {}",
                phase, tick, counts.get("liveSoldiers"), deaths, row);
    }

    // Match this server observation by entity id and death tick to a sampled
    // subject. The range is context only, not evidence of physics activation.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void visualRange(LivingDeathEvent event) {
        if (!MODS || !Boolean.getBoolean("brokenaccord.clientSmoke")
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !(event.getEntity() instanceof net.minecraft.world.entity.monster.Pillager victim)
                || !(victim.level() instanceof net.minecraft.server.level.ServerLevel level)) return;
        var server = level.getServer();
        if (!server.isSameThread() || !server.isSingleplayer() || server.isPublished()
                || level.players().size() != 1 || !"Broken Accord Demo".equals(server.getWorldData().getLevelName())) return;
        var spectator = level.players().getFirst();
        if (COMBAT_MODE && combatScene != null && !spectator.isSpectator() && !spectator.isCreative())
            combatScene.death(event);
        else if (!spectator.isSpectator()) return;
        var offset = victim.position().subtract(spectator.position());
        // Do no log I/O in the death callback ahead of the sampler's timestamp.
        ranges.offer(new Range(victim.getUUID(), victim.getId(), server.getTickCount(),
                victim.getClass().getName().equals("org.brokenaccord.Soldier"),
                Math.round(100 * Math.sqrt(offset.horizontalDistanceSqr())), Math.round(100 * offset.length())));
    }

    // Only report typed hints from the disposable runner's generated defaults.
    // Never copy files, dump the registry list or change optional mod settings.
    private static void visualDefaults(Minecraft mc) throws IOException {
        Range sample;
        while ((sample = ranges.poll()) != null) {
            LOG.info("BA_CLIENT VISUAL_RANGE id={} tick={} horizontalCm={} distanceCm={}",
                    sample.id(), sample.tick(), sample.horizontalCm(), sample.distanceCm());
            RenderTrace trace = renderTraces.get(sample.uuid());
            if (ROSTER_COMBAT) {
                int id = sample.id();
                LOG.info("BA_CLIENT COMBAT_IDENTITY uuid={} id={} tick={} traces={} idMatches={} uuidMatch={} traceId={} setupPre={} setupPost={} samplePre={} samplePost={}",
                        sample.uuid(), id, sample.tick(), renderTraces.size(),
                        renderTraces.values().stream().filter(t -> t.id == id).count(), trace != null,
                        trace == null ? -1 : trace.id, trace == null ? 0 : trace.setupPre,
                        trace == null ? 0 : trace.setupPost, trace == null ? 0 : trace.samplePre,
                        trace == null ? 0 : trace.samplePost);
            }
            if (trace != null && trace.id == sample.id()) {
                LOG.info("BA_CLIENT VISUAL_RENDER id={} tick={} serverSoldier={} exactPillager={} pillagerType={} renderer={} changed={} "
                                + "livePre={} liveCanceled={} livePost={} deadPre={} deadCanceled={} deadPost={}",
                        sample.id(), sample.tick(), sample.soldier(), trace.exactPillager, trace.pillagerType, trace.renderer,
                        trace.changed, trace.livePre, trace.liveCanceled, trace.livePost, trace.deadPre, trace.deadCanceled, trace.deadPost);
            }
        }
        renderTraces.clear();
        Path file = preferences(mc).resolveSibling("activeragdoll.properties");
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 262144) {
                LOG.info("BA_CLIENT VISUAL_DEFAULTS state=unavailable");
                return;
            }
            var props = new Properties();
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { props.load(input); }
            String radius = props.getProperty("voxelMobs.activationRadius", "").strip();
            String types = props.getProperty("voxelMobs.types", "").strip();
            boolean token = Arrays.stream(types.split("[,;\\s]+"))
                    .anyMatch(type -> type.equals("minecraft:pillager") || type.equals("pillager"));
            LOG.info("BA_CLIENT VISUAL_DEFAULTS state=read enabled={} physics={} radius={} pillagerToken={}",
                    visualFlag(props, "enabled"), visualFlag(props, "physics"),
                    radius.matches("[0-9]{1,3}([.][0-9]{1,3})?") ? radius : "unknown",
                    types.isEmpty() ? "unknown" : Boolean.toString(token));
        } catch (IOException | IllegalArgumentException unused) {
            LOG.info("BA_CLIENT VISUAL_DEFAULTS state=unreadable");
        }
    }

    private static String visualFlag(Properties props, String key) {
        String value = props.getProperty("voxelMobs." + key, "").strip();
        return "true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)
                ? Boolean.toString(Boolean.parseBoolean(value)) : "unknown";
    }

    private static Path preferences(Minecraft mc) throws IOException {
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        Path config = FMLPaths.CONFIGDIR.get().toRealPath();
        require(home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-")
                && config.equals(home.resolve("config")), "Outside disposable config directory");
        return config.resolve("brokenaccord-ui.properties");
    }

    private static void checkPreferences(Path file, boolean motion, boolean hud) throws IOException {
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS), "Missing saved interface settings");
        var props = new Properties();
        try (var reader = Files.newBufferedReader(file)) { props.load(reader); }
        require("true".equals(props.getProperty("replaceTitle"))
                && Boolean.toString(motion).equals(props.getProperty("reducedMotion"))
                && Boolean.toString(hud).equals(props.getProperty("hud")), "Unexpected interface preferences");
    }

    private static boolean verifiedRound(Minecraft mc, Role winner, int expectedDeaths) {
        if (summary == null) {
            var server = mc.getSingleplayerServer();
            summary = server.submit(() -> BrokenAccord.lastRound(server.overworld()).orElseThrow());
        }
        var row = summary.getNow(null);
        if (row == null) return false;
        require(row.winner() == winner && row.playerDeaths() == expectedDeaths
                && row.playerCombatDeaths() == expectedDeaths && row.matchId() > 0
                && (previousMatch == 0 || row.matchId() == previousMatch + 1)
                && row.natoDeployed() == (ISOLATED_MODE ? DUEL.botsPerSide() : 8)
                && row.edcDeployed() == (ISOLATED_MODE ? DUEL.botsPerSide() : 8)
                && row.remainingSoldiers() == 0 && row.remainingArrows() == 0
                && row.soldierFallbacks() == 0 && row.targetingFailures() == 0
                && (!MODS || row.arrowsFired() == 0)
                && (!(CONTROL_MODE || COMBAT_MODE) || row.rifleShots() == (ROSTER_COMBAT ? 1 : 0))
                && (winner == Role.NONE || row.spectatorSeconds() > 0 && row.natoPlayerSeconds() == 0
                        && row.edcPlayerSeconds() == 0 && row.watcherSeconds() == 0),
                "Unexpected final observations " + row);
        previousMatch = row.matchId();
        LOG.info("BA_CLIENT SUMMARY {}", row);
        summary = null;
        return true;
    }

    private static boolean kitVisible(Minecraft mc) {
        int weapons = 0, supplies = 0;
        for (var stack : mc.player.getInventory().items) {
            if (stack.isEmpty()) continue;
            if (MODS) {
                if (!"tacz".equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace())) continue;
                if (stack.getCount() == 1) weapons++;
                if (stack.getCount() == 30) supplies++;
            } else {
                if (stack.is(Items.BOW)) weapons++;
                if (stack.is(Items.ARROW) && stack.getCount() == 32) supplies++;
            }
        }
        return weapons == run + 1 && supplies == run + 1;
    }

    // Exercise real accepted snapshots without adding a panel or changing any image gate.
    private static void checkMap(Minecraft mc, View view) {
        long now = Util.getMillis();
        MAP.observe(view, now);
        var player = mc.player;
        require(player != null, "Map has no local player");
        var local = new LocalPlayer(player.getX(), player.getY(), player.getZ(), player.getYRot());
        var area = MapLayout.topRight(320, 240).orElseThrow().map();
        var next = MAP.frame(player.level().dimension().location().toString(), area, local, now, false);
        if (step == Step.STOPPED) {
            require(next.isEmpty(), "Map retained a stopped battle");
            mapStops++;
            return;
        }
        var frame = next.orElseThrow();
        var state = frame.state();
        int n = state.currentSector();
        var marks = frame.projection().objectives(n);
        var anchor = view.route().get(n - 1);
        var mark = marks.get(n - 1);
        require(view.role() == ROLES[run] && marks.size() == view.objective().count()
                && n == view.objective().sector() && state.inside() == view.objective().inside()
                && mark.state() == TacticalMap.State.CURRENT && !mark.center().clipped()
                && mark.center().equals(frame.projection().project(anchor.x() + 0.5, anchor.z() + 0.5))
                && state.player().orElseThrow().equals(local) && state.regroup().isPresent(),
                "Map disagrees with the current deployment");
        if (step == Step.ACTIVE) {
            require(state.cue().isEmpty() && !state.regrouping(), "Map carried a cue into a new deployment");
            mapDeployments++;
        } else if (step == Step.REJOINED) {
            mapRespawns++;
        }
    }

    private static final String LABEL_ROLE = System.getenv("BA_ENEMY_LABELS");
    private static volatile MinecraftServer labelServer;
    private static org.brokenaccord.HostedEnemyLabels labels;

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void labelFrame(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.nextLabelFrame();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void labelFirst(net.neoforged.neoforge.client.event.RenderNameTagEvent event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.labelEvent(event, "EVENT_HIGH");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void labelLast(net.neoforged.neoforge.client.event.RenderNameTagEvent event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.labelEvent(event, "EVENT_LOW");
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void labelPreHIGHEST(RenderLivingEvent.Pre<?, ?> event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.labelLiving(event, "LIVING_PRE_HIGHEST", event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.HIGH, receiveCanceled = true)
    public static void labelPreHIGH(RenderLivingEvent.Pre<?, ?> event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.labelLiving(event, "LIVING_PRE_HIGH", event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.NORMAL, receiveCanceled = true)
    public static void labelPreNORMAL(RenderLivingEvent.Pre<?, ?> event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.labelLiving(event, "LIVING_PRE_NORMAL", event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.LOW, receiveCanceled = true)
    public static void labelPreLOW(RenderLivingEvent.Pre<?, ?> event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.labelLiving(event, "LIVING_PRE_LOW", event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void labelPreLOWEST(RenderLivingEvent.Pre<?, ?> event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.labelLiving(event, "LIVING_PRE_LOWEST", event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void labelPost(RenderLivingEvent.Post<?, ?> event) {
        if (labels != null) org.brokenaccord.client.RiflemanRenderer.labelLiving(event, "LIVING_POST", false);
    }

    private static void closeLabels() {
        var active = labels;
        labels = null;
        try { org.brokenaccord.client.RiflemanRenderer.observeNames(null); }
        finally { active.close(); }
    }

    @SubscribeEvent
    public static void labelShutdown(net.neoforged.neoforge.event.server.ServerStoppedEvent event) {
        if (event.getServer() == labelServer)
            LOG.info("BA_CLIENT LABELS SERVER_STOPPED role={}", LABEL_ROLE);
    }

    private static final String MATCH_PAUSE_ROLE = System.getenv("BA_MATCH_PAUSE");
    private static org.brokenaccord.HostedMatchPause matchPause;
    private static net.minecraft.client.player.LocalPlayer pauseOwner;
    private static volatile MinecraftServer pauseServer;
    private static volatile int pausePost = -1;
    private static boolean pauseClosed, pauseEndSent;
    private static CompletableFuture<Reply> pauseStop;
    private static CompletableFuture<Integer> pauseReleased;
    private static int pauseFrames;
    private static NativeImage pauseActive;
    private static Path pauseActivePath;

    private static void flushPauseActive() throws IOException {
        if (pauseActive == null) return;
        Path destination = pauseActivePath;
        try (NativeImage image = pauseActive) {
            pauseActive = null;
            pauseActivePath = null;
            require(Files.notExists(destination, LinkOption.NOFOLLOW_LINKS), "Existing ACTIVE frame");
            image.writeToFile(destination);
        }
    }
    private static final String[] PAUSE_TAGS = { "ACTIVE", "PAUSED", "RESUMED" };

    private static void matchPauseProfile() {
        require(ISOLATED_MODE && run == 0 && ("NATO".equals(MATCH_PAUSE_ROLE) || "EDC".equals(MATCH_PAUSE_ROLE))
                && (MODS ? "mods" : "standalone").equals(System.getenv("BA_MATCH_PAUSE_PROFILE"))
                && PACING_ROLE == null && !MOVEMENT_MODE && !CONTROL_MODE && !COMBAT_MODE && !GAIT_MODE
                && !CAPACITY_MODE && !SQUAD_MODE && !DEADLINE_MODE && !CROSSING_MODE
                && "false".equals(System.getenv("BA_LATE_OBSERVATION"))
                && !ModList.get().isLoaded("brokenaccord_performance")
                && !ModList.get().isLoaded("tacz_lean_crawl") && !ModList.get().isLoaded("playeranimator"),
                "Unexpected match pause configuration");
    }

    private static void beginMatchPause(Minecraft mc, Role role) throws IOException {
        var server = mc.getSingleplayerServer();
        require(server != null && server.isSingleplayer() && !server.isPublished()
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(
                        mc.gameDirectory.toPath().toRealPath().resolve("saves/Broken Accord Demo"))
                && Settings.DEFAULT.equals(new Settings(8, 30, 120)) && !BattleClient.pending(),
                "Expected private match pause demo");
        if (matchPause == null) {
            pauseServer = server;
            pauseOwner = mc.player;
            matchPause = new org.brokenaccord.HostedMatchPause(mc, role, MODS);
        }
        require(pauseServer == server && pauseOwner == mc.player, "Changed pause setup");
        press(mc, "Choose side", Step.SIDE);
    }

    private static void pauseIdentity(Minecraft mc) {
        require(mc.getSingleplayerServer() == pauseServer && pauseServer != null && pauseServer.isRunning()
                && !pauseServer.isPublished() && mc.level != null && mc.player != null && mc.player == pauseOwner
                && mc.player.isAlive() && !mc.player.isCreative() && !mc.player.isSpectator(),
                "Lost original pause player or world");
    }

    private static void matchPauseObservation(Minecraft mc) throws IOException {
        pauseIdentity(mc);
        if (pauseActive != null && mc.isPaused() && pauseServer.isPaused()) flushPauseActive();
        boolean running = matchPause.tick(mc);
        String tag = matchPause.takeFrame();
        if (tag != null) {
            require(pauseFrames < PAUSE_TAGS.length && PAUSE_TAGS[pauseFrames].equals(tag),
                    "Unexpected pause frame " + tag);
            boolean menuOpen = tag.equals("PAUSED");
            var server = mc.getSingleplayerServer();
            require(server != null && mc.isPaused() == menuOpen && server.isPaused() == menuOpen
                    && (menuOpen ? mc.screen instanceof net.minecraft.client.gui.screens.PauseScreen : mc.screen == null)
                    && mc.getOverlay() == null && !mc.options.hideGui && mc.options.getCameraType().isFirstPerson()
                    && mc.getCameraEntity() == pauseOwner && !BattleClient.pending() && kitVisible(mc),
                    "Unexpected match pause screen, camera or kit");
            String name = MATCH_PAUSE_ROLE + "-" + tag + ".png";
            Path path = mc.gameDirectory.toPath().resolve("frames").resolve(name);
            require(Files.notExists(path, LinkOption.NOFOLLOW_LINKS), "Existing pause frame");
            boolean active = tag.equals("ACTIVE");
            require(pauseActive == null, "Previous ACTIVE frame not flushed");
            NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            try {
                require(image.getWidth() == 1280 && image.getHeight() == 720, "Incorrect pause dimensions");
                if (active) {
                    pauseActivePath = path;
                    pauseActive = image;
                } else image.writeToFile(path);
            } finally {
                if (image != pauseActive) image.close();
            }
            pauseFrames++;
            LOG.info("BA_CLIENT MATCH_PAUSE FRAME role={} tag={} file={} screen={} paused={} serverPaused={}",
                    MATCH_PAUSE_ROLE, tag, name, menuOpen ? "PauseScreen" : "world", mc.isPaused(), server.isPaused());
            if (active) {
                require(running && pauseFrames == 1, "Invalid ACTIVE transition");
                matchPause.activeCaptured(mc);
            }
        }
        if (!running) {
            require(pauseActive == null && pauseFrames == PAUSE_TAGS.length && !BattleClient.pending()
                    && mc.screen == null && !mc.isPaused(), "Incomplete pause sequence");
            pauseStop = BattleClient.read();
            next(Step.MATCH_PAUSE_STOP);
        }
    }

    private static void stopMatchPause(Minecraft mc, Role role) throws IOException {
        pauseIdentity(mc);
        require(Util.getMillis() - started < 15_000L && !mc.isPaused() && mc.screen == null,
                "Interrupted match pause teardown");
        var server = mc.getSingleplayerServer();
        if (pauseReleased != null) {
            if (!pauseReleased.isDone()) return;
            int stoppedTick = pauseReleased.join();
            if (pausePost < stoppedTick + 2) return;
            LOG.info("BA_CLIENT MATCH_PAUSE STOP role={} stage=SETUP match=1", role);
            matchPause.close();
            pauseClosed = true;
            matchPause.verifyClosed();
            require(!BattleClient.pending() && kitVisible(mc) && !mc.options.keyUp.isDown()
                    && !mc.options.keyAttack.isDown() && !mc.options.keyUse.isDown(), "Unexpected pause exit");
            LOG.info("BA_CLIENT MATCH_PAUSE CLOSED role={} frames=3 inputsReleased=true", role);
            step = Step.DONE;
            mc.stop();
            return;
        }
        if (!pauseStop.isDone()) return;
        Reply reply = pauseStop.join();
        require(reply.accepted(), reply.message());
        View view = reply.view();
        if (!pauseEndSent) {
            require(view.stage() == Stage.ACTIVE && view.role() == role && view.objective() != null
                    && view.settings().equals(Settings.DEFAULT) && view.route().size() == 2
                    && view.allows(Action.END) && initialFree - view.freeSlots() == 2 && !BattleClient.pending(),
                    "Unexpected battle before End");
            pauseEndSent = true;
            pauseStop = BattleClient.submit(view, Action.END, view.settings());
            return;
        }
        require(view.stage() == Stage.SETUP && view.role() == Role.NONE && view.objective() == null
                && !BattleClient.pending(), "Expected manual stop");
        pauseReleased = server.submit(() -> {
            var row = BrokenAccord.lastRound(server.overworld()).orElseThrow();
            require(BrokenAccord.profileCounters(server.overworld()).isEmpty() && row.matchId() == 1
                    && row.winner() == Role.NONE && row.natoDeployed() == 8 && row.edcDeployed() == 8
                    && row.playerDeaths() == 0 && row.playerCombatDeaths() == 0 && row.remainingSoldiers() == 0
                    && row.remainingArrows() == 0 && row.soldierFallbacks() == 0 && row.targetingFailures() == 0
                    && (MODS ? row.arrowsFired() == 0 && row.rifleShots() >= 2
                             : row.rifleShots() == 0 && row.arrowsFired() >= 2),
                    "Invalid pause summary " + row);
            return server.getTickCount();
        });
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void matchPauseTick(ServerTickEvent.Post event) {
        if (event.getServer() == pauseServer) pausePost = event.getServer().getTickCount();
    }

    @SubscribeEvent
    public static void matchPauseShutdown(net.neoforged.neoforge.event.server.ServerStoppedEvent event) {
        if (event.getServer() == pauseServer)
            LOG.info("BA_CLIENT MATCH_PAUSE SERVER_STOPPED role={}", MATCH_PAUSE_ROLE);
    }

    private static final String PACING_ROLE = System.getenv("BA_PLAYER_PACING");
    private static org.brokenaccord.HostedPlayerPacing pacing;
    private static final java.util.Set<String> pacingImages = new java.util.HashSet<>();
    private static CompletableFuture<Reply> pacingStop;
    private static CompletableFuture<Integer> pacingReleased;
    private static volatile int pacingPost = -1;

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void pacingTick(ServerTickEvent.Post event) {
        if (PACING_ROLE != null && event.getServer().isSingleplayer())
            pacingPost = event.getServer().getTickCount();
    }
    private static long pacingEnded;
    private static boolean pacingClosed;
    private static net.minecraft.client.player.LocalPlayer activeFrameBody;
    private static Role activeFrameRole;

    @SubscribeEvent
    public static void deployedFrame(net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
        activeFrameBody = null;
        activeFrameRole = null;
        if (step != Step.ACTIVE || run >= 2 || deployment != null || MOVEMENT_MODE || ISOLATED_MODE) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.screen != null || mc.getOverlay() != null
                || mc.options.hideGui || mc.isPaused() || !mc.player.isAlive() || !kitVisible(mc)) return;
        var shown = org.brokenaccord.client.ui.BattleUi.shownView();
        if (shown.stage() == Stage.ACTIVE && shown.objective() != null && shown.role() == ROLES[run]
                && mc.level.dimension().location().toString().equals(shown.dimension())) {
            activeFrameBody = mc.player;
            activeFrameRole = shown.role();
        }
    }

    private static int pacingRenders, controlRender;
    private static net.minecraft.client.player.LocalPlayer controlBody;
    private static boolean guidanceRendered;

    @SubscribeEvent
    public static void pacingRender(net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
        if (pacing == null || step != Step.PACING) return;
        pacingRenders++;
        Minecraft mc = Minecraft.getInstance();
        var view = org.brokenaccord.client.ui.BattleUi.shownView();
        guidanceRendered = controlBody != null && mc.player == controlBody && controlBody.isAlive()
                && mc.level != null && mc.screen == null && mc.getOverlay() == null && !mc.options.hideGui
                && !mc.isPaused() && view.stage() == Stage.ACTIVE && view.objective() != null
                && view.role() == Role.valueOf(PACING_ROLE)
                && mc.level.dimension().location().toString().equals(view.dimension());
    }

    private static void pacingProfile() {
        require((PACING_ROLE.equals("NATO") || PACING_ROLE.equals("EDC")) && ISOLATED_MODE && MODS
                && !CONTROL_MODE && !COMBAT_MODE && !GAIT_MODE && !CAPACITY_MODE && !SQUAD_MODE
                && !DEADLINE_MODE && !CROSSING_MODE && System.getenv("BA_PLAYER_MOVEMENT") == null
                && "false".equals(System.getenv("BA_LATE_OBSERVATION"))
                && !ModList.get().isLoaded("brokenaccord_performance")
                && !ModList.get().isLoaded("tacz_lean_crawl")
                && !ModList.get().isLoaded("playeranimator"), "Unexpected pacing configuration");
    }

    private static void pacingObservation(Minecraft mc) throws IOException {
        require(Util.getMillis() - started < 150_000L, "Pacing observation timeout");
        boolean running = pacing.tick(mc);
        String tag = pacing.takeFrame();
        if (tag != null) {
            require((tag.equals("INITIAL") || tag.equals("DEATH") || tag.equals("CONTROL") || tag.equals("GUIDANCE"))
                    && pacingImages.add(tag), "Invalid pacing image");
            if (tag.equals("CONTROL")) {
                controlBody = mc.player;
                controlRender = pacingRenders;
            } else if (tag.equals("GUIDANCE")) {
                require(guidanceRendered && controlRender > 0 && pacingRenders > controlRender
                        && mc.player == controlBody && controlBody.isAlive() && mc.screen == null
                        && mc.getOverlay() == null && !mc.options.hideGui && !mc.isPaused(),
                        "Guidance without later render on controlled life");
                LOG.info("BA_CLIENT PACING HUD_RENDER role={} control={} guidance={} sameBody=true",
                        PACING_ROLE, controlRender, pacingRenders);
                controlBody = null;
            }
            var name = PACING_ROLE + "-" + tag + ".png";
            var path = mc.gameDirectory.toPath().resolve("frames").resolve(name);
            require(Files.notExists(path, LinkOption.NOFOLLOW_LINKS), "Unexpected pacing image path");
            try (var frame = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                require(frame.getWidth() == 1280 && frame.getHeight() == 720, "Incorrect pacing dimensions");
                frame.writeToFile(path);
            }
            LOG.info("BA_CLIENT PACING FRAME role={} tag={} file={} screen={} paused={}",
                    PACING_ROLE, tag, name, mc.screen == null ? "world" : mc.screen.getClass().getSimpleName(), mc.isPaused());
        }
        if (!running) {
            pacingEnded = Util.getMillis();
            next(Step.PACING_STOP);
        }
    }

    private static void stopPacing(Minecraft mc, Role role) throws IOException {
        require(Util.getMillis() - pacingEnded < 15_000L, "Pacing stop timeout");
        var server = mc.getSingleplayerServer();
        require(server != null && server.isRunning() && !server.isPublished(), "Lost pacing demo");
        if (pacingReleased != null) {
            if (!pacingReleased.isDone()) return;
            int stoppedTick = pacingReleased.join();
            // The specialist's LOWEST listener must finish at least one full post-stop callback,
            // even when it runs after this class at the same priority.
            if (pacingPost < stoppedTick + 2) return;
            pacing.close();
            pacingClosed = true;
            require(!mc.options.keyUp.isDown() && !mc.options.keyAttack.isDown()
                    && !mc.options.keyLeft.isDown() && !mc.options.keyRight.isDown()
                    && !BattleClient.pending(), "Pacing inputs or submission pending");
            pacing.verifyClosed();
            require(pacingImages.size() == 4 && controlBody == null, "Missing pacing image");
            LOG.info("BA_CLIENT PACING CLOSED role={} frames=4 inputsReleased=true", role);
            step = Step.DONE;
            mc.stop();
            return;
        }
        if (pacingStop == null) {
            if (BattleClient.pending() || mc.player == null || mc.level == null) return;
            pacingStop = BattleClient.read();
            return;
        }
        if (!pacingStop.isDone()) return;
        Reply reply = pacingStop.join();
        pacingStop = null;
        // An owner replacement or sector change can invalidate an in-flight snapshot.
        // Re-read within the same match. Never deploy again or repeat the observation.
        if (!reply.accepted()) {
            LOG.info("BA_CLIENT PACING REFRESH role={} stage={}", role, reply.view().stage());
            return;
        }
        View view = reply.view();
        if (view.stage() == Stage.ACTIVE) {
            require(view.role() == role && view.settings().equals(Settings.DEFAULT)
                    && view.route().size() == 2 && view.allows(Action.END), "Wrong pacing match");
            pacingStop = BattleClient.submit(view, Action.END, view.settings());
            return;
        }
        require((view.stage() == Stage.RESULT || view.stage() == Stage.SETUP)
                && view.role() == Role.NONE && view.objective() == null, "Unexpected pacing stop");
        // The observer stays registered until a server-thread read sees the final summary.
        pacingReleased = server.submit(() -> {
            require(BrokenAccord.profileCounters(server.overworld()).isEmpty()
                    && BrokenAccord.lastRound(server.overworld()).isPresent(), "Pacing match still live");
            HostedPacingCamp.finish(server);
            return server.getTickCount();
        });
        LOG.info("BA_CLIENT PACING STOP role={} stage={}", role, view.stage());
    }

    @SubscribeEvent
    public static void pacingShutdown(net.neoforged.neoforge.event.server.ServerStoppedEvent event) {
        if (PACING_ROLE != null && event.getServer().isSingleplayer())
            LOG.info("BA_CLIENT PACING SERVER_STOPPED role={}", PACING_ROLE);
    }

    private static View read() {
        if (reading == null) reading = BattleClient.read();
        Reply reply = reading.getNow(null);
        if (reply == null) return null;
        reading = null;
        require(reply.accepted(), reply.message());
        return reply.view();
    }

    private static boolean paused(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        return mc.isPaused() && server != null && server.isPaused();
    }

    private static boolean visible(Minecraft mc, String screen) {
        return visible(mc, screen, 1000);
    }

    private static boolean visible(Minecraft mc, String screen, int dwellMillis) {
        String current = mc.screen == null ? "" : mc.screen.getClass().getSimpleName();
        if (mc.getOverlay() != null || !screen.equals(current)) {
            visibleSince = 0;
            return false;
        }
        if (visibleSince == 0) visibleSince = Util.getMillis();
        return Util.getMillis() - visibleSince >= dwellMillis;
    }

    private static void press(Minecraft mc, String label, Step following) throws IOException {
        AbstractButton chosen = null;
        for (var child : mc.screen.children()) {
            // Watching changes the confirm button to the same label as the role selector.
            // In that case the last matching button is the footer.
            if (child instanceof AbstractButton button && label.equals(button.getMessage().getString())) chosen = button;
        }
        if (chosen == null || chosen.getTooltip() != null || !chosen.active || !chosen.visible) return;
        if (step != Step.QUIT_ACTIVE && step != Step.QUIT_CLEAN && step != Step.WALK_QUIT) capture(mc);
        if (!ISOLATED_MODE && run == 0 && (step == Step.TITLE || step == Step.PLAY || step == Step.SETUP || step == Step.CONFIRM)) {
            ACCESS.enter(mc, chosen);
        } else {
            require(mc.screen.mouseClicked(chosen.getX() + chosen.getWidth() / 2.0,
                    chosen.getY() + chosen.getHeight() / 2.0, 0), "Click not handled for " + label);
        }
        next(following);
    }

    private static void saveReplayOpening() throws IOException {
        if (replayOpening == null) return;
        try (NativeImage frame = replayOpening) {
            replayOpening = null;
            frame.writeToFile(Path.of(System.getenv("BA_CLIENT_HOME"), "frames", run + "-REPLAY_ACTIVE.png"));
        }
    }

    private static void deploymentFrame(Minecraft mc, String name) throws IOException {
        require(deployment != null && (SQUAD_MODE ^ CAPACITY_MODE), "Unexpected deployment frame");
        try (var frame = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            frame.writeToFile(Path.of(System.getenv("BA_CLIENT_HOME"), "frames", name + ".png"));
        }
    }

    private static void capture(Minecraft mc) throws IOException {
        capture(mc, step.name());
    }

    static void capture(Minecraft mc, String label) throws IOException {
        if (ISOLATED_MODE) return; // Only the independent first-casualty sampler owns this directory.
        Path output = Path.of(System.getenv("BA_CLIENT_HOME"), "frames", run + "-" + label + ".png");
        try (var frame = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            frame.writeToFile(output);
        }
    }

    private static void next(Step following) {
        step = following;
        visibleSince = 0;
        started = Util.getMillis();
        LOG.info("BA_CLIENT step={} run={}", step, run);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
