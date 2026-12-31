package org.brokenaccord.coversampling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.cover.CoverSelector;
import org.brokenaccord.cover.CoverSelector.Access;
import org.brokenaccord.cover.CoverSelector.Candidate;
import org.brokenaccord.cover.CoverSelector.Wall;
import org.brokenaccord.cover.CoverSelector.Walls;
import org.brokenaccord.coversampling.CoverSampler.Area;
import org.brokenaccord.coversampling.CoverSampler.Fill;
import org.brokenaccord.coversampling.CoverSampler.Limits;
import org.brokenaccord.coversampling.CoverSampler.Paths;
import org.brokenaccord.coversampling.CoverSampler.Reading;
import org.brokenaccord.coversampling.CoverSampler.Request;
import org.brokenaccord.coversampling.CoverSampler.Sample;
import org.brokenaccord.coversampling.CoverSampler.Terrain;
import org.brokenaccord.coversampling.CoverSampler.TerrainSnapshot;
import org.brokenaccord.coversampling.CoverSampler.Walk;
import org.brokenaccord.infantry.InfantryTactics;
import org.brokenaccord.pathrecovery.PathRecovery;
import org.brokenaccord.village.VillageBlueprint;
import org.junit.jupiter.api.Test;

class CoverSamplerTest {
    private static final long TICK = 100;
    private static final Bounds FIELD = new Bounds(new Point(-12, 62, -12), new Point(12, 70, 12));
    private static final Area AREA = new Area(FIELD, new Point(0, 64, 0), 6);
    private static final Terrain NOTHING = cell -> Optional.empty();
    private static final Paths OPEN_PATHS = (from, to) -> Optional.of(
            new Walk(true, Math.abs(from.x() - to.x()) + Math.abs(from.z() - to.z()), TICK));

    private static final VillageBlueprint VILLAGE =
            VillageBlueprint.create("brokenaccord:village", new Point(0, 64, 0));
    private static final Area SQUARE = new Area(VILLAGE.plan().bounds(),
            VILLAGE.plan().sectors().get(VillageBlueprint.VILLAGE).center(),
            VILLAGE.plan().sectors().get(VillageBlueprint.VILLAGE).radius());
    private static final InfantryTactics.Point OBJECTIVE = new InfantryTactics.Point(48.5, 64, 0.5);
    private static final InfantryTactics.Point THREAT = new InfantryTactics.Point(60.5, 64, 3.5);
    private static final InfantryTactics.Scope SCOPE = new InfantryTactics.Scope(new UUID(0, 1),
            VillageBlueprint.VILLAGE, new UUID(0, 2), InfantryTactics.Role.ATTACKER);

    // Terrain safety and walls

    @Test
    void reportsAllFourWalls() {
        var field = field(TICK, new Point(1, 64, 0), new Point(1, 65, 0), new Point(-1, 64, 0), new Point(0, 65, 1));
        Candidate here = find(sample(field, OPEN_PATHS), new Point(0, 64, 0)).orElseThrow();
        assertEquals(new Walls(Wall.HIGH, Wall.LOW, Wall.NONE, Wall.NONE), here.walls());
        assertEquals(TICK, here.observed());
    }

    @Test
    void requiresSafeFloorFeetAndHead() {
        Point target = new Point(2, 64, 0);
        Point wall = new Point(3, 64, 0);
        assertTrue(find(sample(field(TICK, wall), OPEN_PATHS), target).isPresent());
        for (int up = -1; up <= 1; up++) {
            var field = field(TICK, wall);
            field.put(new Point(2, 64 + up, 0), new Reading(Fill.UNSAFE, TICK));
            assertTrue(find(sample(field, OPEN_PATHS), target).isEmpty(), "Unsafe at offset " + up);
        }
    }

    @Test
    void partialBlocksAreNotWalls() {
        var field = field(TICK);
        field.put(new Point(1, 64, 0), new Reading(Fill.UNSAFE, TICK));
        assertEquals(List.of(), sample(field, OPEN_PATHS).candidates());
    }

