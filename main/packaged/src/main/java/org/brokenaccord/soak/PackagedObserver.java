package org.brokenaccord.soak;

import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.network.chat.Component;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;

/** Standalone observer mod. No production classes, menu overrides or simulated combat hits. */
@Mod(value = "ba_packaged_observer", dist = Dist.CLIENT)
public final class PackagedObserver {
    private static final String SAVE = "BA-packaged-soak";
    private static final String MARK = "ba_packaged_observer_reopen";
    private enum Phase { TITLE, LOADING, READY, ACTIVE, RESULT, PAUSE, QUIT, REOPEN, DONE }
    private final String marker = UUID.randomUUID().toString();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final SoakWindows windows = new SoakWindows();
    private final PlayAudit audit = new PlayAudit();
    private final boolean preflight = "1".equals(System.getenv("BA_SOAK_PREFLIGHT"));
    private final int reopenAfter = preflight ? 1 : 3;
    private volatile Phase phase = Phase.TITLE;
    private Phase seen;
    private long since, visibleSince;
    private PackagedEvidence evidence;
    private SoakSession session;
    private MinecraftServer server, previous;
    private volatile Thread stoppingThread;
    private volatile MinecraftServer stoppedServer;
    private UUID owner;
    private long match, nextReport;
    private int completed, combatDeaths;
    private boolean reopened, quitting;

