package dev.brokenaccord.performance;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Server-thread owner. Jobs receive only immutable snapshot inputs. */
final class TargetingEngine implements AutoCloseable {
    static final int MAX_SOLDIERS = 2048, MAX_MATCHES = 8, MAX_AGE = 10, MAX_THREADS = 4;

    record Key(String dimension, UUID match) {
        Key {
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(match);
        }
    }

    record Soldier(UUID id, int entityId, int team, double x, double y, double z) {
        Soldier {
            Objects.requireNonNull(id);
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
                throw new IllegalArgumentException("Non-finite soldier position");
        }

        double distanceSquared(Soldier other) {
            double dx = x - other.x, dy = y - other.y, dz = z - other.z;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    record Decision(Soldier seeker, Soldier target, double rangeSquared) {}
    record Stats(int workers, int queued, int pending, long accepted, long rejected,
                 long expired, long failed, long completed, long submittedTasks, long splitBatches) {}

    // Each worker writes only its own slot. The owner reads after resultNow and
    // accounts only fully delivered batches. No atomics or clock calls by default.
    private static final class BatchTiming {
        final long snapshot;
        final long[] delay, search;
        long submit;

        BatchTiming(long snapshot, int parts) {
            this.snapshot = snapshot;
            delay = new long[parts];
            search = new long[parts];
        }

        FutureTask<List<Decision>> task(TargetSearch index, int start, int end, int part) {
            long dispatched = System.nanoTime();
            return new FutureTask<>(() -> {
                long began = System.nanoTime();
                var decisions = index.slice(start, end);
                search[part] = System.nanoTime() - began;
                delay[part] = began - dispatched;
                return decisions;
            });
        }
    }

    private static final class Timing {
        long batches, parts, snapshot, submit, delay, search, apply;

        void add(BatchTiming batch, long applied) {
            batches++;
            parts += batch.delay.length;
            snapshot += batch.snapshot;
            submit += batch.submit;
            apply += applied;
            for (int i = 0; i < batch.delay.length; i++) {
                delay += batch.delay[i];
                search += batch.search[i];
            }
        }
    }

    private final Timing timing;
    private record Batch(int tick, List<FutureTask<List<Decision>>> parts, BatchTiming timing) {}
    private final Thread owner = Thread.currentThread();
    private final Map<Key, Batch> pending = new HashMap<>();
    private final ThreadPoolExecutor pool;
    private final PerformancePolicy policy;
    private LocalSearch local;

    LocalSearch localSearch() {
        checkOwner();
        if (pool.isShutdown()) throw new IllegalStateException("Targeting stopped");
        if (local == null) local = new LocalSearch();
        return local;
    }

    private void invalidateLocal() {
        if (local != null) local.invalidate();
    }

    // Only one advisory request can occupy spare capacity. No queue of old plans.
    private record Plan(Key key, int tick, FutureTask<TacticalPlan.Advice> task) {}
    private Plan planning;
    private Integer lastPlanTick;

    boolean plan(Key key, int tick, TacticalPlan.Input input) {
        checkOwner();
        expire(tick);
        if (pool.isShutdown() || underPressure || planning != null || !pending.isEmpty()
                || policy.workers() < 2 || pool.getActiveCount() != 0 || !pool.getQueue().isEmpty()
                || (lastPlanTick != null && Integer.compareUnsigned(tick - lastPlanTick, 10) < 0))
            return false;
        Objects.requireNonNull(input);
        var task = new FutureTask<>(() -> TacticalPlan.compute(input));
        try {
            pool.execute(task);
        } catch (RejectedExecutionException full) {
            return false;
        }
        planning = new Plan(key, tick, task);
        lastPlanTick = tick;
        return true;
    }

    boolean planReady(Key key) {
        checkOwner();
        return planning != null && planning.key.equals(key) && planning.task.isDone();
    }

    Optional<TacticalPlan.Advice> takePlan(Key key, int tick, long revision) {
        checkOwner();
        expire(tick);
        if (!planReady(key)) return Optional.empty();
        var task = planning.task;
        planning = null;
        if (task.state() != Future.State.SUCCESS) return Optional.empty();
        var result = task.resultNow();
        return result.revision() == revision ? Optional.of(result) : Optional.empty();
    }

    private void abandonPlan() {
        if (planning != null) {
            planning.task.cancel(true);
            pool.remove(planning.task);
            planning = null;
        }
    }
    private boolean underPressure;
    private long tickStarted;
    void startTick() { checkOwner(); tickStarted = System.nanoTime(); }
    void endTick() {
        checkOwner();
        if (tickStarted != 0) observeTick(System.nanoTime() - tickStarted);
        tickStarted = 0;
    }

    PerformancePolicy policy() { checkOwner(); return policy; }
    private int healthyTicks;

    void observeTick(long nanos) {
        checkOwner();
        if (nanos > 45_000_000L) {
            healthyTicks = 0;
            underPressure = true;
            abandonPlan();
        } else if (underPressure && ++healthyTicks >= 40) {
            underPressure = false;
        }
    }
    private long accepted, rejected, expired, failed, completed;
    private long submittedTasks, splitBatches;

    // One mutually exclusive result per live pair attempted on the owner thread.
    enum Validation { FIRST, ALTERNATE, INVALID_SEEKER, INVALID_TARGET, OUTSIDE_RANGE, VETO }
    private final long[] validations = new long[Validation.values().length];

    void recordValidation(Validation result) {
        checkOwner();
        validations[result.ordinal()]++;
    }

    long count(Validation result) {
        checkOwner();
        return validations[result.ordinal()];
    }

    long applied() { return count(Validation.FIRST) + count(Validation.ALTERNATE); }
    long invalidated() {
        return count(Validation.INVALID_SEEKER) + count(Validation.INVALID_TARGET)
                + count(Validation.OUTSIDE_RANGE) + count(Validation.VETO);
    }

    TargetingEngine(int threads) {
        this(new PerformancePolicy(threads, false, false, 1, 60));
    }

    TargetingEngine(PerformancePolicy policy) {
        this(policy, false);
    }

    TargetingEngine(PerformancePolicy policy, boolean measure) {
        this.policy = policy;
        timing = measure ? new Timing() : null;
        int threads = policy.workers();
        if (threads < 1 || threads > MAX_THREADS) throw new IllegalArgumentException("Worker count");
        pool = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(MAX_MATCHES * threads),
                Thread.ofPlatform().daemon().inheritInheritableThreadLocals(false)
                        .name("brokenaccord-target-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
    }

    private void checkOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Server thread required");
    }

    boolean available(Key key, int tick) {
        checkOwner();
        expire(tick);
        if (pool.isShutdown() || pending.containsKey(key) || pending.size() >= MAX_MATCHES) {
            rejected++;
            return false;
        }
        return true;
    }

    static boolean validSizeAndRange(int size, double range) {
        return size >= 2 && size <= MAX_SOLDIERS && range > 0 && range <= 256;
    }

    boolean submit(Key key, int tick, List<Soldier> input, double range) {
        return submit(key, tick, input, range, 0);
    }

    boolean measuring() { return timing != null; }

    Map<String, Long> timings() {
        checkOwner();
        return timing == null ? Map.of() : Map.of(
                "batches", timing.batches, "parts", timing.parts,
                "snapshotNanos", timing.snapshot, "submitNanos", timing.submit,
                "dispatchNanos", timing.delay, "searchNanos", timing.search, "applyNanos", timing.apply);
    }

    boolean submit(Key key, int tick, List<Soldier> input, double range, long snapshotNanos) {
        long began = measuring() ? System.nanoTime() : 0;
        if (!available(key, tick)) return false;
        if (!validSizeAndRange(input.size(), range)) return false;
        var soldiers = List.copyOf(input);
        var ids = new HashSet<UUID>();
        for (Soldier s : soldiers) if (!ids.add(s.id)) return false;

        // Split even a single large battle. Keep small rosters in one task.
        int parts = policy.parts(soldiers.size(), policy.adaptive() ? pool.getActiveCount() : 0, underPressure);
        var search = new TargetSearch(soldiers, range, policy.grid(), policy.candidates());
        // Targeting takes priority. Interrupt a running advisory job if all lanes are needed.
        if (planning != null && !planning.task.isDone()
                && (parts >= policy.workers() || !pool.getQueue().isEmpty())) abandonPlan();
        var measurement = measuring() ? new BatchTiming(snapshotNanos, parts) : null;
        var batch = new Batch(tick, new ArrayList<>(parts), measurement);
        try {
            for (int i = 0; i < parts; i++) {
                int start = i * soldiers.size() / parts;
                int end = (i + 1) * soldiers.size() / parts;
                var task = measurement == null ? new FutureTask<>(() -> search.slice(start, end))
                        : measurement.task(search, start, end, i);
                batch.parts.add(task);
                pool.execute(task);
            }
        } catch (RejectedExecutionException full) {
            discard(batch);
            rejected++;
            return false;
        }
        pending.put(key, batch);
        accepted++;
        submittedTasks += batch.parts.size();
        if (batch.parts.size() > 1) splitBatches++;
        if (measurement != null) measurement.submit = System.nanoTime() - began;
        return true;
    }

    static List<Decision> search(List<Soldier> soldiers, int start, int end, double limit) {
        var decisions = new ArrayList<Decision>(end - start);
        for (int i = start; i < end; i++) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            Soldier source = soldiers.get(i), best = null;
            double nearest = limit;
            for (Soldier candidate : soldiers) {
                if (source.team == candidate.team) continue;
                double d = source.distanceSquared(candidate);
                if (d < nearest || (d == nearest && (best == null || candidate.id.compareTo(best.id) < 0))) {
                    nearest = d;
                    best = candidate;
                }
            }
            if (best != null) decisions.add(new Decision(source, best, limit));
        }
        return List.copyOf(decisions);
    }

