package dev.brokenaccord.profile;

import com.google.gson.Gson;
import java.lang.reflect.Method;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.server.MinecraftServer;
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
    private static final int SECTORS = 12;
    private final boolean approach = pilot();
    private static final String SAVE = "BA-spectator-diagnostic";
    private enum Phase { TITLE, LOAD, SETUP, WARMUP, MEASURE, DONE, FAILED }
    private volatile Phase phase = Phase.TITLE;
    private int warmup;
    private long warmupEnded;
    private RedeploymentTrace.Warmup gate;
    private volatile int lastSector;
    private ObjectiveReader objectives;
    private Phase observed;
    private long observedAt;
    private long firstRender, nextRenderTrace;
    private int renders;

    SpectatorDiagnostic() {
        System.out.println("BA_SPECTATOR_INIT fixture=" + (approach ? "approach-8" : "spectator-8"));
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
        } else if (now - observedAt > (approach && current == Phase.MEASURE
                ? 420_000_000_000L : 180_000_000_000L)) {
            throw new DiagnosticFailure("Stage timeout screen="
                    + (client.screen == null ? "none" : client.screen.getClass().getSimpleName())
                    + " overlay=" + (client.getOverlay() == null ? "none" : client.getOverlay().getClass().getSimpleName())
                    + " player=" + (client.player != null) + " paused=" + client.isPaused()
                    + " mode=" + (client.gameMode == null ? "none" : client.gameMode.getPlayerMode())
                    + " server=" + (client.getSingleplayerServer() != null));
        }
    }

    static boolean pilot() {
        return "approach-8".equals(System.getenv("BA_PROFILE_DRIVE"))
                && "300".equals(System.getenv("BA_PROFILE_SECONDS"));
    }

    static boolean enabled() {
        return "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && (pilot() || ("spectator-8".equals(System.getenv("BA_PROFILE_DRIVE"))
                    && "60".equals(System.getenv("BA_PROFILE_SECONDS"))))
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
        if (phase != Phase.SETUP && phase != Phase.WARMUP
                && !(phase == Phase.MEASURE && event.getServer().getTickCount() % 20 == 0)) return;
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
                // Only this driver can reach SETUP, after creating an empty disposable world.
                if (approach) prepareApproach(level);
                // Use the full supported route. The four-sector fixture finished during sampling.
                for (int sector = 0; sector < SECTORS; sector++) {
                    int z = sector * 32;
                    player.teleportTo(level, 0.5, -60, z + 0.5, 0, 0);
                    run(player, "ba sector 6");
                }
                run(player, approach ? "ba start 8 1000 600" : "ba start 8 250 300");
                objectives = new ObjectiveReader();
                gate = new RedeploymentTrace.Warmup(objectives.counters(level));
                observeFront(player);
                if (lastSector != 1) throw new DiagnosticFailure("Expected first objective");
                phase = Phase.WARMUP;
            } else if (phase == Phase.MEASURE) {
                observeFront(player);
            } else if (++warmup >= 199) {
                long observedAt = System.nanoTime();
                if (warmup == 200) warmupEnded = observedAt;
                var counters = objectives.counters(level);
                Map<String, Long> proof;
                try {
                    proof = gate.observe(counters, warmup == 199 ? -1 : IntegratedProfile.soldiers(level));
                } catch (IllegalStateException invalid) {
                    throw new DiagnosticFailure(invalid.getMessage() + " tick=" + warmup);
                }
                if (proof == null) return;
                observeFront(player);
                if (lastSector != proof.get("sector")) throw new DiagnosticFailure("Warmup objective mismatch");
                var evidence = new java.util.LinkedHashMap<>(proof);
                evidence.put("warmupTicks", 200L);
                evidence.put("waitNanos", observedAt - warmupEnded);
                System.out.println("BA_SPECTATOR_WARMUP " + new Gson().toJson(evidence));
                run(player, "ba_profile");
                phase = Phase.MEASURE;
            }
        } catch (Exception failure) {
            fail(failure);
        }
    }

    // Two offset three-block openings per objective. Spawn rows at +/-13 and +/-15
    // and the three central order positions remain clear. Never edit an existing save.
    private static void prepareApproach(ServerLevel level) {
        var positions = new java.util.ArrayList<BlockPos>(960);
        for (int i = 0; i < SECTORS; i++) {
            for (int offset : new int[]{-9, -5}) {
                int opening = offset == -9 ? 4 : -4;
                for (int x = -11; x <= 11; x++) {
                    if (Math.abs(x - opening) <= 1) continue;
                    var foot = new BlockPos(x, -60, 32 * i + offset);
                    if (!level.getBlockState(foot.below()).is(Blocks.GRASS_BLOCK)
                            || !level.getBlockState(foot).isAir() || !level.getBlockState(foot.above()).isAir())
                        throw new DiagnosticFailure("Expected clear flat pilot ground");
                    positions.add(foot);
                    positions.add(foot.above());
                }
            }
        }
        if (positions.size() != 960) throw new DiagnosticFailure("Unexpected pilot layout");
        for (var pos : positions) {
            if (!level.setBlock(pos, Blocks.STONE_BRICKS.defaultBlockState(), 2))
                throw new DiagnosticFailure("Pilot cover placement failed");
        }
        for (var pos : positions) {
            if (!level.getBlockState(pos).is(Blocks.STONE_BRICKS))
                throw new DiagnosticFailure("Pilot cover verification failed");
        }
        System.out.println("BA_SPECTATOR_APPROACH layout=offset-v1 blocks=960");
    }

    // Use Main's public read-only menu action on the server thread. Resolve it once
    // per fixture so the observer can still be compiled independently of Main.
    private static final class ObjectiveReader {
        private final Method handle, view, objective, sector, count, counters;
        private final Object read;

        ObjectiveReader() throws ReflectiveOperationException {
            counters = Class.forName("org.brokenaccord.BrokenAccord").getMethod("profileCounters", ServerLevel.class);
            var menu = Class.forName("org.brokenaccord.BattleMenu");
            var action = Class.forName(menu.getName() + "$Action");
            var snapshot = Class.forName(menu.getName() + "$View");
            handle = menu.getMethod("handle", MinecraftServer.class, UUID.class, snapshot, action,
                    Class.forName(menu.getName() + "$Settings"));
            read = action.getField("READ").get(null);
            view = handle.getReturnType().getMethod("view");
            objective = snapshot.getMethod("objective");
            sector = objective.getReturnType().getMethod("sector");
            count = objective.getReturnType().getMethod("count");
        }

        @SuppressWarnings("unchecked")
        Map<String, Long> counters(ServerLevel level) throws ReflectiveOperationException {
            return (Map<String, Long>) counters.invoke(null, level);
        }

        int current(ServerPlayer player) throws ReflectiveOperationException {
            var reply = handle.invoke(null, player.serverLevel().getServer(), player.getUUID(), null, read, null);
            var front = objective.invoke(view.invoke(reply));
            if (front == null) return 0; // Match may already be closed.
            int index = (int)sector.invoke(front);
            if ((int)count.invoke(front) != SECTORS || index < 1 || index > SECTORS)
                throw new DiagnosticFailure("Unexpected objective route");
            return index;
        }
    }

    private void observeFront(ServerPlayer player) {
        if (objectives == null || phase == Phase.FAILED || phase == Phase.DONE) return;
        try {
            int sector = objectives.current(player);
            if (sector > 0 && sector != lastSector) {
                lastSector = sector;
                System.out.printf("BA_SPECTATOR_FRONT sector=%d sectors=%d%n", sector, SECTORS);
            }
        } catch (ReflectiveOperationException failure) {
            throw new DiagnosticFailure("Objective read failed " + failure.getClass().getSimpleName());
        }
    }

    private static void run(ServerPlayer player, String command) throws Exception {
        var source = player.createCommandSourceStack();
        if (source.getServer().getCommands().getDispatcher().execute(command, source) <= 0)
            throw new DiagnosticFailure("Failed command " + command);
    }

    // Only after the 60-second result and any pending redeployment have been observed.
    void stopBattle(ServerLevel level) throws Exception {
        var server = level.getServer();
        if (approach || phase != Phase.MEASURE || !server.isSingleplayer() || server.isPublished()
                || server.getPlayerCount() != 1 || server.overworld() != level || level.getSeed() != SEED
                || !SAVE.equals(server.getWorldData().getLevelName()))
            throw new DiagnosticFailure("Unexpected stop fixture");
        var player = server.getPlayerList().getPlayers().getFirst();
        if (player.serverLevel() != level || !player.isSpectator()
                || !server.isSingleplayerOwner(player.getGameProfile()))
            throw new DiagnosticFailure("Unexpected stop owner");
        run(player, "ba stop");
    }

    void finished(String reason) {
        if (phase != Phase.MEASURE) return;
        if ("elapsed".equals(reason)) {
            System.out.printf("BA_SPECTATOR_DONE bots=8 sectors=%d warmup=200 lastSector=%d end=elapsed%n",
                    SECTORS, lastSector);
            phase = Phase.DONE;
        } else fail(new DiagnosticFailure(reason));
    }

    private static final class DiagnosticFailure extends IllegalStateException {
        DiagnosticFailure(String message) { super(message); }
    }

    private void fail(Exception failure) {
        String reason = failure instanceof DiagnosticFailure ? failure.getMessage() : failure.getClass().getName();
        System.err.println("BA_SPECTATOR_FAILED phase=" + phase + " lastSector=" + lastSector + " cause=" + reason);
        phase = Phase.FAILED;
    }
}
