package org.brokenaccord.griddeployment;

import static org.brokenaccord.battlefield.BattlefieldPlan.Team.EDC;
import static org.brokenaccord.battlefield.BattlefieldPlan.Team.NATO;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.brokenaccord.editorpreview.EditorPreviewService.Roster;
import org.brokenaccord.editorpreview.EditorPreviewService.Terrain;
import org.brokenaccord.griddeployment.GridDeployment.Batch;
import org.brokenaccord.griddeployment.GridDeployment.Front;
import org.brokenaccord.griddeployment.GridDeployment.Slot;
import org.junit.jupiter.api.Test;

class GridDeploymentTest {
    private static final String DIM = "minecraft:overworld";
    private static final Bounds WORLD = Bounds.fromWorld(-200, -200, 200, 200, -64, 320);
    private static final BattlefieldPlan PLAN =
            BattlefieldPlan.checkpointToVillage(DIM, new Point(-30, 64, -16), Facing.EAST);
    private static final Roster SMALL = new Roster(1, 1, Optional.empty());
    private static final Front START = front(0, SMALL);
    private static final Slot N = new Slot(NATO, 0);
    private static final Slot E = new Slot(EDC, 0);
    private static final Sample CLEAR = new Sample(true, true, true, true, true, true);
    private static final Sample OCCUPIED = new Sample(true, true, true, true, false, true);
    private static final Sample BLOCKED = new Sample(true, true, false, true, true, true);

    private final GridDeployment adapter = new GridDeployment(-1);
    private final Map<Point, Sample> cells = new HashMap<>();
    private long generation;

    private static Front front(int sector, Roster roster) {
        return new Front(sector, PLAN, DIM, WORLD, sector, roster);
    }

    private static Point up(Point p, int dy) {
        return new Point(p.x(), p.y() + dy, p.z());
    }

    private static List<Point> grid(Front live, Team team) {
        return live.plan().grid(live.sector(), team);
    }

    private void fill(Front live) {
        for (Team team : Team.values())
            for (Point p : grid(live, team)) cells.put(p, CLEAR);
    }

    private Terrain observe() {
        return new Terrain(++generation, cells);
    }

    private Point claim(Batch batch, Front live, Slot slot) {
        return adapter.claim(batch, live, slot, observe()).orElseThrow();
    }

    @Test void minimumBotsOnlyUsesBothAuthoredOffsetsAndActualHeights() {
        var sector = new Sector("Bridge", new Point(0, 64, 0), Facing.NORTH, 4,
                new Deployment(2, 5, 3, 1, 1), new Deployment(9, -7, -2, 1, 1));
        var plan = new BattlefieldPlan("Offsets", DIM, WORLD, List.of(sector));
        var live = new Front(0, plan, DIM, WORLD, 0, SMALL);
        var nato = new Point(5, 66, 6);
        var edc = new Point(-7, 66, -13);
        cells.put(nato, CLEAR);
        cells.put(edc, CLEAR);
        var batch = adapter.initial(live, observe()).orElseThrow();
        assertEquals(List.of(N, E), batch.slots());
        assertEquals(nato, claim(batch, live, N));
        assertEquals(edc, claim(batch, live, E));
    }

    @Test void maximumRostersUse65DistinctColumnsOnEachFrontWithEitherPlayer() {
        record Column(int x, int z) {}
        for (Team player : Team.values()) {
            var match = new GridDeployment(-1);
            for (int sector = 0; sector < 2; sector++) {
                var live = front(sector, new Roster(32, 32, Optional.of(player)));
                fill(live);
                var batch = match.initial(live, observe()).orElseThrow();
                assertEquals(65, batch.slots().size());
                assertTrue(batch.slots().contains(Slot.player(player)));
                var used = new HashSet<Column>();
                for (Slot slot : batch.slots()) {
                    var feet = match.claim(batch, live, slot, observe()).orElseThrow();
                    assertTrue(grid(live, slot.team()).contains(feet));
                    assertTrue(used.add(new Column(feet.x(), feet.z())));
                    cells.put(feet, OCCUPIED);
                }
                assertEquals(65, used.size());
            }
        }
    }

