package dev.brokenaccord.performance;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Render-thread only. Real-time limits prevent bursts when the server catches up. */
final class BattleSoundBudget {
    static final int GUN = 0, BODY = 1, FOOT = 2, IMPACT = 3;
    // Separate reserves by type and distance. Far fire cannot exhaust the close reserve.
    private static final int[] RATE = {19, 11, 6, 14, 7, 3, 9, 4, 1, 8, 5, 2};
    private static final int[] BURST = {6, 4, 3, 4, 3, 2, 3, 2, 1, 3, 2, 1};
    private static final long[] GAP = {42_000_000L, 90_000_000L, 155_000_000L};
    private final long[] credit = new long[RATE.length];
    private final long[] updated = new long[RATE.length];
    private final long[] next = new long[RATE.length * 8];
    final long[] requested = new long[RATE.length];
    final long[] played = new long[RATE.length];
    private static final long UNIT = 1_000_000_000L;

    /**
     * Optional per-match telemetry. The audio callback only compares identity and
     * never inspects the cue, channel, game objects or the render-thread budget.
     * An overwritten request stays unconfirmed. It is not evidence of a failure.
     */
    static final class StartProbe {
        private final AtomicReferenceArray<WeakReference<Object>> pending = new AtomicReferenceArray<>(512);
        private final AtomicLong starts = new AtomicLong();
        private long tracked, overwritten;

        private int slot(Object cue) {
            return System.identityHashCode(cue) & (pending.length() - 1);
        }

        void admit(Object cue) {
            if (pending.getAndSet(slot(cue), new WeakReference<>(cue)) != null) overwritten++;
            tracked++;
        }

        void started(Object cue) {
            if (cue == null) return;
            int index = slot(cue);
            var observed = pending.get(index);
            if (observed != null && observed.refersTo(cue) && pending.compareAndSet(index, observed, null))
                starts.incrementAndGet();
        }

        long confirmed() { return starts.get(); }
        long tracked() { return tracked; }
        long overwritten() { return overwritten; }
    }

    BattleSoundBudget(long now) {
        Arrays.fill(updated, now);
        Arrays.fill(next, now);
        for (int i = 0; i < RATE.length; i++) credit[i] = BURST[i] * UNIT;
    }

    private static int band(double dx, double dy, double dz) {
        double distance = dx * dx + dy * dy + dz * dz;
        return distance <= 144 ? 0 : distance <= 900 ? 1 : 2;
    }

    void observeUnfiltered(int kind, double dx, double dy, double dz) {
        int i = kind * 3 + band(dx, dy, dz);
        requested[i]++;
        played[i]++;
    }

    boolean allow(int kind, double dx, double dy, double dz, long now) {
        int band = band(dx, dy, dz);
        int i = kind * 3 + band;
        requested[i]++;
        int direction = (dx < 0 ? 1 : 0) | (dz < 0 ? 2 : 0) | (Math.abs(dx) > Math.abs(dz) ? 4 : 0);
        int slot = i * 8 + direction;
        if (now - next[slot] < 0) return false;
        long elapsed = Math.min(UNIT, Math.max(0, now - updated[i]));
        updated[i] = now;
        credit[i] = Math.min(BURST[i] * UNIT, credit[i] + elapsed * RATE[i]);
        if (credit[i] < UNIT) return false;
        credit[i] -= UNIT;
        next[slot] = now + GAP[band];
        played[i]++;
        return true;
    }
}
