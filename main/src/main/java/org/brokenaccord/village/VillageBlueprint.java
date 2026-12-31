package org.brokenaccord.village;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;

/**
 * Original checkpoint-to-village scenario as immutable placement data. Reads and
 * writes no world. NATO always advances east (+x), and the origin is the feet
 * position at the checkpoint objective.
 *
 * <p>Every walkable surface is flush at one level, so no jump or step is needed.
 * Cells of {@link #clearance()} without a placement must be air. Nothing below
 * the ground layer is described. Only Main may apply this to a disposable world.
 */
public final class VillageBlueprint {
    public static final int CHECKPOINT = 0;
    public static final int VILLAGE = 1;
    public static final int MAX_PLACEMENTS = 16_384;

    // Local offsets from the origin. x is forward and z is right of the advance.
    private static final int MIN_X = -36, MAX_X = 84, SIDE = 32;
    // The capture zone needs four blocks below its center. Staying at exactly four
    // lets the default superflat surface (feet at -60, world floor at -64) fit.
    private static final int DEPTH = 4, HEIGHT = 8;
    private static final int VILLAGE_X = 48, RADIUS = 6;
    private static final int WALL_HEIGHT = 4, DOOR_HEIGHT = 2;

    private static final Comparator<Point> ORDER = Comparator.comparingInt(Point::y)
            .thenComparingInt(Point::z).thenComparingInt(Point::x);

    /** Every material is a full, sturdy cube in its default block state. */
    public enum Material {
        GRASS("minecraft:grass_block"),
        ROAD("minecraft:gray_concrete"),
        LANE("minecraft:coarse_dirt"),
        FLOOR("minecraft:spruce_planks"),
        WALL("minecraft:mud_bricks"),
        ROOF("minecraft:dark_oak_planks"),
        LAMP("minecraft:glowstone"),
        BARRIER("minecraft:light_gray_concrete"),
        SANDBAG("minecraft:smooth_sandstone"),
        CRATE("minecraft:oak_planks"),
        HAY("minecraft:hay_block"),
        MASONRY("minecraft:stone_bricks");

        private final String blockId;

        Material(String blockId) {
            this.blockId = blockId;
        }

        /** Suggested vanilla block. The adapter resolves it and must reject unknown IDs. */
        public String blockId() {
            return blockId;
        }
    }

    public record Placement(Point position, Material material) {
        public Placement {
            Objects.requireNonNull(position);
            Objects.requireNonNull(material);
        }
    }

    /** Volume includes walls and roof. Entrances are the feet cells of open doorways. */
    public record Building(String name, Bounds volume, List<Point> entrances) {
        public Building {
            Objects.requireNonNull(name);
            Objects.requireNonNull(volume);
            entrances = List.copyOf(entrances);
        }
    }

    /** Axis-aligned walk from the first NATO deployment to the village objective. */
    public record Route(String name, List<Point> waypoints) {
        public Route {
            Objects.requireNonNull(name);
            waypoints = List.copyOf(waypoints);
        }
    }

    /** Street and lane doors are two cells wide, starting at the given x. */
    private record Shell(String name, int x0, int z0, int x1, int z1, int streetDoor, int laneDoor) {
        boolean covers(int x, int z) {
            return x >= x0 && x <= x1 && z >= z0 && z <= z1;
        }
    }

    private static final List<Shell> SHELLS = List.of(
            new Shell("Guard post", -4, -14, 3, -8, -1, -3),
            new Shell("Inspection shed", -4, 8, 4, 14, 1, -2),
            new Shell("Clinic", 28, -16, 38, -8, 34, 30),
            new Shell("Market hall", 42, -16, 54, -8, 47, 51),
            new Shell("Town house", 58, -16, 68, -8, 61, 65),
            new Shell("Workshop", 28, 8, 36, 16, 30, 33),
            new Shell("Bakery", 40, 8, 50, 16, 44, 47),
            new Shell("School", 54, 8, 68, 16, 57, 64));

    private final Point origin;
    private final BattlefieldPlan plan;
    private final TreeMap<Point, Material> cells = new TreeMap<>(ORDER);
    private final List<Placement> placements;
    private final List<Building> buildings;
    private final List<Bounds> cover;
    private final List<Route> routes;

    /**
     * @param dimension namespaced ID of the disposable flat dimension
     * @param origin feet position at the checkpoint center, one above the flat surface
     * @throws IllegalArgumentException if the plan is outside supported coordinates
     * @throws ArithmeticException if the origin overflows block coordinates
     */
    public static VillageBlueprint create(String dimension, Point origin) {
        return new VillageBlueprint(dimension, origin);
    }

