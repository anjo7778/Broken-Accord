package dev.brokenaccord.performance;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import static dev.brokenaccord.performance.TargetingEngine.*;

public final class TargetingChecks {
    static Key key(int i) { return new Key("overworld", new UUID(0, i)); }

    static Soldier soldier(int id, int team, double x, double y, double z) {
        return new Soldier(new UUID(0, id), id, team, x, y, z);
    }

    static List<Soldier> roster(int n, int seed) {
        var random = new Random(seed);
        var result = new ArrayList<Soldier>();
        for (int i = 0; i < n; i++)
            result.add(soldier(i, i % 2, random.nextInt(100), random.nextInt(4), random.nextInt(100)));
        return result;
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static List<Decision> await(TargetingEngine engine, Key key, int tick) {
        var results = new ArrayList<Decision>();
        var owner = Thread.currentThread();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (engine.stats().pending() > 0) {
            engine.drain(key, tick, d -> {
                require(Thread.currentThread() == owner, "Callback outside owner thread");
                results.add(d);
            });
            require(System.nanoTime() < deadline, "Deadline exceeded");
            if (engine.stats().pending() > 0) LockSupport.parkNanos(50_000);
        }
        require(engine.stats().failed() == 0, "Worker failure");
        return results;
    }

    private static void timings() {
        try (var engine = new TargetingEngine(2)) {
            require(engine.timings().isEmpty(), "Timing must be opt-in");
        }
        try (var engine = new TargetingEngine(new PerformancePolicy(4, false, false, 1, 60), true)) {
            var input = roster(256, 10);
            var zero = engine.timings();
            require(engine.submit(key(1), 0, input, 32, 42), "Timing admission");
            require(engine.timings().equals(zero), "Undelivered work counted");
            engine.cancel(key(1));
            require(engine.timings().equals(zero), "Canceled work counted");
            require(engine.submit(key(1), 1, input, 32, 100), "Split sample");
            require(await(engine, key(1), 1).equals(search(input, 0, 256, 1024)), "Timed decisions");
            var split = engine.timings();
            require(split.get("batches") == 1 && split.get("parts") == 4
                    && split.get("snapshotNanos") == 100, "Split timing counted incorrectly");
            require(engine.submit(key(1), 2, input.subList(0, 16), 32, 50), "Small sample");
            await(engine, key(1), 2);
            var end = engine.timings();
            require(end.get("batches") == 2 && end.get("parts") == 5
                    && end.get("snapshotNanos") == 150, "Unsplit timing counted incorrectly");
            for (String field : List.of("submitNanos", "dispatchNanos", "searchNanos", "applyNanos"))
                require(end.get(field) >= split.get(field) && split.get(field) > 0, "Missing " + field);
        }
        System.out.println("PASS optional timing for delivered batches and worker tasks");
    }

    private static void geometry() {
        var s = soldier(0, 0, 0, 0, 0);
        var left = soldier(1, 1, -3, 4, 0);
        var right = soldier(2, 1, 0, 0, 5);
        var ally = soldier(3, 0, 0, 0, 0);
        var input = new ArrayList<>(List.of(s, right, left, ally));
        try (var engine = new TargetingEngine(2)) {
            require(engine.submit(key(0), 1, input, 5), "Valid boundary");
            input.clear();
            var results = await(engine, key(0), 2);
            require(results.size() == 4 && results.getFirst().target().equals(left),
                    "Snapshot isolation, allies and UUID tie-break");
            require(engine.submit(key(0), 2, List.of(s,left), 4.99), "Range input");
            require(await(engine, key(0), 2).isEmpty(), "3D range");
            require(engine.submit(key(0), 3, List.of(s,ally), 5), "Single team input");
            require(await(engine, key(0), 3).isEmpty(), "Friendly fire");
            require(!engine.submit(key(0), 4, List.of(s,s), 5), "Duplicate");
            for (double range : new double[] {0, -1, 257, Double.NaN, Double.POSITIVE_INFINITY})
                require(!engine.submit(key(0), 4, List.of(s,left), range), "Invalid range");
            require(!engine.submit(key(0), 4, roster(MAX_SOLDIERS+1, 1), 5), "Oversize");
            try {
                soldier(0, 0, Double.NaN, 0, 0);
                throw new AssertionError("NaN accepted");
            } catch (IllegalArgumentException expected) { }
        }
    }

    private static void lifecycle() throws Exception {
        var input = roster(129, 33);
        var engine = new TargetingEngine(2);
        try (engine) {
            for (int i = 0; i < MAX_MATCHES; i++)
                require(engine.submit(key(i), 0, input, 200), "Admission");
            require(!engine.submit(key(0), 0, input, 200), "Duplicate admission");
            require(!engine.submit(key(99), 0, input, 200), "Backpressure");
            require(engine.stats().pending() == MAX_MATCHES && engine.stats().queued() <= MAX_MATCHES*2,
                    "Bounded queues");
            engine.cancel(key(0));
            var other = new Key("nether", key(0).match());
            require(engine.submit(other, 1, input, 200), "Reuse capacity");
            engine.unload("overworld");
            require(engine.stats().pending() == 1, "Unload isolation");
            require(await(engine, other, 1).size() == input.size(), "Other dimension");
            require(engine.submit(key(0), 3, input, 200), "TTL");
            engine.drain(key(0), 4+MAX_AGE, d -> { throw new AssertionError("Stale delivery"); });
            require(engine.stats().expired() == 1 && engine.stats().pending() == 0, "Expiry");
            require(engine.submit(key(0), 20, input, 200), "Reset");
            engine.cancel(key(0));
            require(engine.submit(key(0), 21, input.subList(0,2), 200), "Same key");
            require(await(engine, key(0), 21).size() == 2, "Cancelled decision replay");
            var violation = new FutureTask<>(() -> {
                try { engine.cancel(key(0)); return false; }
                catch (IllegalStateException expected) { return true; }
            });
            Thread.ofPlatform().start(violation);
            require(violation.get(5, TimeUnit.SECONDS), "Off-thread access");
            require(engine.submit(key(0), 22, input, 200), "Mid-drain reset");
            int[] calls = {0};
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (engine.stats().pending() > 0) {
                engine.drain(key(0), 23, decision -> {
                    calls[0]++;
                    engine.cancel(key(0));
                });
                require(System.nanoTime() < deadline, "Drain deadline");
                LockSupport.parkNanos(50_000);
            }
            require(calls[0] == 1, "Continued after cancel");
            require(engine.submit(key(0), 24, input, 200), "Shutdown");
        }
        engine.close();
        require(engine.stats().pending() == 0 && engine.stats().queued() == 0, "Shutdown backlog");
        require(!engine.submit(key(0), 25, input, 200), "Closed admission");
    }

    private static void deliveryBoundaries() {
        var id = key(13);
        var input = List.of(soldier(0, 0, 0, 0, 0), soldier(1, 1, 1, 0, 0));
        var expected = search(input, 0, input.size(), 4);
        try (var engine = new TargetingEngine(2)) {
            int tick = Integer.MAX_VALUE - 2;
            require(engine.submit(id, tick, input, 2), "Wraparound submit");
            require(await(engine, id, tick + MAX_AGE).equals(expected), "Expired on inclusive deadline");
            require(engine.submit(id, tick, input, 2), "Wraparound expiry submit");
            engine.drain(id, tick + MAX_AGE + 1, d -> { throw new AssertionError("Late wraparound delivery"); });
            require(engine.stats().expired() == 1 && engine.stats().pending() == 0, "Missed wraparound expiry");

            var marker = new IllegalStateException("Callback sentinel");
            require(engine.submit(id, 40, input, 2), "Callback submit");
            int[] calls = {0};
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            try {
                while (engine.stats().pending() != 0) {
                    engine.drain(id, 41, d -> {
                        calls[0]++;
                        engine.drain(id, 41, nested -> { throw new AssertionError("Recursive delivery"); });
                        throw marker;
                    });
                    require(System.nanoTime() < deadline, "Callback deadline");
                    LockSupport.parkNanos(50_000);
                }
                throw new AssertionError("Callback failure swallowed");
            } catch (IllegalStateException thrown) {
                require(thrown == marker, "Lost callback exception");
            }
            require(calls[0] == 1 && engine.stats().pending() == 0 && engine.stats().completed() == 1,
                    "Partial callback retained or marked complete");

            require(engine.submit(id, 42, input, 2), "Reuse after exception");
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (calls[0] == 1) {
                engine.drain(id, 43, d -> {
                    require(++calls[0] == 2, "Old batch continued after replacement");
                    engine.cancel(id);
                    require(engine.submit(id, 43, input, 2), "Replacement was rejected");
                });
                require(System.nanoTime() < deadline, "Replacement deadline");
                LockSupport.parkNanos(50_000);
            }
            require(await(engine, id, 44).equals(expected) && engine.stats().completed() == 2,
                    "Old delivery cleared the replacement batch");
        }
        System.out.println("PASS targeting tick wrap, recursive drain, callback failure and batch replacement");
    }

    private static void equivalence() {
        for (int workers : new int[] {1, 2, MAX_THREADS}) {
            try (var engine = new TargetingEngine(workers)) {
                for (int size : new int[] {2, 63, 64, 65, 127, 257}) {
                    var input = roster(size, size);
                    var expected = new ArrayList<Decision>();
                    for (var source : input) {
                        input.stream().filter(t -> t.team() != source.team())
                                .filter(t -> source.distanceSquared(t) <= 400)
                                .min(Comparator.comparingDouble(source::distanceSquared).thenComparing(Soldier::id))
                                .ifPresent(t -> expected.add(new Decision(source,t,400)));
                    }
                    var before = engine.stats();
                    require(engine.submit(key(0), 0, input, 20), "Admission failed");
                    var after = engine.stats();
                    int expectedTasks = Math.min(workers, (size + 63) / 64);
                    require(after.submittedTasks() - before.submittedTasks() == expectedTasks
                            && after.splitBatches() - before.splitBatches() == (expectedTasks > 1 ? 1 : 0),
                            "Unexpected worker partition counters");
                    require(await(engine, key(0), 1).equals(expected), "Incorrect ordered results");
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        geometry();
        lifecycle();
        deliveryBoundaries();
        equivalence();
        timings();
        LocalSearchChecks.run();
        ScaleChecks.run();
        dev.brokenaccord.profile.RedeploymentChecks.run();
        System.out.println("PASS targeting geometry, lifecycle, bounds, thread ownership and oracle comparisons");
    }
}