    @Test void asymmetricRosterSkipsBlockedAndUnknownCellsInGridOrder() {
        var live = front(1, new Roster(1, 3, Optional.of(EDC)));
        var defenders = grid(live, EDC);
        cells.put(grid(live, NATO).getLast(), CLEAR);
        cells.put(defenders.getFirst(), BLOCKED);
        cells.put(defenders.get(2), OCCUPIED);
        for (int i : List.of(3, 8, 9, 34)) cells.put(defenders.get(i), CLEAR);
        var batch = adapter.initial(live, observe()).orElseThrow();
        assertEquals(5, batch.slots().size());
        assertEquals(defenders.get(34), claim(batch, live, new Slot(EDC, 2)));
        assertEquals(defenders.get(3), claim(batch, live, Slot.player(EDC)));
        assertEquals(defenders.get(8), claim(batch, live, E));
    }

    @Test void multipleHeightsCannotSupplyTwoSlotsOrBorrowAdjacentCells() {
        var live = front(0, new Roster(1, 1, Optional.of(NATO)));
        var p = grid(live, NATO).getFirst();
        cells.put(grid(live, EDC).getFirst(), CLEAR);
        cells.put(up(p, 1), CLEAR);
        cells.put(up(p, -3), CLEAR);
        cells.put(new Point(p.x() + 1, p.y(), p.z()), CLEAR);
        cells.put(up(grid(live, NATO).get(1), 5), CLEAR);
        assertTrue(adapter.initial(live, observe()).isEmpty());
        cells.put(grid(live, NATO).get(1), CLEAR);
        var batch = adapter.initial(live, observe()).orElseThrow();
        assertEquals(up(p, 1), claim(batch, live, Slot.player(NATO)));
        assertEquals(grid(live, NATO).get(1), claim(batch, live, N));
    }

    @Test void shortDefenderGridRejectsWholeInitialRosterIncludingPlayer() {
        var live = front(0, new Roster(32, 32, Optional.of(EDC)));
        fill(live);
        for (Point p : grid(live, EDC).subList(32, 35)) cells.remove(p);
        assertTrue(adapter.initial(live, observe()).isEmpty());
        cells.put(grid(live, EDC).getLast(), CLEAR);
        assertTrue(adapter.initial(live, observe()).isPresent());
    }

    @Test void mixedReplacementWaveUsesOnlyDueSlotsAndKeepsPlayerSpace() {
        var live = front(1, new Roster(32, 32, Optional.of(NATO)));
        var attackers = grid(live, NATO);
        var defenders = grid(live, EDC);
        var casualty = new Slot(NATO, 31);
        cells.put(attackers.get(0), OCCUPIED);
        cells.put(attackers.get(1), CLEAR);
        cells.put(defenders.get(4), CLEAR);
        var due = List.of(E, casualty);
        assertTrue(adapter.wave(live, due, observe()).isEmpty());
        cells.put(attackers.get(2), CLEAR);
        var batch = adapter.wave(live, due, observe()).orElseThrow();
        assertEquals(due, batch.slots());
        assertEquals(attackers.get(2), claim(batch, live, casualty));
        cells.put(attackers.get(2), OCCUPIED);
        assertEquals(defenders.get(4), claim(batch, live, E));
    }

    @Test void playerCanRedeployAloneOrAlongsideBotsOnEitherSide() {
        for (Team team : Team.values()) {
            var match = new GridDeployment(-1);
            var live = front(0, new Roster(1, 1, Optional.of(team)));
            var player = Slot.player(team);
            var bot = new Slot(team, 0);
            var grid = grid(live, team);
            cells.clear();
            cells.put(grid.get(1), CLEAR);
            var solo = match.wave(live, List.of(player), observe()).orElseThrow();
            assertEquals(grid.get(1), match.claim(solo, live, player, observe()).orElseThrow());
            cells.put(grid.get(1), OCCUPIED);
            cells.put(grid.get(2), CLEAR);
            cells.put(grid.get(4), CLEAR);
            var wave = match.wave(live, List.of(bot, player), observe()).orElseThrow();
            assertEquals(grid.get(4), match.claim(wave, live, bot, observe()).orElseThrow());
            assertEquals(grid.get(2), match.claim(wave, live, player, observe()).orElseThrow());
        }
    }

