package org.brokenaccord.cover;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongFunction;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.cover.CoverSelector.Access;
import org.brokenaccord.cover.CoverSelector.Candidate;
import org.brokenaccord.cover.CoverSelector.Member;
import org.brokenaccord.cover.CoverSelector.Memory;
import org.brokenaccord.cover.CoverSelector.Wall;
import org.brokenaccord.cover.CoverSelector.Walls;
import org.brokenaccord.infantry.InfantryTactics;
import org.brokenaccord.infantry.InfantryTactics.Contact;
import org.brokenaccord.infantry.InfantryTactics.Decision;
import org.brokenaccord.infantry.InfantryTactics.Intent;
import org.brokenaccord.infantry.InfantryTactics.Objective;
import org.brokenaccord.infantry.InfantryTactics.Point;
import org.brokenaccord.infantry.InfantryTactics.Pressure;
import org.brokenaccord.infantry.InfantryTactics.Role;
import org.brokenaccord.infantry.InfantryTactics.Scope;
import org.brokenaccord.infantry.InfantryTactics.Snapshot;
import org.brokenaccord.infantry.InfantryTactics.Squad;
import org.brokenaccord.pathrecovery.PathRecovery;
import org.brokenaccord.village.VillageBlueprint;
import org.junit.jupiter.api.Test;

/** Runs the real tactics and recovery steps before each cover decision, as Main would. */
class CoverSelectorTest {
    private static final int FEET = 64;
    private static final UUID MATCH = new UUID(1, 1);
    private static final Walls OPEN = new Walls(Wall.NONE, Wall.NONE, Wall.NONE, Wall.NONE);
    private static final Walls EAST = new Walls(Wall.HIGH, Wall.NONE, Wall.NONE, Wall.NONE);
    private static final Walls NORTH = new Walls(Wall.NONE, Wall.NONE, Wall.NONE, Wall.HIGH);
    private static final PathRecovery.Terrain NO_TERRAIN = new PathRecovery.Terrain(
            new Bounds(new BattlefieldPlan.Point(-64, 0, -64), new BattlefieldPlan.Point(64, 128, 64)), Set.of());

    /** Main's side of the contract for one soldier. */
    private static final class Bot {
        final UUID id;
        Scope scope;
        Point position;
        Point slot = at(0, 0);
        Point center = at(0, 0);
        boolean onPoint;
        Pressure pressure = Pressure.QUIET;
        int secondsLeft = 90;
        int nearby = -1;
        Optional<Point> rally = Optional.empty();
        long revision = 1;
        Optional<Contact> visible = Optional.empty();
        LongFunction<List<Candidate>> sample = tick -> List.of();
        List<Point> friends = List.of();

        Optional<Point> ordered = Optional.empty();
        Optional<InfantryTactics.Memory> tactics = Optional.empty();
        Optional<PathRecovery.Memory> movement = Optional.empty();
        Optional<Memory> cover = Optional.empty();
        Decision order;

        Bot(int number, int x, int z) {
            id = new UUID(0, number);
            scope = new Scope(MATCH, 0, id, Role.ATTACKER);
            position = at(x, z);
        }

        Bot sees(int x, int z) {
            visible = Optional.of(new Contact(new UUID(9, 9), at(x, z)));
            return this;
        }

        Optional<BattlefieldPlan.Point> cell() {
            return cover.orElseThrow().claim().map(c -> c.spot().cell());
        }

        boolean covered() { return cell().isPresent(); }

        /** Walk back and forth so PathRecovery sees ordinary movement. */
        void pace(long tick, int x) { position = at(x, tick / 10 % 2 == 0 ? 0 : 2); }
    }

    private static Point at(int x, int z) { return new Point(x + 0.5, FEET, z + 0.5); }

    private static BattlefieldPlan.Point cell(int x, int z) { return new BattlefieldPlan.Point(x, FEET, z); }

    private static Candidate spot(long tick, int x, int z, int steps, Walls walls) {
        return new Candidate(cell(x, z), tick, Access.REACHABLE, steps, walls, false);
    }

    private static Candidate onPoint(long tick, int x, int z, int steps, Walls walls) {
        return new Candidate(cell(x, z), tick, Access.REACHABLE, steps, walls, true);
    }