    @Test
    void climbsOneBlockButNotTwo() {
        var field = field(TICK, new Point(2, 64, 0), new Point(3, 64, 0), new Point(3, 65, 0),
                new Point(-2, 64, 0), new Point(-2, 65, 0),
                new Point(-3, 64, 0), new Point(-3, 65, 0), new Point(-3, 66, 0));
        Sample sample = sample(field, OPEN_PATHS);
        assertEquals(Wall.LOW, find(sample, new Point(2, 65, 0)).orElseThrow().walls().east());
        assertTrue(find(sample, new Point(-2, 66, 0)).isEmpty());
    }

    @Test
    void neverReadsOutsideActiveBounds() {
        var bounds = new Bounds(new Point(-2, 63, -2), new Point(2, 66, 2));
        var field = field(TICK, new Point(3, 64, 0), new Point(1, 64, 1));
        Terrain guarded = cell -> {
            assertTrue(bounds.contains(cell), "Read outside bounds at " + cell);
            return Optional.of(field.get(cell));
        };
        Sample sample = CoverSampler.sample(request(Optional.empty()), new Area(bounds, new Point(0, 64, 0), 6),
                guarded, OPEN_PATHS, Limits.STANDARD);
        assertTrue(find(sample, new Point(0, 64, 1)).isPresent());
        // Its only wall lies beyond the boundary.
        assertTrue(find(sample, new Point(2, 64, 0)).isEmpty());
        assertTrue(sample.candidates().stream().allMatch(c -> bounds.containsStandingColumn(c.cell())));
    }

    @Test
    void objectiveMembershipMatchesSectorContains() {
        assertTrue(AREA.onPoint(new Point(6, 64, 0)));
        assertFalse(AREA.onPoint(new Point(6, 64, 1)));
        assertTrue(AREA.onPoint(new Point(0, 68, 0)));
        assertFalse(AREA.onPoint(new Point(0, 69, 0)));

        Sample sample = sample(field(TICK, new Point(5, 64, 0), new Point(8, 64, 0)), OPEN_PATHS);
        assertTrue(find(sample, new Point(4, 64, 0)).orElseThrow().onPoint());
        assertFalse(find(sample, new Point(7, 64, 0)).orElseThrow().onPoint());
    }

    // Missing and stale observations

    @Test
    void staleTerrainIsUnknown() {
        Point wall = new Point(1, 64, 0);
        Sample usable = sample(field(TICK - 20, wall), OPEN_PATHS);
        assertEquals(TICK - 20, find(usable, new Point(0, 64, 0)).orElseThrow().observed());

        Sample stale = sample(field(TICK - 21, wall), OPEN_PATHS);
        assertEquals(List.of(), stale.candidates());
        assertEquals(0, stale.checks());

        var oldWall = field(TICK);
        oldWall.put(wall, new Reading(Fill.SOLID, TICK - 21));
        assertEquals(List.of(), sample(oldWall, OPEN_PATHS).candidates());
    }

    @Test
    void missingTerrainGivesNothing() {
        Sample sample = CoverSampler.sample(request(Optional.empty()), AREA, NOTHING, OPEN_PATHS, Limits.STANDARD);
        assertEquals(List.of(), sample.candidates());
        assertEquals(0, sample.checks());
    }

    @Test
    void rejectsObservationsFromTheFuture() {
        Point wall = new Point(1, 64, 0);
        assertThrows(IllegalArgumentException.class, () -> sample(field(TICK + 1, wall), OPEN_PATHS));
        assertThrows(IllegalArgumentException.class, () -> sample(field(TICK, wall),
                (from, to) -> Optional.of(new Walk(true, 1, TICK + 1))));
    }

