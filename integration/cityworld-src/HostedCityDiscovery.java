package org.brokenaccord;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.client.ui.BattleUi;

/** Dedicated GitHub client. No menu submission, battle, world chooser or existing save access. */
public final class HostedCityDiscovery {
    private enum Stage { HOME, LOADING, SURVEY, CAMERA, EXIT, DONE }
    private enum Pass { FIRST, RECOVERY, CONTROL }
    private Pass pass = Pass.FIRST;
    private Stage stage = Stage.HOME;
    private String screen = "";
    private long since = System.nanoTime(), entered, stableHome;
    private HostedCityWorld session;
    private HostedCityWorld.Identity original;
    private Optional<HostedCitySurvey.Route> reference = Optional.empty();
    private HostedCityCamera camera;
    private Read read;
    private MinecraftServer previous;
    private java.util.UUID owner;
    private volatile boolean cancelled;
    private boolean incomplete;
    private int warningTicks;

    public static final class Read {
        final MinecraftServer server;
        final HostedCityWorld session;
        final Pass pass;
        final long entered;
        final Optional<HostedCitySurvey.Route> reference;
        final CompletableFuture<HostedCitySurvey.Report> result = new CompletableFuture<>();
        HostedCityWorld.Identity identity;
        HostedCitySurvey survey;

        Read(MinecraftServer server, HostedCityWorld session, Pass pass, long entered,
                Optional<HostedCitySurvey.Route> reference) {
            this.server = server;
            this.session = session;
            this.pass = pass;
            this.entered = entered;
            this.reference = reference;
        }

        @SubscribeEvent
        public void post(ServerTickEvent.Post event) {
            if (event.getServer() != server || result.isDone()) return;
            try {
                if (survey == null) {
                    identity = session.identify(server, pass == Pass.RECOVERY);
                    survey = HostedCitySurvey.begin(server, identity, pass.name(), entered, reference);
                }
                survey.tick(server).ifPresent(result::complete);
            } catch (Exception | LinkageError failure) {
                result.completeExceptionally(failure);
            }
        }
    }

    private void next(Stage next) {
        stage = next;
        since = System.nanoTime();
        stableHome = 0;
    }

    private boolean home(Minecraft mc) {
        if (!screen.equals("BattleTitleScreen") || mc.getOverlay() != null || mc.level != null
                || mc.player != null || mc.getSingleplayerServer() != null) {
            stableHome = 0;
            return false;
        }
        if (stableHome == 0) stableHome = System.nanoTime();
        return System.nanoTime() - stableHome >= 1_000_000_000L;
    }

    private void release() {
        if (read != null) {
            read.result.cancel(false);
            NeoForge.EVENT_BUS.unregister(read);
            read = null;
        }
    }

    // Identify a prompt without serializing arguments, labels, save names or other screen contents.
    private static String safeKey(net.minecraft.network.chat.Component text) {
        if (text != null && text.getContents() instanceof
                net.minecraft.network.chat.contents.TranslatableContents contents) {
            String key = contents.getKey();
            if (key.matches("(selectWorld|gui|worldCreation|neoforge)[.][A-Za-z0-9_.-]{1,80}")) return key;
        }
        return "unknown";
    }