    private static List<Member> prepare(long tick, Bot... bots) {
        var snapshots = new ArrayList<Snapshot>();
        for (Bot bot : bots) {
            bot.movement = Optional.of(PathRecovery.observe(new PathRecovery.Observation(
                    bot.scope, bot.revision, tick, bot.position, bot.ordered), bot.movement));
            int others = bots.length - 1;
            snapshots.add(new Snapshot(bot.scope, tick,
                    new Objective(bot.slot, bot.center, bot.onPoint, bot.pressure, bot.secondsLeft, 20),
                    new Squad(others, bot.nearby < 0 ? others : bot.nearby, bot.rally), bot.visible,
                    bot.movement.get().blocked(), bot.revision, Optional.empty()));
        }
        var tactical = new ArrayList<InfantryTactics.Member>();
        for (int i = 0; i < bots.length; i++)
            tactical.add(new InfantryTactics.Member(snapshots.get(i), bots[i].tactics));
        Map<UUID, Decision> orders = InfantryTactics.decideSquad(tactical);

        var members = new ArrayList<Member>();
        for (int i = 0; i < bots.length; i++) {
            Bot bot = bots[i];
            bot.order = orders.get(bot.id);
            bot.tactics = Optional.of(bot.order.memory());
            bot.movement = Optional.of(PathRecovery.reroute(bot.movement.get(), bot.order, NO_TERRAIN));
            members.add(new Member(snapshots.get(i), bot.order, bot.movement.get(), bot.sample.apply(tick),
                    bot.friends, bot.cover));
        }
        return members;
    }

    private static void pass(long tick, Bot... bots) {
        Map<UUID, Memory> chosen = CoverSelector.selectSquad(prepare(tick, bots));
        for (Bot bot : bots) {
            bot.cover = Optional.of(chosen.get(bot.id));
            bot.ordered = Optional.of(CoverSelector.steer(bot.cover.get(), bot.order, bot.movement.get()));
        }
    }

    /** Attacker walking east toward an enemy, with one good spot three steps ahead. */
    private static Bot advancing() {
        Bot bot = new Bot(1, -20, 0).sees(-4, 0);
        bot.sample = tick -> List.of(spot(tick, -17, 0, 3, EAST));
        return bot;
    }

    // Village obstacles

    /** Stands in for Main's sampler. Reads blueprint blocks only and knows no actors. */
    private static List<Candidate> villageSample(VillageBlueprint village, long tick, Point from, int sector) {
        var steps = new HashMap<BattlefieldPlan.Point, Integer>();
        var queue = new ArrayDeque<BattlefieldPlan.Point>();
        var start = new BattlefieldPlan.Point((int) Math.floor(from.x()), FEET, (int) Math.floor(from.z()));
        var zone = village.plan().sectors().get(sector);
        var found = new ArrayList<Candidate>();
        steps.put(start, 0);
        queue.add(start);
        while (!queue.isEmpty() && found.size() < CoverSelector.MAX_CANDIDATES) {
            var at = queue.remove();
            Walls walls = new Walls(wall(village, at, 1, 0), wall(village, at, -1, 0),
                    wall(village, at, 0, 1), wall(village, at, 0, -1));
            int x = at.x() - zone.center().x(), z = at.z() - zone.center().z();
            if (!walls.equals(OPEN)) found.add(new Candidate(at, tick, Access.REACHABLE, steps.get(at), walls,
                    x * x + z * z <= zone.radius() * zone.radius()));
            if (steps.get(at) == CoverSelector.MAX_STEPS) continue;
            for (int[] side : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                var next = new BattlefieldPlan.Point(at.x() + side[0], FEET, at.z() + side[1]);
                if (village.standable(next) && steps.putIfAbsent(next, steps.get(at) + 1) == null) queue.add(next);
            }
        }
        return found;
    }

    private static Wall wall(VillageBlueprint village, BattlefieldPlan.Point feet, int dx, int dz) {
        var low = new BattlefieldPlan.Point(feet.x() + dx, feet.y(), feet.z() + dz);
        var high = new BattlefieldPlan.Point(low.x(), low.y() + 1, low.z());
        if (village.materialAt(low).isEmpty()) return Wall.NONE;
        return village.materialAt(high).isEmpty() ? Wall.LOW : Wall.HIGH;
    }

