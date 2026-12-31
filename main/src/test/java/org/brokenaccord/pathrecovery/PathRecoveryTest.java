package org.brokenaccord.pathrecovery;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.infantry.InfantryTactics;
import org.brokenaccord.infantry.InfantryTactics.Decision;
import org.brokenaccord.infantry.InfantryTactics.Intent;
import org.brokenaccord.infantry.InfantryTactics.Point;
import org.brokenaccord.infantry.InfantryTactics.Role;
import org.brokenaccord.infantry.InfantryTactics.Scope;
import org.brokenaccord.pathrecovery.PathRecovery.Memory;
import org.brokenaccord.pathrecovery.PathRecovery.Observation;
import org.brokenaccord.pathrecovery.PathRecovery.Terrain;
import org.brokenaccord.village.VillageBlueprint;
import org.junit.jupiter.api.Test;

/** Obstacles come from the real village blueprint and orders from the real tactics. */
class PathRecoveryTest {
    private static final int FEET = 64;
    private static final VillageBlueprint VILLAGE =
            VillageBlueprint.create("brokenaccord:test", cell(0, 0));
    private static final Scope SCOPE = new Scope(new UUID(0, 1), 1, new UUID(0, 2), Role.ATTACKER);
    /** Village objective center. */
    private static final Point GOAL = at(48, 0);
    /** Pressed against the west face of the staggered barrier at x 37, z -5 to 0. */
    private static final Point AT_BARRIER = at(36, -2);

    @Test void standingStillUnderOrdersRaisesBlocked() {
        Memory memory = null;
        for (long tick = 0; tick < PathRecovery.STUCK_TICKS; tick += 10) {
            memory = pass(memory, tick, AT_BARRIER, GOAL);
            assertFalse(memory.blocked());
        }
        assertTrue(pass(memory, PathRecovery.STUCK_TICKS, AT_BARRIER, GOAL).blocked());
    }

    @Test void jitterAndJumpingAreNotProgress() {
        Memory memory = pass(null, 0, AT_BARRIER, GOAL);
        for (long tick = 10; tick <= 40; tick += 10) {
            double jitter = tick % 20 == 0 ? 0.4 : -0.4;
            memory = pass(memory, tick, new Point(AT_BARRIER.x(), FEET + 1.2, AT_BARRIER.z() + jitter), GOAL);
        }
        assertTrue(memory.blocked());
    }

    @Test void realMovementClearsBlocked() {
        Memory memory = pass(stuck(AT_BARRIER), 50, at(36, 0), GOAL);
        assertFalse(memory.blocked());
        assertEquals(50, memory.since());
    }

    @Test void arrivedOrUnorderedSoldiersAreNotStuck() {
        Memory arrived = null;
        Memory idle = null;
        for (long tick = 0; tick <= 200; tick += 10) {
            arrived = pass(arrived, tick, at(47, 0), GOAL);
            idle = PathRecovery.observe(new Observation(SCOPE, 1, tick, AT_BARRIER, Optional.empty()),
                    Optional.ofNullable(idle));
            assertFalse(arrived.blocked());
            assertFalse(idle.blocked());
        }
    }

    @Test void missingPassesAreNotEvidenceOfBeingStuck() {
        Memory memory = pass(pass(null, 0, AT_BARRIER, GOAL), 200, AT_BARRIER, GOAL);
        assertFalse(memory.blocked());
        assertEquals(200, memory.since());
    }

    @Test void streetBarrierIsBypassedOnTheObjectiveSide() {
        Memory memory = stuck(AT_BARRIER);
        Decision order = order(memory, null);
        assertTrue(order.requestRepath());

        Memory rerouted = PathRecovery.reroute(memory, order, sample(36, -2, 8));
        assertEquals(cell(44, 0), rerouted.detour().orElseThrow().cell());
        assertEquals(at(44, 0), PathRecovery.steer(rerouted, order));
    }

    @Test void clinicInteriorIsLeftThroughItsStreetDoor() {
        Memory memory = stuck(at(37, -9));
        Memory rerouted = PathRecovery.reroute(memory, order(memory, null), sample(37, -9, 8));
        assertEquals(cell(45, -1), rerouted.detour().orElseThrow().cell());
    }

    @Test void unobservedDoorwayIsNotAssumedOpen() {
        Terrain seen = sample(37, -9, 8);
        Set<BattlefieldPlan.Point> cells = new HashSet<>(seen.standable());
        VILLAGE.buildings().forEach(building -> cells.removeAll(building.entrances()));

        Memory memory = stuck(at(37, -9));
        BattlefieldPlan.Point waypoint = PathRecovery
                .reroute(memory, order(memory, null), new Terrain(seen.bounds(), cells))
                .detour().orElseThrow().cell();
        Bounds clinic = VILLAGE.buildings().stream().filter(b -> b.name().equals("Clinic"))
                .findFirst().orElseThrow().volume();
        assertTrue(clinic.contains(waypoint));
        assertTrue(cells.contains(waypoint));
    }

