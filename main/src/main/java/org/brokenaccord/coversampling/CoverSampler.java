package org.brokenaccord.coversampling;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.cover.CoverSelector;
import org.brokenaccord.cover.CoverSelector.Access;
import org.brokenaccord.cover.CoverSelector.Candidate;
import org.brokenaccord.cover.CoverSelector.Wall;
import org.brokenaccord.cover.CoverSelector.Walls;
import org.brokenaccord.infantry.InfantryTactics;

/**
 * Finds the cover candidates around one soldier that CoverSelector chooses from. Main
 * supplies terrain and path answers, so this class never touches a world.
 *
 * <p>There is deliberately no input for enemies, squadmates or shared budgets. A sample
 * depends only on the soldier's position, its claim and the terrain.
 */
public final class CoverSampler {
    private CoverSampler() {}

    public static final int MAX_PROBES = 1_024;
    public static final int MAX_CHECKS = 8;
    public static final int MAX_SNAPSHOT_CELLS = 32_768;
    /** Floor, feet and head of one cell, then feet and head of its four neighbors. */
    static final int CELL_PROBES = 11;
    /** East, west, south, north, in the order of the Walls components. */
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final Walls OPEN = new Walls(Wall.NONE, Wall.NONE, Wall.NONE, Wall.NONE);

    /**
     * CLEAR has no collision, fluid or hazard. SOLID is a full cube that stops shots and is
     * safe to stand on. Everything else is UNSAFE, including slabs, fences, fluids, fire and
     * magma. It is neither walked through, stood on nor used as a wall.
     */
    public enum Fill { CLEAR, SOLID, UNSAFE }

    /** One block cell as it was at the observed tick. */
    public record Reading(Fill fill, long observed) {
        public Reading {
            Objects.requireNonNull(fill);
            if (observed < 0) throw new IllegalArgumentException("Negative observation");
        }
    }

    /** Return empty for anything not already loaded or not known. Never load a chunk to answer. */
    @FunctionalInterface
    public interface Terrain {
        Optional<Reading> read(Point cell);
    }

    /** Terrain copied beforehand. Absent cells are unknown. */
    public record TerrainSnapshot(Map<Point, Reading> cells) implements Terrain {
        public TerrainSnapshot {
            if (cells.size() > MAX_SNAPSHOT_CELLS) throw new IllegalArgumentException("Terrain snapshot is too large");
            cells = Map.copyOf(cells);
        }

        @Override
        public Optional<Reading> read(Point cell) {
            return Optional.ofNullable(cells.get(cell));
        }
    }

    /** Result of a completed path check. Steps matter only when reachable. */
    public record Walk(boolean reachable, int steps, long observed) {
        public Walk {
            if (steps < 0 || observed < 0) throw new IllegalArgumentException("Negative observation");
        }
    }

    /**
     * A real path check for the sampled soldier. A path that stops short is not reachable.
     * Return empty if no answer was possible, for example while the soldier is airborne.
     */
    @FunctionalInterface
    public interface Paths {
        Optional<Walk> check(Point from, Point to);
    }

    /** Active limits, including floor and headroom, and the capture zone within them. */
    public record Area(Bounds active, Point center, int radius) {
        public Area {
            Objects.requireNonNull(active);
            if (!active.contains(center)) throw new IllegalArgumentException("Objective outside the active bounds");
            if (radius < 1) throw new IllegalArgumentException("Expected a positive radius");
        }

        /** Same rule as Main's Sector.contains, for a soldier in the middle of the cell. */
        boolean onPoint(Point cell) {
            long x = (long) cell.x() - center.x(), y = (long) cell.y() - center.y(), z = (long) cell.z() - center.z();
            return Math.abs(y) <= BattlefieldPlan.CAPTURE_HEIGHT && x * x + z * z <= (long) radius * radius;
        }
    }

    /**
     * Turn counts this soldier's samples and rotates which candidates get a path check.
     * Claim is the cell in the soldier's current cover memory, if any.
     */
    public record Request(InfantryTactics.Point position, long tick, long turn, Optional<Point> claim) {
        public Request {
            Objects.requireNonNull(position);
            Objects.requireNonNull(claim);
            if (tick < 0 || turn < 0) throw new IllegalArgumentException("Negative tick or turn");
        }
    }

    /** Per soldier and sample. The minimum always covers refreshing a claim. */
    public record Limits(int probes, int checks) {
        public static final Limits STANDARD = new Limits(768, 3);

