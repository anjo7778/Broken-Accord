package org.brokenaccord.squadruntime;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.coversampling.CoverSampler.Area;
import org.brokenaccord.coversampling.CoverSampler.Fill;
import org.brokenaccord.infantry.InfantryTactics.Contact;
import org.brokenaccord.infantry.InfantryTactics.Intent;
import org.brokenaccord.infantry.InfantryTactics.Point;
import org.brokenaccord.infantry.InfantryTactics.Pressure;
import org.brokenaccord.squadcontroller.SquadController.Front;
import org.brokenaccord.squadcontroller.SquadController.Order;
import org.brokenaccord.squadruntime.SquadSession.Actor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SquadSessionTest {
    private static final UUID NATO = new UUID(0, 1), EDC = new UUID(0, 2), OTHER = new UUID(0, 3);
    private static final Area AREA = new Area(new BattlefieldPlan.Bounds(
            new BattlefieldPlan.Point(-32, -5, -32), new BattlefieldPlan.Point(32, 5, 32)),
            new BattlefieldPlan.Point(0, 0, 0), 6);
    private static final Front FRONT = new Front(0, AREA, Pressure.QUIET, 30, 20);
    private final SquadSession session = new SquadSession();

    private static Point at(int x) { return new Point(x + 0.5, 0, 0.5); }

    private static Actor actor(UUID id, int x, Contact sight) {
        return new Actor(id, !id.equals(EDC), 0, at(x), at(0), Math.abs(x) <= 6,
                Optional.ofNullable(sight), true);
    }

    private static WalkingTerrain ground(long tick) {
        return new WalkingTerrain(AREA.active(), tick, p -> Optional.of(p.y() == -1 ? Fill.SOLID : Fill.CLEAR));
    }

    private Map<UUID, Order> pass(long tick, Actor... actors) {
        return session.plan(tick, FRONT, Arrays.asList(actors), ground(tick));
    }

    @Test void countsRealProgressOnlyAfterConsumptionByEachSide() {
        var n = actor(NATO, -12, null);
        var e = actor(EDC, 12, null);
        var first = pass(5, n, e);
        assertEquals(Intent.ADVANCE, first.get(NATO).intent());
        assertEquals(Intent.RETURN, first.get(EDC).intent());
        session.consumed(n, first.get(NATO), true);
        session.consumed(e, first.get(EDC), true);
        pass(10, actor(NATO, -11, null), actor(EDC, 11, null));
        pass(15, actor(NATO, -10, null), actor(EDC, 10, null));
        assertEquals(1, session.natoMoved());
        assertEquals(1, session.edcMoved());
    }

    @Test void rejectedStoppedAndDepartingOrdersDoNotCount() {
        var n = actor(NATO, -12, null);
        var e = actor(EDC, 1, null);
        var first = pass(5, n, e);
        session.consumed(n, first.get(NATO), false);
        session.consumed(e, first.get(EDC), false);
        var next = actor(NATO, -10, null);
        var second = pass(10, next, actor(EDC, 0, null));
        session.consumed(next, second.get(NATO), true);
        pass(15, n);
        assertEquals(0, session.natoMoved());
        assertEquals(0, session.edcMoved());
    }

    @Test void replacementInSameSlotCannotInheritMovementOrSight() {
        var n = actor(NATO, -12, new Contact(EDC, at(10)));
        var e = actor(EDC, 10, null);
        session.consumed(n, pass(5, n, e).get(NATO), true);
        assertTrue(pass(10, actor(OTHER, -8, null), e).get(OTHER).watch().isEmpty());
        assertEquals(0, session.natoMoved());
    }

    @Test void lostContactIsPersonalAndDoesNotTrackTheUnseenOpponent() {
        pass(5, actor(NATO, -12, new Contact(EDC, at(10))), actor(OTHER, -11, null), actor(EDC, 10, null));
        var result = pass(10, actor(NATO, -12, null), actor(OTHER, -11, null), actor(EDC, 15, null));
        assertEquals(Optional.of(at(10)), result.get(NATO).watch());
        assertTrue(result.get(OTHER).watch().isEmpty());
        assertTrue(pass(45, actor(NATO, -12, null), actor(EDC, 15, null)).get(NATO).watch().isEmpty());
    }

    @Test void confirmedRemovalForgetsContactImmediatelyAndWipeClearsRoster() {
        pass(5, actor(NATO, -12, new Contact(EDC, at(10))), actor(EDC, 10, null));
        assertTrue(pass(10, actor(NATO, -12, null)).get(NATO).watch().isEmpty());
        assertTrue(pass(15).isEmpty());
        assertEquals(0, session.retained());
    }

    @Test void sectorTransferResetsBothMemoryAndProgress() {
        var n = actor(NATO, -12, new Contact(EDC, at(10)));
        var e = actor(EDC, 10, null);
        session.consumed(n, pass(5, n, e).get(NATO), true);
        var next = new Front(1, AREA, Pressure.QUIET, 35, 25);
        var after = session.plan(10, next, List.of(actor(NATO, -8, null), e), ground(10));
        assertTrue(after.get(NATO).watch().isEmpty());
        assertEquals(0, session.natoMoved());
        session.reset();
        assertEquals(0, session.retained());
    }

    @Test void duplicateUuidAndOldTickRejectedBeforeApplying() {
        var n = actor(NATO, -12, null);
        pass(5, n);
        assertThrows(IllegalArgumentException.class, () -> pass(5, n));
        assertThrows(IllegalArgumentException.class, () -> pass(10, n, n));
        assertEquals(1, pass(10, n).size());
    }

    @Test void isolatedAttackersOnlyRegroupViaReachableFriendlyGround() {
        var a = actor(NATO, -16, new Contact(EDC, at(10)));
        var b = actor(OTHER, -8, new Contact(EDC, at(10)));
        var result = pass(5, a, b, actor(EDC, 10, null));
        assertEquals(Intent.ADVANCE, result.get(NATO).intent());
        assertEquals(Intent.REGROUP, result.get(OTHER).intent());
        assertEquals(at(-14), result.get(OTHER).destination());
        var missing = new WalkingTerrain(AREA.active(), 10, p -> Optional.empty());
        var reset = session.plan(10, FRONT, List.of(a, b, actor(EDC, 10, null)), missing);
        assertEquals(Intent.ADVANCE, reset.get(OTHER).intent());
    }

    @Test void rejectedMovesTriggerBoundedRecoveryWhileArrivalStopsIt() {
        var n = actor(NATO, -12, null);
        for (int tick = 5; tick <= 45; tick += 5) {
            var order = pass(tick, n).get(NATO);
            assertEquals(tick == 45, order.requestRepath());
            if (tick == 45) assertNotEquals(n.goal(), order.destination());
            session.consumed(n, order, false);
        }
        var arrived = actor(NATO, -1, null);
        var stop = pass(50, arrived).get(NATO);
        assertEquals(Intent.SECURE, stop.intent());
        session.consumed(arrived, stop, false);
        assertEquals(1, session.retained());
        assertFalse(pass(55, arrived).get(NATO).requestRepath());
        assertEquals(0, session.natoMoved());
    }

    @Test void coverSearchIsBoundedAndAirborneSoldiersCannotConfirmWalks() {
        for (boolean grounded : List.of(false, true)) {
            int tick = grounded ? 15 : 5;
            var land = new WalkingTerrain(AREA.active(), tick, p -> Optional.of(
                    p.y() == -1 || p.x() == 1 && p.z() == 0 && (p.y() == 0 || p.y() == 1)
                            ? Fill.SOLID : Fill.CLEAR));
            var bot = new Actor(NATO, true, 0, at(0), at(0), true,
                    Optional.of(new Contact(EDC, at(10))), grounded);
            var order = session.plan(tick, FRONT, List.of(bot, actor(EDC, 10, null)), land).get(NATO);
            assertTrue(land.paths() <= 3);
            assertEquals(grounded, land.paths() > 0);
            if (!grounded) assertFalse(order.takingCover());
        }
    }
}
