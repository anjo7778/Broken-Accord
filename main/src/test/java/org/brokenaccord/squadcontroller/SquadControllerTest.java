package org.brokenaccord.squadcontroller;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.cover.CoverSelector;
import org.brokenaccord.coversampling.CoverSampler;
import org.brokenaccord.coversampling.CoverSampler.Fill;
import org.brokenaccord.coversampling.CoverSampler.Reading;
import org.brokenaccord.coversampling.CoverSampler.Walk;
import org.brokenaccord.infantry.InfantryTactics;
import org.brokenaccord.infantry.InfantryTactics.Assignment;
import org.brokenaccord.infantry.InfantryTactics.Contact;
import org.brokenaccord.infantry.InfantryTactics.Intent;
import org.brokenaccord.infantry.InfantryTactics.Pressure;
import org.brokenaccord.infantry.InfantryTactics.Role;
import org.brokenaccord.infantry.InfantryTactics.Scope;
import org.brokenaccord.pathrecovery.PathRecovery;
import org.brokenaccord.squadcontroller.SquadController.Front;
import org.brokenaccord.squadcontroller.SquadController.Ground;
import org.brokenaccord.squadcontroller.SquadController.Member;
import org.brokenaccord.squadcontroller.SquadController.Order;
import org.brokenaccord.village.VillageBlueprint;
import org.junit.jupiter.api.Test;

class SquadControllerTest {
    private static final UUID MATCH = new UUID(1, 1);
    private static final UUID ENEMY = new UUID(2, 1);
    private static final VillageBlueprint MAP = VillageBlueprint.create("brokenaccord:village", cell(0, 0));
    private static final Front GATE = front(VillageBlueprint.CHECKPOINT, Pressure.QUIET);
    private static final Front SQUARE = front(VillageBlueprint.VILLAGE, Pressure.CONTESTED);
    private static final Point TROUGH = cell(49, -3);
    private static final Contact EAST = new Contact(ENEMY, at(60, -3));

    private static Point cell(int x, int z) { return new Point(x, 64, z); }

    private static InfantryTactics.Point at(int x, int z) {
        return new InfantryTactics.Point(x + 0.5, 64, z + 0.5);
    }

    private static Front front(int index, Pressure pressure) {
        var sector = MAP.plan().sectors().get(index);
        return new Front(index, new CoverSampler.Area(MAP.plan().bounds(), sector.center(), sector.radius()),
                pressure, 60, 20);
    }

    // Script only the server inputs. All four movement policies and the blueprint are real.
    private static final class Actor {
        final UUID id;
        InfantryTactics.Point position, issued, rally, slot;
        boolean onPoint;
        Contact visible;
        Assignment assignment;
        long revision = 1;
        List<InfantryTactics.Point> friends = List.of();
        final List<Point> checked = new ArrayList<>();
        Point reachable;
        boolean unanswered;
        long pathOffset;

        Actor(int number, int x, int z) {
            id = new UUID(0, number);
            position = at(x, z);
        }

        Member input(long tick, Front front) {
            var goal = slot == null ? at(front.area().center().x(), 0) : slot;
            return new Member(id, revision, position, Optional.ofNullable(issued), goal, onPoint, 0,
                    Optional.ofNullable(rally), Optional.ofNullable(assignment), Optional.ofNullable(visible),
                    friends, (from, to) -> {
                        checked.add(to);
                        if (unanswered) return Optional.empty();
                        int steps = Math.abs(from.x() - to.x()) + Math.abs(from.z() - to.z());
                        return Optional.of(new Walk(to.equals(reachable) && MAP.standable(to), steps, tick + pathOffset));
                    });
        }
    }

    private static Actor observer(int number) {
        Actor actor = new Actor(number, 48, 0);
        actor.visible = EAST;
        actor.reachable = TROUGH;
        actor.onPoint = true;
        return actor;
    }

    private static Actor atBarrier(int number) {
        Actor actor = new Actor(number, -12, 0);
        actor.visible = new Contact(ENEMY, at(2, 0));
        actor.reachable = cell(-12, 0);
        return actor;
    }

    private static final class Pass {
        final SquadController controller;
        long groundOffset, readingOffset;
        int probes, recoveries;

        Pass(Role role) { controller = new SquadController(MATCH, role); }