    private static Bot inVillage(int x, int z) {
        VillageBlueprint village = VillageBlueprint.create("brokenaccord:test", cell(0, 0));
        Bot bot = new Bot(1, x, z);
        bot.scope = new Scope(MATCH, 1, bot.id, Role.ATTACKER);
        bot.slot = at(48, 0);
        bot.center = at(48, 0);
        bot.sample = tick -> villageSample(village, tick, bot.position, 1);
        return bot;
    }

    @Test void villageBarrierShieldsTheAdvance() {
        Bot bot = inVillage(33, -2).sees(47, -2);
        pass(100, bot);
        // West face of the barrier at x 37, straight ahead.
        assertEquals(Optional.of(cell(36, -2)), bot.cell());
        assertEquals(Optional.of(at(36, -2)), bot.ordered);
        assertEquals(Intent.ADVANCE, bot.order.intent());
    }

    @Test void villageCoverFacesThePerceivedEnemy() {
        Bot bot = inVillage(33, -2).sees(22, -2);
        pass(100, bot);
        // An enemy behind makes the far side of the same barrier the useful one.
        assertEquals(Optional.of(cell(38, 0)), bot.cell());
    }

    @Test void villageCapturerStaysInsideTheZone() {
        Bot bot = inVillage(50, 0).sees(60, 0);
        bot.onPoint = true;
        bot.pressure = Pressure.CAPTURING;
        assertTrue(bot.sample.apply(100).stream().anyMatch(c -> !c.onPoint() && c.walls().east() == Wall.HIGH),
                "The sample must offer tempting cover outside the zone");
        pass(100, bot);
        Candidate spot = bot.cover.orElseThrow().claim().orElseThrow().spot();
        assertTrue(spot.onPoint());
        assertEquals(Wall.LOW, spot.walls().east());
        assertEquals(Intent.SECURE, bot.order.intent());
    }

    // Perception

    @Test void coverNeedsAPerceivedEnemy() {
        Bot bot = advancing();
        bot.visible = Optional.empty();
        pass(100, bot);
        assertFalse(bot.covered());
        assertEquals(Optional.of(bot.slot), bot.ordered);
    }

    @Test void rememberedEnemyExpires() {
        Bot bot = advancing();
        pass(100, bot);
        bot.position = at(-17, 0);
        bot.visible = Optional.empty();
        for (long tick = 110; tick <= 130; tick += 10) {
            pass(tick, bot);
            assertTrue(bot.covered(), "tick " + tick);
        }
        pass(139, bot);
        assertTrue(bot.covered());
        pass(140, bot);
        assertFalse(bot.covered());
        assertEquals(Optional.of(bot.slot), bot.ordered);
    }

    @Test void sightingsAreNotSharedWithinTheSquad() {
        Bot aware = advancing();
        Bot unaware = new Bot(2, -20, 8);
        unaware.sample = tick -> List.of(spot(tick, -17, 8, 3, EAST));
        Bot third = new Bot(3, -30, 20), fourth = new Bot(4, -30, -20);
        pass(100, aware, unaware, third, fourth);
        assertTrue(aware.covered());
        assertFalse(unaware.covered());
    }

    // Candidate checks

    private static boolean accepts(Candidate candidate) {
        Bot bot = advancing();
        bot.sample = tick -> List.of(candidate);
        pass(100, bot);
        return bot.covered();
    }

    @Test void rejectsStaleOrUnreachableCover() {
        assertTrue(accepts(spot(80, -17, 0, 3, EAST)));
        assertFalse(accepts(spot(79, -17, 0, 3, EAST)));
        assertFalse(accepts(new Candidate(cell(-17, 0), 100, Access.UNREACHABLE, 3, EAST, false)));
        assertFalse(accepts(new Candidate(cell(-17, 0), 100, Access.UNKNOWN, 3, EAST, false)));
        assertTrue(accepts(spot(100, -17, 0, CoverSelector.MAX_STEPS, EAST)));
        assertFalse(accepts(spot(100, -17, 0, CoverSelector.MAX_STEPS + 1, EAST)));
    }