    @Test void disconnectedCellsAreNeverProposed() {
        Terrain seen = sample(36, -2, 8);
        Set<BattlefieldPlan.Point> cells = new HashSet<>(seen.standable());
        cells.removeIf(p -> p.x() == 38);
        Memory memory = stuck(AT_BARRIER);
        Memory rerouted = PathRecovery.reroute(memory, order(memory, null), new Terrain(seen.bounds(), cells));
        assertEquals(cell(37, 1), rerouted.detour().orElseThrow().cell());
    }

    @Test void waypointStaysInsideSuppliedBounds() {
        Bounds west = new Bounds(new BattlefieldPlan.Point(28, FEET - 1, -10),
                new BattlefieldPlan.Point(36, FEET + 1, 6));
        Memory memory = stuck(AT_BARRIER);
        Memory rerouted = PathRecovery.reroute(memory, order(memory, null),
                new Terrain(west, sample(36, -2, 8).standable()));
        assertEquals(cell(36, 1), rerouted.detour().orElseThrow().cell());
    }

    @Test void withoutAnAlternateTheTacticalOrderStands() {
        Memory memory = stuck(AT_BARRIER);
        Decision order = order(memory, null);
        for (Terrain terrain : List.of(new Terrain(VILLAGE.plan().bounds(), Set.of()), sample(36, -2, 1))) {
            Memory rerouted = PathRecovery.reroute(memory, order, terrain);
            assertTrue(rerouted.detour().isEmpty());
            assertEquals(GOAL, PathRecovery.steer(rerouted, order));
        }
    }

    @Test void tacticsCooldownLimitsWaypointsAndRetriesDiffer() {
        Terrain terrain = sample(36, -2, 8);
        Memory memory = stuck(AT_BARRIER);
        Decision order = order(memory, null);
        memory = PathRecovery.reroute(memory, order, terrain);
        BattlefieldPlan.Point first = memory.detour().orElseThrow().cell();

        memory = pass(memory, 50, AT_BARRIER, PathRecovery.steer(memory, order));
        order = order(memory, order);
        assertTrue(memory.blocked());
        assertFalse(order.requestRepath());
        assertSame(memory, PathRecovery.reroute(memory, order, terrain));
        assertEquals(first, memory.detour().orElseThrow().cell());

        memory = pass(memory, 60, AT_BARRIER, PathRecovery.steer(memory, order));
        order = order(memory, order);
        assertTrue(order.requestRepath());
        memory = PathRecovery.reroute(memory, order, terrain);
        BattlefieldPlan.Point second = memory.detour().orElseThrow().cell();
        assertNotEquals(first, second);
        assertEquals(List.of(first, second), memory.tried());
    }

    @Test void attemptsStayBoundedDuringALongJam() {
        Terrain terrain = sample(36, -2, 8);
        Memory memory = stuck(AT_BARRIER);
        Decision order = order(memory, null);
        for (long tick = 50; tick <= 1_000; tick += 10) {
            memory = PathRecovery.reroute(memory, order, terrain);
            assertTrue(memory.tried().size() <= PathRecovery.MAX_TRIED);
            memory = pass(memory, tick, AT_BARRIER, PathRecovery.steer(memory, order));
            order = order(memory, order);
        }
        assertTrue(memory.blocked());
    }

    @Test void reachingTheWaypointReturnsToTheObjective() {
        Memory memory = detouring();
        memory = pass(memory, 50, at(43, 0), at(44, 0));
        assertFalse(memory.blocked());
        assertTrue(memory.detour().isEmpty());
        assertEquals(List.of(cell(44, 0)), memory.tried());
        assertEquals(GOAL, PathRecovery.steer(memory, order(memory, null)));
    }

    @Test void detourSurvivesProgressButExpires() {
        Memory memory = detouring();
        for (long tick = 50; tick < 40 + PathRecovery.DETOUR_TICKS; tick += 10) {
            memory = pass(memory, tick, at(tick % 20 == 0 ? 30 : 33, 0), at(44, 0));
            assertFalse(memory.blocked());
            assertEquals(at(44, 0), PathRecovery.steer(memory, order(memory, null)));
        }
        memory = pass(memory, 40 + PathRecovery.DETOUR_TICKS, at(30, 0), at(44, 0));
        assertTrue(memory.detour().isEmpty());
    }

    @Test void newRevisionSectorOrResetStartsOver() {
        Memory old = detouring();
        Scope nextSector = new Scope(SCOPE.match(), 2, SCOPE.soldier(), SCOPE.role());
        for (Memory fresh : List.of(
                PathRecovery.observe(new Observation(SCOPE, 2, 50, AT_BARRIER, Optional.of(GOAL)), Optional.of(old)),
                PathRecovery.observe(new Observation(nextSector, 1, 50, AT_BARRIER, Optional.of(GOAL)), Optional.of(old)),
                PathRecovery.observe(new Observation(SCOPE, 1, 50, AT_BARRIER, Optional.of(GOAL)), Optional.empty()))) {
            assertFalse(fresh.blocked());
            assertTrue(fresh.detour().isEmpty());
            assertTrue(fresh.tried().isEmpty());
        }
    }