        public Limits {
            if (probes < CELL_PROBES || probes > MAX_PROBES || checks < 1 || checks > MAX_CHECKS)
                throw new IllegalArgumentException("Expected 11-1024 probes and 1-8 path checks");
        }
    }

    /** Candidates go to CoverSelector.Member as they are. The counts are callback calls made. */
    public record Sample(List<Candidate> candidates, int probes, int checks) {
        public Sample {
            candidates = List.copyOf(candidates);
        }
    }

    /**
     * The claim is always examined first. While it stands it is the only candidate, because
     * the selector would not leave it for another. If its state cannot be read it is left
     * out, so the selector keeps relying on the previous observation until that expires.
     */
    public static Sample sample(Request request, Area area, Terrain terrain, Paths paths, Limits limits) {
        return new Search(request, area, terrain, paths, limits).run();
    }

    private record Spot(Point cell, Walls walls) {}

    private static final class Search {
        private final Request request;
        private final Area area;
        private final Terrain terrain;
        private final Paths paths;
        private final Limits limits;
        private final Point start;
        /** Every cell probed so far. A null value means unknown or too old. */
        private final Map<Point, Reading> probed = new HashMap<>();
        private int checks;

        Search(Request request, Area area, Terrain terrain, Paths paths, Limits limits) {
            this.request = request;
            this.area = Objects.requireNonNull(area);
            this.terrain = Objects.requireNonNull(terrain);
            this.paths = Objects.requireNonNull(paths);
            this.limits = limits;
            var at = request.position();
            start = new Point((int) Math.floor(at.x()), (int) Math.floor(at.y()), (int) Math.floor(at.z()));
        }

        Sample run() {
            var candidates = new ArrayList<Candidate>();
            if (request.claim().isPresent()) {
                Optional<Candidate> claim = claim(request.claim().get());
                claim.ifPresent(candidates::add);
                if (claim.isEmpty() || claim.get().access() == Access.REACHABLE) return result(candidates);
            }

            List<Spot> spots = spread(discover(), CoverSelector.MAX_CANDIDATES - candidates.size());
            int left = limits.checks() - checks;
            int first = spots.isEmpty() ? 0 : Math.floorMod(request.turn() * left, spots.size());
            for (int i = 0; i < spots.size(); i++) {
                Spot spot = spots.get(i);
                boolean chosen = Math.floorMod(i - first, spots.size()) < left;
                candidates.add(candidate(spot, chosen ? check(spot.cell) : Optional.empty()));
            }
            return result(candidates);
        }

        private Sample result(List<Candidate> candidates) {
            return new Sample(candidates, probed.size(), checks);
        }

        /** Unreachable once known to be unusable, which ends the claim without delay. */
        private Optional<Candidate> claim(Point cell) {
            if (!area.active().containsStandingColumn(cell)) return Optional.of(lost(cell, request.tick()));
            boolean unknown = false;
            for (int up = -1; up <= 1; up++) {
                Reading reading = read(shift(cell, 0, up, 0));
                if (reading == null) unknown = true;
                else if (reading.fill() != (up < 0 ? Fill.SOLID : Fill.CLEAR))
                    return Optional.of(lost(cell, reading.observed()));
            }
            if (unknown) return Optional.empty();
            Spot spot = new Spot(cell, walls(cell));
            Optional<Walk> walk = check(cell);
            return walk.isEmpty() ? Optional.empty() : Optional.of(candidate(spot, walk));
        }

        private Candidate lost(Point cell, long observed) {
            return new Candidate(cell, observed, Access.UNREACHABLE, 0, OPEN, area.onPoint(cell));
        }

        /** Dated by the oldest observation involved. */
        private Candidate candidate(Spot spot, Optional<Walk> walk) {
            Point cell = spot.cell;
            long observed = walk.map(Walk::observed).orElse(request.tick());
            for (int up = -1; up <= 1; up++) observed = Math.min(observed, observedAt(shift(cell, 0, up, 0)));
            for (int[] side : SIDES)
                for (int up = 0; up <= 1; up++)
                    observed = Math.min(observed, observedAt(shift(cell, side[0], up, side[1])));
            Access access = walk.map(w -> w.reachable() ? Access.REACHABLE : Access.UNREACHABLE).orElse(Access.UNKNOWN);
            int steps = walk.filter(Walk::reachable).map(Walk::steps).orElse(0);
            return new Candidate(cell, observed, access, steps, spot.walls, area.onPoint(cell));
        }

        private long observedAt(Point cell) {
            Reading reading = probed.get(cell);
            return reading == null ? request.tick() : reading.observed();
        }

