package dev.brokenaccord.performance;

import java.util.*;
import java.util.concurrent.CancellationException;
import static dev.brokenaccord.performance.TargetingEngine.*;

/** Per-batch index. Only worker threads build or consult it. */
final class TargetSearch {
    private record Cell(int x, int z) {}
    private final List<Soldier> soldiers;
    private final int width, count;
    private final double radiusSquared;
    private final boolean useGrid;
    private volatile Map<Cell,List<Soldier>> cells;

    TargetSearch(List<Soldier> soldiers, double radius, boolean grid, int candidates) {
        this.soldiers = soldiers;
        // Power-of-two scaling preserves adjacent cell boundaries at negative coordinates.
        width = Integer.highestOneBit(Math.max(1, (int)radius)) * 2;
        radiusSquared = radius * radius;
        useGrid = grid;
        count = candidates;
    }

    private int coordinate(double value) {
        return (int)Math.floor(value / width);
    }

    private Cell cell(Soldier s) {
        return new Cell(coordinate(s.x()), coordinate(s.z()));
    }

    // If the occupied cells fit in a 2x2 square, every seeker would scan every
    // soldier through its 3x3 neighborhood. Avoid building buckets in that case.
    boolean singleNeighborhood() {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (var soldier : soldiers) {
            int x = coordinate(soldier.x()), z = coordinate(soldier.z());
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
            if ((long)maxX - minX > 1 || (long)maxZ - minZ > 1) return false;
        }
        return true;
    }

    private Map<Cell,List<Soldier>> index() {
        if (cells == null) synchronized (this) {
            if (cells == null) {
                if (singleNeighborhood()) {
                    cells = Map.of();
                    return cells;
                }
                var result = new HashMap<Cell,List<Soldier>>();
                for (var s : soldiers) result.computeIfAbsent(cell(s), k -> new ArrayList<>()).add(s);
                // The private buckets are never mutated after volatile publication.
                cells = result;
            }
        }
        return cells;
    }

    List<Decision> slice(int begin, int end) {
        var grid = useGrid ? index() : null;
        if (grid != null && grid.isEmpty()) grid = null;
        if (grid == null && count == 1) return search(soldiers, begin, end, radiusSquared);
        var found = new ArrayList<Decision>((end - begin) * count);
        var best = new Soldier[count];
        var distances = new double[count];
        for (int i = begin; i < end; i++) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            var source = soldiers.get(i);
            Arrays.fill(best, null);
            if (grid == null) {
                consider(source, soldiers, best, distances);
            } else {
                Cell home = cell(source);
                // Search home first so a full shortlist can tighten the bound immediately.
                consider(source, grid.get(home), best, distances);
                double minX = (double) home.x * width, minZ = (double) home.z * width;
                for (int x = -1; x <= 1; x++) {
                    double dx = axisGap(x, source.x(), minX);
                    for (int z = -1; z <= 1; z++) {
                        if (x == 0 && z == 0) continue;
                        double dz = axisGap(z, source.z(), minZ);
                        double limit = best[count - 1] == null ? radiusSquared : distances[count - 1];
                        // The closest point of the closed X/Z cell bounds every 3D distance.
                        // Equality can still replace the last candidate by UUID.
                        if (dx * dx + dz * dz > limit) continue;
                        var bucket = grid.get(new Cell(home.x + x, home.z + z));
                        if (bucket != null) consider(source, bucket, best, distances);
                    }
                }
            }
            for (var candidate : best) {
                if (candidate != null) found.add(new Decision(source, candidate, radiusSquared));
            }
        }
        return List.copyOf(found);
    }

    private double axisGap(int offset, double position, double lower) {
        if (offset == 0) return 0;
        return position - (offset < 0 ? lower : lower + width);
    }

    private void consider(Soldier source, List<Soldier> bucket, Soldier[] best, double[] distances) {
        for (var candidate : bucket) {
            if (candidate.team() == source.team()) continue;
            double d = source.distanceSquared(candidate);
            if (d > radiusSquared) continue;
            int at = 0;
            while (at < count && best[at] != null && (distances[at] < d ||
                    (distances[at] == d && best[at].id().compareTo(candidate.id()) < 0))) at++;
            if (at == count) continue;
            for (int j = count - 1; j > at; j--) {
                best[j] = best[j-1];
                distances[j] = distances[j-1];
            }
            best[at] = candidate;
            distances[at] = d;
        }
    }
}
