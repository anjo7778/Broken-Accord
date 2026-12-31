package org.brokenaccord.spawnreview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import org.brokenaccord.spawnreview.SpawnReview.DeploymentReport;
import org.brokenaccord.spawnreview.SpawnReview.Exit;
import org.brokenaccord.spawnreview.SpawnReview.ExitLanes;
import org.brokenaccord.spawnreview.SpawnReview.Exposure;
import org.brokenaccord.spawnreview.SpawnReview.Finding;
import org.brokenaccord.spawnreview.SpawnReview.Kind;
import org.brokenaccord.spawnreview.SpawnReview.Report;
import org.brokenaccord.spawnreview.SpawnReview.Slot;
import org.brokenaccord.spawnreview.SpawnReview.Zone;
import org.brokenaccord.village.VillageBlueprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class SpawnReviewTest {
    private static final String DIMENSION = "brokenaccord:village";
    private static final Point ORIGIN = new Point(0, 0, 0);
    private static final int EDGE = 40;

    // Actual blueprint

    @Test
    void villageSlotsMatchThePlanAndHaveUsableExits() {
        VillageBlueprint village = village(ORIGIN);
        Report report = SpawnReview.review(village);
        assertEquals(4, report.deployments().size());
        for (DeploymentReport d : report.deployments()) {
            assertEquals(village.plan().grid(d.sector(), d.side()), d.slots().stream().map(Slot::feet).toList());
            assertTrue(d.slots().stream().allMatch(s -> s.standable() && s.steps().isPresent()));
            // The nearer staggered barrier closes five of the nine front lanes.
            assertEquals(lanes(4, 9, 13, 13), d.exits());
        }
    }

    @Test
    void villageBarriersHideDeploymentsFromEachOtherAndTheApproach() {
        for (DeploymentReport d : SpawnReview.review(village(ORIGIN)).deployments()) {
            for (Slot slot : d.slots()) {
                assertFalse(slot.exposedTo(Zone.OPPOSING_SPAWN), slot::toString);
                assertFalse(slot.exposedTo(Zone.OPPOSING_APPROACH), slot::toString);
            }
        }
    }

    @Test
    void villageObjectiveCentersDoNotSeeTheirDeployments() {
        VillageBlueprint village = village(ORIGIN);
        Layout layout = Layout.of(village);
        for (int sector = 0; sector < 2; sector++) {
            Point center = village.plan().sectors().get(sector).center();
            for (Team side : Team.values())
                for (Point slot : village.plan().grid(sector, side))
                    assertFalse(Sight.sees(layout, center, slot), slot::toString);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "0, NATO, -13,  2, -1, -5",
            "0, EDC,   13, -2,  1,  5",
            "1, NATO,  35,  2, 47, -5",
            "1, EDC,   61, -2, 49,  5"})
    void villageStaggerLeavesAGroundLevelGapFromTheObjective(
            int sector, Team side, int slotX, int slotZ, int viewX, int viewZ) {
        VillageBlueprint village = village(ORIGIN);
        var feet = new Point(slotX, 0, slotZ);
        assertTrue(Sight.sees(Layout.of(village), new Point(viewX, 0, viewZ), feet));

        DeploymentReport report = SpawnReview.review(village).deployment(sector, side);
        assertTrue(slot(report, feet).exposedTo(Zone.OBJECTIVE));
        // Any reported concern in the current village comes from its objectives.
        for (Finding finding : report.findings()) {
            assertEquals(Kind.SLOT_EXPOSED, finding.kind());
            assertEquals(Zone.OBJECTIVE, finding.zone().orElseThrow());
        }
    }

    @Test
    void standingOnACheckpointSandbagSeesOverTheBarrier() {
        VillageBlueprint village = village(ORIGIN);
        Layout layout = Layout.of(village);
        var rear = new Point(-25, 0, -4);
        assertFalse(Sight.sees(layout, new Point(-3, 0, -4), rear));
        assertTrue(Sight.sees(layout, new Point(-4, 1, -4), rear));
        assertTrue(slot(SpawnReview.review(layout).deployment(0, Team.NATO), rear).exposedTo(Zone.OBJECTIVE));
    }

    @Test
    void reviewIsRepeatableAndIndependentOfPlacementOrder() {
        Layout layout = Layout.of(village(ORIGIN));
        var shuffled = new ArrayList<>(layout.solids());
        Collections.shuffle(shuffled, new Random(7));
        Report expected = SpawnReview.review(layout);
        assertEquals(expected, SpawnReview.review(layout));
        assertEquals(expected, SpawnReview.review(new Layout(layout.plan(), new LinkedHashSet<>(shuffled))));
    }

    @Test
    void movingTheVillageDoesNotChangeTheVerdict() {
        Report here = SpawnReview.review(village(ORIGIN));
        Report there = SpawnReview.review(village(new Point(1_003, -60, -2_001)));
        for (int i = 0; i < here.deployments().size(); i++) {
            DeploymentReport a = here.deployments().get(i), b = there.deployments().get(i);
            assertEquals(a.exits(), b.exits());
            for (int s = 0; s < a.slots().size(); s++) {
                Slot x = a.slots().get(s), y = b.slots().get(s);
                assertEquals(x.steps(), y.steps());
                assertEquals(x.exposures().stream().map(Exposure::seen).toList(),
                        y.exposures().stream().map(Exposure::seen).toList());
            }
        }
    }

    // Contrasting layouts

    @ParameterizedTest
    @EnumSource(Facing.class)
    void openGroundExposesEverySlotAndLeavesEveryExitOpen(Facing facing) {
        for (DeploymentReport d : SpawnReview.review(flat(facing, Set.of())).deployments()) {
            assertEquals(35, d.slots().size());
            for (Slot slot : d.slots()) {
                // 35 slots, 6 by 13 approach cells and 113 cells within radius six.
                assertEquals(List.of(35, 78, 113), slot.exposures().stream().map(Exposure::viewpoints).toList());
                assertEquals(List.of(35, 78, 113), slot.exposures().stream().map(Exposure::seen).toList());
            }
            assertEquals(lanes(9, 9, 13, 13), d.exits());
            assertEquals(35 * 3, d.findings().size());
        }
    }

    @Test
    void openGroundReportsShortestWalkAndNearestViewpoint() {
        Slot slot = slot(SpawnReview.review(flat(Facing.EAST, Set.of())).deployment(0, Team.NATO),
                new Point(-13, 0, 0));
        assertEquals(OptionalInt.of(7), slot.steps());
        assertEquals(new Point(-6, 0, 0), slot.exposures().get(Zone.OBJECTIVE.ordinal()).nearest().orElseThrow());
        assertEquals(new Point(13, 0, 0), slot.exposures().get(Zone.OPPOSING_SPAWN.ordinal()).nearest().orElseThrow());
    }

    @Test
    void fullWallHidesTheDeploymentButCutsItOff() {
        Report report = SpawnReview.review(flat(Facing.EAST, wall(-10, -EDGE, -10, EDGE, 4)));
        DeploymentReport nato = report.deployment(0, Team.NATO);
        for (Slot slot : nato.slots()) {
            assertTrue(slot.standable());
            assertTrue(slot.steps().isEmpty());
            for (Zone zone : Zone.values()) assertFalse(slot.exposedTo(zone));
        }
        assertEquals(lanes(0, 0, 0, 0), nato.exits());
        assertEquals(35, count(nato, Kind.SLOT_CUT_OFF));
        assertEquals(4, count(nato, Kind.EXIT_OBSTRUCTED));
        assertEquals(1, count(nato, Kind.FEW_EXITS));

        DeploymentReport edc = report.deployment(0, Team.EDC);
        assertEquals(lanes(9, 9, 13, 13), edc.exits());
        for (Slot slot : edc.slots()) {
            assertTrue(slot.steps().isPresent());
            assertFalse(slot.exposedTo(Zone.OPPOSING_SPAWN));
            assertTrue(slot.exposedTo(Zone.OBJECTIVE));
        }
    }

    @Test
    void pocketWithOnlyARearWayOutIsFlaggedEvenThoughItIsReachable() {
        var walls = new HashSet<>(wall(-11, -7, -11, 7, 4));
        walls.addAll(wall(-28, -6, -12, -6, 4));
        walls.addAll(wall(-28, 6, -12, 6, 4));
        DeploymentReport nato = SpawnReview.review(flat(Facing.EAST, walls)).deployment(0, Team.NATO);
        assertTrue(nato.slots().stream().allMatch(s -> s.steps().isPresent()));
        assertEquals(lanes(0, 9, 0, 0), nato.exits());
        assertEquals(0, count(nato, Kind.SLOT_CUT_OFF));
        assertEquals(3, count(nato, Kind.EXIT_OBSTRUCTED));
        assertEquals(1, count(nato, Kind.FEW_EXITS));
    }

    @Test
    void leftAndRightAreSeenFacingTheObjective() {
        var walls = new HashSet<>(wall(-28, -6, -12, -6, 4));
        walls.addAll(wall(12, -6, 28, -6, 4));
        Report report = SpawnReview.review(flat(Facing.EAST, walls));
        assertEquals(lanes(9, 9, 0, 13), report.deployment(0, Team.NATO).exits());
        assertEquals(lanes(9, 9, 13, 0), report.deployment(0, Team.EDC).exits());
    }

    @Test
    void singleOpenLaneIsNotAUsableExit() {
        var walls = new HashSet<>(wall(-11, -4, -11, 4, 4));
        walls.removeAll(wall(-11, 0, -11, 0, 4));
        ExitLanes front = SpawnReview.review(flat(Facing.EAST, walls)).deployment(0, Team.NATO).exits().getFirst();
        assertEquals(new ExitLanes(Exit.FRONT, 9, 1), front);
        assertFalse(front.usable());
    }

    @Test
    void lowWallNeitherHidesNorObstructs() {
        DeploymentReport nato = SpawnReview.review(flat(Facing.EAST, wall(-10, -EDGE, -10, EDGE, 1)))
                .deployment(0, Team.NATO);
        assertEquals(lanes(9, 9, 13, 13), nato.exits());
        for (Slot slot : nato.slots()) {
            assertTrue(slot.steps().isPresent());
            assertEquals(35, slot.exposures().get(Zone.OPPOSING_SPAWN.ordinal()).seen());
        }
    }

    @Test
    void blockedSlotIsReportedWithoutExposureAndIsNotAViewpoint() {
        Report report = SpawnReview.review(flat(Facing.EAST, wall(-13, 0, -13, 0, 2)));
        DeploymentReport nato = report.deployment(0, Team.NATO);
        Slot blocked = slot(nato, new Point(-13, 0, 0));
        assertFalse(blocked.standable());
        assertTrue(blocked.steps().isEmpty());
        assertTrue(blocked.exposures().isEmpty());
        assertEquals(1, count(nato, Kind.SLOT_BLOCKED));
        assertEquals(lanes(8, 9, 13, 13), nato.exits());
        for (Slot slot : report.deployment(0, Team.EDC).slots())
            assertEquals(34, slot.exposures().get(Zone.OPPOSING_SPAWN.ordinal()).viewpoints());
    }

    // Sight and input rules

    @Test
    void sightPassesOneCornerButNotTwoMeetingCorners() {
        var from = new Point(0, 0, 0);
        var to = new Point(3, 0, 3);
        var one = new Point(1, 1, 0);
        var other = new Point(0, 1, 1);
        assertTrue(Sight.clear(flat(Facing.EAST, Set.of(one)), from, to, Sight.EYES));
        assertTrue(Sight.clear(flat(Facing.EAST, Set.of(other)), from, to, Sight.EYES));
        assertFalse(Sight.clear(flat(Facing.EAST, Set.of(one, other)), from, to, Sight.EYES));
    }

    @Test
    void sightStopsAtItsRange() {
        Layout layout = flat(Facing.EAST, Set.of());
        assertTrue(Sight.sees(layout, new Point(-32, 0, 0), new Point(32, 0, 0)));
        assertFalse(Sight.sees(layout, new Point(-32, 0, 0), new Point(33, 0, 0)));
    }

    @Test
    void invalidLayoutsAreRejected() {
        var bounds = new Bounds(new Point(-EDGE, -4, -EDGE), new Point(EDGE, 8, EDGE));
        var empty = new BattlefieldPlan("Empty", DIMENSION, bounds, List.of());
        assertThrows(IllegalArgumentException.class, () -> new Layout(empty, Set.of()));

        var tooMany = new HashSet<Point>();
        for (int i = 0; i <= Layout.MAX_SOLIDS; i++) tooMany.add(new Point(i, 0, 0));
        BattlefieldPlan valid = flat(Facing.EAST, Set.of()).plan();
        assertThrows(IllegalArgumentException.class, () -> new Layout(valid, tooMany));
    }

    private static VillageBlueprint village(Point origin) {
        return VillageBlueprint.create(DIMENSION, origin);
    }

    /** One default sector at the origin on level ground, plus the given solid cells. */
    private static Layout flat(Facing facing, Set<Point> structures) {
        var solids = new HashSet<>(structures);
        for (int z = -EDGE; z <= EDGE; z++)
            for (int x = -EDGE; x <= EDGE; x++) solids.add(new Point(x, -1, z));
        var bounds = new Bounds(new Point(-EDGE, -4, -EDGE), new Point(EDGE, 8, EDGE));
        return new Layout(new BattlefieldPlan("Test field", DIMENSION, bounds,
                List.of(new Sector("Point", ORIGIN, facing, 6))), solids);
    }

    private static Set<Point> wall(int x0, int z0, int x1, int z1, int height) {
        var cells = new HashSet<Point>();
        for (int y = 0; y < height; y++)
            for (int z = z0; z <= z1; z++)
                for (int x = x0; x <= x1; x++) cells.add(new Point(x, y, z));
        return cells;
    }

    private static List<ExitLanes> lanes(int front, int rear, int left, int right) {
        return List.of(new ExitLanes(Exit.FRONT, 9, front), new ExitLanes(Exit.REAR, 9, rear),
                new ExitLanes(Exit.LEFT, 13, left), new ExitLanes(Exit.RIGHT, 13, right));
    }

    private static Slot slot(DeploymentReport report, Point feet) {
        return report.slots().stream().filter(s -> s.feet().equals(feet)).findFirst().orElseThrow();
    }

    private static long count(DeploymentReport report, Kind kind) {
        return report.findings().stream().filter(f -> f.kind() == kind).count();
    }
}
