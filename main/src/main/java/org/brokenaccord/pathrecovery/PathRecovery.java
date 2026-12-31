package org.brokenaccord.pathrecovery;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.infantry.InfantryTactics.Decision;
import org.brokenaccord.infantry.InfantryTactics.Intent;
import org.brokenaccord.infantry.InfantryTactics.Point;
import org.brokenaccord.infantry.InfantryTactics.Scope;

/**
 * Notices a soldier that is not getting anywhere and proposes a nearby waypoint.
 * Each order pass: {@link #observe}, feed {@link Memory#blocked()} to InfantryTactics,
 * then {@link #reroute} and {@link #steer}. InfantryTactics alone decides how often to
 * repath. Main owns sampling and navigation. Results are walking destinations only.
 */
public final class PathRecovery {
    private PathRecovery() {}

    static final int STUCK_TICKS = 40;
    /** Longer silence says nothing about movement, so the stuck window starts again. */
    static final int MAX_GAP_TICKS = 20;
    static final int DETOUR_TICKS = 100;
    static final int MAX_STEPS = 24;
    static final int MAX_TRIED = 4;
    public static final int MAX_CELLS = 2_048;
    private static final double PROGRESS_SQUARED = 1;
    /** Soldier.order stops navigating at this squared distance. Keep both equal. */
    private static final double ARRIVED_SQUARED = 3;
    /** Separates a waypoint from the stuck position and from waypoints already tried. */
    private static final double SPACING_SQUARED = 9;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /**
     * Revision is the snapshot's planRevision. Ordered is the destination actually given
     * to the soldier on the preceding pass, or empty if it was not told to move.
     */
    public record Observation(Scope scope, long revision, long tick, Point position, Optional<Point> ordered) {
        public Observation {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(position);
            Objects.requireNonNull(ordered);
            if (tick < 0) throw new IllegalArgumentException("Negative battle tick");
        }
    }

    /**
     * Feet cells Main has just observed to be safely standable. An absent cell is unknown
     * and never used. Bounds limit the detour, including its floor and headroom.
     */
    public record Terrain(Bounds bounds, Set<BattlefieldPlan.Point> standable) {
        public Terrain {
            Objects.requireNonNull(bounds);
            if (standable.size() > MAX_CELLS) throw new IllegalArgumentException("Terrain sample is too large");
            standable = Set.copyOf(standable);
        }

        private boolean usable(BattlefieldPlan.Point feet) {
            return standable.contains(feet) && bounds.containsStandingColumn(feet);
        }
    }

    public record Detour(BattlefieldPlan.Point cell, long start) {
        public Detour {
            Objects.requireNonNull(cell);
        }

        public Point waypoint() { return center(cell); }
    }

    /** Keep only the latest returned state. The anchor is where the stuck window began. */
    public record Memory(Scope scope, long revision, long tick, Point position, Point anchor, long since,
                         Optional<Detour> detour, List<BattlefieldPlan.Point> tried) {
        public Memory {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(position);
            Objects.requireNonNull(anchor);
            Objects.requireNonNull(detour);
            tried = List.copyOf(tried);
            if (since < 0 || since > tick || detour.isPresent() && detour.get().start > tick)
                throw new IllegalArgumentException("Inconsistent memory ticks");
            if (tried.size() > MAX_TRIED) throw new IllegalArgumentException("Too many tried waypoints");
        }

        /** Use as Snapshot.blocked. Stays true until the soldier moves, arrives or is retasked. */
        public boolean blocked() { return tick - since >= STUCK_TICKS; }

        private Memory with(Optional<Detour> next, List<BattlefieldPlan.Point> attempts) {
            return new Memory(scope, revision, tick, position, anchor, since, next, attempts);
        }
    }

    /**
     * Pass Optional.empty() on deployment or to reset. A new scope or revision also starts
     * over. Ticks increase strictly within a scope, as in InfantryTactics.
     */
    public static Memory observe(Observation now, Optional<Memory> previous) {
        Memory prior = previous.filter(m -> m.scope.equals(now.scope)).orElse(null);
        if (prior != null && now.tick <= prior.tick) throw new IllegalArgumentException("Stale movement pass");
        if (prior == null || prior.revision != now.revision)
            return new Memory(now.scope, now.revision, now.tick, now.position, now.position, now.tick,
                    Optional.empty(), List.of());

        boolean waiting = now.ordered.isEmpty() || arrived(now.position, now.ordered.get());
        boolean restart = waiting || now.tick - prior.tick > MAX_GAP_TICKS
                || progressed(prior.anchor, now.position);
        Optional<Detour> detour = prior.detour.filter(d -> now.tick - d.start < DETOUR_TICKS
                && !arrived(now.position, d.waypoint()));
        return new Memory(now.scope, now.revision, now.tick, now.position,
                restart ? now.position : prior.anchor, restart ? now.tick : prior.since, detour, prior.tried);
    }

