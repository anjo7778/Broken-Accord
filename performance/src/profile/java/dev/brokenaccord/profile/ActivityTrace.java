package dev.brokenaccord.profile;

import java.lang.management.ManagementFactory;
import java.util.*;
import net.minecraft.client.Minecraft;

/** One hosted 60-second match. No gameplay callbacks or Flight Recorder startup. */
final class ActivityTrace {
    private static final long PERIOD = 5_000_000_000L;
    private static final List<String> COUNTERS = List.of("soldierDeaths", "soldierReplacements",
            "rifleShots", "spawnCollisionChecks", "spawnEntityQueries", "navigationRequests",
            "orders", "fallbackScans", "providerTargets");
    private final Window[] windows = new Window[12];
    private int index;
    private boolean tickOverflow, invalidCounters;
    private Map<String, Long> previousTick;

    private static final class Window {
        final long[] ticks = new long[512];
        int count, peakQueued, queuedTicks;
        long end;
        Map<String, Long> last;
        final TickSample busiest = new TickSample(), slowest = new TickSample();
    }

    // Preserve the first tied tick. Reuse the already immutable server snapshots.
    private static final class TickSample {
        long time, nanos, events;
        int queued;
        Map<String, Long> before, after;

        void capture(long elapsed, long duration, long count, int queue,
                     Map<String, Long> previous, Map<String, Long> current) {
            time = elapsed;
            nanos = duration;
            events = count;
            queued = queue;
            before = previous;
            after = current;
        }

        Map<String, Long> report() {
            var detail = new LinkedHashMap<String, Long>();
            detail.put("throughNanos", time);
            detail.put("throughTick", after.get("battleTick"));
            detail.put("tickNanos", nanos);
            detail.put("queued", (long)queued);
            for (String key : COUNTERS) detail.put(key, after.get(key) - before.get(key));
            return detail;
        }
    }

    // Render thread writes primitive samples. The server reads only after the
    // observer's synchronized freeze has closed the frame stream.
    private final long[] frameEnds = new long[4096], allocations = new long[4096];
    private final int[] particles = new int[4096];
    private int frames;
    private boolean frameOverflow;
    private long nextParticle;
    private String particleSetting;
    private final com.sun.management.ThreadMXBean bean;

    ActivityTrace() {
        Arrays.setAll(windows, i -> new Window());
        Arrays.fill(particles, -1);
        var platform = ManagementFactory.getThreadMXBean();
        bean = platform instanceof com.sun.management.ThreadMXBean counter
                && counter.isThreadAllocatedMemorySupported() && counter.isThreadAllocatedMemoryEnabled()
                ? counter : null;
    }

    void frame(long elapsed, Minecraft client) {
        if (frames == frameEnds.length) { frameOverflow = true; return; }
        frameEnds[frames] = elapsed;
        allocations[frames] = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
        String setting = client.options.particles().get().name();
        if (particleSetting == null) particleSetting = setting;
        if (!particleSetting.equals(setting)) particleSetting = "changed";
        if (elapsed >= nextParticle) {
            try {
                particles[frames] = Integer.parseInt(client.particleEngine.countParticles());
            } catch (NumberFormatException unsupported) {
                particles[frames] = -1;
            }
            nextParticle = elapsed + 250_000_000L;
        }
        frames++;
    }

    void begin(Map<String, Long> initial) {
        previousTick = initial;
    }

