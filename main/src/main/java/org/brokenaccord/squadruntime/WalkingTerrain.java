package org.brokenaccord.squadruntime;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.cover.CoverSelector;
import org.brokenaccord.coversampling.CoverSampler;
import org.brokenaccord.coversampling.CoverSampler.Fill;
import org.brokenaccord.infantry.InfantryTactics;
import org.brokenaccord.pathrecovery.PathRecovery;
import org.brokenaccord.squadcontroller.SquadController;

/** Read-only block observations shared for one order pass. No entity occupancy or sight input. */
final class WalkingTerrain implements CoverSampler.Terrain {
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int MAX_EXPANDED = 128;
    private static final int RECOVERY_RADIUS = 8;
    private final Bounds bounds;
    private final long tick;
    private final Function<Point, Optional<Fill>> source;
    private final Map<Point, Optional<CoverSampler.Reading>> cells = new HashMap<>();
    private long probes, paths;

    WalkingTerrain(Bounds bounds, long tick, Function<Point, Optional<Fill>> source) {
        this.bounds = bounds;
        this.tick = tick;
        this.source = source;
    }

    long probes() { return probes; }
    long paths() { return paths; }

    @Override public Optional<CoverSampler.Reading> read(Point cell) {
        if (!bounds.contains(cell)) return Optional.empty();
        return cells.computeIfAbsent(cell, p -> {
            probes++;
            return source.apply(p).map(fill -> new CoverSampler.Reading(fill, tick));
        });
    }

    static Point feet(InfantryTactics.Point p) {
        return new Point((int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z()));
    }

    private static Point height(Point p, int dy) {
        return new Point(p.x(), p.y() + dy, p.z());
    }

    private Fill fill(Point p) {
        return read(p).map(CoverSampler.Reading::fill).orElse(null);
    }

    boolean stands(Point p) {
        return bounds.containsStandingColumn(p) && fill(height(p, -1)) == Fill.SOLID
                && fill(p) == Fill.CLEAR && fill(height(p, 1)) == Fill.CLEAR;
    }

    /** Bypass the survey cache when applying orders, since another callback may have changed blocks. */
    boolean stillSafe(Point p) {
        if (!bounds.containsStandingColumn(p)) return false;
        for (int dy = -1; dy <= 1; dy++) {
            probes++;
            if (source.apply(height(p, dy)).orElse(null) != (dy == -1 ? Fill.SOLID : Fill.CLEAR))
                return false;
        }
        return true;
    }

    /** PathRecovery only traverses level edges. Never scan other heights or the whole active area. */
    Optional<SquadController.Ground> recovery(InfantryTactics.Point position) {
        Point start = feet(position);
        if (!stands(start)) return Optional.empty();
        var safe = new HashSet<Point>();
        for (int dx = -RECOVERY_RADIUS; dx <= RECOVERY_RADIUS; dx++) {
            for (int dz = -RECOVERY_RADIUS; dz <= RECOVERY_RADIUS; dz++) {
                Point p = new Point(start.x() + dx, start.y(), start.z() + dz);
                if (stands(p)) safe.add(p);
            }
        }
        return Optional.of(new SquadController.Ground(tick, new PathRecovery.Terrain(bounds, safe)));
    }

    private record Step(Point cell, int walked) {}

    /**
     * Exact, bounded cardinal walk for a ground soldier that fits a 1 x 2 column.
     * A vanilla navigation query can request chunks and reuse the mob's current path.
     * Check only known full floors and two clear blocks, including jump clearance.
     * A failed search through partial data never revokes a previous claim as unreachable.
     */
    Optional<CoverSampler.Walk> walk(Point from, Point to) {
        paths++;
        if (!stands(from) || !stands(to)) return Optional.empty();
        var visited = new HashSet<Point>();
        var queue = new ArrayDeque<Step>();
        visited.add(from);
        queue.add(new Step(from, 0));
        int expanded = 0;
        boolean unknown = false;
        while (!queue.isEmpty()) {
            Step step = queue.remove();
            Point at = step.cell;
            if (at.equals(to)) return Optional.of(new CoverSampler.Walk(true, step.walked, tick));
            if (step.walked == CoverSelector.MAX_STEPS) continue;
            if (++expanded > MAX_EXPANDED) return Optional.empty();
            for (int[] side : SIDES) {
                Point next = new Point(at.x() + side[0], at.y(), at.z() + side[1]);
                int remaining = Math.abs(to.x() - next.x()) + Math.abs(to.z() - next.z());
                if (step.walked + 1 + remaining > CoverSelector.MAX_STEPS) continue;
                Fill foot = fill(next);
                if (foot == null) {
                    unknown = true;
                    continue;
                }
                if (foot == Fill.SOLID) {
                    Fill overhead = fill(height(at, 2));
                    if (overhead == null) unknown = true;
                    if (overhead != Fill.CLEAR) continue;
                    next = height(next, 1);
                } else if (foot == Fill.CLEAR && fill(height(next, -1)) == Fill.CLEAR) {
                    Fill head = fill(height(next, 1));
                    if (head == null) unknown = true;
                    if (head != Fill.CLEAR) continue;
                    next = height(next, -1);
                }
                if (!visited.add(next)) continue;
                if (stands(next)) queue.add(new Step(next, step.walked + 1));
                else if (fill(height(next, -1)) == null || fill(next) == null || fill(height(next, 1)) == null)
                    unknown = true;
            }
        }
        return unknown ? Optional.empty() : Optional.of(new CoverSampler.Walk(false, 0, tick));
    }
}