    @Test
    void pathAnswersBecomeAccess() {
        var field = field(TICK, new Point(1, 64, 0));
        Point here = new Point(0, 64, 0);
        // Few enough spots remain near one block for every one of them to be checked.
        assertEquals(Access.REACHABLE, find(sample(field, OPEN_PATHS), here).orElseThrow().access());
        assertEquals(Access.UNREACHABLE, find(sample(field,
                (from, to) -> Optional.of(new Walk(false, 0, TICK))), here).orElseThrow().access());
        assertEquals(Access.UNKNOWN, find(sample(field, (from, to) -> Optional.empty()), here).orElseThrow().access());
        assertEquals(Access.UNKNOWN, find(sample(field,
                (from, to) -> Optional.of(new Walk(true, 1, TICK - 21))), here).orElseThrow().access());

        Candidate aged = find(sample(field, (from, to) -> Optional.of(new Walk(true, 1, TICK - 5))), here).orElseThrow();
        assertEquals(TICK - 5, aged.observed());
    }

    // Budgets

    @Test
    void probesStayWithinBudget() {
        var field = field(TICK);
        for (int limit : new int[]{CoverSampler.CELL_PROBES, 100, 768}) {
            var reads = new ArrayList<Point>();
            Sample sample = CoverSampler.sample(request(Optional.empty()), AREA, cell -> {
                reads.add(cell);
                return Optional.ofNullable(field.get(cell));
            }, OPEN_PATHS, new Limits(limit, 1));
            assertEquals(reads.size(), sample.probes());
            assertEquals(reads.size(), new HashSet<>(reads).size(), "A cell was read twice");
            assertTrue(reads.size() <= limit);
            if (limit <= 100) assertEquals(limit, reads.size());
        }
    }

    @Test
    void uncheckedPathsAreUnknown() {
        var checked = new HashSet<Point>();
        Sample sample = pillars(0, checked);
        assertEquals(CoverSelector.MAX_CANDIDATES, sample.candidates().size());
        assertEquals(CoverSelector.MAX_CANDIDATES, sample.candidates().stream().map(Candidate::cell).distinct().count());
        assertEquals(3, sample.checks());
        assertEquals(3, checked.size());
        for (Candidate c : sample.candidates())
            assertEquals(checked.contains(c.cell()) ? Access.REACHABLE : Access.UNKNOWN, c.access());
    }

    @Test
    void turnsEventuallyCheckEveryCandidate() {
        var checked = new HashSet<Point>();
        var offered = new HashSet<Point>();
        for (int turn = 0; turn < 11; turn++)
            pillars(turn, checked).candidates().forEach(c -> offered.add(c.cell()));
        assertEquals(CoverSelector.MAX_CANDIDATES, offered.size());
        assertEquals(offered, checked);
    }