    @Test void rejectsExposedRetreatingOrPointBlankCover() {
        assertFalse(accepts(spot(100, -17, 0, 3, OPEN)));
        assertFalse(accepts(spot(100, -17, 0, 3, NORTH)));
        assertTrue(accepts(spot(100, -22, 0, 2, EAST)));
        assertFalse(accepts(spot(100, -23, 0, 3, EAST)));
        assertFalse(accepts(spot(100, -8, 0, 9, EAST)));
    }

    @Test void elevatedEnemySeesOverCover() {
        Walls low = new Walls(Wall.LOW, Wall.NONE, Wall.NONE, Wall.NONE);
        for (var expected : Map.of(0, List.of(true, true), 4, List.of(true, false), 10, List.of(false, false)).entrySet())
            for (int i = 0; i < 2; i++) {
                Bot bot = advancing();
                Walls walls = i == 0 ? EAST : low;
                bot.visible = Optional.of(new Contact(new UUID(9, 9), new Point(-3.5, FEET + expected.getKey(), 0.5)));
                bot.sample = tick -> List.of(spot(tick, -17, 0, 3, walls));
                pass(100, bot);
                assertEquals(expected.getValue().get(i), bot.covered(), "rise " + expected.getKey() + " wall " + i);
            }
    }

    @Test void heldCoverIsDroppedWhenItsObservationAges() {
        Bot bot = advancing();
        pass(100, bot);
        bot.position = at(-17, 0);
        bot.sample = tick -> List.of();
        pass(120, bot);
        assertTrue(bot.covered());
        pass(121, bot);
        assertFalse(bot.covered());
    }

    @Test void heldCoverIsDroppedWhenItBecomesUnreachable() {
        Bot bot = advancing();
        pass(100, bot);
        bot.sample = tick -> List.of(new Candidate(cell(-17, 0), tick, Access.UNREACHABLE, 0, EAST, false));
        pass(110, bot);
        assertFalse(bot.covered());
    }

    // Oscillation

    @Test void betterCoverDoesNotPullASoldierAway() {
        Bot bot = advancing();
        bot.sample = tick -> List.of(spot(tick, -17, 4, 7, EAST));
        pass(100, bot);
        bot.sample = tick -> List.of(spot(tick, -17, 4, 7, EAST), spot(tick, -17, 0, 1, EAST));
        for (long tick = 110; tick < 200; tick += 10) {
            bot.pace(tick, -20);
            pass(tick, bot);
            assertEquals(Optional.of(cell(-17, 4)), bot.cell(), "tick " + tick);
        }
    }

    @Test void pauseShortOfTheObjectiveEndsAndRearms() {
        Bot bot = advancing();
        bot.sample = tick -> List.of(spot(tick, -17, 0, 3, EAST), spot(tick, -17, 6, 9, EAST));
        for (long tick = 100; tick < 400; tick += 10) {
            bot.pace(tick, -20);
            pass(tick, bot);
            assertEquals(tick < 200, bot.covered(), "tick " + tick);
        }
        bot.pace(400, -20);
        pass(400, bot);
        // The first cell was left at 200 and stays out of use longer than the pause timer.
        assertEquals(Optional.of(cell(-17, 6)), bot.cell());
    }

    @Test void coverOnThePointMayBeHeld() {
        Bot bot = new Bot(1, -2, 0).sees(12, 0);
        bot.onPoint = true;
        bot.pressure = Pressure.CAPTURING;
        bot.sample = tick -> List.of(onPoint(tick, -2, 0, 0, EAST));
        for (long tick = 100; tick <= 600; tick += 10) {
            pass(tick, bot);
            assertEquals(Optional.of(cell(-2, 0)), bot.cell(), "tick " + tick);
        }
    }

    @Test void briefExposureIsToleratedAndFlankedCoverIsNotRevisited() {
        Bot bot = advancing();
        bot.sample = tick -> List.of(spot(tick, -17, 0, 3, EAST), spot(tick, -17, 6, 9, NORTH));
        for (long tick = 100; tick <= 200; tick += 10) {
            boolean flanked = tick >= 110 && tick <= 140;
            if (flanked) bot.sees(-18, -20);
            else bot.sees(-4, 0);
            bot.pace(tick, -20);
            pass(tick, bot);
            Optional<BattlefieldPlan.Point> expected = tick <= 120 ? Optional.of(cell(-17, 0))
                    : tick >= 140 && tick <= 160 ? Optional.of(cell(-17, 6)) : Optional.empty();
            assertEquals(expected, bot.cell(), "tick " + tick);
        }
    }

