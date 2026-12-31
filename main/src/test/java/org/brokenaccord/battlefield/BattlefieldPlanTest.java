package org.brokenaccord.battlefield;

import java.util.ArrayList;
import java.util.List;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BattlefieldPlanTest {
    private static final String DIMENSION = "minecraft:overworld";
    private static final Point ORIGIN = new Point(0, 64, 0);
    private final BattlefieldPlan demo = BattlefieldPlan.checkpointToVillage(DIMENSION, ORIGIN, Facing.EAST);

    @Test void editsNeverRewriteAnExistingRoute() {
        var source = new ArrayList<>(demo.sectors());
        var plan = new BattlefieldPlan("Route", DIMENSION, demo.bounds(), source);
        source.clear();
        var midpoint = new Sector("Bridge", new Point(16, 64, 0), Facing.NORTH, 4);
        var inserted = plan.insert(1, midpoint);
        var edited = inserted.move(1, 0).remove(2).replace(1, demo.sectors().getLast());
        assertEquals(List.of(midpoint, demo.sectors().getLast()), edited.sectors());
        assertEquals(demo.sectors(), plan.sectors());
        assertEquals(midpoint, inserted.sectors().get(1));
        assertTrue(edited.issues().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> plan.sectors().clear());
        assertThrows(IndexOutOfBoundsException.class, () -> plan.move(0, 2));
    }

    @Test void draftsCanBeEmptyButOnlyOneToTwelveSectorsCanBeSaved() {
        var empty = demo.remove(0).remove(0);
        assertThrows(IllegalArgumentException.class, empty::requireValid);
        var bounds = new Bounds(new Point(-50, 40, -50), new Point(410, 90, 50));
        var route = new BattlefieldPlan("Long", DIMENSION, bounds, List.of());
        for (int i = 0; i < 12; i++)
            route = route.insert(i, new Sector("Point " + i, new Point(i * 32, 64, 0), Facing.EAST, 6));
        route.requireValid();
        var full = route;
        assertThrows(IllegalArgumentException.class, () -> full.insert(12, demo.sectors().getFirst()));
    }

    @Test void rejectsTouchingObjectivesAndInvalidRadiiWithFieldLocations() {
        var touching = demo.replace(1, new Sector("West", new Point(12, 64, 0), Facing.WEST, 6));
        assertEquals(1, touching.issues().getFirst().index());
        assertEquals("center", touching.issues().getFirst().field());
        assertFalse(demo.replace(1, demo.sectors().getFirst()).issues().isEmpty());
        for (int r : List.of(2, 11, Integer.MAX_VALUE))
            assertEquals("radius", demo.replace(0, new Sector("A", ORIGIN, Facing.EAST, r)).issues().getFirst().field());
        for (int r : List.of(3, 10)) demo.replace(0, new Sector("A", ORIGIN, Facing.EAST, r)).requireValid();
    }

    @Test void rejectsBadGridsOutsideCaptureAndIntegerOverflow() {
        var far = new Sector("Far", ORIGIN, Facing.EAST, 6, new Deployment(32, 0, 0, 1, 1),
                new Deployment(7, 0, 0, 2, 1));
        assertEquals(List.of("NATO", "EDC"), demo.replace(0, far).issues().stream().map(Issue::field).toList());
        for (Point p : List.of(new Point(-27, 64, 0), new Point(0, 69, 0),
                new Point(Integer.MIN_VALUE, 64, 0), new Point(0, Integer.MAX_VALUE, 0)))
            assertEquals("center", demo.replace(0, new Sector("Edge", p, Facing.EAST, 6)).issues().getFirst().field());
        assertThrows(IllegalArgumentException.class, () -> new Bounds(ORIGIN, new Point(-1, 64, 0)));
        var huge = new Bounds(new Point(Integer.MIN_VALUE, -64, 0), new Point(Integer.MAX_VALUE, 319, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new BattlefieldPlan("Wide", DIMENSION, huge, demo.sectors()).requireValid());
    }

    @Test void worldEdgesExcludePartialBlocksAndTheBuildCeiling() {
        var world = Bounds.fromWorld(-32.75, -32, 65, 33.25, -64, 320);
        assertEquals(new Point(-32, -64, -32), world.min());
        assertEquals(new Point(64, 319, 32), world.max());
        demo.requireFits(DIMENSION, world);
        assertFalse(world.containsStandingColumn(new Point(0, 319, 0)));
        assertTrue(world.containsStandingColumn(new Point(0, 318, 0)));
        var narrowed = Bounds.fromWorld(-32, -32, 64.99, 33, -64, 320);
        assertThrows(IllegalArgumentException.class, () -> demo.requireFits(DIMENSION, narrowed));
        assertEquals(-3, Bounds.fromWorld(-8, -8, -1.5, -1, 0, 10).max().x());
    }

    @Test void rejectsUnusableWorldLimitsBeforePositionSampling() {
        for (double edge : List.of(Double.NaN, Double.POSITIVE_INFINITY, Double.MAX_VALUE))
            assertThrows(IllegalArgumentException.class, () -> Bounds.fromWorld(0, 0, edge, 8, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> Bounds.fromWorld(0.1, 0, 1.9, 8, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> Bounds.fromWorld(0, 0, 8, 8, 0, Integer.MIN_VALUE));
    }

    @Test void worldChecksIncludeBothCornersAndDimension() {
        var bounds = demo.bounds();
        demo.requireFits(DIMENSION, bounds);
        assertTrue(bounds.contains(bounds.min()));
        assertTrue(bounds.contains(bounds.max()));
        assertThrows(IllegalArgumentException.class, () -> demo.requireFits("minecraft:the_nether", bounds));
        var smaller = new Bounds(bounds.min(), new Point(63, 72, 32));
        assertThrows(IllegalArgumentException.class, () -> demo.requireFits(DIMENSION, smaller));
        assertThrows(IllegalArgumentException.class,
                () -> new BattlefieldPlan("Demo", "Over World", bounds, demo.sectors()).requireValid());
    }
}
