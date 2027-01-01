package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.common.NeoForge;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.client.BattleClient;
import org.brokenaccord.client.ui.BattleGateway;
import org.brokenaccord.client.ui.BattleOptionsScreen;
import org.brokenaccord.client.ui.BattleUi;
import org.brokenaccord.smoke.player.HostedPlayerChecks;

/** Dedicated Custom Games comparison. Uses the normal menu bridge and real replacement player. */
final class HostedHotbar implements AutoCloseable {
    private enum Phase {
        BEFORE, DEPLOY, ACTIVE, ON, INPUT, OFF, DEATH, RETURN, END, STOPPED,
        WATCH, OBSERVE, CHANGE, CAMERA, RESULT, WORLD, QUIT, REOPEN, REENTRY
    }

    private final HostedHotbarFrames frames = new HostedHotbarFrames();
    private final HostedPlayerChecks player = new HostedPlayerChecks();
    private final MinecraftServer server;
    private final Path save;
    private final UUID owner;
    private Role role = Role.NATO;
    private Phase phase = Phase.BEFORE;
    private long entered = Util.getMillis();
    private CompletableFuture<Reply> response;
    private CompletableFuture<Boolean> mode;
    private boolean canceled;
    private boolean hud = true;
    private boolean observing;

    HostedHotbar(Minecraft mc) throws IOException {
        server = mc.getSingleplayerServer();
        owner = mc.player.getUUID();
        save = server.getWorldPath(LevelResource.ROOT).toRealPath();
        var home = mc.gameDirectory.toPath().toRealPath();
        require("refs/heads/test/client-hud-hotbar-82550fd-hud1".equals(System.getenv("GITHUB_REF"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && home.equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && save.equals(home.resolve("saves/Broken Accord Demo"))
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && mc.player.getInventory().isEmpty() && mc.player.isAlive(), "wrong demo");
        NeoForge.EVENT_BUS.register(frames);
        observing = true;
        mc.setScreen(null);
        refresh();
    }

    @Override public void close() {
        if (observing) {
            observing = false;
            NeoForge.EVENT_BUS.unregister(frames);
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("Hotbar " + reason);
    }

    private void next(Phase next) {
        phase = next;
        entered = Util.getMillis();
        LogUtils.getLogger().info("BA_CLIENT HOTBAR STEP phase={} role={}", phase, role);
    }

    private static void refresh() { BattleUi.connect(BattleGateway.LIVE); }

    private static boolean click(Minecraft mc, String name) {
        for (var child : mc.screen.children()) {
            if (child instanceof AbstractButton button && button.visible && button.active
                    && button.getMessage().getString().equals(name)) {
                return mc.screen.mouseClicked(button.getX() + button.getWidth() / 2.0,
                        button.getY() + button.getHeight() / 2.0, 0);
            }
        }
        return false;
    }

    private void toggle(Minecraft mc) {
        require(mc.screen == null, "HUD toggle covered");
        mc.setScreen(new BattleOptionsScreen(null));
        require(click(mc, hud ? "Battle HUD: On" : "Battle HUD: Off")
                && click(mc, "Back") && mc.screen == null, "HUD toggle failed");
        hud = !hud;
    }

    private boolean capture(Minecraft mc, String name, Stage stage, Role side, boolean spectator) {
        var view = BattleUi.shownView();
        String page = name.equals("result") ? "BattleResultScreen" : "world";
        String shown = mc.screen == null ? "world" : mc.screen.getClass().getSimpleName();
        if (!page.equals(shown) || mc.getOverlay() != null || mc.player == null || !mc.player.isAlive()
                || mc.player.isSpectator() != spectator || view.stage() != stage || view.role() != side) return false;
        return frames.pair(mc, name, stage, side, hud, page, spectator);
    }

    private void send(Action action, Settings rules, Phase after) {
        require(response == null && !BattleClient.pending() && BattleUi.shownView().allows(action), "blocked " + action);
        response = BattleClient.submit(BattleUi.shownView(), action, rules);
        next(after);
    }

    private void gameMode(GameType value) {
        mode = server.submit(() -> {
            var p = server.getPlayerList().getPlayer(owner);
            require(p != null && p.isAlive() && !server.isPublished(), "lost camera owner");
            return p.setGameMode(value);
        });
    }

    boolean tick(Minecraft mc) throws IOException {
        require(!canceled && Util.getMillis() - entered < 55000, "timeout at " + phase);
        if (phase != Phase.REOPEN && phase != Phase.REENTRY)
            require(server == mc.getSingleplayerServer() && server.isRunning() && !server.isPublished()
                    && mc.player != null && owner.equals(mc.player.getUUID()), "lost demo at " + phase);
        if (response != null) {
            if (!response.isDone()) return false;
            var reply = response.join();
            require(reply.accepted(), "rejected at " + phase + " " + reply.message());
            response = null;
            refresh();
            return false;
        }
        if (mode != null) {
            if (!mode.isDone()) return false;
            require(mode.join(), "camera mode unchanged");
            mode = null;
            refresh();
            return false;
        }
        var view = BattleUi.shownView();
        switch (phase) {
            case BEFORE -> {
                if (capture(mc, "before", Stage.SETUP, Role.NONE, false)) next(Phase.DEPLOY);
            }
            case DEPLOY -> send(Action.valueOf(role.name()), new Settings(4, 30, 120), Phase.ACTIVE);
            case ACTIVE -> {
                if (view.stage() != Stage.ACTIVE || view.role() != role || mc.screen != null
                        || mc.isPaused() || mc.player.getMainHandItem().isEmpty()) return false;
                require(!mc.player.isSpectator() && view.objective() != null && view.settings().botsPerSide() == 4,
                        "wrong deployment");
                if (!frames.prepare(mc, role)) return false;
                mc.gui.getChat().addMessage(Component.literal("Hotbar check " + role));
                next(Phase.ON);
            }
            case ON -> {
                if (capture(mc, role + "-on", Stage.ACTIVE, role, false)) next(Phase.INPUT);
            }
            case INPUT -> {
                if (!frames.selection(mc, role)) return false;
                toggle(mc);
                next(Phase.OFF);
            }
            case OFF -> {
                if (!capture(mc, role + "-off", Stage.ACTIVE, role, false)) return false;
                if (role == Role.EDC) toggle(mc);
                frames.transition(role.name(), mc.player);
                player.begin(mc, view);
                next(Phase.DEATH);
            }
            case DEATH -> {
                if (player.tick(mc)) return false;
                next(Phase.RETURN);
            }
            case RETURN -> {
                if (view.stage() != Stage.ACTIVE || view.role() != role || !view.allows(Action.REDEPLOY)
                        || view.allows(Action.SUPPLY) || mc.screen != null || mc.isPaused()
                        || Util.getMillis() - entered < 350) return false;
                if (!capture(mc, role + "-respawn", Stage.ACTIVE, role, false)) return false;
                frames.settled();
                if (!hud) toggle(mc);
                next(Phase.END);
            }
            case END -> send(Action.END, view.settings(), Phase.STOPPED);
            case STOPPED -> {
                if (!capture(mc, role + "-end", Stage.SETUP, Role.NONE, false)) return false;
                if (role == Role.NATO) {
                    role = Role.EDC;
                    next(Phase.DEPLOY);
                } else if (role == Role.EDC) {
                    role = Role.SPECTATE;
                    next(Phase.WATCH);
                } else {
                    gameMode(GameType.SPECTATOR);
                    next(Phase.CHANGE);
                }
            }
            case WATCH -> send(Action.SPECTATE, new Settings(1, 30, 60), Phase.OBSERVE);
            case OBSERVE -> {
                if (capture(mc, "watch", Stage.ACTIVE, Role.SPECTATE, false)) next(Phase.END);
            }
            case CHANGE -> {
                if (mc.player.isSpectator() && view.spectatorCamera() && view.stage() == Stage.SETUP)
                    send(Action.SPECTATE, new Settings(1, 30, 10), Phase.CAMERA);
            }
            case CAMERA -> {
                if (capture(mc, "spectator", Stage.ACTIVE, Role.SPECTATE, true)) next(Phase.RESULT);
            }
            case RESULT -> {
                if (!capture(mc, "result", Stage.RESULT, Role.NONE, true)) return false;
                require(view.result() != null && click(mc, "Return to world"), "no result return");
                gameMode(GameType.SURVIVAL);
                next(Phase.WORLD);
            }
            case WORLD -> {
                if (view.spectatorCamera() || !capture(mc, "world", Stage.RESULT, Role.NONE, false)) return false;
                mc.pauseGame(false);
                next(Phase.QUIT);
            }
            case QUIT -> {
                if (mc.screen == null || !mc.isPaused() || !server.isPaused()) return false;
                require(click(mc, Component.translatable("menu.returnToMenu").getString()), "cannot quit");
                next(Phase.REOPEN);
            }
            case REOPEN -> {
                if (!server.isStopped() || mc.getSingleplayerServer() != null || mc.level != null || mc.player != null
                        || mc.screen == null || !mc.screen.getClass().getSimpleName().equals("BattleTitleScreen")) return false;
                require(save.toRealPath().equals(save) && Files.isRegularFile(save.resolve("level.dat"),
                        LinkOption.NOFOLLOW_LINKS), "missing demo");
                frames.transition("reentry", null);
                mc.createWorldOpenFlows().openWorld(save.getFileName().toString(), () -> canceled = true);
                next(Phase.REENTRY);
            }
            case REENTRY -> {
                var current = mc.getSingleplayerServer();
                if (current == null || mc.level == null || mc.player == null || mc.screen != null || mc.isPaused()) return false;
                require(server != current && current.isSingleplayer() && !current.isPublished()
                        && owner.equals(mc.player.getUUID()) && current.getWorldPath(LevelResource.ROOT).toRealPath().equals(save)
                        && mc.level.dimension() == net.minecraft.world.level.Level.OVERWORLD, "reentry identity");
                if (!capture(mc, "reentry", Stage.SETUP, Role.NONE, false)) return false;
                frames.settled();
                require(frames.total() == 30, "incomplete comparison");
                LogUtils.getLogger().info("BA_CLIENT HOTBAR PASS frames=30 roles=NATO,EDC respawns=2 watch=true spectator=true reentry=true");
                return true;
            }
        }
        return false;
    }
}
