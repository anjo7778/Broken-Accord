package org.brokenaccord.wavesampling;

import static org.brokenaccord.battlefield.BattlefieldPlan.Team.EDC;
import static org.brokenaccord.battlefield.BattlefieldPlan.Team.NATO;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.brokenaccord.editorpreview.EditorPreviewService.Roster;
import org.brokenaccord.griddeployment.GridDeployment.Batch;
import org.brokenaccord.griddeployment.GridDeployment.Front;
import org.brokenaccord.griddeployment.GridDeployment.Slot;
import org.brokenaccord.wavesampling.WaveSampler.Active;
import org.junit.jupiter.api.Test;

class WaveSamplerTest {
    private static final String DIM = "minecraft:overworld";
    private static final Bounds WORLD = Bounds.fromWorld(-200, -200, 200, 200, -64, 320);
    private static final BattlefieldPlan PLAN =
            BattlefieldPlan.checkpointToVillage(DIM, new Point(-3, 64, -12), Facing.EAST);
    private static final Roster BOTS = new Roster(1, 1, Optional.empty());
    private static final Front START = new Front(0, PLAN, DIM, WORLD, 0, BOTS);
    private static final Slot N = new Slot(NATO, 0);
    private static final Slot E = new Slot(EDC, 0);
    private static final Sample CLEAR = new Sample(true, true, true, true, true, true);
    private static final Sample OCCUPIED = new Sample(true, true, true, true, false, true);
    private static final Sample BLOCKED = new Sample(true, true, true, false, true, true);

    private record Chunk(int x, int z) {}

    private static final class World implements WaveSampler.Source {
        Object level = new String("level");
        String dimension = DIM;
        Bounds bounds = WORLD;
        boolean serverThread = true;
        final Set<Chunk> missing = new HashSet<>();
        final List<Chunk> queries = new ArrayList<>();
        final List<Point> reads = new ArrayList<>();
        final Map<Point, Sample> changes = new HashMap<>();
        Runnable duringRead;

        @Override public boolean isServerThread() { return serverThread; }
        @Override public Object currentLevel() { return level; }
        @Override public String dimension() { return dimension; }
        @Override public Bounds bounds() { return bounds; }
        @Override public boolean loaded(int x, int z) {
            var chunk = new Chunk(x, z);
            queries.add(chunk);
            return !missing.contains(chunk);
        }
        @Override public Optional<Sample> observe(Point feet) {
            reads.add(feet);
            if (duringRead != null) {
                Runnable action = duringRead;
                duringRead = null;
                action.run();
            }
            return Optional.ofNullable(changes.getOrDefault(feet, feet.y() == 64 ? CLEAR : BLOCKED));
        }
    }

    private final World world = new World();
    private final Object round = new String("round");
    private Active active = new Active(round, world.level, START);
    private final Set<Slot> due = new HashSet<>(List.of(N, E));
    private final List<List<Slot>> requests = new ArrayList<>();
    private final WaveSampler sampler = bind(WaveSampler.MAX_SAMPLES);

    private WaveSampler bind(int budget) {
        return new WaveSampler(world, round, remaining -> {
            requests.add(remaining);
            return due.containsAll(remaining) ? active : null;
        }, budget);
    }

    private static List<Point> targets(Front front, Team team) {
        return new SpawnPreview(front.plan(), DIM, WORLD, front.sector(), team)
                .columns().stream().flatMap(List::stream).toList();
    }

    private Batch allocate(Slot... slots) {
        return sampler.wave(active.front(), List.of(slots)).orElseThrow();
    }

    @Test void onlyRequestedTeamOnActiveFrontIsReadAgainForPlacement() {
        Front next = new Front(1, PLAN, DIM, WORLD, 1, BOTS);
        active = new Active(round, world.level, next);
        var batch = allocate(E);
        var expected = targets(next, EDC);
        assertEquals(expected, world.reads);
        world.reads.clear();
        assertEquals(expected.getFirst(), sampler.claim(batch, E).orElseThrow());
        assertEquals(expected, world.reads);
        assertEquals(Collections.nCopies(4, List.of(E)), requests);
    }

