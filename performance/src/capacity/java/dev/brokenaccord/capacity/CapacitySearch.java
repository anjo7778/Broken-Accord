package dev.brokenaccord.capacity;

import com.google.gson.Gson;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Read-only companion to Main's hosted capacity client. No battle or window controls. */
@Mod(value = "ba_capacity_search", dist = Dist.CLIENT)
public final class CapacitySearch {
    private static final int WARM = 40, WINDOW = 60, END = WARM + 3 * WINDOW;
    private static final String ARM = System.getenv("BA_CAPACITY_SEARCH");
    private static final String PROVIDER = "dev.brokenaccord.performance.TargetingApi";
    private final long[] ticks = new long[END - WARM];
    private final List<Boundary> boundaries = new ArrayList<>(4);
    private final long[][] steps = new long[(END - WARM) / 5][15];
    private final Map<String, Milestone> first = new TreeMap<>();
    private final Frames frames = new Frames();
    private final Method battle, stats, local;
    private long began, start, peakUsed;
    private int tick;
    private ServerLevel world;

    public CapacitySearch() throws ReflectiveOperationException {
        require("true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && "true".equals(System.getenv("BA_CAPACITY"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && ("control".equals(ARM) || "nearest".equals(ARM))
                && Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.activity")
                && Boolean.getBoolean("brokenaccord.localTiming")
                && Boolean.toString("nearest".equals(ARM)).equals(System.getProperty("brokenaccord.localSearch")),
                "launcher");
        battle = query("org.brokenaccord.BrokenAccord", "profileCounters");
        stats = query(PROVIDER, "stats");
        local = query(PROVIDER, "localStats");
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(EventPriority.HIGHEST, this::pre);
        bus.addListener(EventPriority.LOW, this::post);
        bus.addListener(this::frame);
    }

