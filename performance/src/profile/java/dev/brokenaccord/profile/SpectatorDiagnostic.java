package dev.brokenaccord.profile;

import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Opt-in hosted observer smoke trial. Never loaded as part of the production mod. */
final class SpectatorDiagnostic {
    private static final long SEED = 21010074L;
    private static final String SAVE = "BA-spectator-diagnostic";
    private enum Phase { TITLE, LOAD, SETUP, WARMUP, MEASURE, DONE, FAILED }
    private volatile Phase phase = Phase.TITLE;
    private int warmup;
    private Phase observed;
    private long observedAt;
    private long firstRender, nextRenderTrace;
    private int renders;

    SpectatorDiagnostic() {
        System.out.println("BA_SPECTATOR_INIT fixture=spectator-8");
    }

    // Capture the last reachable stage even if Minecraft never enters the world.
    // Read screen and player state only from the client thread, never inside the hot frame loop.
    private void watch(Minecraft client) {
        Phase current = phase;
        if (current == Phase.DONE || current == Phase.FAILED) return;
        long now = System.nanoTime();
        if (current != observed) {
            observed = current;
            observedAt = now;
            System.out.println("BA_SPECTATOR_PHASE " + current);
        } else if (now - observedAt > 180_000_000_000L) {
            throw new DiagnosticFailure("Stage timeout screen="
                    + (client.screen == null ? "none" : client.screen.getClass().getSimpleName())
                    + " overlay=" + (client.getOverlay() == null ? "none" : client.getOverlay().getClass().getSimpleName())
                    + " player=" + (client.player != null) + " paused=" + client.isPaused()
                    + " mode=" + (client.gameMode == null ? "none" : client.gameMode.getPlayerMode())
                    + " server=" + (client.getSingleplayerServer() != null));
        }
    }

    static boolean enabled() {
        return "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && "spectator-8".equals(System.getenv("BA_PROFILE_DRIVE"))
                && "60".equals(System.getenv("BA_PROFILE_SECONDS"))
                && !Boolean.getBoolean("brokenaccord.clientSmoke");
    }

    // Client-only trace independent of server ticks. An open pause screen can stop
    // integrated simulation, so reject the window immediately instead of waiting for Post.
    void renderProgress(long now, Minecraft client) {
        if (phase != Phase.MEASURE) return;
        if (renders++ == 0) firstRender = now;
        if (renders == 1 || now >= nextRenderTrace || client.isPaused()) {
            String screen = client.screen == null ? "none" : client.screen.getClass().getSimpleName();
            System.out.printf("BA_PROFILE_RENDER elapsedMs=%d frames=%d paused=%s screen=%s%n",
                    (now - firstRender) / 1_000_000L, renders, client.isPaused(), screen);
            nextRenderTrace = now + 10_000_000_000L;
            if (client.isPaused()) fail(new DiagnosticFailure("Paused during measurement screen=" + screen));
        }
    }

    void client(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        try {
            watch(client);
            switch (phase) {
                case TITLE -> {
                    if (client.screen == null || client.getOverlay() != null
                            || !client.screen.getClass().getSimpleName().equals("BattleTitleScreen")) return;
                    var home = Path.of(System.getenv("BA_PROFILE_HOME")).toRealPath();
                    var temp = Path.of(System.getenv("RUNNER_TEMP")).toRealPath();
                    var saves = client.getLevelSource().getBaseDir().toRealPath();
                    if (!home.getParent().equals(temp) || !home.getFileName().toString().startsWith("ba-profile-home-")
                            || !home.equals(client.gameDirectory.toPath().toRealPath())
                            || !saves.equals(home.resolve("saves")) || client.level != null)
                        throw new DiagnosticFailure("Expected isolated profile home");
                    try (var existing = Files.list(saves)) {
                        if (existing.findAny().isPresent()) throw new DiagnosticFailure("Expected empty saves");
                    }
                    var rules = new GameRules();
                    rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
                    rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
                    rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
                    // The first hosted run reached measurement through direct Spectator creation.
                    var settings = new LevelSettings(SAVE, GameType.SPECTATOR, false, Difficulty.NORMAL,
                            true, rules, WorldDataConfiguration.DEFAULT);
                    phase = Phase.LOAD;
                    client.createWorldOpenFlows().createFreshLevel(SAVE, settings,
                            new WorldOptions(SEED, false, false), registry -> registry
                                    .registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT)
                                    .value().createWorldDimensions(), client.screen);
                }
                case LOAD -> {
                    if (client.screen == null && client.player != null && client.player.isSpectator()
                            && client.hasSingleplayerServer() && !client.isPaused()) phase = Phase.SETUP;
                }
                case DONE, FAILED -> client.stop();
                default -> { }
            }
        } catch (Exception failure) {
            fail(failure);
            client.stop();
        }
    }

    // The logical server holds every live player reference and dispatches as the world owner.
    void server(ServerTickEvent.Post event) {
        if (phase != Phase.SETUP && phase != Phase.WARMUP) return;
        try {
            var server = event.getServer();
            if (!server.isSingleplayer() || server.isPublished() || server.getPlayerCount() != 1)
                throw new DiagnosticFailure("Expected private solo session");
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            var level = player.serverLevel();
            if (!server.isSingleplayerOwner(player.getGameProfile()) || level != server.overworld()
                    || level.getSeed() != SEED || !SAVE.equals(server.getWorldData().getLevelName()))
                throw new DiagnosticFailure("Unexpected spectator fixture");
            if (!player.isSpectator()) throw new DiagnosticFailure("Spectator mode required");
            if (phase == Phase.SETUP) {
                // Flat preset surface at Y=-60. Extra sectors allow a short natural battle to continue.
                for (int z = 0; z <= 96; z += 32) {
                    player.teleportTo(level, 0.5, -60, z + 0.5, 0, 0);
                    run(player, "ba sector 6");
                }
                run(player, "ba start 8 250 300");
                phase = Phase.WARMUP;
            } else if (++warmup >= 200) {
                run(player, "ba_profile");
                phase = Phase.MEASURE;
            }
        } catch (Exception failure) {
            fail(failure);
        }
    }

    private static void run(ServerPlayer player, String command) throws Exception {
        var source = player.createCommandSourceStack();
        if (source.getServer().getCommands().getDispatcher().execute(command, source) <= 0)
            throw new DiagnosticFailure("Failed command " + command);
    }

    void finished(String reason) {
        if (phase != Phase.MEASURE) return;
        if ("elapsed".equals(reason)) {
            System.out.println("BA_SPECTATOR_DONE bots=8 sectors=4 warmup=200");
            phase = Phase.DONE;
        } else fail(new DiagnosticFailure(reason));
    }

    private static final class DiagnosticFailure extends IllegalStateException {
        DiagnosticFailure(String message) { super(message); }
    }

    private void fail(Exception failure) {
        String reason = failure instanceof DiagnosticFailure ? failure.getMessage() : failure.getClass().getName();
        System.err.println("BA_SPECTATOR_FAILED phase=" + phase + " cause=" + reason);
        phase = Phase.FAILED;
    }
}