    @Test void fullRosterRequiresOneFreshPassPerClaimAndOnlyUnspentActorsRemainDue() {
        var batch = allocate(N, E);
        var first = sampler.claim(batch, N).orElseThrow();
        due.remove(N);
        world.changes.put(first, OCCUPIED);
        assertEquals(PLAN.grid(0, EDC).getFirst(), sampler.claim(batch, E).orElseThrow());
        assertEquals(3 * 630, world.reads.size());
        assertEquals(List.of(List.of(N, E), List.of(N, E), List.of(N, E), List.of(N, E),
                List.of(E), List.of(E)), requests);
        assertTrue(sampler.claim(batch, E).isEmpty());
    }

    @Test void changedOccupancyOfAnotherReservationAbortsAndRetryUsesSpare() {
        var batch = allocate(N, E);
        var defenders = PLAN.grid(0, EDC);
        world.changes.put(defenders.getFirst(), OCCUPIED);
        assertTrue(sampler.claim(batch, N).isEmpty());
        assertTrue(sampler.claim(batch, E).isEmpty());
        assertEquals(defenders.get(1), sampler.claim(allocate(E), E).orElseThrow());
    }

    @Test void spentTeamStillNeedsItsPlayerHoldDuringOppositeClaim() {
        var roster = new Roster(1, 1, Optional.of(NATO));
        active = new Active(round, world.level, new Front(0, PLAN, DIM, WORLD, 0, roster));
        var batch = allocate(N, E);
        var attackers = PLAN.grid(0, NATO);
        assertEquals(attackers.get(1), sampler.claim(batch, N).orElseThrow());
        world.changes.put(attackers.getFirst(), OCCUPIED);
        assertTrue(sampler.claim(batch, E).isEmpty());
    }

    @Test void changedSelectedHeightDoesNotMoveAReservation() {
        var first = PLAN.grid(0, NATO).getFirst();
        var raised = new Point(first.x(), first.y() + 1, first.z());
        world.changes.put(first, BLOCKED);
        world.changes.put(raised, CLEAR);
        var batch = allocate(N);
        world.changes.put(first, CLEAR);
        assertTrue(sampler.claim(batch, N).isEmpty());
        world.changes.put(first, BLOCKED);
        assertEquals(raised, sampler.claim(allocate(N), N).orElseThrow());
    }

    @Test void unavailableObservationAtClaimCannotBeReplayedAfterRecovery() {
        var batch = allocate(N);
        world.changes.put(PLAN.grid(0, NATO).getFirst(), null);
        assertTrue(sampler.claim(batch, N).isEmpty());
        world.changes.clear();
        assertTrue(sampler.claim(batch, N).isEmpty());
    }

    @Test void negativeEdgeRequiresDiagonalChunkButNeverReadsItAsACandidate() {
        Point first = PLAN.grid(0, NATO).getFirst();
        assertEquals(new Point(-16, 64, -16), first);
        var diagonal = new Chunk(-2, -2);
        world.missing.add(diagonal);
        var batch = allocate(N);
        assertTrue(world.queries.contains(diagonal));
        assertTrue(world.reads.stream().noneMatch(p -> p.x() == -16 && p.z() == -16));
        assertEquals(PLAN.grid(0, NATO).get(1), sampler.claim(batch, N).orElseThrow());
    }

    @Test void dependencyDisappearingDuringReadInvalidatesAlreadySampledPoint() {
        var batch = allocate(N);
        world.duringRead = () -> world.missing.add(new Chunk(-2, -2));
        assertTrue(sampler.claim(batch, N).isEmpty());
        world.missing.clear();
        assertTrue(sampler.claim(batch, N).isEmpty());
    }

    @Test void whollyUnloadedRequestedGridHasNoFallback() {
        world.missing.add(new Chunk(-2, -1));
        assertTrue(sampler.wave(START, List.of(N)).isEmpty());
        assertTrue(world.reads.isEmpty());
        assertTrue(sampler.wave(START, List.of(E)).isPresent());
    }

    @Test void budgetIncludesMissingPointsAndRejectsBeforeChunkAccess() {
        assertThrows(IllegalArgumentException.class, () -> bind(0));
        assertThrows(IllegalArgumentException.class, () -> bind(WaveSampler.MAX_SAMPLES + 1));
        world.missing.add(new Chunk(-2, -1));
        assertTrue(bind(314).wave(START, List.of(N)).isEmpty());
        assertTrue(bind(629).wave(START, List.of(N, E)).isEmpty());
        assertTrue(world.queries.isEmpty());
        assertTrue(bind(315).wave(START, List.of(E)).isPresent());
        assertEquals(315, world.reads.size());
    }

