package org.brokenaccord.terrainsampling;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.brokenaccord.battlefield.SpawnPreview.Status;
import org.brokenaccord.editorpreview.EditorPreviewService;
import org.brokenaccord.editorpreview.EditorPreviewService.*;
import org.brokenaccord.terrainsampling.SamplingPolicy.Cell;
import org.junit.jupiter.api.Test;

class SamplingPolicyTest {
    private static final String DIM = "minecraft:overworld";
    private static final Bounds WORLD = Bounds.fromWorld(-100, -100, 1300, 100, -64, 320);
    private static final Bounds AREA = new Bounds(new Point(-64, 56, -64), new Point(64, 72, 64));
    private static final Deployment ONE = new Deployment(1, 0, 0, 1, 1);
    private static final Sector FIRST = new Sector("Checkpoint", new Point(3, 64, 3), Facing.EAST, 3, ONE, ONE);
    private static final BattlefieldPlan PLAN = new BattlefieldPlan("Test", DIM, AREA, List.of(FIRST));
    private static final Point WEST = new Point(-1, 64, 3);
    private static final Point EAST = new Point(7, 64, 3);
    private static final Sample CLEAR = new Sample(true, true, true, true, true, true);
    private static final Sample OCCUPIED = new Sample(true, true, true, true, false, true);
    private static final Cell AIR = new Cell(true, true, true);
    private static final Cell SOLID = new Cell(false, true, true);

    private record Chunk(int x, int z) {}

    private static final class Synthetic implements SamplingPolicy.Source {
        boolean onThread = true;
        Bounds limits = WORLD;
        Bounds afterRead;
        String dimension = DIM;
        int boundsReads;
        final Set<Chunk> missing = new HashSet<>();
        final Set<Chunk> checked = new HashSet<>();
        final List<Point> visits = new ArrayList<>();
        final Map<Point, Optional<Sample>> overrides = new HashMap<>();

        @Override public boolean isServerThread() { return onThread; }
        @Override public String dimension() { return dimension; }
        @Override public Bounds bounds() { boundsReads++; return limits; }
        @Override public boolean loaded(int x, int z) {
            var chunk = new Chunk(x, z);
            checked.add(chunk);
            return !missing.contains(chunk);
        }
        @Override public Optional<Sample> observe(Point feet) {
            visits.add(feet);
            if (afterRead != null) limits = afterRead;
            return overrides.getOrDefault(feet, Optional.of(CLEAR));
        }
    }

    private final Synthetic world = new Synthetic();
    private final SamplingPolicy sampler = new SamplingPolicy(world, SamplingPolicy.MAX_SAMPLES);
    private final Context live = context(true, false);
    private final EditorPreviewService service = new EditorPreviewService(live.session(), live.actor());

    private static Context context(boolean allowed, boolean active) {
        return new Context(UUID.randomUUID(), UUID.randomUUID(), 5, DIM, WORLD,
                new Roster(1, 1, Optional.empty()), allowed, active);
    }