    void tick(long elapsed, long nanos, Map<String, Long> battle, int queued) {
        if (invalidCounters) return;
        // Detect resets even when the counter catches up before the interval closes.
        for (String key : COUNTERS) {
            Long before = previousTick.get(key), after = battle.get(key);
            if (before == null || after == null || before < 0 || after < before) {
                invalidCounters = true;
                return;
            }
        }
        if (battle.get("spawnEntityQueries") - previousTick.get("spawnEntityQueries")
                > battle.get("spawnCollisionChecks") - previousTick.get("spawnCollisionChecks")) {
            invalidCounters = true;
            return;
        }
        if (index == windows.length || windows[index].count == windows[index].ticks.length) {
            tickOverflow = true;
            return;
        }
        Window w = windows[index];
        long events = (battle.get("soldierDeaths") - previousTick.get("soldierDeaths"))
                + (battle.get("soldierReplacements") - previousTick.get("soldierReplacements"));
        if (w.count == 0 || events > w.busiest.events)
            w.busiest.capture(elapsed, nanos, events, queued, previousTick, battle);
        if (w.count == 0 || nanos > w.slowest.nanos)
            w.slowest.capture(elapsed, nanos, events, queued, previousTick, battle);
        previousTick = battle;
        w.ticks[w.count++] = nanos;
        if (queued > 0) w.queuedTicks++;
        w.peakQueued = Math.max(w.peakQueued, queued);
        if (elapsed >= (index + 1) * PERIOD) {
            w.end = elapsed;
            w.last = battle;
            index++;
        }
    }

    private static void times(Map<String, Object> row, String name, long[] nanos, int count) {
        Arrays.sort(nanos, 0, count);
        row.put(name + "s", count);
        if (count == 0) return;
        row.put(name + "P95Nanos", nanos[(count * 95 + 99) / 100 - 1]);
        row.put(name + "P99Nanos", nanos[(count * 99 + 99) / 100 - 1]);
        row.put(name + "MaxNanos", nanos[count - 1]);
        for (int ms : new int[]{40, 50}) {
            int over = 0;
            for (int i = count - 1; i >= 0 && nanos[i] > ms * 1_000_000L; i--) over++;
            row.put(name + "sOver" + ms + "Ms", over);
        }
    }

    Map<String, Object> report(long elapsed, Map<String, Long> initial) {
        if (invalidCounters) return Map.of("error", "missing or inconsistent per-tick activity");
        if (tickOverflow || frameOverflow || index != windows.length || frames < 2)
            return Map.of("error", "incomplete or overflow");
        windows[index - 1].end = elapsed;
        var rows = new ArrayList<Map<String, Object>>();
        var previous = initial;
        long[] intervals = new long[frameEnds.length];
        int frame = 1;
        for (Window w : windows) {
            if (w.last == null || !w.last.keySet().containsAll(COUNTERS)
                    || !previous.keySet().containsAll(COUNTERS))
                return Map.of("error", "missing activity counters");
            var row = new LinkedHashMap<String, Object>();
            row.put("throughNanos", w.end);
            row.put("throughTick", w.last.get("battleTick"));
            row.put("sector", w.last.get("sector"));
            row.put("matchId", w.last.get("matchId"));
            for (String key : COUNTERS) row.put(key, w.last.get(key) - previous.get(key));
            previous = w.last;
            row.put("busiestCasualtyTick", w.busiest.report());
            row.put("slowestTick", w.slowest.report());
            row.put("queuedTicks", w.queuedTicks);
            row.put("peakQueued", w.peakQueued);
            times(row, "tick", w.ticks, w.count);
            int first = frame, peak = -1, samples = 0;
            boolean measured = true;
            while (frame < frames && frameEnds[frame] <= w.end) {
                intervals[frame - first] = frameEnds[frame] - frameEnds[frame - 1];
                if (allocations[frame - 1] < 0 || allocations[frame] < allocations[frame - 1]) measured = false;
                frame++;
            }
            for (int i = first == 1 ? 0 : first; i < frame; i++) {
                if (particles[i] >= 0) { samples++; peak = Math.max(peak, particles[i]); }
            }
            times(row, "frame", intervals, frame - first);
            row.put("particlePolls", samples);
            row.put("peakParticles", peak);
            if (measured && frame > first)
                row.put("renderAllocatedBytes", allocations[frame - 1] - allocations[first - 1]);
            rows.add(row);
        }
        return Map.of("particleSetting", particleSetting, "windows", rows);
    }
}