    // Nonblocking, atomic delivery in original seeker order. Keep the batch registered
    // during callbacks so match cancellation also stops the remainder of this drain.
    void drain(Key key, int tick, Consumer<Decision> consume) {
        checkOwner();
        expire(tick);
        var batch = pending.get(key);
        if (batch == null || !draining.add(key)) return;
        try {
            for (var part : batch.parts) {
                if (!part.isDone()) return;
                if (part.state() != Future.State.SUCCESS) {
                    failed++;
                    cancel(key);
                    return;
                }
            }
            long began = measuring() ? System.nanoTime() : 0;
            try {
                for (var part : batch.parts) {
                    for (var decision : part.resultNow()) {
                        if (pending.get(key) != batch) return;
                        consume.accept(decision);
                    }
                }
                if (timing != null) timing.add(batch.timing, System.nanoTime() - began);
                completed++;
            } finally {
                pending.remove(key, batch);
            }
        } finally {
            draining.remove(key);
        }
    }

    private final Set<Key> draining = new HashSet<>();

    void expire(int tick) {
        checkOwner();
        if (planning != null && Integer.compareUnsigned(tick - planning.tick, MAX_AGE) > 0) abandonPlan();
        pending.values().removeIf(batch -> {
            int age = tick - batch.tick;
            if (age >= 0 && age <= MAX_AGE) return false;
            discard(batch);
            expired++;
            return true;
        });
    }

    void cancel(Key key) {
        checkOwner();
        invalidateLocal();
        if (planning != null && planning.key.equals(key)) abandonPlan();
        var batch = pending.remove(key);
        if (batch != null) discard(batch);
    }

    void unload(String dimension) {
        checkOwner();
        invalidateLocal();
        if (planning != null && planning.key.dimension.equals(dimension)) abandonPlan();
        pending.entrySet().removeIf(entry -> {
            if (!entry.getKey().dimension.equals(dimension)) return false;
            discard(entry.getValue());
            return true;
        });
    }

    private void discard(Batch batch) {
        for (var task : batch.parts) {
            task.cancel(true);
            pool.remove(task);
        }
    }

    Stats stats() {
        checkOwner();
        return new Stats(pool.getMaximumPoolSize(), pool.getQueue().size(), pending.size(),
                accepted, rejected, expired, failed, completed, submittedTasks, splitBatches);
    }

    @Override public void close() {
        checkOwner();
        invalidateLocal();
        abandonPlan();
        pending.values().forEach(this::discard);
        pending.clear();
        pool.shutdownNow();
    }
}
