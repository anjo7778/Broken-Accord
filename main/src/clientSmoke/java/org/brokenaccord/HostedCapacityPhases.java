package org.brokenaccord;

import com.google.gson.Gson;
import static org.brokenaccord.HostedDeployment.check;

/** Server-thread-only telemetry for the paired capacity search. No per-tick serialization. */
final class HostedCapacityPhases {
    private record Result(int schema, String arm, int match, long[][] ticks, int[][] shots) {}
    private final long[][] ticks = new long[180][3];
    private final int[][] shots = new int[36][2];
    private int elapsed, baseline = -1, clock, phase;
    private long levelStart, levelNanos, postStart;

    private boolean measuring() { return elapsed >= 40 && elapsed < 220; }

    void levelStart(int serverTick) {
        if (!measuring()) return;
        levelStart = System.nanoTime();
        phase = phase == 0 && serverTick == clock + 1 ? 1 : -1;
    }

    void levelEnd(int serverTick) {
        if (!measuring()) return;
        levelNanos = System.nanoTime() - levelStart;
        phase = phase == 1 && serverTick == clock + 1 ? 2 : -1;
    }

    void postStart() {
        if (!measuring()) return;
        postStart = System.nanoTime();
        phase = phase == 2 ? 3 : -1;
    }

    void postEnd(Battle battle, int serverTick) {
        long end = System.nanoTime();
        if (elapsed >= 220) return;
        int tick = ++elapsed;
        if (tick < 40) return;
        if (tick == 40) {
            baseline = battle.weapons.shots;
            clock = serverTick;
            return;
        }
        check(phase == 3 && serverTick == clock + 1 && baseline >= 0 && levelNanos > 0 && end > postStart,
                "capacity phase callback order");
        clock = serverTick;
        phase = 0;
        long[] row = ticks[tick - 41];
        row[0] = tick;
        row[1] = levelNanos;
        row[2] = end - postStart;
        if (tick % 5 != 0) return;
        int current = battle.weapons.shots;
        check(current >= baseline, "capacity shot regression");
        int[] pair = shots[(tick - 45) / 5];
        pair[0] = tick;
        pair[1] = current - baseline;
        baseline = current;
        if (tick == 220) {
            var result = new Result(1, System.getenv("BA_CAPACITY_SEARCH"), 1, ticks, shots);
            BrokenAccord.LOG.info("BA_CLIENT CAPACITY PHASES {}", new Gson().toJson(result));
        }
    }
}
