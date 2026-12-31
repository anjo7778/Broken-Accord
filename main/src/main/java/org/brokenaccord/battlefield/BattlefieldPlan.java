package org.brokenaccord.battlefield;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable editor value. Incomplete drafts are allowed. Validate before saving
 * and require the current dimension and usable world limits before deployment.
 * Coordinates are block positions at the actor's feet.
 */
public record BattlefieldPlan(String name, String dimension, Bounds bounds, List<Sector> sectors) {
    public static final int MAX_SECTORS = 12;
    public static final int MIN_RADIUS = 3;
    public static final int MAX_RADIUS = 10;
    public static final int CAPTURE_HEIGHT = 4;
    private static final int HORIZONTAL_LIMIT = 29_999_984;

    public BattlefieldPlan {
        Objects.requireNonNull(name);
        Objects.requireNonNull(dimension);
        Objects.requireNonNull(bounds);
        if (sectors.size() > MAX_SECTORS) throw new IllegalArgumentException("Use up to 12 sectors.");
        sectors = List.copyOf(sectors);
    }

    public enum Team { NATO, EDC }
    public enum Facing {
        NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);

        private final int dx, dz;

        Facing(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }

        Point offset(Point origin, int forward, int right, int up) {
            return new Point(Math.addExact(origin.x, dx * forward - dz * right),
                    Math.addExact(origin.y, up), Math.addExact(origin.z, dz * forward + dx * right));
        }
    }

    public record Point(int x, int y, int z) {}

    /** Both corners are inclusive. Use fromWorld for continuous border coordinates. */
    public record Bounds(Point min, Point max) {
        public Bounds {
            Objects.requireNonNull(min);
            Objects.requireNonNull(max);
            if (min.x > max.x || min.y > max.y || min.z > max.z)
                throw new IllegalArgumentException("Minimum bounds must not exceed maximum bounds.");
        }

        /**
         * Retain complete block cells only. Border edges are continuous and the
         * height ceiling is exclusive. A partial edge block cannot host a spawn.
         */
        public static Bounds fromWorld(double minX, double minZ, double maxX, double maxZ,
                                       int minBuildHeight, int maxBuildHeightExclusive) {
            if (maxBuildHeightExclusive <= minBuildHeight)
                throw new IllegalArgumentException("Empty build height range.");
            Point low = new Point(block(Math.ceil(minX)), minBuildHeight, block(Math.ceil(minZ)));
            Point high = new Point(block(Math.floor(maxX) - 1), maxBuildHeightExclusive - 1,
                    block(Math.floor(maxZ) - 1));
            return new Bounds(low, high);
        }

        private static int block(double coordinate) {
            if (!Double.isFinite(coordinate) || coordinate < Integer.MIN_VALUE || coordinate > Integer.MAX_VALUE)
                throw new IllegalArgumentException("Invalid world border coordinate.");
            return (int) coordinate;
        }

        public boolean contains(Point p) {
            return p.x >= min.x && p.x <= max.x && p.y >= min.y && p.y <= max.y
                    && p.z >= min.z && p.z <= max.z;
        }

        public boolean contains(Bounds other) {
            return contains(other.min) && contains(other.max);
        }

        /** Geometric test for floor, feet and head only. Terrain may still be blocked. */
        public boolean containsStandingColumn(Point feet) {
            return covers(feet, 0, 1, 1);
        }

        // Long arithmetic keeps extreme draft coordinates from wrapping into the arena.
        boolean covers(Point p, int radius, int below, int above) {
            return (long) p.x - radius >= min.x && (long) p.x + radius <= max.x
                    && (long) p.z - radius >= min.z && (long) p.z + radius <= max.z
                    && (long) p.y - below >= min.y && (long) p.y + above <= max.y;
        }
    }

    /**
     * Gap beyond the capture edge, signed right and vertical offsets, then grid size.
     * Rows extend away from the objective. Both teams use the NATO advance axis.
     */
    public record Deployment(int gap, int right, int up, int columns, int rows) {
        public static final Deployment DEFAULT = new Deployment(7, 0, 0, 5, 7);

        boolean valid() {
            return gap >= 1 && gap <= 32 && right >= -32 && right <= 32 && up >= -16 && up <= 16
                    && columns >= 1 && columns <= org.brokenaccord.DeploymentLayout.MAX_COLUMNS && columns % 2 == 1
                    && rows >= 1 && rows <= org.brokenaccord.DeploymentLayout.MAX_ROWS;
        }
    }

    public record Sector(String name, Point center, Facing facing, int radius, Deployment nato, Deployment edc) {
        public Sector {
            Objects.requireNonNull(name);
            Objects.requireNonNull(center);
            Objects.requireNonNull(facing);
            Objects.requireNonNull(nato);
            Objects.requireNonNull(edc);
        }

        public Sector(String name, Point center, Facing facing, int radius) {
            this(name, center, facing, radius, Deployment.DEFAULT, Deployment.DEFAULT);
        }

        // Call only after checking center, radius and grid limits.
        private List<Point> grid(Team side) {
            Deployment area = side == Team.NATO ? nato : edc;
            int sign = side == Team.NATO ? -1 : 1;
            var points = new ArrayList<Point>(area.columns * area.rows);
            for (int row = 0; row < area.rows; row++) {
                for (int column = 0; column < area.columns; column++) {
                    int forward = sign * (radius + area.gap + 2 * row);
                    int right = area.right + 2 * (column - area.columns / 2);
                    points.add(facing.offset(center, forward, right, area.up));
                }
            }
            return List.copyOf(points);
        }
    }

    /** Matches Main's existing two-point demo on supplied terrain. Creates no world data. */
    public static BattlefieldPlan checkpointToVillage(String dimension, Point start, Facing facing) {
        Point end = facing.offset(start, 32, 0, 0);
        Point low = new Point(Math.subtractExact(Math.min(start.x, end.x), 32), Math.subtractExact(start.y, 8),
                Math.subtractExact(Math.min(start.z, end.z), 32));
        Point high = new Point(Math.addExact(Math.max(start.x, end.x), 32), Math.addExact(start.y, 8),
                Math.addExact(Math.max(start.z, end.z), 32));
        return new BattlefieldPlan("Checkpoint to village", dimension, new Bounds(low, high), List.of(
                new Sector("Checkpoint", start, facing, 6), new Sector("Village", end, facing, 6)));
    }

    public BattlefieldPlan insert(int index, Sector sector) {
        var copy = new ArrayList<>(sectors);
        copy.add(index, sector);
        return withSectors(copy);
    }

    public BattlefieldPlan replace(int index, Sector sector) {
        var copy = new ArrayList<>(sectors);
        copy.set(index, sector);
        return withSectors(copy);
    }

    public BattlefieldPlan remove(int index) {
        var copy = new ArrayList<>(sectors);
        copy.remove(index);
        return withSectors(copy);
    }

    /** Both indices are zero-based. Destination is the final position. */
    public BattlefieldPlan move(int from, int to) {
        var copy = new ArrayList<>(sectors);
        Sector moved = copy.remove(from);
        copy.add(to, moved);
        return withSectors(copy);
    }

    private BattlefieldPlan withSectors(List<Sector> copy) {
        return new BattlefieldPlan(name, dimension, bounds, copy);
    }

    /** Nominal feet positions for the editor map. They carry no terrain verdict. */
    public List<Point> grid(int sector, Team side) {
        return grid(sector, side, dimension, bounds);
    }

    List<Point> grid(int sector, Team side, String currentDimension, Bounds world) {
        requireFits(currentDimension, world);
        return sectors.get(sector).grid(Objects.requireNonNull(side));
    }

    /** Index -1 identifies a plan-wide issue. */
    public record Issue(int index, String field, String message) {}

    public List<Issue> issues() {
        var problems = new ArrayList<Issue>();
        if (!validName(name)) problems.add(new Issue(-1, "name", "Choose a plan name of 1 to 64 characters."));
        if (dimension.length() > 128 || !dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
            problems.add(new Issue(-1, "dimension", "Use a namespaced dimension ID."));
        if (sectors.isEmpty()) problems.add(new Issue(-1, "sectors", "Add at least one sector."));
        var limits = new Bounds(new Point(-HORIZONTAL_LIMIT, -2048, -HORIZONTAL_LIMIT),
                new Point(HORIZONTAL_LIMIT, 2047, HORIZONTAL_LIMIT));
        if (!limits.contains(bounds)) {
            problems.add(new Issue(-1, "bounds", "Battlefield exceeds supported block coordinates."));
            return List.copyOf(problems);
        }
        for (int i = 0; i < sectors.size(); i++) {
            Sector s = sectors.get(i);
            if (!validName(s.name)) problems.add(new Issue(i, "name", "Choose a sector name of 1 to 64 characters."));
            if (s.radius < MIN_RADIUS || s.radius > MAX_RADIUS) {
                problems.add(new Issue(i, "radius", "Choose a radius from 3 to 10 blocks."));
                continue;
            }
            if (!bounds.covers(s.center, s.radius, CAPTURE_HEIGHT, CAPTURE_HEIGHT)) {
                problems.add(new Issue(i, "center", "Keep the whole capture zone inside the battlefield."));
                continue;
            }
            for (int j = 0; j < i; j++) {
                Sector previous = sectors.get(j);
                if (!bounds.contains(previous.center) || previous.radius < MIN_RADIUS || previous.radius > MAX_RADIUS)
                    continue;
                long x = (long) s.center.x - previous.center.x;
                long z = (long) s.center.z - previous.center.z;
                int distance = s.radius + previous.radius;
                if (x * x + z * z <= distance * distance)
                    problems.add(new Issue(i, "center", "Capture zone touches or overlaps sector " + (j + 1) + "."));
            }
            for (Team side : Team.values()) {
                Deployment area = side == Team.NATO ? s.nato : s.edc;
                if (!area.valid()) {
                    problems.add(new Issue(i, side.name(),
                            "Use gap 1–32, right ±32, up ±16, odd columns 1–29 and rows 1–9."));
                } else if (s.grid(side).stream().anyMatch(p -> !bounds.containsStandingColumn(p))) {
                    problems.add(new Issue(i, side.name(), "Keep the entire grid, floor and headroom inside bounds."));
                }
            }
        }
        return List.copyOf(problems);
    }

    private static boolean validName(String value) {
        return !value.isBlank() && value.length() <= 128 && value.codePointCount(0, value.length()) <= 64
                && value.codePoints().noneMatch(c -> Character.isISOControl(c)
                        || Character.getType(c) == Character.SURROGATE || Character.getType(c) == Character.FORMAT
                        || c == 0x2028 || c == 0x2029);
    }

    public void requireValid() {
        List<Issue> problems = issues();
        if (!problems.isEmpty()) throw new IllegalArgumentException(problems.getFirst().message());
    }

    public void requireFits(String currentDimension, Bounds world) {
        requireValid();
        if (!dimension.equals(currentDimension)) throw new IllegalArgumentException("Open the planned dimension.");
        if (!world.contains(bounds)) throw new IllegalArgumentException("Battlefield exceeds the current world limits.");
    }
}