    @Test void dueSideDoesNotRequireIdleSideOrInactiveSector() {
        var live = front(1, new Roster(1, 1, Optional.of(NATO)));
        var feet = grid(live, EDC).getLast();
        cells.put(feet, CLEAR);
        var batch = adapter.wave(live, List.of(E), observe()).orElseThrow();
        assertEquals(feet, claim(batch, live, E));
    }

    @Test void lostPlayerHoldAbortsBotOnlyWave() {
        var live = front(1, new Roster(1, 1, Optional.of(EDC)));
        fill(live);
        var batch = adapter.wave(live, List.of(E), observe()).orElseThrow();
        cells.put(grid(live, EDC).getFirst(), OCCUPIED);
        assertTrue(adapter.claim(batch, live, E, observe()).isEmpty());
        assertTrue(adapter.claim(batch, live, Slot.player(EDC), observe()).isEmpty());
    }

    @Test void changedOccupancyRejectsWholeBatchAndNewWaveFindsSpare() {
        fill(START);
        var batch = adapter.initial(START, observe()).orElseThrow();
        var defenders = grid(START, EDC);
        cells.put(defenders.getFirst(), OCCUPIED);
        assertTrue(adapter.claim(batch, START, N, observe()).isEmpty());
        assertTrue(adapter.claim(batch, START, E, observe()).isEmpty());
        var retry = adapter.wave(START, List.of(E), observe()).orElseThrow();
        assertEquals(defenders.get(1), claim(retry, START, E));
    }

    @Test void missingObservationBetweenPlacementsCannotBeRetriedOnSameBatch() {
        fill(START);
        var batch = adapter.initial(START, observe()).orElseThrow();
        cells.put(claim(batch, START, E), OCCUPIED);
        var p = grid(START, NATO).getFirst();
        cells.remove(p);
        assertTrue(adapter.claim(batch, START, N, observe()).isEmpty());
        cells.put(p, CLEAR);
        assertTrue(adapter.claim(batch, START, N, observe()).isEmpty());
    }

    @Test void everySafetyFlagIsRequiredEvenWithAnotherClearHeight() {
        var p = grid(START, NATO).getFirst();
        for (Sample unsafe : List.of(new Sample(false, true, true, true, true, true),
                new Sample(true, false, true, true, true, true), BLOCKED,
                new Sample(true, true, true, false, true, true), OCCUPIED,
                new Sample(true, true, true, true, true, false))) {
            cells.put(p, CLEAR);
            cells.put(up(p, 4), CLEAR);
            var batch = adapter.wave(START, List.of(N), observe()).orElseThrow();
            cells.put(p, unsafe);
            assertTrue(adapter.claim(batch, START, N, observe()).isEmpty());
        }
    }

    @Test void staleAndRepeatedObservationsFailEvenAcrossFailedReservations() {
        fill(START);
        var prior = observe();
        var match = new GridDeployment(prior.generation());
        assertTrue(match.initial(START, prior).isEmpty());
        var sampled = observe();
        var batch = match.initial(START, sampled).orElseThrow();
        assertTrue(match.claim(batch, START, N, sampled).isEmpty());
        assertTrue(match.claim(batch, START, N, observe()).isEmpty());
        cells.clear();
        var shortPass = observe();
        assertTrue(match.initial(START, shortPass).isEmpty());
        fill(START);
        assertTrue(match.initial(START, new Terrain(shortPass.generation(), cells)).isEmpty());
        assertTrue(match.initial(START, prior).isEmpty());
        assertTrue(match.initial(START, null).isEmpty());
        assertTrue(match.initial(START, observe()).isPresent());
    }

    @Test void sameRecheckCannotServeTwoPlacements() {
        fill(START);
        var batch = adapter.initial(START, observe()).orElseThrow();
        var fresh = observe();
        assertTrue(adapter.claim(batch, START, E, fresh).isPresent());
        assertTrue(adapter.claim(batch, START, N, fresh).isEmpty());
        assertTrue(adapter.claim(batch, START, N, observe()).isEmpty());
    }

    @Test void frontChangeInvalidatesOldWaveAndPreventsRevisionRollback() {
        var next = front(1, SMALL);
        fill(START);
        fill(next);
        var batch = adapter.wave(START, List.of(N), observe()).orElseThrow();
        assertTrue(adapter.claim(batch, next, N, observe()).isEmpty());
        assertTrue(adapter.wave(START, List.of(N), observe()).isEmpty());
        var retry = adapter.wave(next, List.of(N), observe()).orElseThrow();
        assertEquals(grid(next, NATO).getFirst(), claim(retry, next, N));
    }