    private static Method query(String owner, String method) throws ReflectiveOperationException {
        return Class.forName(owner, false, CapacitySearch.class.getClassLoader()).getMethod(method, ServerLevel.class);
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("capacity search " + reason);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Long> read(Method method, ServerLevel level) {
        try {
            return (Map<String, Long>) method.invoke(null, level);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("capacity search observation", e);
        }
    }

    private void pre(ServerTickEvent.Pre event) {
        if (tick < END) start = System.nanoTime();
    }

    private void frame(RenderFrameEvent.Pre event) {
        frames.record();
    }

    private void post(ServerTickEvent.Post event) {
        if (tick >= END) return;
        boolean boundary = tick + 1 >= WARM && (tick + 1 - WARM) % WINDOW == 0;
        long now = boundary ? frames.cut(tick + 1 == END) : System.nanoTime();
        var server = event.getServer();
        var level = server.overworld();
        // Read the slot census on the five-tick battle cadence. Before the
        // first shot we also check intervening ticks for the exact milestone.
        int next = tick + 1;
        boolean step = next % 5 == 0;
        Map<String, Long> b = null;
        if (step || !first.containsKey("rifleShots")) {
            b = read(battle, level);
            if (tick == 0 && b.getOrDefault("battleTick", 0L) == 0) return;
            require(b.get("battleTick") == next && b.get("matchId") == 1
                    && b.get("botsPerSide") == 256, "battle changed");
        }
        if (tick == 0) {
            world = level;
            began = start;
            require(level.getSeed() == 21010074L
                    && level.getChunkSource().getGenerator() instanceof FlatLevelSource, "map");
        }
        require(start != 0 && now > start && world == level && server.isSingleplayer()
                && !server.isPublished() && server.getPlayerCount() == 1, "session");
        tick = next;
        if (tick > WARM) {
            ticks[tick - WARM - 1] = now - start;
            var runtime = Runtime.getRuntime();
            peakUsed = Math.max(peakUsed, runtime.totalMemory() - runtime.freeMemory());
        }
        start = 0;
        if (b == null) return;
        for (String key : List.of("rifleShots", "soldierDeaths", "soldierReplacements")) {
            if (!first.containsKey(key) && b.get(key) > 0)
                first.put(key, new Milestone(tick, now - began));
        }
        if (!step || tick < WARM) return;
        var p = read(stats, level);
        if (tick > WARM) {
            var row = steps[(tick - WARM) / 5 - 1];
            row[0] = b.get("liveSoldiers");
            row[1] = b.get("pendingReplacements");
            row[2] = b.get("soldierDeaths");
            row[3] = b.get("soldierReplacements");
            row[4] = b.get("spawnCollisionChecks");
            row[5] = b.get("spawnEntityQueries");
            row[6] = p.get("pending");
            row[7] = p.get("queued");
            row[8] = b.get("unprocessedDeaths");
            row[9] = b.get("spawnRetries");
            row[10] = b.get("orders");
            row[11] = b.get("fallbackScans");
            row[12] = b.get("localSetupNanos");
            row[13] = b.get("localSearchNanos");
            row[14] = b.get("navigationRequests");
        }
        if (!boundary) return;
        long cpu = ProcessHandle.current().info().totalCpuDuration().orElseThrow().toNanos();
        boundaries.add(new Boundary(now - began, cpu, allocated(), b, p, read(local, level)));
        if (tick == END) {
            finish();
            world = null;
        }
    }

    public record Milestone(int tick, long nanos) {}
    public record Boundary(long nanos, long cpu, long allocated, Map<String, Long> battle,
                            Map<String, Long> provider, Map<String, Long> local) {}

    private static final com.sun.management.ThreadMXBean ALLOCATION =
            ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean
                    && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled() ? bean : null;

    private static long allocated() {
        return ALLOCATION == null ? -1L : ALLOCATION.getCurrentThreadAllocatedBytes();
    }

    public record Display(int width, int height, double scale, int limit, boolean vsync,
                           int render, int simulation, double entityDistance, String graphics) {}
    public record FrameWindow(int count, long total, long p95, long p99, long worst,
                               int over40, int over50, int slowCount, long slowSum) {}

    // The client thread alone reads options, records time and samples its own allocations.
    // Each interval belongs to the window containing its end. Sort only after collection.
    private static final class Frames {
        private final long[] elapsed = new long[32768];
        private final int[] cuts = new int[4];
        private int count, index;
        private long prior, initial, latest, firstFrame;
        private boolean active;
        private Display display;

        synchronized void record() {
            if (!active) return;
            long now = System.nanoTime();
            var client = Minecraft.getInstance();
            var window = client.getWindow();
            var options = client.options;
            require(!client.isPaused() && client.level != null && client.player != null, "paused or left");
            if (prior == 0) {
                firstFrame = now;
                initial = allocated();
                display = new Display(window.getWidth(), window.getHeight(), window.getGuiScale(),
                        options.framerateLimit().get(), options.enableVsync().get(),
                        options.renderDistance().get(), options.simulationDistance().get(),
                        options.entityDistanceScaling().get(), options.graphicsMode().get().name());
            } else {
                require(display.width == window.getWidth() && display.height == window.getHeight()
                        && display.scale == window.getGuiScale() && display.limit == options.framerateLimit().get()
                        && display.vsync == options.enableVsync().get() && display.render == options.renderDistance().get()
                        && display.simulation == options.simulationDistance().get()
                        && display.entityDistance == options.entityDistanceScaling().get()
                        && display.graphics.equals(options.graphicsMode().get().name()), "display changed");
                require(count < elapsed.length && now > prior, "frame bounds");
                elapsed[count++] = now - prior;
            }
            latest = allocated();
            prior = now;
        }

        synchronized long cut(boolean last) {
            active = !last;
            cuts[index++] = count;
            return System.nanoTime();
        }

        FrameWindow summarize(int from, int to) {
            int n = to - from;
            require(n > 0, "no frames");
            long[] values = Arrays.copyOfRange(elapsed, from, to);
            Arrays.sort(values);
            long sum = 0, slow = 0;
            int over40 = 0, over50 = 0, tail = (n + 99) / 100;
            for (int i = 0; i < n; i++) {
                sum += values[i];
                if (i >= n - tail) slow += values[i];
                if (values[i] > 40_000_000L) over40++;
                if (values[i] > 50_000_000L) over50++;
            }
            return new FrameWindow(n, sum, values[(95*n-1)/100], values[(99*n-1)/100], values[n-1],
                    over40, over50, tail, slow);
        }
    }

    private void finish() {
        Map<String, Object> result = new TreeMap<>();
        for (String key : List.of("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_JOB"))
            result.put(key, System.getenv(key));
        var mods = new TreeMap<String, String>();
        for (String id : List.of("minecraft", "neoforge", "brokenaccord", "brokenaccord_performance",
                "tacz", "activeragdoll", "lithium", "sodium", "immediatelyfast", "entityculling",
                "ferritecore", "ba_integrated_profile"))
            mods.put(id, ModList.get().getModContainerById(id)
                    .map(m -> m.getModInfo().getVersion().toString()).orElse("absent"));
        result.put("mods", mods);
        result.put("arm", ARM);
        result.put("sample", UUID.randomUUID().toString());
        result.put("java", Runtime.version().feature());
        result.put("processors", Runtime.getRuntime().availableProcessors());
        result.put("heapLimit", Runtime.getRuntime().maxMemory());
        result.put("peakUsed", peakUsed);
        result.put("seed", world.getSeed());
        result.put("display", frames.display);
        result.put("firstFrameNanos", frames.firstFrame - began);
        result.put("lastFrameNanos", frames.prior - began);
        result.put("first", first);
        result.put("ticks", ticks);
        result.put("steps", steps);
        result.put("boundaries", boundaries);
        result.put("frames", frames.summarize(0, frames.count));
        result.put("renderAllocatedBytes", frames.initial < 0 ? -1 : frames.latest - frames.initial);
        var windows = new ArrayList<FrameWindow>();
        for (int i = 1; i < frames.cuts.length; i++)
            windows.add(frames.summarize(frames.cuts[i-1], frames.cuts[i]));
        result.put("frameWindows", windows);
        System.out.println("BA_CLIENT CAPACITY_SEARCH RESULT " + new Gson().toJson(result));
    }
}
