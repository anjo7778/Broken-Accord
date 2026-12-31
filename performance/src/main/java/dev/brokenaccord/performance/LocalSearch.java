package dev.brokenaccord.performance;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.ToDoubleBiFunction;

/** Server-thread scratch space. Retains only roster indexes and primitive distances. */
final class LocalSearch {
    private final Thread owner = Thread.currentThread();
    private int[] order = new int[0];
    private double[] squared = new double[0];
    private int size, split;
    private long pass;
    private boolean busy, bound;
    private long bindings, boundPasses, boundSearches;

    void recordBinding() {
        checkThread();
        bindings++;
    }
    private long searches, rosterEntries, distances, predicates, blockedNearest, selected, resizes;

    private void checkThread() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Local search requires server thread");
    }

    long begin(int[] teams) {
        return begin(teams, false);
    }

    long begin(int[] teams, boolean bound) {
        checkThread();
        if (busy) throw new IllegalStateException("Recursive local search");
        invalidate();
        if (teams.length == 0 || teams.length > TargetingEngine.MAX_SOLDIERS) return 0;
        if (order.length < teams.length) {
            int capacity = Math.max(1, Integer.highestOneBit(teams.length - 1) << 1);
            order = new int[capacity];
            squared = new double[capacity];
            resizes++;
        }
        // Side zero fills from the left, side one from the right. Read each
        // partition in insertion order, including when the nearest is vetoed.
        int left = 0, right = teams.length;
        for (int i = 0; i < teams.length; i++) {
            if (teams[i] == 0) order[left++] = i;
            else if (teams[i] == 1) order[--right] = i;
            else return 0;
        }
        this.bound = bound;
        if (bound) boundPasses++;
        split = left;
        size = teams.length;
        return pass;
    }

    void invalidate() {
        checkThread();
        size = 0;
        pass++;
    }

    <T> T find(long token, List<? extends T> actors, T source, int team, double rangeSquared,
               ToDoubleBiFunction<T, T> distance, BiPredicate<T, T> enemy) {
        checkThread();
        if (busy || token == 0 || token != pass || size == 0 || actors.size() != size
                || (team != 0 && team != 1)) throw new IllegalStateException("Invalid local targeting pass");
        busy = true;
        T result;
        try {
            result = choose(actors, source, team, rangeSquared, distance, enemy);
        } finally {
            busy = false;
        }
        if (token != pass) throw new IllegalStateException("Local targeting pass cancelled");
        return result;
    }

    private <T> T choose(List<? extends T> actors, T source, int team, double rangeSquared,
                         ToDoubleBiFunction<T, T> distance, BiPredicate<T, T> enemy) {
        int start = team == 0 ? size - 1 : 0;
        int step = team == 0 ? -1 : 1;
        int end = team == 0 ? split - 1 : split;
        searches++;
        if (bound) boundSearches++;
        rosterEntries += size;
        distances += team == 0 ? size - split : split;
        double nearest = Double.MAX_VALUE;
        int first = -1;
        for (int i = start; i != end; i += step) {
            double d = distance.applyAsDouble(source, actors.get(order[i]));
            squared[i] = d;
            if (d <= rangeSquared && d < nearest) {
                nearest = d;
                first = i;
            }
        }
        if (first < 0) return null;
        T candidate = actors.get(order[first]);
        predicates++;
        if (enemy.test(source, candidate)) {
            selected++;
            return candidate;
        }

        // A failed nearest check changes no selection in the original scan.
        // Replay its strict improvement rule over the other opponents. No
        // second distance pass, no sort, and never retry a rejected pair.
        blockedNearest++;
        T result = null;
        double best = Double.MAX_VALUE;
        for (int i = start; i != end; i += step) {
            double d = squared[i];
            if (i != first && d <= rangeSquared && d < best) {
                candidate = actors.get(order[i]);
                predicates++;
                if (enemy.test(source, candidate)) {
                    result = candidate;
                    best = d;
                }
            }
        }
        if (result != null) selected++;
        return result;
    }

    Map<String, Long> stats() {
        checkThread();
        return Map.of("searches", searches, "rosterEntries", rosterEntries, "distances", distances,
                "predicates", predicates, "blockedNearest", blockedNearest, "selected", selected, "resizes", resizes,
                "bindings", bindings, "boundPasses", boundPasses, "boundSearches", boundSearches);
    }
}