        Map<UUID, Order> run(long tick, Front front, Actor... living) {
            var actors = Arrays.stream(living).map(a -> a.input(tick, front)).toList();
            var result = controller.orders(tick, front, actors, cell -> {
                probes++;
                if (cell.y() < 63) return Optional.empty();
                var fill = MAP.materialAt(cell).isPresent() ? Fill.SOLID : Fill.CLEAR;
                return Optional.of(new Reading(fill, tick + readingOffset));
            }, (id, from) -> {
                recoveries++;
                // Walk around the end of the staggered road barrier on either approach.
                int side = from.x() < 0 ? -1 : 1;
                var lane = Set.of(cell(12 * side, 0), cell(12 * side, -side), cell(12 * side, -2 * side),
                        cell(12 * side, -3 * side), cell(11 * side, -3 * side),
                        cell(10 * side, -3 * side), cell(9 * side, -3 * side));
                assertTrue(lane.stream().allMatch(MAP::standable));
                return Optional.of(new Ground(tick + groundOffset, new PathRecovery.Terrain(MAP.plan().bounds(), lane)));
            });
            for (Actor a : living) a.issued = result.get(a.id).destination();
            return result;
        }

        Order one(long tick, Front front, Actor actor) { return run(tick, front, actor).get(actor.id); }
    }

    @Test
    void bothSidesUseRealSquareCoverWithoutSharingSightings() {
        for (Role role : Role.values()) {
            Pass pass = new Pass(role);
            Actor a = observer(1), b = new Actor(2, 45, 0);
            b.onPoint = true;
            var orders = pass.run(0, SQUARE, b, a);
            assertEquals(role == Role.ATTACKER ? Intent.SECURE : Intent.HOLD, orders.get(a.id).intent());
            assertTrue(orders.get(a.id).takingCover());
            assertEquals(at(49, -3), a.issued);
            assertEquals(at(48, 0), b.issued);
            a.visible = null;
            var lost = pass.run(5, SQUARE, a, b);
            assertEquals(Optional.of(EAST.position()), lost.get(a.id).watch());
            assertTrue(lost.get(b.id).watch().isEmpty());
            assertTrue(b.checked.isEmpty());
            assertThrows(UnsupportedOperationException.class, orders::clear);
        }
    }

    @Test
    void reachableAnswersArePrivateEvenWithTheSameThreatAndPosition() {
        Actor a = observer(1), b = observer(2);
        a.unanswered = true;
        var orders = new Pass(Role.DEFENDER).run(0, SQUARE, b, a);
        assertTrue(a.checked.contains(TROUGH));
        assertTrue(b.checked.contains(TROUGH));
        assertFalse(orders.get(a.id).takingCover());
        assertTrue(orders.get(b.id).takingCover());
    }

    @Test
    void staleTerrainWithinOneDeploymentCannotStartANewClaim() {
        Actor a = observer(1);
        Pass pass = new Pass(Role.ATTACKER);
        a.visible = null;
        pass.one(0, SQUARE, a);
        a.visible = EAST;
        pass.readingOffset = -21;
        assertFalse(pass.one(30, SQUARE, a).takingCover());
        assertTrue(a.checked.isEmpty());
    }

    @Test
    void stalePathAnswersCannotRefreshAClaimOrKeepAWatchAlive() {
        Pass pass = new Pass(Role.DEFENDER);
        Actor a = observer(1);
        assertTrue(pass.one(100, SQUARE, a).takingCover());
        a.visible = null;
        a.pathOffset = -21;
        assertTrue(pass.one(120, SQUARE, a).takingCover());
        assertEquals(TROUGH, a.checked.getLast());
        assertFalse(pass.one(121, SQUARE, a).takingCover());
        assertEquals(at(48, 0), a.issued);
        assertTrue(pass.one(139, SQUARE, a).watch().isPresent());
        assertTrue(pass.one(140, SQUARE, a).watch().isEmpty());
    }

