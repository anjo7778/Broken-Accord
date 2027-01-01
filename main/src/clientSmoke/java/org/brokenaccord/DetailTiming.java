package org.brokenaccord;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.brokenaccord.HostedDeployment.check;

/** One integrated server and one client. Keep native capture, JSON and logging outside the anchors. */
final class DetailTiming {
    static final long DURATION = 10_000_000_000L;
    static final List<String> NAMES = List.of("FAR", "GAP_APPROACH", "NEAR", "GAP_RETREAT", "FAR_RETURN");
    record Hold(String name, long anchorSerial, long endSerial, long[] frameNanos, long[] tickNanos,
                int[][] draws, boolean paused, int captures, Long processCpuNanos, Long gcCount,
                Long gcMillis, Long sampledHeapBytes, Long serverAllocatedBytes, Long renderAllocatedBytes) {}
    final List<Hold> holds = new ArrayList<>(5);
    private final long[] frames = new long[4096], ticks = new long[1024], finishes = new long[1024];
    private final int[][] counts = new int[4096][4];
    private final long renderId = Thread.currentThread().threadId();
    private final java.lang.management.GarbageCollectorMXBean[] collectors =
            ManagementFactory.getGarbageCollectorMXBeans().toArray(java.lang.management.GarbageCollectorMXBean[]::new);
    private final com.sun.management.OperatingSystemMXBean process =
            ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os ? os : null;
    private final com.sun.management.ThreadMXBean threads =
            ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean t ? t : null;
    private long first, last, serial, high, serverId;
    private int n, m;
    private boolean active;
    private Sample baseline;
    private record Sample(long cpu, long runs, long ms, long server, long render) {}

    private static long heap() {
        var r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    private long allocated(long id) {
        if (threads == null || !threads.isThreadAllocatedMemorySupported()
                || !threads.isThreadAllocatedMemoryEnabled()) return -1;
        return threads.getThreadAllocatedBytes(id);
    }

    private Sample sample() {
        long runs = 0, ms = 0;
        boolean haveRuns = collectors.length > 0, haveTime = haveRuns;
        for (var bean : collectors) {
            long count = bean.getCollectionCount(), time = bean.getCollectionTime();
            haveRuns &= count >= 0;
            haveTime &= time >= 0;
            runs += count;
            ms += time;
        }
        return new Sample(process == null ? -1 : process.getProcessCpuTime(), haveRuns ? runs : -1,
                haveTime ? ms : -1, allocated(serverId), allocated(renderId));
    }

    private static Long delta(long from, long to) {
        return from < 0 || to < from ? null : to - from;
    }

    synchronized void anchor(long frame, long serverThread) {
        check(!active && holds.size() < NAMES.size(), "duplicate detail anchor");
        n = m = 0;
        serial = frame;
        serverId = serverThread;
        baseline = sample();
        high = heap();
        first = last = System.nanoTime();
        active = true;
    }

    // The server timestamp is taken inside the same lock as the closing wall timestamp.
    synchronized void tick(long start) {
        if (!active || start < first) return;
        long end = System.nanoTime();
        check(m < ticks.length && end > start && (m == 0 || start >= finishes[m - 1]), "detail tick");
        finishes[m] = end;
        ticks[m++] = end - start;
    }

    synchronized boolean frame(long frame, int control, int near, int far, int repeats) {
        long now = System.nanoTime();
        check(active && n < frames.length && frame == serial + n + 1 && now > last, "detail interval");
        int[] row = counts[n];
        row[0] = control;
        row[1] = near;
        row[2] = far;
        row[3] = repeats;
        frames[n++] = now - last;
        last = now;
        high = Math.max(high, heap());
        if (now - first < DURATION) return false;
        close(false);
        return true;
    }

    synchronized boolean active() { return active; }

    synchronized void interrupt(boolean paused) {
        while (m > 0 && finishes[m - 1] > last) m--;
        if (active) close(paused);
    }

    private void close(boolean paused) {
        active = false;
        Sample after = sample();
        int[][] rows = new int[n][];
        for (int i = 0; i < n; i++) rows[i] = counts[i].clone();
        holds.add(new Hold(NAMES.get(holds.size()), serial, serial + n, Arrays.copyOf(frames, n),
                Arrays.copyOf(ticks, m), rows, paused, 0, delta(baseline.cpu, after.cpu),
                delta(baseline.runs, after.runs), delta(baseline.ms, after.ms), high,
                delta(baseline.server, after.server), delta(baseline.render, after.render)));
    }
}