    @Test
    void rejectsInvalidLimitsAndInput() {
        assertThrows(IllegalArgumentException.class, () -> new Limits(CoverSampler.CELL_PROBES - 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Limits(CoverSampler.MAX_PROBES + 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Limits(100, 0));
        assertThrows(IllegalArgumentException.class, () -> new Limits(100, CoverSampler.MAX_CHECKS + 1));
        assertThrows(IllegalArgumentException.class, () -> new Request(OBJECTIVE, -1, 0, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new Area(FIELD, new Point(13, 64, 0), 6));
    }

    // Claims

    @Test
    void standingClaimIsTheOnlyWork() {
        Point claim = new Point(9, 64, 9);
        var field = field(TICK, new Point(10, 64, 9), new Point(1, 64, 0));
        var asked = new ArrayList<Point>();
        Sample sample = CoverSampler.sample(request(Optional.of(claim)), AREA, new TerrainSnapshot(field), (from, to) -> {
            asked.add(to);
            return OPEN_PATHS.check(from, to);
        }, new Limits(CoverSampler.CELL_PROBES, 1));
        assertEquals(List.of(claim), asked);
        assertEquals(1, sample.candidates().size());
        Candidate refreshed = sample.candidates().getFirst();
        assertEquals(claim, refreshed.cell());
        assertEquals(Access.REACHABLE, refreshed.access());
        assertEquals(Wall.LOW, refreshed.walls().east());
    }

    @Test
    void lostClaimIsReportedAndReplaced() {
        Point claim = new Point(2, 64, 0);
        Point wall = new Point(-1, 64, 0);
        var blocked = sample(field(TICK, claim, wall), claim, OPEN_PATHS);
        var unreachable = sample(field(TICK, new Point(3, 64, 0), wall), claim,
                (from, to) -> Optional.of(new Walk(!to.equals(claim), 1, TICK)));
        Point outside = new Point(40, 64, 0);
        var left = sample(field(TICK, wall), outside, OPEN_PATHS);
        for (Sample sample : List.of(blocked, unreachable, left)) {
            Candidate first = sample.candidates().getFirst();
            assertEquals(sample == left ? outside : claim, first.cell());
            assertEquals(Access.UNREACHABLE, first.access());
            assertTrue(find(sample, new Point(0, 64, 0)).isPresent());
            assertEquals(sample.candidates().size(),
                    sample.candidates().stream().map(Candidate::cell).distinct().count());
        }
    }

    @Test
    void unansweredClaimIsLeftOut() {
        Point claim = new Point(2, 64, 0);
        var field = field(TICK, new Point(3, 64, 0));
        assertEquals(List.of(), CoverSampler.sample(request(Optional.of(claim)), AREA, NOTHING, OPEN_PATHS,
                Limits.STANDARD).candidates());
        assertEquals(List.of(), sample(field, claim, (from, to) -> Optional.empty()).candidates());
    }

    @Test
    void snapshotIsACopy() {
        var field = field(TICK, new Point(1, 64, 0));
        var snapshot = new TerrainSnapshot(field);
        Sample before = CoverSampler.sample(request(Optional.empty()), AREA, cell -> Optional.ofNullable(field.get(cell)),
                OPEN_PATHS, Limits.STANDARD);
        assertFalse(before.candidates().isEmpty());
        field.clear();
        assertEquals(before, CoverSampler.sample(request(Optional.empty()), AREA, snapshot, OPEN_PATHS, Limits.STANDARD));
    }

    // Village geometry and the real selector

    @Test
    void villageSquareOffersEverySideFirst() {
        List<Candidate> found = squareSample(TICK, Optional.empty(), village(TICK)).candidates();
        assertEquals(List.of(new Point(49, 64, -3), new Point(47, 64, 3), new Point(46, 64, 2), new Point(50, 64, -2)),
                found.subList(0, 4).stream().map(Candidate::cell).toList());
        assertEquals(List.of(Access.REACHABLE, Access.REACHABLE, Access.REACHABLE, Access.UNKNOWN),
                found.subList(0, 4).stream().map(Candidate::access).toList());
        assertEquals(new Walls(Wall.LOW, Wall.NONE, Wall.NONE, Wall.NONE), found.getFirst().walls());
        assertEquals(4, found.getFirst().steps());
        assertTrue(found.getFirst().onPoint());
    }

    @Test
    void villageCandidatesMatchTheBlueprint() {
        int total = 0;
        for (var route : VILLAGE.routes())
            for (Point at : route.waypoints()) {
                var request = new Request(new InfantryTactics.Point(at.x() + 0.5, at.y(), at.z() + 0.5), TICK, 0,
                        Optional.empty());
                Sample sample = CoverSampler.sample(request, SQUARE, village(TICK), walker(TICK), Limits.STANDARD);
                assertTrue(sample.probes() <= 768 && sample.checks() <= 3);
                for (Candidate c : sample.candidates()) {
                    Point p = c.cell();
                    assertTrue(VILLAGE.standable(p), "Not standable: " + p);
                    assertTrue(Math.abs(p.x() - at.x()) + Math.abs(p.z() - at.z()) <= CoverSelector.MAX_STEPS);
                    for (Wall wall : List.of(c.walls().east(), c.walls().west(), c.walls().south(), c.walls().north()))
                        if (wall != Wall.NONE) total++;
                    if (c.walls().east() == Wall.HIGH) assertTrue(solid(p, 1, 0, 0) && solid(p, 1, 1, 0));
                    if (c.walls().north() == Wall.HIGH) assertTrue(solid(p, 0, 0, -1) && solid(p, 0, 1, -1));
                }
            }
        assertTrue(total > 0);
    }

    @Test
    void selectorTakesKeepsAndDropsSampledCover() {
        Point cover = new Point(49, 64, -3);
        var taken = select(TICK, squareSample(TICK, Optional.empty(), village(TICK)), Optional.empty());
        assertEquals(Optional.of(cover), cell(taken));
        assertEquals(new InfantryTactics.Point(49.5, 64, -2.5),
                CoverSelector.steer(taken, order(TICK), movement(TICK)));

        var kept = select(TICK + 10, squareSample(TICK + 10, cell(taken), village(TICK + 10)), Optional.of(taken));
        assertEquals(Optional.of(cover), cell(kept));
        assertEquals(TICK + 10, kept.claim().orElseThrow().spot().observed());

        Terrain rubble = at -> at.equals(cover) ? Optional.of(new Reading(Fill.SOLID, TICK + 20))
                : village(TICK + 20).read(at);
        var dropped = select(TICK + 20, squareSample(TICK + 20, cell(kept), rubble), Optional.of(kept));
        assertEquals(Optional.empty(), cell(dropped));
    }

    @Test
    void selectorKeepsAnUnansweredClaimOnlyUntilItExpires() {
        var taken = select(TICK, squareSample(TICK, Optional.empty(), village(TICK)), Optional.empty());
        assertTrue(cell(taken).isPresent());
        var waiting = select(TICK + 20, squareSample(TICK + 20, cell(taken), NOTHING), Optional.of(taken));
        assertEquals(cell(taken), cell(waiting));
        var expired = select(TICK + 21, squareSample(TICK + 21, cell(waiting), NOTHING), Optional.of(waiting));
        assertEquals(Optional.empty(), cell(expired));
    }

    @Test
    void selectorNeverTakesUncheckedCover() {
        Sample sample = CoverSampler.sample(new Request(OBJECTIVE, TICK, 0, Optional.empty()), SQUARE, village(TICK),
                (from, to) -> Optional.empty(), Limits.STANDARD);
        assertFalse(sample.candidates().isEmpty());
        assertEquals(Optional.empty(), cell(select(TICK, sample, Optional.empty())));
    }

    // Fixtures

    /** Flat ground with its surface at feet level 64, plus the given solid cells. */
    private static Map<Point, Reading> field(long observed, Point... solid) {
        var blocks = Set.of(solid);
        var cells = new HashMap<Point, Reading>();
        for (int x = FIELD.min().x(); x <= FIELD.max().x(); x++)
            for (int y = FIELD.min().y(); y <= FIELD.max().y(); y++)
                for (int z = FIELD.min().z(); z <= FIELD.max().z(); z++) {
                    var cell = new Point(x, y, z);
                    cells.put(cell, new Reading(y < 64 || blocks.contains(cell) ? Fill.SOLID : Fill.CLEAR, observed));
                }
        return cells;
    }

    private static Request request(Optional<Point> claim) {
        return new Request(new InfantryTactics.Point(0.5, 64, 0.5), TICK, 0, claim);
    }

    private static Sample sample(Map<Point, Reading> field, Paths paths) {
        return CoverSampler.sample(request(Optional.empty()), AREA, new TerrainSnapshot(field), paths,
                new Limits(CoverSampler.MAX_PROBES, CoverSampler.MAX_CHECKS));
    }

    private static Sample sample(Map<Point, Reading> field, Point claim, Paths paths) {
        return CoverSampler.sample(request(Optional.of(claim)), AREA, new TerrainSnapshot(field), paths, Limits.STANDARD);
    }

    /** A two-high pillar on every third cell, which leaves far more spots than the cap. */
    private static Sample pillars(int turn, Set<Point> checked) {
        var solid = new ArrayList<Point>();
        for (int x = -12; x <= 12; x += 3)
            for (int z = -12; z <= 12; z += 3)
                for (int y = 64; y <= 65; y++) solid.add(new Point(x, y, z));
        var request = new Request(new InfantryTactics.Point(1.5, 64, 1.5), TICK, turn, Optional.empty());
        return CoverSampler.sample(request, AREA, new TerrainSnapshot(field(TICK, solid.toArray(Point[]::new))),
                (from, to) -> {
                    checked.add(to);
                    return OPEN_PATHS.check(from, to);
                }, new Limits(CoverSampler.MAX_PROBES, 3));
    }

    private static Optional<Candidate> find(Sample sample, Point cell) {
        return sample.candidates().stream().filter(c -> c.cell().equals(cell)).findFirst();
    }

    private static Terrain village(long observed) {
        int ground = VILLAGE.clearance().min().y() - 1;
        return cell -> cell.y() < ground ? Optional.empty() : Optional.of(
                new Reading(VILLAGE.materialAt(cell).isPresent() ? Fill.SOLID : Fill.CLEAR, observed));
    }

    private static boolean solid(Point p, int x, int y, int z) {
        return VILLAGE.materialAt(new Point(p.x() + x, p.y() + y, p.z() + z)).isPresent();
    }

    /** Level walk through the blueprint, standing in for Main's navigation. */
    private static Paths walker(long tick) {
        return (from, to) -> {
            var steps = new HashMap<Point, Integer>();
            var queue = new ArrayDeque<Point>();
            steps.put(from, 0);
            queue.add(from);
            while (!queue.isEmpty() && !steps.containsKey(to)) {
                Point at = queue.remove();
                int next = steps.get(at) + 1;
                if (next > 2 * CoverSelector.MAX_STEPS) continue;
                for (Point side : List.of(new Point(at.x() + 1, at.y(), at.z()), new Point(at.x() - 1, at.y(), at.z()),
                        new Point(at.x(), at.y(), at.z() + 1), new Point(at.x(), at.y(), at.z() - 1)))
                    if (VILLAGE.standable(side) && steps.putIfAbsent(side, next) == null) queue.add(side);
            }
            Integer found = steps.get(to);
            return Optional.of(new Walk(found != null, found == null ? 0 : found, tick));
        };
    }

    private static Sample squareSample(long tick, Optional<Point> claim, Terrain terrain) {
        return CoverSampler.sample(new Request(OBJECTIVE, tick, 0, claim), SQUARE, terrain, walker(tick), Limits.STANDARD);
    }

    private static InfantryTactics.Snapshot snapshot(long tick) {
        var objective = new InfantryTactics.Objective(OBJECTIVE, OBJECTIVE, true,
                InfantryTactics.Pressure.CONTESTED, 60, 20);
        return new InfantryTactics.Snapshot(SCOPE, tick, objective,
                new InfantryTactics.Squad(0, 0, Optional.empty()),
                Optional.of(new InfantryTactics.Contact(new UUID(0, 3), THREAT)), false, 1, Optional.empty());
    }

    private static InfantryTactics.Decision order(long tick) {
        return InfantryTactics.decide(snapshot(tick), Optional.empty());
    }

    private static PathRecovery.Memory movement(long tick) {
        return PathRecovery.observe(new PathRecovery.Observation(SCOPE, 1, tick, OBJECTIVE, Optional.empty()),
                Optional.empty());
    }

    private static CoverSelector.Memory select(long tick, Sample sample, Optional<CoverSelector.Memory> previous) {
        var member = new CoverSelector.Member(snapshot(tick), order(tick), movement(tick), sample.candidates(),
                List.of(), previous);
        return CoverSelector.selectSquad(List.of(member)).get(SCOPE.soldier());
    }

    private static Optional<Point> cell(CoverSelector.Memory memory) {
        return memory.claim().map(c -> c.spot().cell());
    }
}