    @Test void maximumBattleCanReserveAll512SoldiersAndOneOwner() {
        var area = new Deployment(7, 0, 0, 29, 9);
        var sector = new Sector("Bridge", new Point(0, 64, 0), Facing.NORTH, 6, area, area);
        var plan = new BattlefieldPlan("Full", DIM, WORLD, List.of(sector));
        var roster = new Roster(256, 256, Optional.of(EDC));
        var front = new Front(0, plan, DIM, WORLD, 0, roster);
        active = new Active(round, world.level, front);
        var slots = new ArrayList<Slot>();
        slots.add(Slot.player(EDC));
        for (Team team : Team.values())
            for (int i = 0; i < 256; i++) slots.add(new Slot(team, i));
        due.addAll(slots);
        var batch = sampler.wave(front, slots).orElseThrow();
        assertEquals(513, batch.slots().size());
        assertEquals(4698, world.reads.size());
        for (Slot slot : List.of(Slot.player(EDC), new Slot(NATO, 255), new Slot(EDC, 255))) {
            world.reads.clear();
            Point actual = sampler.claim(batch, slot).orElseThrow();
            assertEquals(4698, world.reads.size());
            assertNull(world.changes.put(actual, OCCUPIED));
            due.remove(slot);
        }
    }

    @Test void largestGridsAnd65ActorsStayWithinTheSingleSectorBound() {
        var area = new Deployment(7, 0, 0, 9, 9);
        var sector = new Sector("Bridge", new Point(0, 64, 0), Facing.NORTH, 6, area, area);
        var plan = new BattlefieldPlan("Largest", DIM, WORLD, List.of(sector));
        var roster = new Roster(32, 32, Optional.of(EDC));
        var front = new Front(0, plan, DIM, WORLD, 0, roster);
        active = new Active(round, world.level, front);
        var slots = new ArrayList<Slot>();
        slots.add(Slot.player(EDC));
        for (Team team : Team.values())
            for (int i = 0; i < 32; i++) slots.add(new Slot(team, i));
        due.addAll(slots);
        var batch = sampler.wave(front, slots).orElseThrow();
        slots.clear();
        assertEquals(65, batch.slots().size());
        for (Slot slot : batch.slots()) {
            assertEquals(1458, world.reads.size());
            world.reads.clear();
            Point actual = sampler.claim(batch, slot).orElseThrow();
            assertNull(world.changes.put(actual, OCCUPIED));
            due.remove(slot);
        }
        assertEquals(1458, world.reads.size());
        assertEquals(65, world.changes.size());
    }

    @Test void inactiveRoundAndUnauthorizedActorsDoNotReadChunks() {
        active = null;
        assertTrue(sampler.wave(START, List.of(E)).isEmpty());
        active = new Active(round, world.level, START);
        due.remove(E);
        assertTrue(sampler.wave(START, List.of(N, E)).isEmpty());
        assertTrue(world.queries.isEmpty());
    }

    @Test void malformedSlotsAndInvalidPlansFailBeforeChunkReads() {
        for (var slots : List.of(List.of(N, N), List.of(new Slot(null, 0)), List.of(new Slot(NATO, 1)),
                List.of(Slot.player(EDC)), Collections.nCopies(66, N)))
            assertTrue(sampler.wave(START, slots).isEmpty());
        assertTrue(sampler.wave(START, List.of()).isEmpty());
        var invalid = new BattlefieldPlan("", DIM, WORLD, PLAN.sectors());
        var bad = new Front(1, invalid, DIM, WORLD, 0, BOTS);
        active = new Active(round, world.level, bad);
        assertTrue(sampler.wave(bad, List.of(N)).isEmpty());
        assertTrue(world.queries.isEmpty());
    }

    @Test void withdrawalDuringAllocationAndDuringClaimIsTerminalForThatPass() {
        world.duringRead = () -> due.remove(N);
        assertTrue(sampler.wave(START, List.of(N)).isEmpty());
        due.add(N);
        var batch = allocate(N, E);
        world.duringRead = () -> due.remove(E);
        assertTrue(sampler.claim(batch, N).isEmpty());
        due.add(E);
        assertTrue(sampler.claim(batch, E).isEmpty());
    }