    /**
     * Choose a new waypoint when this pass's order asks for a repath. Otherwise, or for an
     * order from another pass, return the same memory. Terrain is read only when repathing.
     * Without a usable alternate the detour ends and the tactical destination stands.
     */
    public static Memory reroute(Memory memory, Decision order, Terrain terrain) {
        if (!samePass(memory, order) || !order.requestRepath()) return memory;
        // A soldier already on the point must not be walked off it.
        if (onPoint(order)) return memory.with(Optional.empty(), memory.tried);

        Optional<BattlefieldPlan.Point> found = alternate(memory, order.destination(), terrain);
        // Forget exhausted attempts, since a jam may have cleared by the next repath.
        if (found.isEmpty()) return memory.with(Optional.empty(), List.of());
        var tried = new ArrayList<>(memory.tried);
        if (tried.size() == MAX_TRIED) tried.removeFirst();
        tried.add(found.get());
        return memory.with(Optional.of(new Detour(found.get(), memory.tick)), tried);
    }

    /** Walking destination for this pass: the active detour, or else the tactical order. */
    public static Point steer(Memory memory, Decision order) {
        if (!samePass(memory, order) || onPoint(order)) return order.destination();
        return memory.detour.map(Detour::waypoint).orElse(order.destination());
    }

    private static boolean samePass(Memory memory, Decision order) {
        return order.memory().scope().equals(memory.scope) && order.memory().tick() == memory.tick;
    }

    private static boolean onPoint(Decision order) {
        return order.intent() == Intent.SECURE || order.intent() == Intent.HOLD;
    }

    /**
     * Closest cell to the goal that connects to the soldier through observed level cells.
     * Breadth-first order settles ties by walking distance, then by side order.
     */
    private static Optional<BattlefieldPlan.Point> alternate(Memory memory, Point goal, Terrain terrain) {
        BattlefieldPlan.Point start = cell(memory.position);
        if (!terrain.usable(start)) return Optional.empty();
        var steps = new HashMap<BattlefieldPlan.Point, Integer>();
        var queue = new ArrayDeque<BattlefieldPlan.Point>();
        steps.put(start, 0);
        queue.add(start);
        BattlefieldPlan.Point best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        while (!queue.isEmpty()) {
            BattlefieldPlan.Point at = queue.remove();
            double distance = squared(center(at), goal);
            if (distance < bestDistance && distance > ARRIVED_SQUARED && spaced(at, start)
                    && memory.tried.stream().allMatch(old -> spaced(at, old))) {
                best = at;
                bestDistance = distance;
            }
            int next = steps.get(at) + 1;
            if (next > MAX_STEPS) continue;
            for (int[] side : SIDES) {
                var neighbor = new BattlefieldPlan.Point(at.x() + side[0], at.y(), at.z() + side[1]);
                if (terrain.usable(neighbor) && steps.putIfAbsent(neighbor, next) == null) queue.add(neighbor);
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean spaced(BattlefieldPlan.Point a, BattlefieldPlan.Point b) {
        return squared(center(a), center(b)) >= SPACING_SQUARED;
    }

    private static boolean arrived(Point position, Point destination) {
        return squared(position, destination) <= ARRIVED_SQUARED;
    }

    /** Horizontal only, so jumping against a wall is not progress. */
    private static boolean progressed(Point from, Point to) {
        double x = to.x() - from.x(), z = to.z() - from.z();
        return x * x + z * z >= PROGRESS_SQUARED;
    }

    private static double squared(Point a, Point b) {
        double x = a.x() - b.x(), y = a.y() - b.y(), z = a.z() - b.z();
        return x * x + y * y + z * z;
    }

    private static BattlefieldPlan.Point cell(Point p) {
        return new BattlefieldPlan.Point((int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z()));
    }

    private static Point center(BattlefieldPlan.Point cell) {
        return new Point(cell.x() + 0.5, cell.y(), cell.z() + 0.5);
    }
}
