package org.brokenaccord.villageadapter;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.placement.VillagePlacement;
import org.brokenaccord.placement.VillagePlacement.Cell;
import org.brokenaccord.placement.VillagePlacement.Terrain;
import org.brokenaccord.village.VillageBlueprint;
import org.brokenaccord.village.VillageBlueprint.Material;
import org.brokenaccord.village.VillageBlueprint.Placement;
import org.brokenaccord.villageadapter.VillageAdapter.Permit;
import org.brokenaccord.villageadapter.VillageAdapter.Proof;
import org.brokenaccord.villageadapter.VillageAdapter.State;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VillageAdapterTest {
    private static final Object LEVEL = new Object();
    private static final UUID SESSION = new UUID(1, 2);
    private static final Point ORIGIN = new Point(-37, -60, 18);
    private static final VillageBlueprint VILLAGE = VillageBlueprint.create("minecraft:overworld", ORIGIN);
    private static final Proof<Object> READY = proof(true, true, true, true);
    private static final int BATCH = 137;
    private static final Cell GRASS = new Cell(Terrain.GRASS_BLOCK, false, false);
    private static final Cell AIR = new Cell(Terrain.AIR, false, false);
    private static final Cell OTHER = new Cell(Terrain.OTHER, false, false);

    private static Proof<Object> proof(boolean fresh, boolean disposable, boolean optedIn, boolean monitored) {
        return new Proof<>(LEVEL, VILLAGE, SESSION, 8, fresh, disposable, optedIn, monitored);
    }

    private static final class Fake implements VillageAdapter.Arena {
        Proof<Object> live = READY;
        Permit<Object> permit = new Permit<>(READY, () -> live);
        Bounds limits = Bounds.fromWorld(-1000, -1000, 1000, 1000, -64, 320);
        VillageAdapter adapter;
        long tick;
        int sampled;
        boolean privateFlat = true, loaded = true, palette = true, writable = true;
        Cell obstruction;
        Consumer<Point> onSample = p -> {};
        Consumer<Placement> onWrite = p -> {};
        Placement badReadback;
        final List<Placement> writes = new ArrayList<>();
        final List<Placement> verified = new ArrayList<>();

        void begin() {
            adapter = new VillageAdapter(LEVEL, VILLAGE, permit, BATCH, this);
        }

        State next() {
            tick++;
            return adapter.step();
        }

        void scan() {
            begin();
            for (int i = 1; i <= 77; i++) {
                assertEquals(i == 77 ? State.PLACING : State.SCANNING, next());
                assertTrue(writes.isEmpty());
                assertTrue(verified.isEmpty());
            }
            assertEquals(VillagePlacement.MAX_CELLS, sampled);
        }

        void failNext() {
            assertThrows(IllegalStateException.class, this::next);
            assertEquals(State.ABORTED, adapter.state());
            assertNull(adapter.pendingWrite());
            assertThrows(IllegalStateException.class, this::next);
        }

        void untilFirstWriteFails() {
            // First ten rows are unchanged grass. Stop at the batch containing the first edit.
            int first = 0;
            while (VILLAGE.placements().get(first).material() == Material.GRASS) first++;
            for (int i = 0; i < first / BATCH; i++) assertEquals(State.PLACING, next());
            failNext();
        }

        @Override public void requirePrivateFlatServer() {
            if (!privateFlat) throw new IllegalStateException("Server unavailable");
        }

        @Override public long tick() { return tick; }
        @Override public Bounds limits() { return limits; }

        @Override public void requireLoaded(Bounds area) {
            assertEquals(VILLAGE.plan().bounds(), area);
            if (!loaded) throw new IllegalStateException("Chunk unavailable");
        }

        @Override public void resolvePalette() {
            if (!palette) throw new IllegalStateException("Unknown material");
        }

        @Override public Cell sample(Point point) {
            sampled++;
            onSample.accept(point);
            if (obstruction != null) return obstruction;
            return point.y() == ORIGIN.y() - 1 ? GRASS : AIR;
        }

        @Override public boolean put(Placement placement) {
            assertEquals(placement, adapter.pendingWrite());
            writes.add(placement);
            onWrite.accept(placement);
            return writable;
        }

        @Override public boolean matches(Placement placement) {
            assertNull(adapter.pendingWrite());
            if (placement.equals(badReadback)) return false;
            if (placement.material() != Material.GRASS) assertEquals(placement, writes.getLast());
            verified.add(placement);
            return true;
        }
    }

    @Test void completeOnlyAfterOrderedReadbackIncludingUnchangedGrass() {
        var f = new Fake();
        f.scan();
        var all = VILLAGE.placements();
        for (int i = 0; i < all.size(); i += BATCH) {
            int end = Math.min(i + BATCH, all.size());
            assertEquals(end == all.size() ? State.COMPLETE : State.PLACING, f.next());
            assertEquals(end, f.verified.size());
        }
        assertEquals(all, f.verified);
        assertEquals(all.stream().filter(p -> p.material() != Material.GRASS).toList(), f.writes);
        assertEquals(VillagePlacement.MAX_CELLS + 2 * all.size(), f.sampled);
        assertThrows(IllegalStateException.class, f::next);
        assertThrows(IllegalStateException.class, f::begin);
        assertEquals(State.COMPLETE, f.adapter.state());
    }

    @Test void rejectsExistingWorldMissingConsentOrUnmonitoredDemoBeforeSampling() {
        for (var denied : List.of(proof(false, true, true, true), proof(true, false, true, true),
                proof(true, true, false, true), proof(true, true, true, false))) {
            var f = new Fake();
            f.live = denied;
            f.permit = new Permit<>(denied, () -> f.live);
            assertThrows(IllegalStateException.class, f::begin);
            assertEquals(0, f.sampled);
        }
        var absent = new Fake();
        absent.live = null;
        assertThrows(IllegalStateException.class, absent::begin);
        absent.live = READY;
        assertThrows(IllegalStateException.class, absent::begin);
    }

    @Test void bindsExactLevelAndBlueprintEvenWhenCoordinatesMatch() {
        var f = new Fake();
        assertThrows(IllegalStateException.class,
                () -> new VillageAdapter(new Object(), VILLAGE, f.permit, BATCH, f));
        assertThrows(IllegalStateException.class, f::begin);
        var g = new Fake();
        var copy = VillageBlueprint.create("minecraft:overworld", ORIGIN);
        assertThrows(IllegalStateException.class,
                () -> new VillageAdapter(LEVEL, copy, g.permit, BATCH, g));
        assertEquals(0, g.sampled);
    }

    @Test void refusesWrongServerMissingChunksOrUnresolvedPalette() {
        for (int fault = 0; fault < 3; fault++) {
            var f = new Fake();
            f.privateFlat = fault != 0;
            f.loaded = fault != 1;
            f.palette = fault != 2;
            assertThrows(IllegalStateException.class, f::begin);
            assertEquals(0, f.sampled);
            assertTrue(f.writes.isEmpty());
        }
    }

    @Test void abortsOnAnyUnsafeObservation() {
        for (Cell cell : List.of(OTHER, AIR, new Cell(Terrain.UNLOADED, false, false),
                new Cell(Terrain.GRASS_BLOCK, true, false), new Cell(Terrain.GRASS_BLOCK, false, true))) {
            var f = new Fake();
            f.begin();
            f.obstruction = cell;
            f.failNext();
            assertTrue(f.writes.isEmpty());
        }
    }

    @Test void stopsOnChangedSessionRevisionOrLostLiveProof() {
        for (int fault = 0; fault < 4; fault++) {
            var f = new Fake();
            f.begin();
            f.next();
            f.live = switch (fault) {
                case 0 -> new Proof<>(LEVEL, VILLAGE, new UUID(2, 3), 8, true, true, true, true);
                case 1 -> new Proof<>(LEVEL, VILLAGE, SESSION, 9, true, true, true, true);
                case 2 -> proof(true, true, false, true);
                default -> null;
            };
            f.failNext();
            assertEquals(VillagePlacement.MAX_SCAN, f.sampled);
        }
    }

    @Test void staleTickOrInterruptedSamplingRetiresCursor() {
        var duplicate = new Fake();
        duplicate.begin();
        duplicate.next();
        assertThrows(IllegalStateException.class, duplicate.adapter::step);
        assertEquals(State.ABORTED, duplicate.adapter.state());
        var changed = new Fake();
        changed.begin();
        changed.onSample = p -> changed.tick++;
        changed.failNext();
        var interrupted = new Fake();
        interrupted.begin();
        interrupted.onSample = p -> { throw new IllegalStateException("Interrupted"); };
        interrupted.failNext();
    }

    @Test void rejectsBorderChangesAndServerLossBetweenSteps() {
        var f = new Fake();
        f.begin();
        f.limits = VILLAGE.plan().bounds();
        f.failNext();
        var g = new Fake();
        g.begin();
        g.privateFlat = false;
        g.failNext();
    }

    @Test void cancellationIsTerminalAndConsumesPermit() {
        var f = new Fake();
        f.begin();
        f.next();
        f.adapter.abort();
        f.adapter.abort();
        f.failNext();
        assertThrows(IllegalStateException.class, f::begin);
        assertTrue(f.writes.isEmpty());
    }

    @Test void changedDestinationAfterBatchSampleIsNeverWritten() {
        var f = new Fake();
        f.scan();
        Placement first = VILLAGE.placements().stream().filter(p -> p.material() != Material.GRASS)
                .findFirst().orElseThrow();
        f.onSample = point -> {
            if (point.equals(first.position()) && f.verified.size() == VILLAGE.placements().indexOf(first))
                f.obstruction = OTHER;
        };
        f.untilFirstWriteFails();
        assertTrue(f.writes.isEmpty());
    }

    @Test void chunkLossOrRevocationDuringWriteStopsTheBatch() {
        for (int fault = 0; fault < 3; fault++) {
            var f = new Fake();
            f.scan();
            f.onWrite = switch (fault) {
                case 0 -> p -> f.loaded = false;
                case 1 -> p -> f.live = null;
                default -> p -> f.adapter.abort();
            };
            f.untilFirstWriteFails();
            assertEquals(1, f.writes.size());
        }
    }

    @Test void refusesFailedWriteOrExceptionWithoutRetry() {
        var f = new Fake();
        f.scan();
        f.writable = false;
        f.untilFirstWriteFails();
        assertEquals(1, f.writes.size());
        var g = new Fake();
        g.scan();
        g.onWrite = p -> { throw new IllegalStateException("Write interrupted"); };
        g.untilFirstWriteFails();
        assertEquals(1, g.writes.size());
    }

    @Test void rejectsBadReadbackEvenOnSkippedGrassOrFinalIssuedBatch() {
        var grass = new Fake();
        grass.scan();
        grass.badReadback = VILLAGE.placements().getFirst();
        grass.failNext();
        assertTrue(grass.writes.isEmpty());
        var last = new Fake();
        last.scan();
        last.badReadback = VILLAGE.placements().getLast();
        while (last.verified.size() + BATCH < VILLAGE.placements().size())
            assertEquals(State.PLACING, last.next());
        last.failNext();
        assertEquals(VILLAGE.placements().size() - 1, last.verified.size());
    }
}
