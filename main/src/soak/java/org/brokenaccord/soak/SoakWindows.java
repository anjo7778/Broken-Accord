package org.brokenaccord.soak;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * One clock for the whole client process. Call startRound immediately before the first
 * measured tick. RenderFrameEvent.Pre and the two ServerTickEvent handlers share this lock.
 * Assign complete intervals to the window in which they end, including across boundaries.
 */
final class SoakWindows {
    record Sample(long fromMs, long toMs, int ticks, int frames, long sampledHeapBytes,
                  double tickP95Ms, double frameIntervalP95Ms) {}

    private static final long MS = 1_000_000L;
    private static final long WINDOW = 5_000 * MS;
    private final LongSupplier clock;
    private final ArrayList<Sample> samples = new ArrayList<>();
    private boolean started, ticking, rendered;
    private long origin, lastTime, tickStart, previousFrame;
    private Window pending, current;

    SoakWindows() { this(System::nanoTime); }
    SoakWindows(LongSupplier clock) { this.clock = clock; }

    private long now() {
        long raw = clock.getAsLong();
        if (!started) {
            started = true;
            origin = raw;
        }
        long elapsed = raw - origin;
        require(elapsed >= lastTime, "Non-monotonic observer clock");
        lastTime = elapsed;
        return elapsed;
    }

    synchronized void startRound() {
        require(current == null, "Overlapping rounds");
        long previousEnd = lastTime;
        long start = now();
        require(start - previousEnd <= 60_000 * MS, "Excessive round transition");
        samples.clear();
        current = new Window(start);
        rendered = false;
    }

    synchronized void frame(boolean paused) {
        if (current == null) return;
        require(!paused, "Paused during active play");
        long at = now();
        if (rendered) current.frames.add(at - previousFrame);
        previousFrame = at;
        rendered = true;
    }

    synchronized void preTick() {
        require(current != null && !ticking, "Unexpected tick start");
        tickStart = now();
        ticking = true;
    }

    /** Returns the immutable samples for a completed round and an empty list otherwise. */
    synchronized List<Sample> postTick(long heapBytes, boolean finished) {
        require(ticking && heapBytes > 0, "Missing tick start or heap observation");
        long at = now();
        ticking = false;
        current.ticks.add(at - tickStart);
        current.heap = Math.max(current.heap, heapBytes);
        current.end = at;
        long duration = at - current.start;
        require(duration <= 15_000 * MS, "Observer window exceeded 15s");
        if (finished) {
            // Retain one preceding window so that a result just after a boundary
            // cannot discard a tick or manufacture an unobserved frame interval.
            if (pending != null && (duration < 1_000 * MS || current.frames.size == 0)) {
                pending.merge(current);
                current = pending;
            } else if (pending != null) {
                samples.add(pending.sample());
            }
            samples.add(current.sample());
            pending = current = null;
            return List.copyOf(samples);
        }
        if (duration >= WINDOW) {
            if (pending != null) samples.add(pending.sample());
            pending = current;
            current = new Window(at);
        }
        return List.of();
    }

    private static final class Window {
        final long start;
        long end, heap;
        final Times ticks = new Times(), frames = new Times();
        Window(long start) { this.start = start; }

        void merge(Window tail) {
            require(end == tail.start, "Nonadjacent samples");
            ticks.append(tail.ticks);
            frames.append(tail.frames);
            end = tail.end;
            heap = Math.max(heap, tail.heap);
        }

        Sample sample() {
            require(end / MS > start / MS && end - start <= 15_000 * MS, "Invalid sample duration");
            return new Sample(start / MS, end / MS, ticks.size, frames.size, heap, ticks.p95(), frames.p95());
        }
    }

    private static final class Times {
        private int[] bins = new int[256];
        int size;

        void add(long nanos) {
            require(nanos > 0, "Invalid interval");
            // Same upper 0.1 ms bin and ten-second overflow as IntegratedProfile.
            addBin((int) Math.min(100_000L, 1 + (nanos - 1) / 100_000L));
        }

        void addBin(int value) {
            require(size < 65_536, "Too many samples in a window");
            if (size == bins.length) bins = Arrays.copyOf(bins, size * 2);
            bins[size++] = value;
        }

        void append(Times tail) {
            for (int i = 0; i < tail.size; ++i) addBin(tail.bins[i]);
        }

        double p95() {
            require(size > 0, "No measured intervals");
            Arrays.sort(bins, 0, size);
            return bins[(size * 95 - 1) / 100] / 10.0;
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
