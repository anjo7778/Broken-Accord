package org.brokenaccord.village;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.village.VillageBlueprint.Building;
import org.brokenaccord.village.VillageBlueprint.Placement;
import org.brokenaccord.village.VillageBlueprint.Route;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VillageBlueprintTest {
    private static final String DIMENSION = "minecraft:overworld";
    /** Feet position on the default superflat surface. */
    private static final Point ORIGIN = new Point(0, -60, 0);
    private static final Bounds WORLD = Bounds.fromWorld(-1000, -1000, 1000, 1000, -64, 320);

    private final VillageBlueprint village = VillageBlueprint.create(DIMENSION, ORIGIN);

    @Test void sameInputsGiveTheSameImmutableBlueprint() {
        var again = VillageBlueprint.create(DIMENSION, ORIGIN);
        assertEquals(village.placements(), again.placements());
        assertEquals(village.plan(), again.plan());
        assertEquals(village.buildings(), again.buildings());
        assertEquals(village.cover(), again.cover());
        assertEquals(village.routes(), again.routes());
        assertThrows(UnsupportedOperationException.class, () -> village.placements().clear());
        assertThrows(UnsupportedOperationException.class, () -> village.buildings().getFirst().entrances().clear());
    }

    @Test void movingTheOriginOnlyTranslatesTheLayout() {
        var moved = VillageBlueprint.create(DIMENSION, new Point(-137, 70, 513));
        var expected = village.placements().stream().map(p -> new Placement(new Point(p.position().x() - 137,
                p.position().y() + 130, p.position().z() + 513), p.material())).toList();
        assertEquals(expected, moved.placements());
    }

    @Test void placementsAreUniqueBoundedAndCoverTheWholeGround() {
        var bounds = village.plan().bounds();
        var seen = new HashSet<Point>();
        for (Placement placement : village.placements()) {
            Point p = placement.position();
            assertTrue(bounds.contains(p), () -> "Outside: " + placement);
            assertTrue(p.y() >= ORIGIN.y() - 1, () -> "Below the ground layer: " + placement);
            assertTrue(seen.add(p), () -> "Duplicate: " + placement);
            assertEquals(placement.material(), village.materialAt(p).orElseThrow());
        }
        assertTrue(village.placements().size() <= VillageBlueprint.MAX_PLACEMENTS);
        for (int x = bounds.min().x(); x <= bounds.max().x(); x++)
            for (int z = bounds.min().z(); z <= bounds.max().z(); z++)
                assertTrue(seen.contains(new Point(x, ORIGIN.y() - 1, z)), "Missing ground at " + x + ", " + z);
        assertTrue(bounds.contains(village.clearance()));
        assertEquals(ORIGIN.y(), village.clearance().min().y());
    }

    @Test void planIsValidMatchesTheObjectivesAndFitsDefaultSuperflat() {
        var plan = village.plan();
        assertTrue(plan.issues().isEmpty(), () -> plan.issues().toString());
        plan.requireFits(DIMENSION, WORLD);
        assertEquals(2, plan.sectors().size());
        assertEquals(ORIGIN, plan.sectors().get(VillageBlueprint.CHECKPOINT).center());
        assertEquals(new Point(48, -60, 0), plan.sectors().get(VillageBlueprint.VILLAGE).center());
        for (var sector : plan.sectors()) {
            assertEquals(Facing.EAST, sector.facing());
            assertTrue(village.standable(sector.center()));
        }
    }

    @Test void rejectsUnsupportedDimensionsAndOrigins() {
        assertThrows(IllegalArgumentException.class, () -> VillageBlueprint.create("Over World", ORIGIN));
        assertThrows(IllegalArgumentException.class,
                () -> VillageBlueprint.create(DIMENSION, new Point(29_999_984, 64, 0)));
        assertThrows(ArithmeticException.class,
                () -> VillageBlueprint.create(DIMENSION, new Point(Integer.MAX_VALUE, 64, 0)));
        var tooLow = VillageBlueprint.create(DIMENSION, new Point(0, -61, 0));
        assertThrows(IllegalArgumentException.class, () -> tooLow.plan().requireFits(DIMENSION, WORLD));
    }

    @Test void everySpawnHasMarginAndOpenSky() {
        for (Point feet : spawns()) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    assertTrue(village.standable(new Point(feet.x() + dx, feet.y(), feet.z() + dz)), feet::toString);
                    for (int y = feet.y(); y <= village.plan().bounds().max().y(); y++)
                        assertTrue(village.materialAt(new Point(feet.x() + dx, y, feet.z() + dz)).isEmpty(),
                                feet::toString);
                }
            }
        }
    }

    @Test void spawnPreviewFitsThirtyTwoBotsAndThePlayerAtNominalPositions() {
        for (int sector = 0; sector < 2; sector++) {
            for (Team side : Team.values()) {
                var preview = new SpawnPreview(village.plan(), DIMENSION, WORLD, sector, side);
                var samples = new HashMap<Point, SpawnPreview.Sample>();
                for (List<Point> column : preview.columns())
                    for (Point feet : column) {
                        boolean clear = village.standable(feet);
                        samples.put(feet, new SpawnPreview.Sample(clear, clear, clear, clear, true, true));
                    }
                var result = preview.inspect(samples);
                assertEquals(SpawnPreview.Status.CLEAR, result.capacity(32, true));
                assertEquals(village.plan().grid(sector, side), result.clearPositions());
            }
        }
    }

    @Test void barriersHideEveryDeploymentFromItsObjectiveCenter() {
        for (int sector = 0; sector < 2; sector++)
            for (Team side : Team.values())
                for (Point feet : village.plan().grid(sector, side))
                    assertTrue(sightBlocked(feet, village.plan().sectors().get(sector).center()), feet::toString);
    }

    @Test void allGroundIsOneConnectedAreaIncludingSpawnsAndInteriors() {
        var reached = flood(ORIGIN, p -> true);
        var bounds = village.plan().bounds();
        for (int x = bounds.min().x(); x <= bounds.max().x(); x++)
            for (int z = bounds.min().z(); z <= bounds.max().z(); z++) {
                var feet = new Point(x, ORIGIN.y(), z);
                if (village.standable(feet)) assertTrue(reached.contains(feet), () -> "Isolated: " + feet);
            }
        assertTrue(reached.containsAll(spawns()));
        for (var sector : village.plan().sectors()) assertTrue(reached.contains(sector.center()));
    }

    @Test void everyBuildingCanBeEnteredFromStreetAndLane() {
        assertEquals(8, village.buildings().size());
        for (Building building : village.buildings()) {
            Bounds volume = building.volume();
            assertEquals(4, building.entrances().size(), building.name());
            assertEquals(Set.of(volume.min().z(), volume.max().z()),
                    new HashSet<>(building.entrances().stream().map(Point::z).toList()), building.name());
            for (Point door : building.entrances())
                for (int dz = -1; dz <= 1; dz++)
                    assertTrue(village.standable(new Point(door.x(), door.y(), door.z() + dz)), building.name());
            // Crossing from one doorway to the other must work without going outside.
            var inside = flood(building.entrances().getFirst(), volume::contains);
            assertTrue(inside.containsAll(building.entrances()), building.name());
        }
    }

    @Test void eachApproachReachesTheVillageWithTheOthersClosed() {
        Point start = village.plan().grid(VillageBlueprint.CHECKPOINT, Team.NATO).getFirst();
        Point goal = village.plan().sectors().get(VillageBlueprint.VILLAGE).center();
        List<Predicate<Point>> corridors = List.of(p -> Math.abs(p.z()) <= 5, p -> p.z() < -5, p -> p.z() > 5);
        for (Predicate<Point> corridor : corridors)
            assertTrue(flood(start, p -> p.x() < 12 || p.x() > 26 || corridor.test(p)).contains(goal));
        assertFalse(flood(start, p -> p.x() < 12 || p.x() > 26).contains(goal), "The cut must separate the areas");
    }

    @Test void publishedRoutesAreWalkableEndToEnd() {
        assertEquals(List.of("Main street", "North lane", "South lane"),
                village.routes().stream().map(Route::name).toList());
        var deployment = village.plan().grid(VillageBlueprint.CHECKPOINT, Team.NATO);
        for (Route route : village.routes()) {
            assertTrue(deployment.contains(route.waypoints().getFirst()), route.name());
            assertEquals(village.plan().sectors().get(VillageBlueprint.VILLAGE).center(), route.waypoints().getLast());
            for (int i = 1; i < route.waypoints().size(); i++)
                for (Point feet : segment(route.waypoints().get(i - 1), route.waypoints().get(i)))
                    assertTrue(village.standable(feet), () -> route.name() + " blocked at " + feet);
        }
    }

    @Test void coverIsSolidAndPresentOnEveryApproach() {
        for (Bounds piece : village.cover())
            for (int x = piece.min().x(); x <= piece.max().x(); x++)
                for (int y = piece.min().y(); y <= piece.max().y(); y++)
                    for (int z = piece.min().z(); z <= piece.max().z(); z++)
                        assertTrue(village.materialAt(new Point(x, y, z)).isPresent(), piece::toString);
        assertTrue(village.cover().stream().anyMatch(c -> c.max().z() <= -16));
        assertTrue(village.cover().stream().anyMatch(c -> c.min().z() >= 16));
        assertTrue(village.cover().stream().anyMatch(c -> c.min().z() >= -6 && c.max().z() <= 6));
    }

    private List<Point> spawns() {
        var points = new ArrayList<Point>();
        for (int sector = 0; sector < 2; sector++)
            for (Team side : Team.values()) points.addAll(village.plan().grid(sector, side));
        return points;
    }

    /** Conservative walk. Four directions, same level, no jumps. */
    private Set<Point> flood(Point start, Predicate<Point> allowed) {
        var reached = new HashSet<Point>();
        var queue = new ArrayDeque<Point>();
        if (village.standable(start) && allowed.test(start)) {
            reached.add(start);
            queue.add(start);
        }
        while (!queue.isEmpty()) {
            Point p = queue.remove();
            for (Point next : List.of(new Point(p.x() + 1, p.y(), p.z()), new Point(p.x() - 1, p.y(), p.z()),
                    new Point(p.x(), p.y(), p.z() + 1), new Point(p.x(), p.y(), p.z() - 1)))
                if (village.standable(next) && allowed.test(next) && reached.add(next)) queue.add(next);
        }
        return reached;
    }

    private static List<Point> segment(Point from, Point to) {
        assertTrue(from.x() == to.x() || from.z() == to.z(), "Route legs must be axis-aligned");
        int dx = Integer.signum(to.x() - from.x()), dz = Integer.signum(to.z() - from.z());
        var points = new ArrayList<Point>(List.of(from));
        while (!points.getLast().equals(to)) {
            Point last = points.getLast();
            points.add(new Point(last.x() + dx, last.y(), last.z() + dz));
        }
        return points;
    }

    /** Samples between block centers at standing eye level, which is the head cell. */
    private boolean sightBlocked(Point from, Point to) {
        int steps = 1000;
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            int x = (int) Math.round(from.x() + (to.x() - from.x()) * t);
            int z = (int) Math.round(from.z() + (to.z() - from.z()) * t);
            if (village.materialAt(new Point(x, from.y() + 1, z)).isPresent()) return true;
        }
        return false;
    }
}