    @Test
    void refreshPrioritizesClaimAndConfirmedObstructionEndsItImmediately() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor a = observer(1);
        assertTrue(pass.one(0, SQUARE, a).takingCover());
        int probes = pass.probes;
        assertTrue(pass.one(5, SQUARE, a).takingCover());
        assertEquals(probes, pass.probes);
        a.checked.clear();
        assertTrue(pass.one(10, SQUARE, a).takingCover());
        assertEquals(List.of(TROUGH), a.checked);
        a.reachable = null;
        assertFalse(pass.one(20, SQUARE, a).takingCover());
        assertEquals(at(48, 0), a.issued);
    }

    @Test
    void newChecksRotateAndUnknownPathsNeverAuthorizeCover() {
        Pass pass = new Pass(Role.DEFENDER);
        Actor a = observer(1);
        a.unanswered = true;
        assertFalse(pass.one(0, SQUARE, a).takingCover());
        var first = List.copyOf(a.checked);
        assertEquals(CoverSampler.Limits.STANDARD.checks(), first.size());
        a.checked.clear();
        assertFalse(pass.one(10, SQUARE, a).takingCover());
        assertFalse(a.checked.isEmpty());
        assertTrue(a.checked.stream().noneMatch(first::contains));
    }

    @Test
    void anExternalAllyCanReserveAReachableSpot() {
        Pass pass = new Pass(Role.DEFENDER);
        Actor a = observer(1);
        a.friends = List.of(at(49, -3));
        assertFalse(pass.one(0, SQUARE, a).takingCover());
        a.friends = List.of();
        assertTrue(pass.one(5, SQUARE, a).takingCover());
    }

    @Test
    void oneAttackerStillAdvancesWhenEveryMobileMemberWouldRegroup() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor a = atBarrier(1), b = new Actor(2, -25, 0);
        a.rally = at(-19, 0);
        b.rally = at(-18, 0);
        b.visible = a.visible;
        var orders = pass.run(0, GATE, b, a);
        assertEquals(Intent.REGROUP, orders.get(b.id).intent());
        assertEquals(b.rally, b.issued);
        assertEquals(Intent.ADVANCE, orders.get(a.id).intent());
        assertTrue(a.checked.contains(a.reachable));
        assertFalse(orders.get(a.id).takingCover());
        assertEquals(at(0, 0), a.issued);
        assertEquals(Intent.ADVANCE, pass.run(40, GATE, a, b).get(b.id).intent());
    }

    @Test
    void actualCoverDestinationFeedsProgressAndPressureReleasesThePause() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor a = atBarrier(1), b = new Actor(2, -25, 0);
        for (int tick = 0; tick <= 40; tick += 10) {
            b.position = at(-25 + tick / 10, 0);
            assertTrue(pass.run(tick, GATE, a, b).get(a.id).takingCover());
            assertEquals(a.position, a.issued);
        }
        assertEquals(0, pass.recoveries);
        var capture = front(0, Pressure.CAPTURING);
        assertFalse(pass.run(45, capture, a, b).get(a.id).takingCover());
        assertEquals(at(0, 0), a.issued);
    }

    @Test
    void continuouslyRefreshedOffPointCoverStillHasADeadline() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor a = atBarrier(1), b = new Actor(2, -25, 0);
        for (int tick = 0; tick <= 100; tick += 10) {
            b.position = at(-25 + tick / 10, 0);
            var order = pass.run(tick, GATE, b, a).get(a.id);
            assertEquals(tick < 100, order.takingCover());
        }
        assertEquals(at(0, 0), a.issued);
    }

    @Test
    void finalTicketAndCasualtyBothProtectObjectiveProgress() {
        for (boolean casualty : List.of(false, true)) {
            Pass pass = new Pass(Role.ATTACKER);
            Actor a = atBarrier(1), b = new Actor(2, -25, 0);
            assertTrue(pass.run(0, GATE, a, b).get(a.id).takingCover());
            Front last = new Front(0, GATE.area(), Pressure.QUIET, 60, 1);
            Order next = casualty ? pass.one(5, GATE, a) : pass.run(5, last, a, b).get(a.id);
            assertFalse(next.takingCover());
            assertEquals(at(0, 0), next.destination());
        }
    }

    @Test
    void defendersCounterattackOnceAndRetainTheirOwnSlots() {
        Pass pass = new Pass(Role.DEFENDER);
        Actor a = new Actor(1, 12, 0), b = new Actor(2, 15, 0);
        a.slot = at(0, 1);
        b.slot = at(0, -1);
        var orders = pass.run(0, front(0, Pressure.CAPTURING), b, a);
        assertEquals(Intent.COUNTERATTACK, orders.get(a.id).intent());
        assertEquals(at(0, 0), a.issued);
        assertEquals(Intent.RETURN, orders.get(b.id).intent());
        assertEquals(b.slot, b.issued);
        pass.run(5, GATE, a, b);
        assertEquals(a.slot, a.issued);
    }

    @Test
    void bothSidesRecoverAroundTheRoadBarrierAndRespectRepathCooldown() {
        for (Role role : Role.values()) {
            Pass pass = new Pass(role);
            int side = role == Role.ATTACKER ? -1 : 1;
            Actor a = new Actor(1, 12 * side, 0);
            for (int tick = 0; tick < 40; tick += 5)
                assertFalse(pass.one(tick, GATE, a).requestRepath());
            assertEquals(0, pass.recoveries);
            assertTrue(pass.one(40, GATE, a).requestRepath());
            assertEquals(at(9 * side, -3 * side), a.issued);
            assertFalse(pass.one(45, GATE, a).requestRepath());
            assertEquals(at(9 * side, -3 * side), a.issued);
            assertEquals(1, pass.recoveries);
            a.position = a.issued;
            assertEquals(at(0, 0), pass.one(50, GATE, a).destination());
        }
    }

    @Test
    void oldRecoverySampleCannotStartOrExtendADetour() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor a = new Actor(1, -12, 0);
        pass.groundOffset = -1;
        for (int tick = 0; tick <= 40; tick += 20) pass.one(tick, GATE, a);
        assertEquals(1, pass.recoveries);
        assertEquals(at(0, 0), a.issued);
        pass.groundOffset = 0;
        assertEquals(at(-9, 3), pass.one(60, GATE, a).destination());
        pass.groundOffset = -1;
        assertEquals(at(0, 0), pass.one(80, GATE, a).destination());
    }

    @Test
    void blockedDefenderYieldsCenterToMobilePartnerThenHoldsOnPoint() {
        Pass pass = new Pass(Role.DEFENDER);
        Actor a = new Actor(1, 12, 0), b = new Actor(2, 15, 0);
        a.slot = at(0, -1);
        var pressured = front(0, Pressure.CONTESTED);
        pass.run(0, pressured, a, b);
        pass.run(20, pressured, a, b);
        b.position = at(13, 0);
        var orders = pass.run(40, pressured, b, a);
        assertEquals(at(9, -3), a.issued);
        assertEquals(Intent.COUNTERATTACK, orders.get(b.id).intent());
        assertEquals(at(0, 0), b.issued);
        a.position = at(5, 0);
        a.onPoint = true;
        assertEquals(Intent.HOLD, pass.run(45, pressured, a, b).get(a.id).intent());
        assertEquals(a.slot, a.issued);
    }

    @Test
    void retaskDropsDetourAndRejectsStaleOrForeignAdvice() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor a = new Actor(1, -12, 0);
        Scope scope = new Scope(MATCH, 0, a.id, Role.ATTACKER);
        a.assignment = new Assignment(scope, 1, at(0, 1));
        assertEquals(at(0, 1), pass.one(0, GATE, a).destination());
        pass.one(20, GATE, a);
        assertEquals(at(-9, 3), pass.one(40, GATE, a).destination());
        a.revision++;
        assertEquals(at(0, 0), pass.one(45, GATE, a).destination());
        a.assignment = new Assignment(new Scope(MATCH, 0, ENEMY, Role.ATTACKER), 2, at(0, 2));
        assertEquals(at(0, 0), pass.one(50, GATE, a).destination());
        a.assignment = new Assignment(scope, 2, at(0, -1));
        assertEquals(at(0, -1), pass.one(55, GATE, a).destination());
    }

    @Test
    void reassignmentInvalidatesYoungTerrainAndPathAnswers() {
        for (boolean oldTerrain : List.of(false, true)) {
            Actor a = observer(1);
            Pass pass = new Pass(Role.DEFENDER);
            assertTrue(pass.one(0, SQUARE, a).takingCover());
            a.revision++;
            if (oldTerrain) pass.readingOffset = -5;
            else a.pathOffset = -5;
            assertFalse(pass.one(5, SQUARE, a).takingCover());
            assertEquals(at(48, 0), a.issued);
        }
    }

    @Test
    void sectorAdvanceClearsCoverContactAndDetourEvenWithTheSameRoster() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor a = atBarrier(1), b = new Actor(2, -25, 0);
        assertTrue(pass.run(0, GATE, a, b).get(a.id).takingCover());
        a.visible = null;
        var next = pass.run(5, SQUARE, a, b);
        assertTrue(next.get(a.id).watch().isEmpty());
        assertFalse(next.get(a.id).takingCover());
        assertEquals(at(48, 0), a.issued);
        assertThrows(IllegalArgumentException.class, () -> pass.run(10, GATE, a, b));

        Pass stuck = new Pass(Role.DEFENDER);
        Actor c = new Actor(3, 12, 0);
        for (int tick = 0; tick <= 40; tick += 20) stuck.one(tick, GATE, c);
        assertEquals(at(9, -3), c.issued);
        assertEquals(at(48, 0), stuck.one(45, SQUARE, c).destination());
    }

    @Test
    void turnoverPrunesMissingActorsAndConfirmedDeathsErasePrivateWatches() {
        Pass pass = new Pass(Role.DEFENDER);
        Actor a = observer(1), b = observer(2), replacement = new Actor(3, 48, 0);
        pass.run(0, SQUARE, a, b);
        a.visible = b.visible = null;
        var changed = pass.run(5, SQUARE, b, replacement);
        assertEquals(Set.of(b.id, replacement.id), changed.keySet());
        assertTrue(changed.get(replacement.id).watch().isEmpty());
        assertTrue(changed.get(b.id).watch().isPresent());
        assertTrue(pass.run(10, SQUARE, b, a).get(a.id).watch().isEmpty());
        pass.controller.remove(ENEMY);
        var after = pass.one(15, SQUARE, b);
        assertTrue(after.watch().isEmpty());
        assertFalse(after.takingCover());
    }

    @Test
    void wipeRemovalAndRoundResetEachDropState() {
        Pass pass = new Pass(Role.DEFENDER);
        Actor a = observer(1);
        pass.one(0, SQUARE, a);
        assertTrue(pass.run(5, SQUARE).isEmpty());
        a.visible = null;
        assertTrue(pass.one(10, SQUARE, a).watch().isEmpty());
        a.visible = EAST;
        pass.one(15, SQUARE, a);
        pass.controller.remove(a.id);
        a.visible = null;
        assertTrue(pass.one(20, SQUARE, a).watch().isEmpty());
        a.visible = EAST;
        pass.one(25, SQUARE, a);
        pass.controller.clear();
        a.visible = null;
        assertTrue(pass.one(0, SQUARE, a).watch().isEmpty());
    }

    @Test
    void rejectedPassCannotCommitAnotherMembersSightingOrConsumeTheTick() {
        Pass pass = new Pass(Role.DEFENDER);
        Actor a = observer(1), b = observer(2);
        b.pathOffset = 1;
        assertThrows(IllegalArgumentException.class, () -> pass.run(10, SQUARE, a, b));
        a.visible = b.visible = null;
        assertTrue(pass.run(10, SQUARE, a, b).get(a.id).watch().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> pass.run(10, SQUARE, new Actor(3, 48, 0)));
        assertThrows(IllegalArgumentException.class, () -> pass.run(9, SQUARE));
    }

    @Test
    void rejectsDuplicateIdsFriendlyContactsAndOversizeBeforeSampling() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor a = observer(1), b = observer(2);
        assertThrows(IllegalArgumentException.class, () -> pass.run(0, SQUARE, a, a));
        a.visible = new Contact(b.id, b.position);
        assertThrows(IllegalArgumentException.class, () -> pass.run(0, SQUARE, a, b));
        Actor[] oversized = new Actor[17];
        Arrays.setAll(oversized, SquadControllerTest::observer);
        assertThrows(IllegalArgumentException.class, () -> pass.run(0, SQUARE, oversized));
        b.friends = java.util.Collections.nCopies(CoverSelector.MAX_FRIENDS + 1, a.position);
        assertThrows(IllegalArgumentException.class, () -> pass.one(0, SQUARE, b));
        assertEquals(0, pass.probes);
    }

    @Test
    void maximumRosterBoundsEveryCallbackAndReturnsOneOrderPerActor() {
        Pass pass = new Pass(Role.ATTACKER);
        Actor[] roster = new Actor[SquadController.MAX_MEMBERS];
        Arrays.setAll(roster, SquadControllerTest::observer);
        assertEquals(roster.length, pass.run(0, SQUARE, roster).size());
        assertTrue(pass.probes > 0 && pass.probes <= roster.length * CoverSampler.Limits.STANDARD.probes());
        for (Actor a : roster)
            assertTrue(!a.checked.isEmpty() && a.checked.size() <= CoverSampler.Limits.STANDARD.checks());
        assertEquals(1, Arrays.stream(roster).filter(a -> a.issued.equals(at(49, -3))).count());
        assertEquals(0, pass.recoveries);
    }
}