    // Spacing and squad movement

    @Test void claimedDestinationDoesNotFreeOccupiedSpace() {
        Bot first = new Bot(1, -20, 0).sees(0, 0);
        Bot second = new Bot(2, -20, 4).sees(0, 0);
        first.sample = tick -> List.of(onPoint(tick, -16, 0, 4, EAST));
        second.sample = tick -> List.of(onPoint(tick, -20, 1, 3, EAST));
        pass(100, first, second);
        assertTrue(first.covered());
        assertFalse(second.covered());
    }

    @Test void squadmatesSpreadOutAndRosterOrderDoesNotMatter() {
        var results = new ArrayList<List<Optional<BattlefieldPlan.Point>>>();
        for (boolean reversed : new boolean[]{false, true}) {
            Bot first = new Bot(1, -20, 0).sees(0, 0), second = new Bot(2, -20, 3).sees(0, 0);
            LongFunction<List<Candidate>> sample = tick -> {
                var list = new ArrayList<>(List.of(onPoint(tick, -16, 0, 4, EAST),
                        onPoint(tick, -16, 1, 5, EAST), onPoint(tick, -16, 4, 8, EAST)));
                if (reversed) Collections.reverse(list);
                return list;
            };
            first.sample = sample;
            second.sample = sample;
            if (reversed) pass(100, second, first);
            else pass(100, first, second);
            results.add(List.of(first.cell(), second.cell()));
        }
        assertEquals(List.of(Optional.of(cell(-16, 0)), Optional.of(cell(-16, 4))), results.getFirst());
        assertEquals(results.getFirst(), results.getLast());
    }

    @Test void halfTheSquadKeepsAdvancing() {
        Bot[] squad = new Bot[4];
        for (int i = 0; i < squad.length; i++) {
            int z = i * 5 - 8;
            squad[i] = new Bot(i + 1, -20, z).sees(0, 0);
            squad[i].sample = tick -> List.of(spot(tick, -17, z, 3, EAST));
        }
        pass(100, squad);
        assertEquals(2, Arrays.stream(squad).filter(Bot::covered).count());
        for (Bot bot : squad) if (!bot.covered()) assertEquals(Optional.of(bot.slot), bot.ordered);
    }

    @Test void friendsOutsideTheSquadAreRespected() {
        Bot bot = advancing();
        bot.sample = tick -> List.of(spot(tick, -17, 0, 3, EAST), spot(tick, -17, 6, 9, EAST));
        bot.friends = List.of(at(-17, 0));
        pass(100, bot);
        assertEquals(Optional.of(cell(-17, 6)), bot.cell());

        bot.friends = List.of(at(-17, 4));
        pass(110, bot);
        assertTrue(bot.covered(), "Someone passing nearby does not evict a claim");

        bot.friends = List.of(at(-17, 6));
        pass(120, bot);
        assertFalse(bot.covered(), "Another soldier got there first");
    }

    // Objective constraints

    @Test void finalSecondsAndContestedPointAcceptOnlyCoverOnThePoint() {
        for (boolean lateRound : new boolean[]{true, false}) {
            Bot bot = advancing();
            if (lateRound) bot.secondsLeft = 15;
            else bot.pressure = Pressure.CONTESTED;
            pass(100, bot);
            assertFalse(bot.covered());

            Bot closer = advancing();
            if (lateRound) closer.secondsLeft = 15;
            else closer.pressure = Pressure.CONTESTED;
            closer.sample = tick -> List.of(onPoint(tick, -17, 0, 3, EAST));
            pass(100, closer);
            assertTrue(closer.covered());
        }
    }

    @Test void changedObjectiveEndsCoverShortOfThePoint() {
        Bot bot = advancing();
        pass(100, bot);
        assertTrue(bot.covered());
        bot.pressure = Pressure.CONTESTED;
        pass(110, bot);
        assertFalse(bot.covered());
    }