    @Test void staleOrderCannotChangeTheWaypoint() {
        Memory memory = stuck(AT_BARRIER);
        Decision stale = order(memory, null);
        assertTrue(stale.requestRepath());
        Memory later = pass(PathRecovery.reroute(memory, stale, sample(36, -2, 8)), 50, AT_BARRIER, at(44, 0));

        assertSame(later, PathRecovery.reroute(later, stale, sample(36, -2, 8)));
        assertEquals(stale.destination(), PathRecovery.steer(later, stale));
    }

    @Test void orderFromAnotherSoldierIsIgnored() {
        Memory memory = stuck(AT_BARRIER);
        Scope other = new Scope(SCOPE.match(), SCOPE.sector(), new UUID(0, 3), SCOPE.role());
        Decision foreign = decide(other, memory.tick(), true, false, null);
        assertTrue(foreign.requestRepath());
        assertSame(memory, PathRecovery.reroute(memory, foreign, sample(36, -2, 8)));
    }

    @Test void repeatedOrOlderPassIsRejected() {
        Memory memory = stuck(AT_BARRIER);
        assertThrows(IllegalArgumentException.class, () -> pass(memory, memory.tick(), AT_BARRIER, GOAL));
        assertThrows(IllegalArgumentException.class, () -> pass(memory, 10, AT_BARRIER, GOAL));
    }

    @Test void soldierOnThePointIsNotWalkedOffIt() {
        Memory memory = stuck(at(44, 0));
        Decision order = decide(SCOPE, memory.tick(), memory.blocked(), true, null);
        assertEquals(Intent.SECURE, order.intent());
        assertTrue(order.requestRepath());
        Memory rerouted = PathRecovery.reroute(memory, order, sample(44, 0, 8));
        assertTrue(rerouted.detour().isEmpty());
        assertEquals(order.destination(), PathRecovery.steer(rerouted, order));
    }

    @Test void terrainSampleIsCappedAndCopied() {
        Set<BattlefieldPlan.Point> cells = new HashSet<>();
        for (int i = 0; i < PathRecovery.MAX_CELLS; i++) cells.add(cell(i, 0));
        Terrain terrain = new Terrain(VILLAGE.plan().bounds(), cells);
        cells.add(cell(-1, 0));
        assertEquals(PathRecovery.MAX_CELLS, terrain.standable().size());
        assertThrows(IllegalArgumentException.class, () -> new Terrain(VILLAGE.plan().bounds(), cells));
    }

    private static Memory detouring() {
        Memory memory = stuck(AT_BARRIER);
        return PathRecovery.reroute(memory, order(memory, null), sample(36, -2, 8));
    }

    /** Blocked at tick 40 after five passes without movement. */
    private static Memory stuck(Point position) {
        Memory memory = null;
        for (long tick = 0; tick <= PathRecovery.STUCK_TICKS; tick += 10) memory = pass(memory, tick, position, GOAL);
        assertTrue(memory.blocked());
        return memory;
    }

    private static Memory pass(Memory previous, long tick, Point position, Point ordered) {
        return PathRecovery.observe(new Observation(SCOPE, 1, tick, position, Optional.of(ordered)),
                Optional.ofNullable(previous));
    }

    private static Decision order(Memory memory, Decision previous) {
        return decide(memory.scope(), memory.tick(), memory.blocked(), false, previous);
    }

    private static Decision decide(Scope scope, long tick, boolean blocked, boolean onPoint, Decision previous) {
        var objective = new InfantryTactics.Objective(GOAL, GOAL, onPoint, InfantryTactics.Pressure.QUIET, 60, 20);
        var squad = new InfantryTactics.Squad(0, 0, Optional.empty());
        return InfantryTactics.decide(new InfantryTactics.Snapshot(scope, tick, objective, squad, Optional.empty(),
                blocked, 1, Optional.empty()), Optional.ofNullable(previous).map(Decision::memory));
    }

    private static Terrain sample(int x, int z, int radius) {
        Set<BattlefieldPlan.Point> cells = new HashSet<>();
        for (int dx = -radius; dx <= radius; dx++)
            for (int dz = -radius; dz <= radius; dz++) {
                BattlefieldPlan.Point feet = cell(x + dx, z + dz);
                if (VILLAGE.standable(feet)) cells.add(feet);
            }
        return new Terrain(VILLAGE.plan().bounds(), cells);
    }

    private static BattlefieldPlan.Point cell(int x, int z) {
        return new BattlefieldPlan.Point(x, FEET, z);
    }

    private static Point at(int x, int z) {
        return new Point(x + 0.5, FEET, z + 0.5);
    }
}
