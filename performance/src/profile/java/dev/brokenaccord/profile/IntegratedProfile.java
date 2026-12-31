package dev.brokenaccord.profile;

import com.google.gson.Gson;
import java.lang.reflect.Method;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** CI-only observer. Render thread records intervals, integrated server owns all world reads. */
@Mod(value = "ba_integrated_profile", dist = Dist.CLIENT)
public final class IntegratedProfile {
    // A short Survival check must never satisfy the five-minute scale comparison.
    private static final int SECONDS = "60".equals(System.getenv("BA_PROFILE_SECONDS")) ? 60 : 300;
    private volatile Sample active;
    private final SpectatorDiagnostic diagnostic =
            SpectatorDiagnostic.enabled() ? new SpectatorDiagnostic() : null;
    // Allocate before world setup and warmup. Keep ordinary diagnostics unchanged.
    private final ActivityTrace activity = diagnostic != null && SECONDS == 60
            && Boolean.getBoolean("brokenaccord.activity") ? new ActivityTrace() : null;

    public IntegratedProfile() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::commands);
        bus.addListener(EventPriority.HIGHEST, this::pre);
        bus.addListener(EventPriority.LOWEST, this::post);
        bus.addListener(this::frame);
        bus.addListener(this::stopping);
        if ("true".equals(System.getenv("GITHUB_ACTIONS"))) {
            System.out.println("BA_PROFILE_LOADED automatic=" + (diagnostic != null)
                    + " seconds=" + SECONDS);
        }
        if (diagnostic != null) {
            bus.addListener(diagnostic::client);
            bus.addListener(EventPriority.LOW, diagnostic::server);
        }
    }

    static int soldiers(ServerLevel level) {
        int count = 0;
        for (var e : level.getAllEntities()) {
            if (e.isAlive() && e.getClass().getName().equals("org.brokenaccord.Soldier")) count++;
        }
        return count;
    }

    private void commands(RegisterCommandsEvent event) {
        if (!"true".equals(System.getenv("GITHUB_ACTIONS"))
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))) return;
        event.getDispatcher().register(Commands.literal("ba_profile")
                .requires(s -> s.getServer().isSingleplayer() && !s.getServer().isPublished()
                        && s.getEntity() instanceof ServerPlayer p
                        && s.getServer().isSingleplayerOwner(p.getGameProfile()))
                .executes(ctx -> {
                    var source = ctx.getSource();
                    var server = source.getServer();
                    if (active != null || server.getPlayerCount() != 1) {
                        source.sendFailure(Component.literal("Requires one hosted single-player session and no active sample"));
                        return 0;
                    }
                    var sample = new Sample(source.getLevel(), source.getPlayerOrException(), activity);
                    if (sample.soldiers() == 0) {
                        System.out.println("BA_PROFILE_SKIPPED reason=no_builtin_soldiers variant=" + sample.variant);
                        source.sendFailure(Component.literal("No built-in soldiers found. Check the active NPC provider."));
                        return 0;
                    }
                    System.out.printf("BA_PROFILE_BEGIN variant=%s mode=%s seconds=%d%n",
                            sample.variant, sample.mode, SECONDS);
                    active = sample;
                    return 1;
                }));
    }

    private void pre(ServerTickEvent.Pre event) {
        var sample = active;
        if (sample != null && !sample.finished) {
            if (sample.started == 0) {
                System.out.println("BA_PROFILE_FIRST_PRE");
                sample.begin();
                System.out.println("BA_PROFILE_READY counters=" + !sample.initialBattle.isEmpty());
            }
            sample.tickStart = System.nanoTime();
        }
    }

    private void post(ServerTickEvent.Post event) {
        var s = active;
        if (s == null || (!s.finished && s.tickStart == 0)) return;
        long now = System.nanoTime();
        long tickNanos = now - s.tickStart;
        if (!s.finished) {
            s.ticks.add(tickNanos);
            s.tickStart = 0;
            if (s.ticks.count == 1) System.out.println("BA_PROFILE_FIRST_POST");
            if (now - s.started >= s.nextTrace) {
                System.out.printf("BA_PROFILE_SERVER elapsedMs=%d ticks=%d paused=%s%n",
                        (now - s.started) / 1_000_000L, s.ticks.count, s.paused);
                s.nextTrace += 10_000_000_000L;
            }
        }
        // The timing and counter intervals both include this entire server tick.
        var server = event.getServer();
        if (server.getPlayerCount() != 1 || s.level.getServer() != server || server.isPublished()) {
            finish(s, "session_changed");
            return;
        }
        var player = server.getPlayerList().getPlayers().getFirst();
        if (player.level() != s.level || !s.mode.equals(player.gameMode.getGameModeForPlayer().getName())) {
            finish(s, "mode_or_level_changed");
            return;
        }
        if (s.finished) {
            // The measured result is already frozen. Only observe the pending transfer.
            s.roster.observe(s.readBattle(), -1, s::soldiers);
            if (!s.roster.needsRecovery()) finish(s, "elapsed");
            return;
        }
        var counters = s.stats();
        s.observeBacklog(counters);
        if (counters.getOrDefault("queued", 0L) > 0) {
            s.queuedTicks++;
            s.longestQueued = Math.max(s.longestQueued, ++s.consecutiveQueued);
        } else {
            s.consecutiveQueued = 0;
        }
        int worldPoll = -1;
        if (now >= s.nextPoll) {
            s.nextPoll = now + 1_000_000_000L;
            var runtime = Runtime.getRuntime();
            s.heap = Math.max(s.heap, runtime.totalMemory() - runtime.freeMemory());
            worldPoll = s.soldiers();
            s.peakSoldiers = Math.max(s.peakSoldiers, worldPoll);
            if (worldPoll == 0) s.emptyPolls++;
        }
        // LOWEST Post sees Main's completed tick. Keep the raw polling cadence unchanged.
        var battle = s.readBattle();
        s.roster.observe(battle, worldPoll, s::soldiers);
        if (s.activity != null)
            s.activity.tick(now - s.started, tickNanos, battle, counters.getOrDefault("queued", 0L).intValue());
        if (s.pilotActivity != null) s.pilotActivity.observe(now - s.started, battle);
        if (now - s.started >= SECONDS * 1_000_000_000L) finish(s, "elapsed");
    }

    private void frame(RenderFrameEvent.Pre event) {
        var s = active;
        if (s == null) return;
        var client = Minecraft.getInstance();
        long now = System.nanoTime();
        s.frame(now, client);
        if (diagnostic != null) diagnostic.renderProgress(now, client);
    }

    private void stopping(ServerStoppingEvent event) {
        var s = active;
        if (s != null) finish(s, "server_stopping");
    }

    private void finish(Sample sample, String reason) {
        try {
            if (!sample.finished) {
                sample.freeze();
                if ("elapsed".equals(reason) && sample.roster.needsRecovery()) {
                    System.out.println("BA_PROFILE_BOUNDARY " + sample.roster.boundary());
                    return;
                }
            }
            active = null;
            System.out.println("BA_PROFILE_REPORT entering reason=" + reason);
            if (diagnostic != null && SECONDS == 60 && "elapsed".equals(reason))
                sample.observeStop(diagnostic);
            sample.emit(reason);
        } catch (RuntimeException | LinkageError failure) {
            active = null;
            System.err.println("BA_PROFILE_REPORT failed=" + failure.getClass().getName());
            if (diagnostic != null) diagnostic.finished("report_failed");
            throw failure;
        }
        System.out.println("BA_PROFILE_REPORT returned");
        if (diagnostic != null) diagnostic.finished(reason);
    }

    // 0.1 ms bins with overflow at 10 seconds. Space stays fixed regardless of FPS.
    private static final class Times {
        final int[] bins = new int[100_001];
        int count, over50;
        long longest;
        void add(long nanos) {
            longest = Math.max(longest, nanos);
            if (nanos > 50_000_000L) over50++;
            bins[(int)Math.clamp((nanos + 99_999L) / 100_000L, 0, bins.length - 1)]++;
            count++;
        }
        double lowOnePercentFps() {
            int slowest = (int)Math.ceil(count * .01);
            long total = 0;
            int remaining = slowest;
            for (int i = bins.length - 1; i >= 0 && remaining > 0; i--) {
                int used = Math.min(remaining, bins[i]);
                total += (long)i * used;
                remaining -= used;
            }
            return total > 0 ? 10000.0 * slowest / total : 0;
        }
        double percentile(double p) {
            int target = (int)Math.ceil(count * p);
            for (int i = 0; i < bins.length; i++) {
                if ((target -= bins[i]) <= 0) return i / 10.0;
            }
            return 0;
        }
    }

    // Five wall-clock intervals share the original timing boundaries. Never restart
    // the match or remove time spent on a transfer, an idle front or a long tick.
    private static final class PilotActivity {
        private final List<Map<String, Long>> minutes = new ArrayList<>();
        private Map<String, Long> previous;

        void observe(long elapsed, Map<String, Long> counters) {
            if (elapsed < (minutes.size() + 1L) * 60_000_000_000L || counters.isEmpty()) return;
            var sample = new LinkedHashMap<String, Long>();
            sample.put("elapsedMs", elapsed / 1_000_000L);
            sample.put("through", counters.get("battleTick"));
            sample.put("matchId", counters.get("matchId"));
            for (String key : List.of("orders", "localTargets", "providerTargets", "soldierDeaths", "spectatorSeconds")) {
                if (counters.containsKey(key) && previous.containsKey(key))
                    sample.put(key, counters.get(key) - previous.get(key));
            }
            minutes.add(sample);
            previous = counters;
        }
    }

    private static final class Sample {
        final ServerLevel level;
        final ActivityTrace activity;
        final PilotActivity pilotActivity = SpectatorDiagnostic.enabled() && SpectatorDiagnostic.pilot()
                ? new PilotActivity() : null;
        Optional<java.time.Duration> initialCpu = Optional.empty();
        final Times ticks = new Times(), frames = new Times();
        final RedeploymentTrace roster = new RedeploymentTrace(SECONDS == 60 && SpectatorDiagnostic.enabled());
        final Method query;
        final String variant, mode;
        private static final List<String> ORDER_KEYS = List.of("orders", "fallbackScans", "providerTargets",
                "localTargets", "natoPlayerSeconds", "edcPlayerSeconds", "spectatorSeconds", "watcherSeconds");
        final Method battleQuery;
        Map<String, Long> before = Map.of(), initialBattle = Map.of(), initialTiming = Map.of();
        private LocalTrace local;
        volatile long started;
        long tickStart, previousFrame, nextPoll, heap, peakPending, peakQueued;
        int peakSoldiers, emptyPolls, queuedTicks, longestQueued, consecutiveQueued;
        int width, height, frameLimit, renderDistance, simulationDistance;
        double guiScale, entityDistance;
        boolean vsync;
        String graphics;
        long firstFrame;
        private long nextTrace = 10_000_000_000L;
        volatile boolean paused;
        volatile boolean finished;
        boolean displayChanged;
        private final Map<String, Object> out = new LinkedHashMap<>();

        Sample(ServerLevel level, ServerPlayer player, ActivityTrace activity) {
            this.level = level;
            this.activity = activity;
            mode = player.gameMode.getGameModeForPlayer().getName();
            var mods = ModList.get();
            boolean lithium = mods.isLoaded("lithium");
            boolean targeting = mods.isLoaded("brokenaccord_performance");
            variant = lithium ? (targeting ? "both" : "lithium") : (targeting ? "targeting" : "baseline");
            try {
                query = targeting ? Class.forName("dev.brokenaccord.performance.TargetingApi")
                        .getMethod("stats", ServerLevel.class) : null;
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Missing targeting diagnostics", error);
            }
            Method bridge;
            try {
                bridge = Class.forName("org.brokenaccord.BrokenAccord").getMethod("profileCounters", ServerLevel.class);
            } catch (ReflectiveOperationException unavailable) {
                bridge = null;
            }
            battleQuery = bridge;
        }

        private void observeBacklog(Map<String, Long> counters) {
            peakPending = Math.max(peakPending, counters.getOrDefault("pending", 0L));
            peakQueued = Math.max(peakQueued, counters.getOrDefault("queued", 0L));
        }

        void begin() {
            initialBattle = readBattle();
            if (activity != null) activity.begin(initialBattle);
            if (pilotActivity != null) pilotActivity.previous = initialBattle;
            roster.begin(initialBattle, this::soldiers);
            before = stats();
            initialTiming = timings();
            if (activity != null) local = LocalTrace.begin(level, query);
            observeBacklog(before);
            initialCpu = ProcessHandle.current().info().totalCpuDuration();
            started = System.nanoTime();
        }

        @SuppressWarnings("unchecked")
        private Map<String, Long> readBattle() {
            if (battleQuery == null) return Map.of();
            try {
                return Map.copyOf((Map<String, Long>)battleQuery.invoke(null, level));
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                System.out.println("BA_PROFILE_COUNTERS unavailable=" + unavailable.getClass().getSimpleName());
                return Map.of();
            }
        }

        private String battleDelta(Map<String, Object> out) {
            if (battleQuery == null) return "missing_bridge";
            var end = readBattle();
            if (initialBattle.isEmpty() || end.isEmpty()) return "inactive";
            for (String field : List.of("matchId", "botsPerSide")) {
                if (!initialBattle.containsKey(field) || !initialBattle.get(field).equals(end.get(field)))
                    return "round_changed";
            }
            var delta = new LinkedHashMap<String, Long>();
            for (String field : ORDER_KEYS) {
                Long first = initialBattle.get(field), last = end.get(field);
                if (first == null || last == null || first < 0 || last < first) return "invalid_counters";
                delta.put(field, last - first);
            }
            if (activity != null) {
                for (String key : List.of("soldierDeaths", "soldierReplacements", "rifleShots",
                        "spawnCollisionChecks", "spawnEntityQueries", "navigationRequests")) {
                    Long first = initialBattle.get(key), last = end.get(key);
                    if (first == null || last == null || first < 0 || last < first) return "invalid_activity";
                    delta.put(key, last - first);
                }
            }
            if (pilotActivity != null) {
                Long first = initialBattle.get("soldierDeaths"), last = end.get("soldierDeaths");
                if (first == null || last == null || first < 0 || last < first) return "invalid_counters";
                delta.put("soldierDeaths", last - first);
            }
            out.put("matchId", end.get("matchId"));
            out.put("botsPerSide", end.get("botsPerSide"));
            out.put("battle", delta);
            if (local != null) out.put("localSearch", local.finish(initialBattle, end));
            return "aligned";
        }

        int soldiers() { return IntegratedProfile.soldiers(level); }

        @SuppressWarnings("unchecked")
        Map<String,Long> stats() {
            if (query == null) return Map.of();
            try {
                return (Map<String,Long>) query.invoke(null, level);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Could not read targeting diagnostics", error);
            }
        }

        @SuppressWarnings("unchecked")
        private Map<String, Long> timings() {
            if (query == null || !Boolean.getBoolean("brokenaccord.timing")) return Map.of();
            try {
                return (Map<String, Long>) query.getDeclaringClass().getMethod("timings", ServerLevel.class)
                        .invoke(null, level);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Missing provider timing counters", error);
            }
        }

        synchronized void frame(long now, Minecraft client) {
            if (finished || started == 0 || now < started) return;
            if (activity != null) activity.frame(now - started, client);
            paused |= client.isPaused();
            var window = client.getWindow();
            var options = client.options;
            if (previousFrame == 0) {
                firstFrame = now;
                width = window.getWidth();
                height = window.getHeight();
                guiScale = window.getGuiScale();
                frameLimit = options.framerateLimit().get();
                vsync = options.enableVsync().get();
                renderDistance = options.renderDistance().get();
                simulationDistance = options.simulationDistance().get();
                entityDistance = options.entityDistanceScaling().get();
                graphics = options.graphicsMode().get().name();
            } else if (width != window.getWidth() || height != window.getHeight()
                    || guiScale != window.getGuiScale() || frameLimit != options.framerateLimit().get()
                    || vsync != options.enableVsync().get() || renderDistance != options.renderDistance().get()
                    || simulationDistance != options.simulationDistance().get()
                    || entityDistance != options.entityDistanceScaling().get()
                    || !graphics.equals(options.graphicsMode().get().name())) {
                displayChanged = true;
            }
            if (previousFrame != 0) frames.add(now - previousFrame);
            previousFrame = now;
        }

        synchronized void freeze() {
            finished = true;
            long endNanos = System.nanoTime();
            var after = stats();
            out.put("battleWindow", battleDelta(out));
            if (pilotActivity != null) out.put("approachMinutes", pilotActivity.minutes);
            out.put("sampleId", UUID.randomUUID().toString());
            out.put("variant", variant);
            out.put("gameMode", mode);
            out.put("seed", Long.toString(level.getSeed()));
            out.put("dimension", level.dimension().location().toString());
            out.put("width", width);
            out.put("height", height);
            out.put("guiScale", guiScale);
            out.put("displayChanged", displayChanged);
            out.put("frameLimit", frameLimit);
            out.put("vsync", vsync);
            out.put("renderDistance", renderDistance);
            out.put("simulationDistance", simulationDistance);
            out.put("entityDistance", entityDistance);
            out.put("graphics", graphics);
            out.put("processors", Runtime.getRuntime().availableProcessors());
            out.put("heapLimit", Runtime.getRuntime().maxMemory());
            out.put("java", System.getProperty("java.version"));
            out.put("requestedSeconds", SECONDS);
            out.put("seconds", started == 0 ? 0 : (endNanos-started) / 1.0e9);
            out.put("paused", paused);
            out.put("ticks", ticks.count);
            out.put("ticksOver50Ms", ticks.over50);
            out.put("longestTickMs", ticks.longest / 1.0e6);
            out.put("tickP50Ms", ticks.percentile(.50));
            out.put("tickP95Ms", ticks.percentile(.95));
            out.put("tickP99Ms", ticks.percentile(.99));
            out.put("frames", frames.count);
            out.put("framesOver50Ms", frames.over50);
            out.put("longestFrameIntervalMs", frames.longest / 1.0e6);
            // The first and last partial intervals cannot be assigned to a complete frame.
            if (firstFrame != 0) {
                out.put("firstFrameGapMs", (firstFrame - started) / 1.0e6);
                out.put("lastFrameGapMs", (endNanos - previousFrame) / 1.0e6);
            }
            out.put("frameIntervalP50Ms", frames.percentile(.50));
            out.put("frameIntervalP95Ms", frames.percentile(.95));
            out.put("frameIntervalP99Ms", frames.percentile(.99));
            out.put("onePercentLowFps", frames.lowOnePercentFps());
            var cpu = ProcessHandle.current().info().totalCpuDuration();
            if (initialCpu.isPresent() && cpu.isPresent()) {
                double cpuSeconds = cpu.get().minus(initialCpu.get()).toNanos() / 1.0e9;
                out.put("processCpuSeconds", cpuSeconds);
            }
            out.put("sampledHeapBytes", heap);
            if (activity != null) out.put("activity", activity.report(endNanos - started, initialBattle));
            if (!initialTiming.isEmpty()) {
                var elapsed = new LinkedHashMap<String, Long>();
                timings().forEach((key, total) -> elapsed.put(key, total - initialTiming.get(key)));
                out.put("providerTiming", elapsed);
            }
            out.put("peakSoldiers", peakSoldiers);
            out.put("emptyPolls", emptyPolls);
            roster.closeWindow();
            observeBacklog(after);
            out.put("initialPending", before.getOrDefault("pending", 0L));
            out.put("finalPending", after.getOrDefault("pending", 0L));
            out.put("queuedTicks", queuedTicks);
            out.put("longestQueuedTicks", longestQueued);
            out.put("peakPending", peakPending);
            out.put("peakQueued", peakQueued);
            for (String setting : List.of("workers", "grid", "adaptive", "candidates"))
                out.put(setting, after.getOrDefault(setting, 0L));
            String targetingActivity = "active";
            if (query == null) targetingActivity = "absent";
            else if (after.isEmpty()) targetingActivity = "disabled";
            else if (after.get("accepted").equals(before.get("accepted"))) targetingActivity = "no_admissions";
            else if (after.get("applied").equals(before.get("applied"))) targetingActivity = "no_applications";
            out.put("targetingActivity", targetingActivity);
            for (String key : List.of("accepted", "applied", "invalidated", "expired", "failed", "rejected",
                    "submittedTasks", "splitBatches", "completed"))
                out.put(key, after.getOrDefault(key,0L) - before.getOrDefault(key,0L));
            // Do not turn an older provider's missing diagnostic keys into measured zeroes.
            for (String key : List.of("invalidSeeker", "invalidTarget", "outsideRange",
                    "predicateVeto", "alternateApplied")) {
                if (query == null) out.put(key, 0L);
                else if (before.containsKey(key) && after.containsKey(key))
                    out.put(key, after.get(key) - before.get(key));
            }
            for (String id : List.of("neoforge","brokenaccord","tacz","activeragdoll","lithium",
                    "brokenaccord_performance","sodium","immediatelyfast","entityculling","ferritecore"))
                out.put(id, ModList.get().getModContainerById(id)
                        .map(mod -> mod.getModInfo().getVersion().toString()).orElse("absent"));
        }

        // Whole-round checks are outside all measured windows. Never stop a manual profile
        // or a different match. Keep the timing evidence even when teardown is incomplete.
        void observeStop(SpectatorDiagnostic driver) {
            var cleanup = new LinkedHashMap<String, Object>();
            out.put("cleanup", cleanup);
            try {
                var current = readBattle();
                if (!"aligned".equals(out.get("battleWindow"))
                        || !Objects.equals(current.get("matchId"), out.get("matchId"))) return;
                cleanup.put("soldierDeaths", current.get("soldierDeaths"));
                driver.stopBattle(level);
                var result = (Optional<?>) battleQuery.getDeclaringClass()
                        .getMethod("lastRound", ServerLevel.class).invoke(null, level);
                Object summary = result.orElseThrow();
                for (String key : List.of("matchId", "natoDeployed", "edcDeployed", "rifleShots",
                        "arrowsFired", "soldierFallbacks", "targetingFailures", "remainingSoldiers",
                        "remainingArrows")) {
                    cleanup.put(key, summary.getClass().getMethod(key).invoke(summary));
                }
                cleanup.put("winner", ((Enum<?>) summary.getClass().getMethod("winner").invoke(summary)).name());
                cleanup.put("inactive", ((Map<?, ?>) battleQuery.invoke(null, level)).isEmpty());
                cleanup.put("worldSoldiers", soldiers());
                if (query != null) {
                    var counters = stats();
                    cleanup.put("pending", counters.get("pending"));
                    cleanup.put("queued", counters.get("queued"));
                }
            } catch (Exception | LinkageError error) {
                cleanup.put("error", error.getClass().getSimpleName());
            }
        }

        void emit(String reason) {
            // A stop, changed session or interrupted follow-up must remain a failure.
            out.put("end", reason);
            roster.report(out, emptyPolls);
            System.out.println("BA_PROFILE_RESULT " + new Gson().toJson(out));
        }
    }
}