        /** Safe cells with at least one wall, nearest first through observed terrain. */
        private List<Spot> discover() {
            var found = new ArrayList<Spot>();
            var steps = new HashMap<Point, Integer>();
            var queue = new ArrayDeque<Point>();
            steps.put(start, 0);
            queue.add(start);
            while (!queue.isEmpty()) {
                Point at = queue.remove();
                if (stands(at) && !request.claim().equals(Optional.of(at))) {
                    Walls walls = walls(at);
                    if (!walls.equals(OPEN)) found.add(new Spot(at, walls));
                }
                int next = steps.get(at) + 1;
                if (next > CoverSelector.MAX_STEPS) continue;
                for (int[] side : SIDES) {
                    Point neighbor = step(at, side[0], side[1]);
                    if (neighbor != null && steps.putIfAbsent(neighbor, next) == null) queue.add(neighbor);
                }
            }
            return found;
        }

        /** The neighboring cell a soldier can walk to, at most one block up or down, or null. */
        private Point step(Point at, int dx, int dz) {
            Point level = shift(at, dx, 0, dz);
            Fill feet = fill(level);
            if (feet == Fill.SOLID) {
                Point up = shift(level, 0, 1, 0);
                return stands(up) && fill(shift(at, 0, 2, 0)) == Fill.CLEAR ? up : null;
            }
            if (feet != Fill.CLEAR || fill(shift(level, 0, 1, 0)) != Fill.CLEAR) return null;
            Point down = shift(level, 0, -1, 0);
            Fill floor = fill(down);
            if (floor == Fill.SOLID) return level;
            return floor == Fill.CLEAR && stands(down) ? down : null;
        }

        private boolean stands(Point feet) {
            return fill(shift(feet, 0, -1, 0)) == Fill.SOLID && fill(feet) == Fill.CLEAR
                    && fill(shift(feet, 0, 1, 0)) == Fill.CLEAR;
        }

        private Walls walls(Point feet) {
            var walls = new Wall[SIDES.length];
            for (int i = 0; i < SIDES.length; i++) {
                Point side = shift(feet, SIDES[i][0], 0, SIDES[i][1]);
                if (fill(side) != Fill.SOLID) walls[i] = Wall.NONE;
                else walls[i] = fill(shift(side, 0, 1, 0)) == Fill.SOLID ? Wall.HIGH : Wall.LOW;
            }
            return new Walls(walls[0], walls[1], walls[2], walls[3]);
        }

        private Fill fill(Point cell) {
            Reading reading = read(cell);
            return reading == null ? null : reading.fill();
        }

        /** Null when unknown, too old, over budget or outside the active bounds. */
        private Reading read(Point cell) {
            if (!area.active().contains(cell)) return null;
            if (probed.containsKey(cell)) return probed.get(cell);
            if (probed.size() == limits.probes()) return null;
            Reading reading = terrain.read(cell).filter(r -> fresh(r.observed())).orElse(null);
            probed.put(cell, reading);
            return reading;
        }

        private Optional<Walk> check(Point cell) {
            checks++;
            return paths.check(start, cell).filter(w -> fresh(w.observed()));
        }

        private boolean fresh(long observed) {
            if (observed > request.tick()) throw new IllegalArgumentException("Observation from the future");
            return request.tick() - observed <= CoverSelector.OBSERVATION_TICKS;
        }
    }

    /**
     * Take the nearest spot for each wall side in turn. The threat direction is not known
     * here, so the size cap and the few path checks must not all go to one side.
     */
    private static List<Spot> spread(List<Spot> found, int room) {
        List<Iterator<Spot>> sides = List.of(
                facing(found, w -> w.east() != Wall.NONE), facing(found, w -> w.west() != Wall.NONE),
                facing(found, w -> w.south() != Wall.NONE), facing(found, w -> w.north() != Wall.NONE));
        var order = new LinkedHashSet<Spot>();
        // Every spot has a wall, so each round adds at least one until all are taken.
        while (order.size() < Math.min(room, found.size()))
            for (Iterator<Spot> side : sides)
                while (side.hasNext() && !order.add(side.next())) { }
        return order.stream().limit(room).toList();
    }

    private static Iterator<Spot> facing(List<Spot> found, Predicate<Walls> side) {
        return found.stream().filter(s -> side.test(s.walls)).iterator();
    }

    private static Point shift(Point p, int x, int y, int z) {
        return new Point(p.x() + x, p.y() + y, p.z() + z);
    }
}
