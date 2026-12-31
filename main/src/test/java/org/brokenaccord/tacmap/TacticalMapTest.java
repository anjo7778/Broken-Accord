package org.brokenaccord.tacmap;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.tacmap.TacticalMap.State;
import org.junit.jupiter.api.Test;

class TacticalMapTest {
    private static final double DELTA = 1e-6;
    private static final MapArea SQUARE = new MapArea(0, 0, 100, 100);
    /** 200 blocks wide and 50 deep. Half a pixel per block with a 37.5 pixel margin above. */
    private static final Bounds WIDE = bounds(-100, -20, 99, 29);

    private static Bounds bounds(int minX, int minZ, int maxX, int maxZ) {
        return new Bounds(new Point(minX, 0, minZ), new Point(maxX, 20, maxZ));
    }

    private static TacticalMap map(Bounds bounds, MapArea area, Sector... sectors) {
        return new TacticalMap(new BattlefieldPlan("Test", "minecraft:overworld", bounds, List.of(sectors)), area);
    }

    private static Sector sector(int x, int z, Facing facing, int radius) {
        return new Sector("Sector", new Point(x, 5, z), facing, radius);
    }

    private static void assertPoint(double x, double y, boolean clipped, MapPoint actual) {
        assertEquals(x, actual.x(), DELTA);
        assertEquals(y, actual.y(), DELTA);
        assertEquals(clipped, actual.clipped());
    }

    @Test
    void wideBattlefieldKeepsOneScaleAndCentersVertically() {
        TacticalMap map = map(WIDE, SQUARE);
        assertEquals(0.5, map.pixelsPerBlock(), DELTA);
        assertPoint(50, 47.5, false, map.project(0, 0));
        assertEquals(new MapArea(0, 37, 100, 63), map.battlefield());
    }

    @Test
    void deepBattlefieldCentersHorizontallyInAnOffsetArea() {
        TacticalMap map = map(bounds(0, -200, 49, -1), new MapArea(10, 20, 110, 120));
        assertEquals(0.5, map.pixelsPerBlock(), DELTA);
        assertPoint(60, 70, false, map.project(25, -100));
    }

    @Test
    void negativeCoordinatesKeepNorthUpAndEastRight() {
        TacticalMap map = map(bounds(-1100, -600, -901, -401), SQUARE);
        MapPoint middle = map.project(-1000, -500);
        assertPoint(50, 50, false, middle);
        assertTrue(map.project(-1000, -550).y() < middle.y());
        assertTrue(map.project(-950, -500).x() > middle.x());
    }

    @Test
    void distantPlayerIsClippedToTheLastPixel() {
        TacticalMap map = map(bounds(-1100, -600, -901, -401), SQUARE);
        var mark = map.player(new LocalPlayer(0, 5, 0, 0)).orElseThrow();
        assertTrue(mark.point().clipped());
        assertEquals(99, mark.point().column());
        assertEquals(99, mark.point().row());
        assertFalse(mark.insideBattlefield());

        var opposite = map.player(new LocalPlayer(-5000, 5, -5000, 0)).orElseThrow().point();
        assertPoint(0, 0, true, opposite);
    }

    @Test
    void playerInTheMarginIsVisibleButOutsideTheBattlefield() {
        var mark = map(WIDE, SQUARE).player(new LocalPlayer(0, 5, -60, 90)).orElseThrow();
        assertPoint(50, 17.5, false, mark.point());
        assertFalse(mark.insideBattlefield());
        assertEquals(270, mark.heading(), DELTA);
    }

    @Test
    void playerOnTheLastBlockIsInside() {
        TacticalMap map = map(WIDE, SQUARE);
        assertTrue(map.player(new LocalPlayer(99.9, 5, 29.9, 0)).orElseThrow().insideBattlefield());
        assertFalse(map.player(new LocalPlayer(100, 5, 0, 0)).orElseThrow().insideBattlefield());
    }