    @Test void walksOnlyRequestedHeightsInOrderEvenAfterClear() {
        var result = sampler.sample(live, PLAN);
        var expected = new ArrayList<Point>();
        for (int x : new int[]{-1, 7})
            for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3, 4, -4})
                expected.add(new Point(x, 64 + dy, 3));
        assertEquals(expected, world.visits);
        assertEquals(Set.copyOf(expected), result.samples().keySet());
        assertThrows(UnsupportedOperationException.class, () -> result.samples().clear());
    }

    @Test void clipsAtPlanFloorAndHeadroom() {
        var bounds = new Bounds(new Point(-10, 60, -10), new Point(10, 68, 10));
        var result = sampler.sample(live, new BattlefieldPlan("Short", DIM, bounds, List.of(FIRST)));
        assertEquals(14, result.samples().size());
        assertTrue(world.visits.stream().allMatch(bounds::containsStandingColumn));
    }

    @Test void sharesOneObservationAcrossSectorsEvenWhenUnavailable() {
        var next = new Sector("Square", new Point(11, 64, 3), Facing.EAST, 3, ONE, ONE);
        world.overrides.put(EAST, Optional.empty());
        var terrain = new SamplingPolicy(world, 27).sample(live, PLAN.insert(1, next));
        assertEquals(27, world.visits.size());
        assertEquals(27, Set.copyOf(world.visits).size());
        assertEquals(26, terrain.samples().size());
        assertFalse(terrain.samples().containsKey(EAST));
    }

    @Test void unavailableChunkIsUnknownAndNeverProbed() {
        world.missing.add(new Chunk(-1, 0));
        var terrain = sampler.sample(live, PLAN);
        assertEquals(9, world.visits.size());
        assertTrue(world.visits.stream().allMatch(p -> p.x() == 7));
        var grid = new SpawnPreview(PLAN, DIM, WORLD, 0, Team.NATO);
        assertEquals(Status.UNKNOWN, grid.inspect(terrain.samples()).capacity(1, false));
        world.missing.clear();
        assertTrue(sampler.sample(live, PLAN).samples().containsKey(WEST));
    }

    @Test void cornerRequiresAllCollisionNeighborsIncludingNegativeChunks() {
        var corner = new Sector("Edge", new Point(-12, 64, -16), Facing.EAST, 3, ONE, ONE);
        world.missing.add(new Chunk(-2, -2));
        var terrain = sampler.sample(live, PLAN.replace(0, corner));
        assertEquals(9, terrain.samples().size());
        assertTrue(world.visits.stream().allMatch(p -> p.x() == -8));
        assertTrue(world.checked.contains(new Chunk(-2, -2)));
    }

    @Test void rejectsOffThreadBeforeWorldReads() {
        world.onThread = false;
        assertThrows(IllegalStateException.class, sampler::bounds);
        assertThrows(IllegalStateException.class, () -> sampler.sample(live, PLAN));
        assertEquals(0, world.boundsReads);
        assertTrue(world.checked.isEmpty());
    }

    @Test void rejectsLockedContextsAndInvalidDraftsBeforeChunkReads() {
        assertThrows(IllegalStateException.class, () -> sampler.sample(context(false, false), PLAN));
        assertThrows(IllegalStateException.class, () -> sampler.sample(context(true, true), PLAN));
        assertThrows(IllegalArgumentException.class, () -> sampler.sample(live, PLAN.remove(0)));
        var wrong = new BattlefieldPlan("Other", "minecraft:the_end", AREA, PLAN.sectors());
        assertThrows(IllegalArgumentException.class, () -> sampler.sample(live, wrong));
        assertTrue(world.checked.isEmpty());
    }

    @Test void checksActualDimensionBorderAndBuildHeights() {
        world.dimension = "minecraft:the_nether";
        assertThrows(IllegalStateException.class, () -> sampler.sample(live, PLAN));
        world.dimension = DIM;
        world.limits = Bounds.fromWorld(-99.9, -100, 1300, 100, -64, 320);
        assertThrows(IllegalStateException.class, () -> sampler.sample(live, PLAN));
        world.limits = Bounds.fromWorld(-100, -100, 1300, 100, -64, 319);
        assertThrows(IllegalStateException.class, () -> sampler.sample(live, PLAN));
        var tooWide = new Bounds(new Point(-101, 56, -64), AREA.max());
        world.limits = WORLD;
        assertThrows(IllegalArgumentException.class, () ->
                sampler.sample(live, new BattlefieldPlan("Wide", DIM, tooWide, List.of(FIRST))));
        assertTrue(world.checked.isEmpty());
    }

    @Test void discardsPassIfUsableBorderChangesDuringSampling() {
        world.afterRead = AREA;
        assertThrows(IllegalStateException.class, () -> sampler.sample(live, PLAN));
        assertFalse(world.visits.isEmpty());
    }

    @Test void rejectsOverBudgetBeforeCheckingEvenMissingChunks() {
        assertThrows(IllegalArgumentException.class, () -> new SamplingPolicy(world, 0));
        assertThrows(IllegalArgumentException.class, () -> new SamplingPolicy(world, 56377));
        world.missing.add(new Chunk(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new SamplingPolicy(world, 17).sample(live, PLAN));
        assertTrue(world.checked.isEmpty());
        assertEquals(9, new SamplingPolicy(world, 18).sample(live, PLAN).samples().size());
    }

    @Test void handlesMaximumLegalNonOverlappingGridsWithinHardBound() {
        var grid = new Deployment(1, 0, 0, 29, 9);
        var sectors = new ArrayList<Sector>();
        for (int i = 0; i < 12; i++)
            sectors.add(new Sector("Sector " + i, new Point(i * 100, 64, 0), Facing.EAST, 3, grid, grid));
        var full = new BattlefieldPlan("Full", DIM, WORLD, sectors);
        assertEquals(56376, sampler.sample(live, full).samples().size());
        assertEquals(56376, world.visits.size());
    }

    @Test void requiresDrySupportAndTwoDryAirCells() {
        var wet = new Cell(true, false, true);
        assertEquals(CLEAR, SamplingPolicy.classify(SOLID, AIR, AIR, true, true, true));
        assertFalse(SamplingPolicy.classify(SOLID, AIR, AIR, false, true, true).sturdyFloor());
        assertFalse(SamplingPolicy.classify(wet, AIR, AIR, true, true, true).sturdyFloor());
        for (Cell obstacle : List.of(wet, SOLID)) {
            assertFalse(SamplingPolicy.classify(SOLID, obstacle, AIR, true, true, true).feetClear());
            assertFalse(SamplingPolicy.classify(SOLID, AIR, obstacle, true, true, true).headClear());
        }
    }

    @Test void checksEachHazardAndSeparatesCollisionFromOccupancy() {
        var unsafe = new Cell(true, true, false);
        assertFalse(SamplingPolicy.classify(unsafe, AIR, AIR, true, true, true).hazardFree());
        assertFalse(SamplingPolicy.classify(SOLID, unsafe, AIR, true, true, true).hazardFree());
        assertFalse(SamplingPolicy.classify(SOLID, AIR, unsafe, true, true, true).hazardFree());
        assertFalse(SamplingPolicy.classify(SOLID, AIR, AIR, true, false, true).collisionFree());
        assertEquals(OCCUPIED, SamplingPolicy.classify(SOLID, AIR, AIR, true, true, false));
    }

    @Test void confirmationRechecksAlternateHeightAndRejectsChangedOccupancy() {
        var first = sampler.sample(live, PLAN);
        var preview = assertInstanceOf(Preview.class, service.preview(live, new Submission(1, 5, PLAN), first));
        assertTrue(preview.clear());
        var spare = new Point(EAST.x(), EAST.y() - 4, EAST.z());
        world.overrides.put(spare, Optional.of(OCCUPIED));
        var second = sampler.sample(live, PLAN);
        assertEquals(CLEAR, first.samples().get(spare));
        assertEquals(OCCUPIED, second.samples().get(spare));
        assertTrue(second.generation() > first.generation());
        assertInstanceOf(Rejected.class, service.confirm(live, new Submission(2, 5, PLAN), preview.ticket(), second));
    }

    @Test void confirmationAcceptsUnchangedFreshPassOnlyAfterReadingAgain() {
        var preview = assertInstanceOf(Preview.class,
                service.preview(live, new Submission(1, 5, PLAN), sampler.sample(live, PLAN)));
        world.visits.clear();
        var reply = service.confirm(live, new Submission(2, 5, PLAN), preview.ticket(), sampler.sample(live, PLAN));
        assertEquals(18, world.visits.size());
        assertEquals(new Confirmed(PLAN), reply);
    }
}