    private VillageBlueprint(String dimension, Point origin) {
        this.origin = Objects.requireNonNull(origin);
        plan = new BattlefieldPlan("Checkpoint to village", dimension,
                new Bounds(at(MIN_X, -DEPTH, -SIDE), at(MAX_X, HEIGHT, SIDE)), List.of(
                new Sector("Checkpoint", origin, Facing.EAST, RADIUS),
                new Sector("Village", at(VILLAGE_X, 0, 0), Facing.EAST, RADIUS)));
        plan.requireValid();

        placeGround();
        buildings = SHELLS.stream().map(this::placeBuilding).toList();
        cover = placeCover();
        routes = List.of(
                route("Main street", -25, 0, -12, 0, -12, 3, -9, 3, -9, -3, -5, -3, -5, 0, 0, 0,
                        6, 0, 6, 3, 9, 3, 9, -3, 13, -3, 13, 0, 36, 0, 36, 3, 38, 3, 38, -3, 41, -3, 41, 0, 48, 0),
                route("North lane", -25, 0, -28, 0, -28, -21, 40, -21, 40, -6, 48, -6, 48, 0),
                route("South lane", -25, 0, -28, 0, -28, 21, 38, 21, 38, 6, 48, 6, 48, 0));
        placements = cells.entrySet().stream().map(e -> new Placement(e.getKey(), e.getValue())).toList();
        requireBoundedAndClear();
    }

    /** Validated two-sector plan. Still call requireFits against the live world. */
    public BattlefieldPlan plan() {
        return plan;
    }

    /** One entry per cell, ordered by y, then z, then x. */
    public List<Placement> placements() {
        return placements;
    }

    public List<Building> buildings() {
        return buildings;
    }

    /** Freestanding cover volumes outside buildings, including tall barriers. */
    public List<Bounds> cover() {
        return cover;
    }

    public List<Route> routes() {
        return routes;
    }

    /** Inclusive volume above ground. Any cell here without a placement must be air. */
    public Bounds clearance() {
        return new Bounds(at(MIN_X, 0, -SIDE), plan.bounds().max());
    }

    /** Empty means air within clearance and undescribed terrain anywhere else. */
    public Optional<Material> materialAt(Point point) {
        return Optional.ofNullable(cells.get(point));
    }

    /** Blueprint geometry only. Live entities, hazards and edits remain unknown. */
    public boolean standable(Point feet) {
        return plan.bounds().containsStandingColumn(feet)
                && cells.containsKey(new Point(feet.x(), feet.y() - 1, feet.z()))
                && !cells.containsKey(feet)
                && !cells.containsKey(new Point(feet.x(), feet.y() + 1, feet.z()));
    }

    private Point at(int x, int y, int z) {
        return new Point(Math.addExact(origin.x(), x), Math.addExact(origin.y(), y), Math.addExact(origin.z(), z));
    }

    private void put(int x, int y, int z, Material material) {
        if (cells.putIfAbsent(at(x, y, z), material) != null)
            throw new IllegalStateException("Overlapping structures at " + x + ", " + y + ", " + z);
    }

    private void placeGround() {
        for (int z = -SIDE; z <= SIDE; z++)
            for (int x = MIN_X; x <= MAX_X; x++) put(x, -1, z, groundAt(x, z));
    }

    private static Material groundAt(int x, int z) {
        for (Shell shell : SHELLS) if (shell.covers(x, z)) return Material.FLOOR;
        int side = Math.abs(z);
        if (side <= 5) return Material.ROAD;
        if (side > 22) return Material.GRASS;
        boolean crossStreet = within(x, -29, -27) || within(x, 75, 77);
        boolean alley = z < 0 ? within(x, 39, 41) || within(x, 55, 57) : within(x, 37, 39) || within(x, 51, 53);
        return side >= 20 || crossStreet || alley ? Material.LANE : Material.GRASS;
    }

    private static boolean within(int value, int low, int high) {
        return value >= low && value <= high;
    }

    private Building placeBuilding(Shell s) {
        var entrances = new ArrayList<Point>();
        int streetSide = Math.min(Math.abs(s.z0), Math.abs(s.z1));
        int midX = Math.floorDiv(s.x0 + s.x1, 2), midZ = Math.floorDiv(s.z0 + s.z1, 2);
        for (int z = s.z0; z <= s.z1; z++) {
            for (int x = s.x0; x <= s.x1; x++) {
                put(x, WALL_HEIGHT, z, x == midX && z == midZ ? Material.LAMP : Material.ROOF);
                boolean facade = z == s.z0 || z == s.z1;
                boolean gable = x == s.x0 || x == s.x1;
                if (!facade && !gable) continue;
                boolean corner = facade && gable;
                int doorX = Math.abs(z) == streetSide ? s.streetDoor : s.laneDoor;
                boolean door = facade && !corner && within(x, doorX, doorX + 1);
                // The sill stays solid, so a window is a firing port and not an entrance.
                boolean window = !corner && !door && (facade ? x - s.x0 : z - s.z0) % 4 == 2;
                if (door) entrances.add(at(x, 0, z));
                for (int y = 0; y < WALL_HEIGHT; y++) {
                    if (door && y < DOOR_HEIGHT || window && y == 1) continue;
                    put(x, y, z, Material.WALL);
                }
            }
        }
        put(midX, 0, midZ, Material.CRATE);
        put(midX + 1, 0, midZ, Material.CRATE);
        return new Building(s.name, new Bounds(at(s.x0, 0, s.z0), at(s.x1, WALL_HEIGHT, s.z1)), entrances);
    }

