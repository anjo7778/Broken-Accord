package org.brokenaccord;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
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

    // Dedicated, disposable GitHub comparison. Never enabled by the ordinary discovery profile.
    private static final boolean REPLICA = "backup-replica".equals(System.getenv("BA_CITY_RECOVERY"));
    private Path replica, backups;
    private byte[] beforeOpen;
    private boolean requested, verified;
    private net.minecraft.client.gui.screens.Screen observedPrompt;
    private boolean promptClosed;

    private static void requireReplica(boolean ok) {
        if (!ok) throw new IllegalStateException("unverified disposable replica");
    }

    private void detached(Minecraft mc) {
        requireReplica(REPLICA && "cityworld".equals(System.getenv("GITHUB_JOB"))
                && "anjo7778/Broken-Accord".equals(System.getenv("GITHUB_REPOSITORY"))
                && "refs/heads/integration/next".equals(System.getenv("GITHUB_REF"))
                && "push".equals(System.getenv("GITHUB_EVENT_NAME"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")) && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "true".equals(System.getenv("BA_CITYWORLD")) && Boolean.getBoolean("brokenaccord.clientSmoke")
                && pass == Pass.RECOVERY && original != null && session != null && owner != null
                && "BA-City-first".equals(session.folderName()) && previous != null && previous.isStopped()
                && mc.isSameThread() && mc.level == null && mc.player == null && mc.getSingleplayerServer() == null
                && !cancelled && !requested && !verified);
    }

    private byte[] originalLevel() throws java.io.IOException {
        Path dat = replica.resolve("level.dat");
        requireReplica(replica.equals(replica.toRealPath()) && Files.isRegularFile(dat, LinkOption.NOFOLLOW_LINKS)
                && Files.size(dat) > 0 && Files.size(dat) <= 16_777_216);
        return Files.readAllBytes(dat);
    }

    private void emptyBackups() throws java.io.IOException {
        if (Files.notExists(backups, LinkOption.NOFOLLOW_LINKS)) return;
        requireReplica(backups.equals(backups.toRealPath()) && Files.isDirectory(backups, LinkOption.NOFOLLOW_LINKS));
        try (var files = Files.list(backups)) { requireReplica(files.findAny().isEmpty()); }
    }

    private void prepareBackup(Minecraft mc) throws java.io.IOException {
        detached(mc);
        Path home = mc.gameDirectory.toPath().toRealPath();
        requireReplica(beforeOpen == null && home.equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-city-")
                && mc.getLevelSource().getBaseDir().toRealPath().equals(home.resolve("saves")));
        replica = home.resolve("saves").resolve(session.folderName());
        backups = home.resolve("backups");
        emptyBackups();
        beforeOpen = originalLevel();
        BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui=backupReady phase=RECOVERY detached=true prior=0");
    }

    private void requestBackup(Minecraft mc) throws java.io.IOException {
        detached(mc);
        var prompt = mc.screen;
        requireReplica(stage == Stage.LOADING && prompt != null && mc.getOverlay() == null
                && "BackupConfirmScreen".equals(prompt.getClass().getSimpleName())
                && "selectWorld.backupQuestion.experimental".equals(safeKey(prompt.getTitle())));
        var keys = java.util.List.of("selectWorld.backupJoinConfirmButton", "selectWorld.backupJoinSkipButton", "gui.cancel");
        var buttons = prompt.children().stream().filter(net.minecraft.client.gui.components.Button.class::isInstance)
                .map(net.minecraft.client.gui.components.Button.class::cast).toList();
        requireReplica(prompt.children().stream().filter(net.minecraft.client.gui.components.AbstractButton.class::isInstance).count() == 3
                && buttons.size() == 3 && buttons.stream().allMatch(b -> b.active && b.visible)
                && buttons.stream().map(b -> safeKey(b.getMessage())).toList().equals(keys)
                && beforeOpen != null && java.util.Arrays.equals(beforeOpen, originalLevel()));
        emptyBackups();
        requireReplica(prompt == observedPrompt && !promptClosed && !cancelled
                && System.nanoTime() - since <= 180_000_000_000L);
        requested = true;
        BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui=backupConfirm phase=RECOVERY attempt=1 experimental=true skip=false");
        buttons.getFirst().onPress();
    }

    private void verifyBackup() throws java.io.IOException {
        requireReplica(requested && promptClosed && !verified && pass == Pass.RECOVERY && beforeOpen != null
                && backups.equals(backups.toRealPath()) && Files.isDirectory(backups, LinkOption.NOFOLLOW_LINKS));
        Path zip;
        try (var stream = Files.list(backups)) {
            var files = stream.limit(2).toList();
            requireReplica(files.size() == 1);
            zip = files.getFirst();
        }
        requireReplica(Files.isRegularFile(zip, LinkOption.NOFOLLOW_LINKS) && zip.equals(zip.toRealPath())
                && zip.getFileName().toString().endsWith("_BA-City-first.zip"));
        try (var archive = new java.util.zip.ZipFile(zip.toFile())) {
            var levels = archive.stream().filter(e -> e.getName().equals("level.dat") || e.getName().endsWith("/level.dat"))
                    .limit(2).toList();
            requireReplica(levels.size() == 1);
            var level = levels.getFirst();
            requireReplica(level.getName().equals("BA-City-first/level.dat") && !level.isDirectory()
                    && level.getSize() == beforeOpen.length);
            try (var input = archive.getInputStream(level)) {
                var bytes = input.readNBytes(beforeOpen.length + 1);
                var crc = new java.util.zip.CRC32();
                crc.update(bytes);
                requireReplica(crc.getValue() == level.getCrc() && java.util.Arrays.equals(beforeOpen, bytes));
            }
        }
        verified = true;
        beforeOpen = null;
        BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui=backupVerified phase=RECOVERY archives=1 levelDat=matched crc=true");
    }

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
        BrokenAccord.LOG.info(REPLICA ? "BA_CLIENT CITYWORLD ui=warningTitle phase={} key={} buttons={} decision=pending"
                : "BA_CLIENT CITYWORLD ui=warningTitle phase={} key={} buttons={} continued=false",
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
        if (REPLICA && stage == Stage.LOADING && pass == Pass.RECOVERY) {
            if (current.equals("BackupConfirmScreen")) {
                requireReplica(!cancelled && now - since <= 180_000_000_000L);
                requireReplica(!promptClosed && mc.screen.getClass() == net.minecraft.client.gui.screens.BackupConfirmScreen.class
                        && safeKey(mc.screen.getTitle()).equals("selectWorld.backupQuestion.experimental"));
                if (observedPrompt == null) observedPrompt = mc.screen;
                requireReplica(mc.screen == observedPrompt);
                if (!requested && mc.getOverlay() == null && ++warningTicks >= 20) {
                    describeWarning(mc.screen);
                    requestBackup(mc);
                }
                return false;
            }
            if (observedPrompt != null) {
                requireReplica(requested);
                observedPrompt = null;
                promptClosed = true;
            }
            requireReplica(current.equals("none") || current.equals("LevelLoadingScreen")
                    || current.equals("ReceivingLevelScreen") || current.equals("GenericMessageScreen")
                    || current.equals("ProgressScreen"));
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
                if (pass == Pass.RECOVERY) {
                    if (REPLICA) prepareBackup(mc);
                    session.reopen(mc, () -> cancelled = true);
                } else {
                    if (REPLICA && pass == Pass.CONTROL) requireReplica(verified);
                    session = HostedCityWorld.create(mc, mc.screen, pass == Pass.CONTROL);
                }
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
                if (REPLICA && pass == Pass.RECOVERY) verifyBackup();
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
                    if (REPLICA) requireReplica(requested && verified);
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