    @Test void retaskingAndNewScopesEndCover() {
        Bot bot = advancing();
        pass(100, bot);
        bot.revision++;
        pass(110, bot);
        assertFalse(bot.covered());

        Bot moved = advancing();
        pass(100, moved);
        moved.scope = new Scope(MATCH, 1, moved.id, Role.ATTACKER);
        moved.visible = Optional.empty();
        pass(110, moved);
        assertFalse(moved.covered());
        assertTrue(moved.cover.orElseThrow().left().isEmpty());
    }

    // Cooperation with the existing controllers

    @Test void regroupOrdersAreLeftAlone() {
        Bot lead = new Bot(1, 20, 20);
        Bot isolated = new Bot(2, -20, 0).sees(-4, 0);
        isolated.sample = tick -> List.of(spot(tick, -17, 0, 3, EAST));
        isolated.nearby = 0;
        isolated.rally = Optional.of(at(-26, 0));
        pass(100, lead, isolated);
        assertEquals(Intent.REGROUP, isolated.order.intent());
        assertFalse(isolated.covered());
        assertEquals(isolated.rally, isolated.ordered);
    }

    @Test void pathRecoveryTakesOverFromUnreachedCover() {
        Bot bot = advancing();
        bot.sample = tick -> List.of(spot(tick, -17, 0, 3, EAST), spot(tick, -17, 6, 9, EAST));
        for (long tick = 100; tick <= 130; tick += 10) {
            pass(tick, bot);
            assertEquals(Optional.of(cell(-17, 0)), bot.cell(), "tick " + tick);
        }
        pass(140, bot);
        assertTrue(bot.movement.orElseThrow().blocked());
        assertFalse(bot.covered());
        assertEquals(Optional.of(bot.slot), bot.ordered);

        bot.position = at(-20, 2);
        pass(150, bot);
        assertFalse(bot.movement.orElseThrow().blocked());
        assertEquals(Optional.of(cell(-17, 6)), bot.cell(), "The cell that could not be reached is not retried");
    }

    @Test void steerIgnoresCoverFromAnotherPass() {
        Bot bot = advancing();
        pass(100, bot);
        Memory old = bot.cover.orElseThrow();
        prepare(110, bot);
        assertEquals(bot.slot, CoverSelector.steer(old, bot.order, bot.movement.orElseThrow()));
    }

    // Input contract

    @Test void rejectsInvalidInput() {
        Bot future = advancing();
        future.sample = tick -> List.of(spot(tick + 1, -17, 0, 3, EAST));
        assertThrows(IllegalArgumentException.class, () -> pass(100, future));

        Bot repeated = advancing();
        repeated.sample = tick -> List.of(spot(tick, -17, 0, 3, EAST), spot(tick, -17, 0, 4, EAST));
        assertThrows(IllegalArgumentException.class, () -> pass(100, repeated));

        Bot crowded = advancing();
        crowded.sample = tick -> Collections.nCopies(CoverSelector.MAX_CANDIDATES + 1, spot(tick, -17, 0, 3, EAST));
        assertThrows(IllegalArgumentException.class, () -> pass(100, crowded));

        assertThrows(IllegalArgumentException.class, () -> CoverSelector.selectSquad(List.of()));
        List<Member> pair = prepare(100, new Bot(1, -20, 0), new Bot(2, -20, 4));
        assertThrows(IllegalArgumentException.class, () -> CoverSelector.selectSquad(pair.subList(0, 1)));
        assertThrows(IllegalArgumentException.class,
                () -> CoverSelector.selectSquad(List.of(pair.getFirst(), pair.getFirst())));
    }

    @Test void rejectsAReplayedPass() {
        Bot bot = advancing();
        List<Member> first = prepare(100, bot);
        Memory memory = CoverSelector.selectSquad(first).get(bot.id);
        Member now = first.getFirst();
        Member replay = new Member(now.snapshot(), now.order(), now.movement(), now.candidates(), now.friends(),
                Optional.of(memory));
        assertThrows(IllegalArgumentException.class, () -> CoverSelector.selectSquad(List.of(replay)));
    }
}
