package dev.brokenaccord.performance;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import static dev.brokenaccord.performance.TargetingChecks.*;
import static dev.brokenaccord.performance.TargetingEngine.*;

/** Paired synthetic targeting samples. Polling and pacing are exclusive to this harness. */
public final class TargetingBenchmark {
    record Scale(int soldiers, int warmup, int samples) {}

    private static double percentile(long[] values, double quantile) {
        long[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[(int)Math.ceil(sorted.length * quantile)-1] / 1_000.0;
    }

    public static void main(String[] args) {
        String scale = System.getenv().getOrDefault("BA_SCALE", "small");
        Scale spec = switch (scale) {
            case "tiny" -> new Scale(32, 5, 20);
            case "small" -> new Scale(256, 20, 100);
            case "full" -> new Scale(1024, 30, 200);
            default -> throw new IllegalArgumentException("Expected BA_SCALE=full,small,tiny");
        };
        int workers = Math.clamp(Integer.getInteger("brokenaccord.workers", 2), 1, MAX_THREADS);
        // Retain the requested setting first. Keep memory-recovery runs at one worker.
        var sizes = new LinkedHashSet<Integer>();
        sizes.add(workers);
        if ("full".equals(scale)) sizes.addAll(List.of(1, 2, 4));
        for (int size : sizes)
            compare(scale, spec, new PerformancePolicy(size, false, false, 1, 60), false);
        compare(scale, spec, new PerformancePolicy(workers, true, true, 1, 60), false);
        compare(scale, spec, new PerformancePolicy(workers, true, true, 1, 60), true);
        compare(scale, spec, new PerformancePolicy(workers, false, false, 1, 60), true);
    }

    private static void compare(String scale, Scale spec, PerformancePolicy policy, boolean dispersed) {
        System.out.printf("BA_SCALE=%s soldiers=%d warmup=%d samples=%d workers=%d range=32 adaptive=%s grid=%s dispersed=%s%n",
                scale, spec.soldiers, spec.warmup, spec.samples, policy.workers(), policy.adaptive(), policy.grid(), dispersed);
        long[] synchronous = new long[spec.samples], owner = synchronous.clone(), total = synchronous.clone();
        long decisions = 0;
        int queued = 0, pending = 0;
        var key = key(1);
        try (var engine = new TargetingEngine(policy)) {
            for (int i = -spec.warmup; i < spec.samples; i++) {
                var input = roster(spec.soldiers, 12345+i);
                if (dispersed) input.replaceAll(s -> new Soldier(s.id(), s.entityId(), s.team(),
                        (s.x() - 50) * 8, s.y(), (s.z() - 50) * 8));
                var actual = new ArrayList<Decision>(input.size());
                int tick = i + spec.warmup;
                long start = System.nanoTime();
                var expected = search(input, 0, input.size(), 32 * 32);
                long syncNs = System.nanoTime() - start;
                start = System.nanoTime();
                boolean admitted = engine.submit(key, tick, input, 32);
                long ownerNs = System.nanoTime() - start;
                require(admitted, "Unexpected backlog");
                var stats = engine.stats();
                pending = Math.max(pending, stats.pending());
                queued = Math.max(queued, stats.queued());
                while (engine.stats().pending() != 0) {
                    long poll = System.nanoTime();
                    engine.drain(key, tick, actual::add);
                    ownerNs += System.nanoTime() - poll;
                    require(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10), "Batch deadline");
                    if (engine.stats().pending() != 0) LockSupport.parkNanos(50_000);
                }
                long totalNs = System.nanoTime() - start;
                require(actual.equals(expected), "Output mismatch at sample " + i);
                if (i >= 0) {
                    decisions += actual.size();
                    synchronous[i] = syncNs;
                    owner[i] = ownerNs;
                    total[i] = totalNs;
                }
            }
            var stats = engine.stats();
            require(stats.completed() == spec.samples + spec.warmup && stats.failed() == 0
                    && stats.expired() == 0 && stats.rejected() == 0, "Incomplete benchmark");
            System.out.printf(Locale.ROOT,
                    "synthetic_us sync_p50=%.2f sync_p95=%.2f owner_p50=%.2f owner_p95=%.2f " +
                    "end_to_end_p50=%.2f end_to_end_p95=%.2f decisions=%d mismatches=0 " +
                    "sampled_max_pending=%d sampled_max_queued=%d stats=%s%n",
                    percentile(synchronous,.5), percentile(synchronous,.95),
                    percentile(owner,.5), percentile(owner,.95),
                    percentile(total,.5), percentile(total,.95), decisions, pending, queued, stats);
        }
    }
}