    @Test void planRosterRevisionDimensionAndExactBoundsBindClaims() {
        fill(START);
        var wider = Bounds.fromWorld(-201, -200, 200, 200, -64, 320);
        var renamed = new BattlefieldPlan("Changed", DIM, PLAN.bounds(), PLAN.sectors());
        for (Front changed : List.of(new Front(0, renamed, DIM, WORLD, 0, SMALL),
                front(0, new Roster(1, 1, Optional.of(NATO))),
                new Front(1, PLAN, DIM, WORLD, 0, SMALL),
                new Front(0, PLAN, "minecraft:the_end", WORLD, 0, SMALL),
                new Front(0, PLAN, DIM, wider, 0, SMALL))) {
            var match = new GridDeployment(-1);
            var batch = match.initial(START, observe()).orElseThrow();
            assertTrue(match.claim(batch, changed, N, observe()).isEmpty());
            assertTrue(match.claim(batch, START, N, observe()).isEmpty());
        }
    }

    @Test void invalidPlanWorldOrSectorNeverYieldsBatch() {
        fill(START);
        var invalid = new BattlefieldPlan("", DIM, PLAN.bounds(), PLAN.sectors());
        var smaller = Bounds.fromWorld(-10, -10, 10, 10, -64, 320);
        for (Front bad : List.of(new Front(0, invalid, DIM, WORLD, 0, SMALL),
                new Front(0, PLAN, DIM, smaller, 0, SMALL),
                new Front(0, PLAN, "minecraft:the_end", WORLD, 0, SMALL),
                front(-1, SMALL), front(2, SMALL))) {
            assertTrue(new GridDeployment(-1).initial(bad, observe()).isEmpty());
        }
    }

    @Test void waveRejectsInvalidDuplicateOrUnauthorizedSlots() {
        fill(START);
        assertTrue(adapter.wave(START, List.of(), observe()).isEmpty());
        assertTrue(adapter.wave(START, List.of(E, E), observe()).isEmpty());
        for (Slot invalid : List.of(new Slot(NATO, 1), new Slot(EDC, -2),
                new Slot(null, 0), Slot.player(NATO), Slot.player(EDC)))
            assertTrue(adapter.wave(START, List.of(invalid), observe()).isEmpty());
        var live = front(1, new Roster(1, 1, Optional.of(NATO)));
        fill(live);
        assertTrue(adapter.wave(live, List.of(Slot.player(EDC)), observe()).isEmpty());
        var batch = adapter.wave(live, List.of(N), observe()).orElseThrow();
        assertTrue(adapter.claim(batch, live, Slot.player(NATO), observe()).isEmpty());
    }

    @Test void supersededCancelledAndDuplicateClaimsStaySpent() {
        fill(START);
        var first = adapter.initial(START, observe()).orElseThrow();
        var second = adapter.initial(START, observe()).orElseThrow();
        assertTrue(adapter.claim(first, START, N, observe()).isEmpty());
        claim(second, START, N);
        assertTrue(adapter.claim(second, START, N, observe()).isEmpty());
        assertTrue(adapter.claim(second, START, E, observe()).isEmpty());
        var third = adapter.initial(START, observe()).orElseThrow();
        adapter.cancel();
        assertTrue(adapter.claim(third, START, N, observe()).isEmpty());
    }

    @Test void snapshotAndBatchIdentityArePrivateToOneAllocator() {
        fill(START);
        var due = new ArrayList<>(List.of(N));
        var batch = adapter.wave(START, due, observe()).orElseThrow();
        due.clear();
        assertEquals(List.of(N), batch.slots());
        assertThrows(UnsupportedOperationException.class, () -> batch.slots().clear());
        var other = new GridDeployment(-1);
        var foreign = other.wave(START, List.of(N), observe()).orElseThrow();
        assertTrue(adapter.claim(foreign, START, N, observe()).isEmpty());
        assertTrue(other.claim(batch, START, N, observe()).isEmpty());
        assertEquals(grid(START, NATO).getFirst(), claim(batch, START, N));
    }
}