    private void describeWarning(net.minecraft.client.gui.screens.Screen prompt) {
        int buttons = 0;
        for (var child : prompt.children()) {
            if (!(child instanceof net.minecraft.client.gui.components.Button button)) continue;
            if (++buttons > 8) break;
            BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui=warningButton phase={} index={} key={} active={} visible={}",
                    pass, buttons, safeKey(button.getMessage()), button.active, button.visible);
        }
        BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui=warningTitle phase={} key={} buttons={} continued=false",
                pass, safeKey(prompt.getTitle()), buttons);
    }

    public boolean tick(Minecraft mc) {
        try {
            return advance(mc);
        } catch (Exception | LinkageError failure) {
            release();
            if (camera != null) camera.restore(mc);
            Throwable root = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
                    ? failure.getCause() : failure;
            BrokenAccord.LOG.error("BA_CLIENT CITYWORLD abort={} phase={} screen={} type={}",
                    stage, pass, screen, root.getClass().getSimpleName());
            throw new IllegalStateException("CityWorld discovery stopped in " + pass + " " + stage, failure);
        }
    }

    private boolean advance(Minecraft mc) throws Exception {
        long now = System.nanoTime();
        String current = mc.screen == null ? "none" : mc.screen.getClass().getSimpleName();
        if (!current.equals(screen)) {
            warningTicks = 0;
            screen = current;
            BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui={} phase={} stage={}", screen, pass, stage);
        }
        if (stage == Stage.LOADING && mc.getOverlay() == null
                && (screen.contains("Confirm") || screen.contains("Warning") || screen.contains("Alert")
                || screen.contains("Backup") || screen.contains("Error")) && ++warningTicks >= 20) {
            // Keep private paths out of evidence even when the game shows a save warning.
            describeWarning(mc.screen);
            BrokenAccord.LOG.error("BA_CLIENT CITYWORLD warning={} phase={} continued=false", screen, pass);
            throw new IllegalStateException("world opening requires review");
        }
        if (cancelled || now - since > 180_000_000_000L) throw new IllegalStateException("cancelled or timeout");
        switch (stage) {
            case HOME -> {
                if (!home(mc)) return false;
                if (pass == Pass.RECOVERY) session.reopen(mc, () -> cancelled = true);
                else session = HostedCityWorld.create(mc, mc.screen, pass == Pass.CONTROL);
                entered = 0;
                next(Stage.LOADING);
            }
            case LOADING -> {
                if (mc.level == null) return false;
                if (entered == 0) entered = now;
                if (now - entered > 120_000_000_000L) throw new IllegalStateException("late entry");
                var server = mc.getSingleplayerServer();
                if (server == null || mc.player == null || mc.screen != null || mc.getOverlay() != null
                        || mc.isPaused() || server.isPaused()) return false;
                if (previous != null && (server == previous || !previous.isStopped()))
                    throw new IllegalStateException("prior server still in use");
                previous = null;
                if (owner == null) owner = mc.player.getUUID();
                else if (!owner.equals(mc.player.getUUID())) throw new IllegalStateException("client owner changed");
                session.bind(mc);
                read = new Read(server, session, pass, entered, reference);
                NeoForge.EVENT_BUS.register(read);
                next(Stage.SURVEY);
            }
            case SURVEY -> {
                if (mc.getSingleplayerServer() != read.server || mc.level == null || mc.player == null
                        || now - entered > 120_000_000_000L) throw new IllegalStateException("survey lost or timed out");
                if (!read.result.isDone()) return false;
                var report = read.result.join();
                if (pass == Pass.FIRST) {
                    original = read.identity;
                    reference = report.route();
                } else if (!original.matches(read.identity) || !reference.equals(report.route())) {
                    throw new IllegalStateException("generator, settings, spawn or first route changed");
                }
                if (report.status() == HostedCitySurvey.Status.MISMATCH
                        || report.status() == HostedCitySurvey.Status.INCOMPLETE && reference.isPresent())
                    throw new IllegalStateException("incomplete critical comparison");
                incomplete |= report.status() == HostedCitySurvey.Status.INCOMPLETE;
                previous = read.server;
                release();
                camera = new HostedCityCamera(mc, pass.name(), original.spawn(), reference);
                next(Stage.CAMERA);
            }
            case CAMERA -> {
                if (mc.getSingleplayerServer() != previous || mc.player == null || mc.level == null
                        || mc.isPaused() || mc.screen != null) throw new IllegalStateException("camera session lost");
                if (!camera.tick(mc)) return false;
                camera.restore(mc);
                camera = null;
                var title = BattleUi.title();
                mc.level.disconnect();
                mc.disconnect(title);
                mc.setScreen(title);
                next(Stage.EXIT);
            }
            case EXIT -> {
                if (!previous.isStopped() || !home(mc)) return false;
                BrokenAccord.LOG.info("BA_CLIENT CITYWORLD stopped={} detached=true", pass);
                if (pass == Pass.CONTROL) {
                    previous = null;
                    session = null;
                    if (incomplete) throw new IllegalStateException("survey incomplete after scene capture");
                    next(Stage.DONE);
                    BrokenAccord.LOG.info("BA_CLIENT CITYWORLD PASS identities=3 recovered=true cleaned=true");
                    return true;
                }
                pass = pass == Pass.FIRST ? Pass.RECOVERY : Pass.CONTROL;
                next(Stage.HOME);
            }
            case DONE -> throw new IllegalStateException("unexpected tick after shutdown");
        }
        return false;
    }
}