    public PackagedObserver() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::client);
        bus.addListener(this::frame);
        bus.addListener(EventPriority.HIGHEST, this::pre);
        bus.addListener(EventPriority.LOWEST, this::post);
        bus.addListener(EventPriority.HIGHEST, this::stopping);
        bus.addListener(EventPriority.LOWEST, this::stopped);
    }

    private void stopping(ServerStoppingEvent event) {
        if (phase != Phase.QUIT || event.getServer() != previous) return;
        if (!previous.isSameThread()) {
            failed(new ObservationFailure("shutdown off server thread"));
            return;
        }
        stoppingThread = Thread.currentThread();
        System.out.println("BA_SOAK_PHASE SERVER_STOPPING");
    }

    private void stopped(ServerStoppedEvent event) {
        if (phase != Phase.QUIT || event.getServer() != previous) return;
        if (Thread.currentThread() != stoppingThread) {
            failed(new ObservationFailure("missing or mismatched shutdown"));
            return;
        }
        System.out.println("BA_SOAK_PHASE SERVER_STOPPED");
        stoppedServer = previous;
    }

    private void failed(Throwable reason) {
        if (failure.compareAndSet(null, reason)) {
            System.out.println("BA_SOAK_FAILED phase=" + phase + " type=" + reason.getClass().getSimpleName()
                    + " reason=" + (reason instanceof ObservationFailure ? reason.getMessage() : "observer"));
            // Keep exceptions from libraries, save paths and player data out of public logs.
            // The first observer frames distinguish identity, timing and round ledger failures.
            int sites = 0;
            for (var frame : reason.getStackTrace()) {
                if (!frame.getClassName().startsWith("org.brokenaccord.soak.")) continue;
                System.out.println("BA_SOAK_SITE class=" + frame.getClassName() + " line=" + frame.getLineNumber());
                if (++sites == 3) break;
            }
        }
    }

    private void client(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        try {
            if (failure.get() == null) drive(mc);
        } catch (Exception | LinkageError problem) {
            failed(problem);
        }
        if (failure.get() != null) {
            try {
                audit.release(mc);
            } finally {
                mc.stop();
            }
        } else if (phase == Phase.DONE) mc.stop();
    }

    private void drive(Minecraft mc) throws Exception {
        Phase current = phase;
        long now = System.nanoTime();
        if (seen != current) {
            seen = current;
            since = now;
            visibleSince = 0;
            System.out.println("BA_SOAK_PHASE " + current);
        }
        check(current == Phase.ACTIVE || now - since < 180_000_000_000L, "transition timeout");
        switch (current) {
            case TITLE -> {
                if (!screen(mc, "BattleTitleScreen") || mc.getOverlay() != null) return;
                check(!preflight || ("combined".equals(System.getenv("BA_SOAK_VARIANT"))
                        && "full".equals(System.getenv("BA_SCALE"))), "invalid preflight workload");
                evidence = new PackagedEvidence(mc);
                session = new SoakSession(evidence.settings);
                evidence.save(session, false);
                var rules = new GameRules();
                rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
                rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
                rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
                rules.getRule(GameRules.RULE_DO_IMMEDIATE_RESPAWN).set(true, null);
                rules.getRule(GameRules.RULE_KEEPINVENTORY).set(true, null);
                var settings = new LevelSettings(SAVE, GameType.SURVIVAL, false, Difficulty.NORMAL,
                        true, rules, WorldDataConfiguration.DEFAULT);
                phase = Phase.LOADING;
                mc.createWorldOpenFlows().createFreshLevel(SAVE, settings,
                        new WorldOptions(21010074L, false, false), registry -> registry
                                .registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT)
                                .value().createWorldDimensions(), mc.screen);
            }
            case LOADING -> {
                if (mc.player == null || mc.level == null || mc.screen != null || mc.getOverlay() != null
                        || mc.isPaused() || mc.getSingleplayerServer() == null) return;
                server = mc.getSingleplayerServer();
                check(server != previous, "reused integrated server");
                if (owner == null) owner = mc.player.getUUID();
                check(owner.equals(mc.player.getUUID()), "changed owner");
                phase = Phase.READY;
            }
            case RESULT -> {
                if (mc.getOverlay() != null) return;
                if (screen(mc, "BattleResultScreen")) {
                    mc.setScreen(null);
                    return;
                }
                // Let the HUD observe RESULT before starting the next round.
                if (mc.screen != null || mc.isPaused() || now - since < 2_500_000_000L) return;
                audit.clean(mc);
                quitting = preflight ? reopened && completed == 2 : session.coverageMet();
                if ((!reopened && completed == reopenAfter) || quitting) {
                    check(mc.level != null && mc.getSingleplayerServer() == server && !server.isStopped(),
                            "lost result server");
                    previous = server;
                    stoppingThread = null;
                    stoppedServer = null;
                    phase = Phase.PAUSE;
                    mc.pauseGame(false);
                } else phase = Phase.READY;
            }
            case PAUSE -> {
                check(mc.getSingleplayerServer() == previous && mc.level != null && mc.player != null
                        && owner.equals(mc.player.getUUID()) && !previous.isStopped(), "lost paused world");
                if (!visible(mc, "PauseScreen", now, 200) || !mc.isPaused() || !mc.getSingleplayerServer().isPaused()) return;
                var screen = mc.screen;
                String label = Component.translatable("menu.returnToMenu").getString();
                for (var child : screen.children()) {
                    if (!(child instanceof AbstractButton button) || !button.visible || !button.active
                            || !label.equals(button.getMessage().getString())) continue;
                    // Publish the expected server before the vanilla action starts shutdown.
                    phase = Phase.QUIT;
                    System.out.println("BA_SOAK_PHASE RETURN_CLICK");
                    check(screen.mouseClicked(button.getX() + button.getWidth() / 2.0,
                            button.getY() + button.getHeight() / 2.0, 0), "return click rejected");
                    return;
                }
                throw new ObservationFailure("missing return button");
            }
            case QUIT -> {
                if (!visible(mc, "BattleTitleScreen", now, 1000) || mc.level != null || mc.player != null
                        || mc.getSingleplayerServer() != null || !previous.isStopped()) return;
                // Never block the render thread while the previous server finishes its final callbacks.
                // isStopped alone does not establish that the thread has returned from shutdown.
                if (stoppedServer != previous || stoppingThread == null || stoppingThread.isAlive()) return;
                var savedLevel = evidence.home.resolve("saves").resolve(SAVE).resolve("level.dat");
                check(Files.isRegularFile(savedLevel) && Files.size(savedLevel) > 0, "missing saved level");
                System.out.println("BA_SOAK_PHASE SAVE_CLOSED");
                if (quitting) {
                    evidence.save(session, !preflight);
                    String marker = preflight ? "BA_SOAK_PREFLIGHT" : "BA_SOAK_COMPLETE";
                    System.out.println(marker + " rounds=" + completed + " activeMs=" + session.activeMs()
                            + " combatDeaths=" + combatDeaths);
                    phase = Phase.DONE;
                } else phase = Phase.REOPEN;
            }
            case REOPEN -> {
                phase = Phase.LOADING;
                System.out.println("BA_SOAK_PHASE OPEN_SAVE");
                mc.createWorldOpenFlows().openWorld(SAVE, () -> failed(new ObservationFailure("reopen cancelled")));
            }
            case ACTIVE -> {
                check(mc.getSingleplayerServer() == server && mc.level != null
                        && mc.player != null && owner.equals(mc.player.getUUID()), "lost active world");
                audit.input(mc);
            }
            default -> {}
        }
    }

    private boolean visible(Minecraft mc, String name, long now, int millis) {
        if (mc.getOverlay() != null || !screen(mc, name)) {
            visibleSince = 0;
            return false;
        }
        if (visibleSince == 0) visibleSince = now;
        return now - visibleSince >= millis * 1_000_000L;
    }

    private static boolean screen(Minecraft mc, String name) {
        return mc.screen != null && name.equals(mc.screen.getClass().getSimpleName());
    }

    private void frame(RenderFrameEvent.Pre event) {
        if (phase != Phase.ACTIVE || failure.get() != null) return;
        try {
            windows.frame(Minecraft.getInstance().isPaused());
        } catch (RuntimeException problem) {
            failed(problem);
        }
    }

    private void pre(ServerTickEvent.Pre event) {
        if (failure.get() != null) return;
        try {
            if (phase == Phase.READY) {
                check(event.getServer() == server, "wrong launch server");
                deploy();
                windows.startRound();
                nextReport = System.nanoTime() + 30_000_000_000L;
                phase = Phase.ACTIVE;
            }
            if (phase == Phase.ACTIVE) {
                check(event.getServer() == server, "changed server during round");
                windows.preTick();
            }
        } catch (Exception | LinkageError problem) {
            failed(problem);
        }
    }

    private ServerPlayer player() {
        var current = server.getPlayerList().getPlayer(owner);
        check(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && current != null && server.isSingleplayerOwner(current.getGameProfile())
                && current.level() == server.overworld(), "invalid integrated player");
        return current;
    }

    private void deploy() throws Exception {
        ServerPlayer player = player();
        ServerLevel level = server.overworld();
        check(SAVE.equals(server.getWorldData().getLevelName()) && server.getWorldPath(LevelResource.ROOT)
                .toRealPath().equals(evidence.home.resolve("saves").resolve(SAVE)), "wrong disposable save");
        check(BrokenAccord.profileCounters(level).isEmpty(), "previous battle active");
        int soldiers = 0, arrows = 0;
        for (var entity : level.getAllEntities()) {
            if (!entity.isAlive()) continue;
            if (entity.getClass().getName().equals("org.brokenaccord.Soldier")) soldiers++;
            if (entity instanceof Arrow) arrows++;
        }
        check(soldiers == 0 && arrows == 0, "prior actors survived");
        if (previous != null && !reopened) {
            check(previous.isStopped() && server != previous && BrokenAccord.lastRound(level).isEmpty()
                    && marker.equals(player.getPersistentData().getString(MARK)), "save identity or cleanup mismatch");
            session.reopenedAfter(match);
            reopened = true;
            System.out.println("BA_SOAK_REOPEN match=" + match);
        }
        command(player, "ba reset");
        Action role = completed == 0 ? Action.NATO : completed == 1 ? Action.EDC
                : completed >= 3 && combatDeaths == 0 ? Action.NATO : Action.SPECTATE;
        player.setGameMode(role == Action.SPECTATE ? GameType.SPECTATOR : GameType.SURVIVAL);
        // One route and one fixed workload, including after reopening the same save.
        for (int i = 0; i < 6; i++) {
            player.teleportTo(level, 0.5, -60, 32 * i + 0.5, 0, 0);
            command(player, "ba sector 6");
        }
        var before = BattleMenu.handle(server, owner, null, Action.READ, null);
        check(before.accepted() && before.view().stage() == Stage.SETUP && before.view().route().size() == 6,
                "invalid setup");
        var reply = BattleMenu.handle(server, owner, before.view(), role, evidence.settings);
        check(reply.accepted() && reply.view().allows(Action.END)
                && (role == Action.SPECTATE || !reply.view().allows(Action.SUPPLY)
                    && reply.view().freeSlots() == before.view().freeSlots() - 2), "failed role or kit");
        var counters = BrokenAccord.profileCounters(level);
        session.start(reply.view(), counters, soldiers, arrows);
        match = counters.get("matchId");
        audit.start(match, reply.view(), counters);
        System.out.println("BA_SOAK_START match=" + match + " role=" + role);
    }

    private static void command(ServerPlayer player, String command) throws Exception {
        var source = player.createCommandSourceStack().withSuppressedOutput();
        check(source.getServer().getCommands().getDispatcher().execute(command, source) > 0, "setup command failed");
    }

    private void post(ServerTickEvent.Post event) {
        if (phase != Phase.ACTIVE || failure.get() != null) return;
        try {
            check(event.getServer() == server, "unexpected post tick");
            var result = BrokenAccord.lastRound(server.overworld());
            var runtime = Runtime.getRuntime();
            var samples = windows.postTick(runtime.totalMemory() - runtime.freeMemory(), result.isPresent());
            ServerPlayer player = player();
            if (result.isEmpty()) {
                var counters = BrokenAccord.profileCounters(server.overworld());
                check(counters.getOrDefault("matchId", -1L) == match, "lost active match");
                View view = null;
                if (counters.get("battleTick") % 20 == 0) {
                    var live = BattleMenu.handle(server, owner, null, Action.READ, null);
                    check(live.accepted(), "live menu read rejected");
                    view = live.view();
                }
                audit.tick(counters, view, player);
                if (System.nanoTime() >= nextReport) {
                    nextReport += 30_000_000_000L;
                    System.out.println("BA_SOAK_LIVE match=" + match + " tick=" + counters.get("battleTick"));
                }
                return;
            }
            var row = result.orElseThrow();
            session.finish(row, samples);
            audit.finish(row, BrokenAccord.profileCounters(server.overworld()));
            completed++;
            combatDeaths += row.playerCombatDeaths();
            evidence.save(session, false);
            check(session.soldierFallbacks() == 0 && session.targetingFailures() == 0, "fallback or targeting failure");
            check(evidence.rifles ? row.rifleShots() > 0 && row.arrowsFired() == 0
                    : row.arrowsFired() > 0 && row.rifleShots() == 0, "unexpected weapons");
            if (completed == reopenAfter) player.getPersistentData().putString(MARK, marker);
            System.out.println("BA_SOAK_RESULT match=" + match + " winner=" + row.winner()
                    + " activeMs=" + session.activeMs() + " combatDeaths=" + combatDeaths);
            phase = Phase.RESULT;
        } catch (Exception | LinkageError problem) {
            failed(problem);
        }
    }

    private static final class ObservationFailure extends IllegalStateException {
        ObservationFailure(String detail) { super(detail); }
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new ObservationFailure(detail);
    }
}