    @Test void equalButDifferentRoundOrLevelIdentitiesAreDenied() {
        active = new Active(new String("round"), world.level, START);
        assertTrue(sampler.wave(START, List.of(N)).isEmpty());
        active = new Active(round, new String("level"), START);
        assertTrue(sampler.wave(START, List.of(N)).isEmpty());
        assertTrue(world.queries.isEmpty());
        active = new Active(round, world.level, START);
        var batch = allocate(N);
        world.duringRead = () -> world.level = new String("level");
        assertTrue(sampler.claim(batch, N).isEmpty());
        assertTrue(sampler.wave(START, List.of(N)).isEmpty());
    }

    @Test void changedDimensionOrExactLimitsInvalidateThePass() {
        world.dimension = "minecraft:the_nether";
        assertTrue(sampler.wave(START, List.of(N)).isEmpty());
        assertTrue(world.queries.isEmpty());
        world.dimension = DIM;
        var batch = allocate(N);
        world.duringRead = () -> world.bounds = Bounds.fromWorld(-201, -200, 200, 200, -64, 320);
        assertTrue(sampler.claim(batch, N).isEmpty());
    }

    @Test void changedRosterPlanOrFrontCannotReuseARevision() {
        var renamed = new BattlefieldPlan("Other", DIM, PLAN.bounds(), PLAN.sectors());
        for (var changed : List.of(new Front(0, PLAN, DIM, WORLD, 0, new Roster(2, 1, Optional.empty())),
                new Front(0, renamed, DIM, WORLD, 0, BOTS), new Front(0, PLAN, DIM, WORLD, 1, BOTS))) {
            var batch = allocate(N);
            world.duringRead = () -> active = new Active(round, world.level, changed);
            assertTrue(sampler.claim(batch, N).isEmpty());
            assertTrue(sampler.wave(changed, List.of(N)).isEmpty());
            active = new Active(round, world.level, START);
            assertTrue(sampler.claim(batch, N).isEmpty());
        }
    }

    @Test void newerRevisionDuringClaimRejectsRollbackAndCanAdvance() {
        var batch = allocate(N);
        var advanced = new Active(round, world.level, new Front(1, PLAN, DIM, WORLD, 1, BOTS));
        world.duringRead = () -> active = advanced;
        assertTrue(sampler.claim(batch, N).isEmpty());
        active = new Active(round, world.level, START);
        assertTrue(sampler.wave(START, List.of(N)).isEmpty());
        active = advanced;
        assertEquals(PLAN.grid(1, NATO).getFirst(), sampler.claim(allocate(N), N).orElseThrow());
    }

    @Test void cancellationInterruptsSamplingAndRevokesOutstandingClaims() {
        world.duringRead = sampler::cancel;
        assertTrue(sampler.wave(START, List.of(N)).isEmpty());
        assertEquals(1, world.reads.size());
        var batch = allocate(N);
        world.duringRead = sampler::cancel;
        assertTrue(sampler.claim(batch, N).isEmpty());
        assertTrue(sampler.claim(batch, N).isEmpty());
        var retry = allocate(E);
        sampler.cancel();
        assertTrue(sampler.claim(retry, E).isEmpty());
    }

    @Test void exceptionClearsBatchBeforePropagating() {
        var batch = allocate(N, E);
        world.duringRead = () -> { throw new IllegalStateException("Interrupted"); };
        assertThrows(IllegalStateException.class, () -> sampler.claim(batch, N));
        assertTrue(sampler.claim(batch, E).isEmpty());
        assertTrue(sampler.wave(START, List.of(N)).isPresent());
    }

    @Test void supersededBatchCannotConsumeNewClaimOrReuseTerrain() {
        var old = allocate(N);
        var next = allocate(N, E);
        world.reads.clear();
        assertTrue(sampler.claim(old, N).isEmpty());
        assertTrue(world.reads.isEmpty());
        assertTrue(sampler.claim(next, N).isPresent());
        assertTrue(sampler.claim(next, N).isEmpty());
        assertTrue(sampler.claim(next, E).isEmpty());
    }

    @Test void offThreadCallsCannotReachAuthorityOrChunks() {
        world.serverThread = false;
        assertThrows(IllegalStateException.class, () -> bind(315));
        assertThrows(IllegalStateException.class, () -> sampler.wave(START, List.of(N)));
        assertThrows(IllegalStateException.class, () -> sampler.claim(null, E));
        assertThrows(IllegalStateException.class, sampler::cancel);
        assertTrue(requests.isEmpty());
        assertTrue(world.queries.isEmpty());
    }
}