    @Test
    void invalidPositionsNeverReachTheScreen() {
        TacticalMap map = map(WIDE, SQUARE);
        assertTrue(map.player(new LocalPlayer(Double.NaN, 0, 0, 0)).isEmpty());
        assertTrue(map.player(new LocalPlayer(0, 0, Double.POSITIVE_INFINITY, 0)).isEmpty());
        assertTrue(map.player(new LocalPlayer(0, 0, 0, Float.NaN)).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> map.project(Double.NaN, 0));
    }

    @Test
    void captureZoneIsClippedAtTheMapEdge() {
        var mark = map(WIDE, SQUARE, sector(-100, 0, Facing.WEST, 10)).objectives(1).getFirst();
        assertPoint(0.25, 47.75, false, mark.center());
        assertEquals(5, mark.radius(), DELTA);
        assertEquals(Optional.of(new MapArea(0, 42, 6, 53)), mark.zone());
        assertEquals(270, mark.advance(), DELTA);
    }

    @Test
    void draftObjectiveBeyondTheMapHasNoVisibleZone() {
        var mark = map(WIDE, SQUARE, sector(500, 0, Facing.EAST, 10)).objectives(0).getFirst();
        assertTrue(mark.center().clipped());
        assertEquals(99, mark.center().column());
        assertTrue(mark.zone().isEmpty());
    }

    @Test
    void currentSectorSplitsTheRoute() {
        TacticalMap map = map(WIDE, SQUARE, sector(-50, 0, Facing.EAST, 5), sector(0, 0, Facing.EAST, 5),
                sector(50, 0, Facing.EAST, 5));
        assertEquals(List.of(State.TAKEN, State.CURRENT, State.UPCOMING), states(map, 2));
        List<State> none = List.of(State.UPCOMING, State.UPCOMING, State.UPCOMING);
        assertEquals(none, states(map, 0));
        assertEquals(none, states(map, 4));
        assertEquals(List.of(1, 2, 3), map.objectives(2).stream().map(TacticalMap.ObjectiveMark::number).toList());
    }

    private static List<State> states(TacticalMap map, int current) {
        return map.objectives(current).stream().map(TacticalMap.ObjectiveMark::state).toList();
    }

    @Test
    void demoRouteAdvancesUpTheMapWhenFacingNorth() {
        var plan = BattlefieldPlan.checkpointToVillage("minecraft:overworld", new Point(-40, 64, -900), Facing.NORTH);
        var marks = new TacticalMap(plan, new MapArea(6, 6, 126, 86).inset(8)).objectives(1);
        assertEquals(marks.get(0).center().x(), marks.get(1).center().x(), DELTA);
        assertTrue(marks.get(1).center().y() < marks.get(0).center().y());
        assertTrue(marks.stream().noneMatch(mark -> mark.center().clipped()));
    }

    @Test
    void extremeAndSingleBlockBoundsStayFinite() {
        TacticalMap whole = map(bounds(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE),
                SQUARE, sector(0, 0, Facing.NORTH, 3));
        assertPoint(50, 50, false, whole.project(0, 0));
        assertEquals(1, whole.objectives(1).getFirst().zone().orElseThrow().width());

        TacticalMap single = map(bounds(-7, -7, -7, -7), SQUARE);
        assertPoint(50, 50, false, single.project(-6.5, -6.5));
    }

    @Test
    void directionTipFollowsTheHeadingAndStaysInside() {
        TacticalMap map = map(WIDE, SQUARE);
        MapPoint from = map.project(0, 0);
        assertPoint(50, 37.5, false, map.tip(from, 0, 10));
        assertPoint(60, 47.5, false, map.tip(from, 90, 10));
        assertPoint(0, 47.5, true, map.tip(from, 270, 80));
    }

    @Test
    void insetNeverProducesAnEmptyArea() {
        assertEquals(new MapArea(8, 8, 92, 92), SQUARE.inset(8));
        assertEquals(new MapArea(1, 1, 3, 2), new MapArea(0, 0, 4, 3).inset(50));
        assertEquals(SQUARE, SQUARE.inset(-5));
        assertThrows(IllegalArgumentException.class, () -> new MapArea(5, 0, 5, 10));
    }
}
