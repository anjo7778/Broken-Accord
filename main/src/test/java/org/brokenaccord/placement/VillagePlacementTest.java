package org.brokenaccord.placement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.placement.VillagePlacement.Cell;
import org.brokenaccord.placement.VillagePlacement.Context;
import org.brokenaccord.placement.VillagePlacement.Phase;
import org.brokenaccord.placement.VillagePlacement.Snapshot;
import org.brokenaccord.placement.VillagePlacement.Terrain;
import org.brokenaccord.village.VillageBlueprint;
import org.brokenaccord.village.VillageBlueprint.Placement;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VillagePlacementTest {
    private static final UUID SESSION = new UUID(1, 2);
    private static final String DIM = "minecraft:overworld";
    private static final Bounds WORLD = Bounds.fromWorld(-1000, -1000, 1000, 1000, -64, 320);
    private static final Context READY = new Context(SESSION, 7, DIM, WORLD, true, true, true);
    private static final VillageBlueprint VILLAGE = VillageBlueprint.create(DIM, new Point(-137, -60, 513));
    private static final Cell GRASS = new Cell(Terrain.GRASS_BLOCK, false, false);
    private static final Cell AIR = new Cell(Terrain.AIR, false, false);

    private static VillagePlacement start() {
        return new VillagePlacement(VILLAGE, READY, 113);
    }

    private static Map<Point, Cell> clear(VillagePlacement cursor) {
        var cells = new HashMap<Point, Cell>();
        for (Point p : cursor.positions()) cells.put(p, p.y() == -61 ? GRASS : AIR);
        return cells;
    }

    private static List<Placement> advance(VillagePlacement cursor) {
        long tick = 100L + cursor.step();
        return cursor.advance(new Snapshot(READY, tick, cursor.step(), clear(cursor)), READY, tick);
    }

    private static void scan(VillagePlacement cursor) {
        for (int i = 0; i < 77; i++) {
            assertEquals(Phase.SCAN, cursor.phase());
            assertTrue(advance(cursor).isEmpty());
        }
        assertEquals(Phase.PLACE, cursor.phase());
    }

    private static void reject(VillagePlacement cursor, Snapshot sample, Context current, long tick) {
        assertThrows(IllegalStateException.class, () -> cursor.advance(sample, current, tick));
        assertEquals(Phase.ABORTED, cursor.phase());
        assertTrue(cursor.positions().isEmpty());
        assertThrows(IllegalStateException.class, () -> advance(cursor));
    }

    private static void rejectCell(VillagePlacement cursor, Point point, Cell cell) {
        var cells = clear(cursor);
        assertNotNull(cells.put(point, cell));
        reject(cursor, new Snapshot(READY, 500, cursor.step(), cells), READY, 500);
    }

    @Test void requiresDisposableOptInAndWholeAreaLoaded() {
        for (var context : List.of(
                new Context(SESSION, 7, DIM, WORLD, false, true, true),
                new Context(SESSION, 7, DIM, WORLD, true, false, true),
                new Context(SESSION, 7, DIM, WORLD, true, true, false)))
            assertThrows(IllegalArgumentException.class, () -> new VillagePlacement(VILLAGE, context, 1));
    }

    @Test void requiresDimensionAndFullPlanIncludingDepthAndWholeBorderBlocks() {
        Bounds exact = VILLAGE.plan().bounds();
        var edge = Bounds.fromWorld(-172.9, -1000, 1000, 1000, -64, 320);
        var shallow = Bounds.fromWorld(-1000, -1000, 1000, 1000, -63, 320);
        var low = Bounds.fromWorld(-1000, -1000, 1000, 1000, -64, -52);
        for (var context : List.of(
                new Context(SESSION, 7, "minecraft:the_end", WORLD, true, true, true),
                new Context(SESSION, 7, DIM, edge, true, true, true),
                new Context(SESSION, 7, DIM, shallow, true, true, true),
                new Context(SESSION, 7, DIM, low, true, true, true)))
            assertThrows(IllegalArgumentException.class, () -> new VillagePlacement(VILLAGE, context, 1));
        var fits = new Context(SESSION, 7, DIM, exact, true, true, true);
        assertEquals(Phase.SCAN, new VillagePlacement(VILLAGE, fits, 1).phase());
    }

    @Test void capsBatchAndSnapshotBeforeProcessing() {
        for (int size : new int[]{-1, 0, 257, Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class, () -> new VillagePlacement(VILLAGE, READY, size));
        var oversized = clear(start());
        oversized.put(new Point(0, 0, 0), AIR);
        assertThrows(IllegalArgumentException.class, () -> new Snapshot(READY, 0, 0, oversized));
    }

    @Test void scansExactlyFloorAndAllClearanceBeforeIssuingAnything() {
        var cursor = start();
        var seen = new HashSet<Point>();
        for (int i = 0; i < 77; i++) {
            var points = cursor.positions();
            assertEquals(Math.min(1024, 78650 - seen.size()), points.size());
            for (Point point : points) {
                assertTrue(seen.add(point));
                assertTrue(VILLAGE.plan().bounds().contains(point));
                assertTrue(point.y() >= -61);
            }
            assertTrue(advance(cursor).isEmpty());
        }
        assertEquals(78650, seen.size());
        assertEquals(Phase.PLACE, cursor.phase());
    }

    @Test void returnsExactOrderedImmutableBatchesIncludingFinalRemainder() {
        for (int size : new int[]{113, VillagePlacement.MAX_BATCH}) {
            var cursor = new VillagePlacement(VILLAGE, READY, size);
            scan(cursor);
            var issued = new ArrayList<Placement>();
            for (int i = 0; i < VILLAGE.placements().size(); i += size) {
                var requested = cursor.positions();
                var batch = advance(cursor);
                assertEquals(Math.min(size, VILLAGE.placements().size() - i), batch.size());
                assertEquals(requested, batch.stream().map(Placement::position).toList());
                assertThrows(UnsupportedOperationException.class, batch::clear);
                issued.addAll(batch);
            }
            assertEquals(VILLAGE.placements(), issued);
            assertEquals(Phase.EXHAUSTED, cursor.phase());
            assertTrue(cursor.positions().isEmpty());
            assertThrows(IllegalStateException.class, () -> advance(cursor));
        }
    }

    @Test void snapshotsAndRequestsCannotBeMutatedThroughAliases() {
        var cursor = start();
        var original = clear(cursor);
        var sample = new Snapshot(READY, 1, 0, original);
        original.clear();
        assertThrows(UnsupportedOperationException.class, sample.cells()::clear);
        assertThrows(UnsupportedOperationException.class, cursor.positions()::clear);
        assertTrue(cursor.advance(sample, READY, 1).isEmpty());
        assertEquals(1, cursor.step());
    }

    @Test void missingOrSubstitutedCoordinateCannotPassByCount() {
        for (boolean replace : new boolean[]{false, true}) {
            var cursor = start();
            var cells = clear(cursor);
            cells.remove(cursor.positions().getLast());
            if (replace) cells.put(new Point(0, -61, 0), GRASS);
            reject(cursor, new Snapshot(READY, 1, 0, cells), READY, 1);
        }
    }

    @Test void rejectsUnloadedFloorHolesAndNonstandardGround() {
        for (var terrain : List.of(Terrain.UNLOADED, Terrain.AIR, Terrain.OTHER)) {
            var cursor = start();
            rejectCell(cursor, cursor.positions().getLast(), new Cell(terrain, false, false));
        }
    }

    @Test void rejectsObstructionEvenAtLastUnbuiltClearanceCell() {
        var cursor = start();
        for (int i = 0; i < 76; i++) assertTrue(advance(cursor).isEmpty());
        var last = VILLAGE.clearance().max();
        assertTrue(VILLAGE.materialAt(last).isEmpty());
        rejectCell(cursor, last, new Cell(Terrain.OTHER, false, false));
    }

    @Test void occupiedAirAndBlockEntityOnGoodFloorBothAbort() {
        var cursor = start();
        rejectCell(cursor, cursor.positions().getFirst(), new Cell(Terrain.GRASS_BLOCK, false, true));
        var other = start();
        for (int i = 0; i < 8; i++) advance(other);
        rejectCell(other, other.positions().getFirst(), new Cell(Terrain.AIR, true, false));
    }

    @Test void staleStepWrongTickAndRewoundClockAreTerminal() {
        var cursor = start();
        var first = new Snapshot(READY, 10, 0, clear(cursor));
        assertTrue(cursor.advance(first, READY, 10).isEmpty());
        reject(cursor, new Snapshot(READY, 10, 0, clear(cursor)), READY, 10);
        reject(start(), first, READY, 11);
        var other = start();
        advance(other);
        reject(other, new Snapshot(READY, 99, 1, clear(other)), READY, 99);
    }

    @Test void staleSampleOrLiveContextAbortsEvenWhenLimitsStillFit() {
        for (var changed : List.of(
                new Context(new UUID(1, 3), 7, DIM, WORLD, true, true, true),
                new Context(SESSION, 8, DIM, WORLD, true, true, true),
                new Context(SESSION, 7, DIM, VILLAGE.plan().bounds(), true, true, true),
                new Context(SESSION, 7, "minecraft:the_end", WORLD, true, true, true),
                new Context(SESSION, 7, DIM, WORLD, true, false, true),
                new Context(SESSION, 7, DIM, WORLD, true, true, false))) {
            var cells = clear(start());
            reject(start(), new Snapshot(changed, 5, 0, cells), READY, 5);
            reject(start(), new Snapshot(READY, 5, 0, cells), changed, 5);
        }
    }

    @Test void rechecksWholeBatchAndNeverIssuesPartialPrefix() {
        var cursor = start();
        scan(cursor);
        assertEquals(113, advance(cursor).size());
        rejectCell(cursor, cursor.positions().getLast(), new Cell(Terrain.GRASS_BLOCK, true, false));
        assertEquals(78, cursor.step());
    }

    @Test void changedArenaAfterSurveyInvalidatesFirstBatch() {
        var cursor = start();
        scan(cursor);
        var changed = new Context(SESSION, 8, DIM, WORLD, true, true, true);
        reject(cursor, new Snapshot(READY, 500, cursor.step(), clear(cursor)), changed, 500);
    }

    @Test void cancellationRetiresOutstandingRequest() {
        var cursor = start();
        var pending = new Snapshot(READY, 2, 0, clear(cursor));
        cursor.abort();
        reject(cursor, pending, READY, 2);
    }
}
