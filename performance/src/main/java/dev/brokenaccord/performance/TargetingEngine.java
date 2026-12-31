package dev.brokenaccord.performance;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Server-thread owner. Only the static search receives work on pool threads. */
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
                 long expired, long failed, long completed) {}

    private record Batch(int tick, List<FutureTask<List<Decision>>> parts) {}
    private final Thread owner = Thread.currentThread();
    private final Map<Key, Batch> pending = new HashMap<>();
    private final ThreadPoolExecutor pool;
    private long accepted, rejected, expired, failed, completed;

    TargetingEngine(int threads) {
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
        if (!available(key, tick)) return false;
        if (!validSizeAndRange(input.size(), range)) return false;
        var soldiers = List.copyOf(input);
        var ids = new HashSet<UUID>();
        for (Soldier s : soldiers) if (!ids.add(s.id)) return false;

        // Split even a single large battle. Keep small rosters in one task.
        int parts = Math.min(pool.getMaximumPoolSize(), (soldiers.size() + 63) / 64);
        var batch = new Batch(tick, new ArrayList<>(parts));
        try {
            for (int i = 0; i < parts; i++) {
                int start = i * soldiers.size() / parts;
                int end = (i + 1) * soldiers.size() / parts;
                var task = new FutureTask<>(() -> search(soldiers, start, end, range * range));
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
            try {
                for (var part : batch.parts) {
                    for (var decision : part.resultNow()) {
                        if (pending.get(key) != batch) return;
                        consume.accept(decision);
                    }
                }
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
        var batch = pending.remove(key);
        if (batch != null) discard(batch);
    }

    void unload(String dimension) {
        checkOwner();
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
                accepted, rejected, expired, failed, completed);
    }

    @Override public void close() {
        checkOwner();
        pending.values().forEach(this::discard);
        pending.clear();
        pool.shutdownNow();
    }
}