    private List<Bounds> placeCover() {
        var list = new ArrayList<Bounds>();
        // Paired staggered barriers hide each deployment from its objective center.
        for (int center : new int[]{0, VILLAGE_X}) {
            list.add(block(center - 11, -5, center - 11, 0, 2, Material.BARRIER));
            list.add(block(center - 8, 0, center - 8, 5, 2, Material.BARRIER));
            list.add(block(center + 8, -5, center + 8, 0, 2, Material.BARRIER));
            list.add(block(center + 11, 0, center + 11, 5, 2, Material.BARRIER));
        }
        // Checkpoint gate posts and sandbags.
        list.add(block(0, -6, 0, -6, 4, Material.BARRIER));
        list.add(block(0, 6, 0, 6, 4, Material.BARRIER));
        list.add(block(-3, 3, -2, 3, 1, Material.SANDBAG));
        list.add(block(2, -3, 3, -3, 1, Material.SANDBAG));
        list.add(block(-4, -4, -4, -3, 1, Material.SANDBAG));
        list.add(block(4, 3, 4, 4, 1, Material.SANDBAG));
        // Village square, with a stone trough beside the objective.
        list.add(block(50, -4, 51, -3, 1, Material.MASONRY));
        list.add(block(45, 3, 46, 3, 1, Material.SANDBAG));
        list.add(block(51, 3, 51, 4, 1, Material.SANDBAG));
        list.add(block(44, -4, 44, -3, 1, Material.SANDBAG));
        // Garden walls between rear doors and the flank lanes.
        list.add(block(30, -19, 34, -19, 1, Material.MASONRY));
        list.add(block(58, -19, 63, -19, 1, Material.MASONRY));
        list.add(block(44, 19, 49, 19, 1, Material.MASONRY));
        list.add(block(58, 19, 62, 19, 1, Material.MASONRY));
        // Hay stacks beside the flank lanes and in the open ground.
        list.add(block(-18, -18, -16, -17, 2, Material.HAY));
        list.add(block(4, -25, 6, -24, 2, Material.HAY));
        list.add(block(16, -14, 18, -13, 2, Material.HAY));
        list.add(block(46, -25, 48, -24, 2, Material.HAY));
        list.add(block(-20, 17, -18, 18, 2, Material.HAY));
        list.add(block(8, 24, 10, 25, 2, Material.HAY));
        list.add(block(20, 12, 22, 13, 2, Material.HAY));
        list.add(block(30, 24, 32, 25, 2, Material.HAY));
        // Low walls near the outer staging areas.
        for (int x : new int[]{-30, 78}) {
            list.add(block(x, -11, x, -8, 1, Material.SANDBAG));
            list.add(block(x, 8, x, 11, 1, Material.SANDBAG));
        }
        return List.copyOf(list);
    }

    private Bounds block(int x0, int z0, int x1, int z1, int height, Material material) {
        for (int y = 0; y < height; y++)
            for (int z = z0; z <= z1; z++)
                for (int x = x0; x <= x1; x++) put(x, y, z, material);
        return new Bounds(at(x0, 0, z0), at(x1, height - 1, z1));
    }

    private Route route(String name, int... xz) {
        var points = new ArrayList<Point>();
        for (int i = 0; i < xz.length; i += 2) points.add(at(xz[i], 0, xz[i + 1]));
        return new Route(name, points);
    }

    // Fail construction instead of handing Main a layout that breaks its contract.
    private void requireBoundedAndClear() {
        if (placements.size() > MAX_PLACEMENTS) throw new IllegalStateException("Blueprint exceeds its placement limit.");
        for (Placement placement : placements)
            if (!plan.bounds().contains(placement.position()))
                throw new IllegalStateException("Placement outside the battlefield: " + placement);
        for (int sector = 0; sector < plan.sectors().size(); sector++)
            for (Team side : Team.values())
                for (Point feet : plan.grid(sector, side))
                    for (int dx = -1; dx <= 1; dx++)
                        for (int dz = -1; dz <= 1; dz++)
                            if (!standable(new Point(feet.x() + dx, feet.y(), feet.z() + dz)))
                                throw new IllegalStateException("Obstructed deployment near " + feet);
    }
}
