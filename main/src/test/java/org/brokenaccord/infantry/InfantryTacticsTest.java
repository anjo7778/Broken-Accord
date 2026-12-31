package org.brokenaccord.infantry;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.brokenaccord.infantry.InfantryTactics.*;
import static org.junit.jupiter.api.Assertions.*;

final class InfantryTacticsTest {
    private static final UUID MATCH = new UUID(0, 1);
    private static final Scope NATO = new Scope(MATCH, 0, new UUID(0, 2), Role.ATTACKER);
    private static final Scope EDC = new Scope(MATCH, 0, new UUID(0, 3), Role.DEFENDER);
    private static final Point CENTER = new Point(0, 64, 0);
    private static final Point SLOT = new Point(1, 64, 0);
    private static final Point COVER = new Point(-2, 64, 1);
    private static final Point RALLY = new Point(0, 64, -8);
    private static final Contact ENEMY = new Contact(EDC.soldier(), new Point(4, 65, 12));
    private static final Objective QUIET = new Objective(SLOT, CENTER, false, Pressure.QUIET, 90, 12);
    private static final Squad ALONE = new Squad(0, 0, Optional.empty());
    private static final Squad ISOLATED = new Squad(3, 0, Optional.of(RALLY));
    private static final long REVISION = 7;

    private static Snapshot pass(Scope scope, long tick, Objective objective, Squad squad, Contact contact) {
        return new Snapshot(scope, tick, objective, squad, Optional.ofNullable(contact), false,
                REVISION, Optional.empty());
    }

    private static Decision first(Snapshot now) {
        return decide(now, Optional.empty());
    }

    private static Decision next(Snapshot now, Decision prior) {
        return decide(now, Optional.of(prior.memory()));
    }

    @Test void objectiveIsEnoughWithoutAProviderOrSquad() {
        Snapshot input = pass(NATO, 5, QUIET, ALONE, null);
        Decision order = first(input);
        assertEquals(Intent.ADVANCE, order.intent());
        assertEquals(SLOT, order.destination());
        assertTrue(order.watch().isEmpty());
        assertEquals(order, first(input));
        assertEquals(Intent.RETURN, first(pass(EDC, 5, QUIET, ALONE, null)).intent());
    }

    @Test void lostContactOnlyGuidesLookingAndExpiresFromActualSighting() {
        Decision live = first(pass(NATO, 5, QUIET, ALONE, ENEMY));
        assertTrue(live.watch().isEmpty());
        Decision lost = next(pass(NATO, 10, QUIET, ALONE, null), live);
        assertEquals(Optional.of(ENEMY.position()), lost.watch());
        assertEquals(SLOT, lost.destination());
        assertEquals(live.memory().lastSeen(), lost.memory().lastSeen());
        Decision edge = next(pass(NATO, 44, QUIET, ALONE, null), lost);
        assertEquals(lost.watch(), edge.watch());
        Decision expired = next(pass(NATO, 45, QUIET, ALONE, null), edge);
        assertTrue(expired.watch().isEmpty());
        assertTrue(expired.memory().lastSeen().isEmpty());
    }

    @Test void newObservationReplacesOldOneAndRemovalForgetsOnlyThatOpponent() {
        Decision live = first(pass(NATO, 5, QUIET, ISOLATED, ENEMY));
        Contact other = new Contact(new UUID(0, 4), new Point(5, 64, 6));
        Decision changed = next(pass(NATO, 10, QUIET, ISOLATED, other), live);
        Memory kept = changed.memory().forget(ENEMY.opponent());
        assertEquals(new Sighting(other, 10), kept.lastSeen().orElseThrow());
        Memory cleared = kept.forget(other.opponent());
        assertEquals(kept.regroupStart(), cleared.regroupStart());
        Decision after = decide(pass(NATO, 15, QUIET, ISOLATED, null), Optional.of(cleared));
        assertTrue(after.watch().isEmpty());
        assertEquals(Intent.ADVANCE, after.intent());
    }

    @Test void noMemoryOrTimersAcrossRespawnFrontRoleOrMatchChanges() {
        Decision prior = first(pass(NATO, 35, QUIET, ISOLATED, ENEMY));
        for (Scope scope : new Scope[] {
                new Scope(MATCH, 0, new UUID(0, 4), Role.ATTACKER),
                new Scope(MATCH, 1, NATO.soldier(), Role.ATTACKER),
                new Scope(MATCH, 0, NATO.soldier(), Role.DEFENDER),
                new Scope(new UUID(0, 5), 0, NATO.soldier(), Role.ATTACKER)}) {
            Snapshot fresh = pass(scope, 5, QUIET, ISOLATED, null);
            assertEquals(first(fresh), next(fresh, prior));
        }
    }

    @Test void repeatedOrReversedTicksCannotRefreshState() {
        Snapshot input = pass(NATO, 20, QUIET, ALONE, ENEMY);
        Decision prior = first(input);
        assertThrows(IllegalArgumentException.class, () -> next(input, prior));
        assertThrows(IllegalArgumentException.class, () -> next(pass(NATO, 15, QUIET, ALONE, null), prior));
    }

    @Test void continuousContactCannotKeepAnIsolatedAttackerAtRally() {
        Decision order = first(pass(NATO, 5, QUIET, ISOLATED, ENEMY));
        assertEquals(Intent.REGROUP, order.intent());
        assertEquals(RALLY, order.destination());
        for (int tick = 10; tick <= 125; tick += 5) {
            order = next(pass(NATO, tick, QUIET, ISOLATED, ENEMY), order);
            assertEquals(tick < 45 ? Intent.REGROUP : Intent.ADVANCE, order.intent());
            assertEquals(tick < 45 ? RALLY : SLOT, order.destination());
        }
        Squad joined = new Squad(3, 1, Optional.of(RALLY));
        Decision together = next(pass(NATO, 130, QUIET, joined, ENEMY), order);
        assertEquals(Intent.ADVANCE, together.intent());
        Decision separated = next(pass(NATO, 135, QUIET, ISOLATED, null), together);
        assertEquals(Intent.REGROUP, separated.intent());
    }

    @Test void briefReunionDoesNotRestartAnExpiredRallyWindow() {
        Decision rally = first(pass(NATO, 5, QUIET, ISOLATED, ENEMY));
        Squad together = new Squad(3, 1, Optional.of(RALLY));
        Decision joined = next(pass(NATO, 40, QUIET, together, ENEMY), rally);
        assertEquals(Intent.ADVANCE, joined.intent());
        Decision split = next(pass(NATO, 45, QUIET, ISOLATED, ENEMY), joined);
        assertEquals(Intent.ADVANCE, split.intent());
        Decision rejoined = next(pass(NATO, 125, QUIET, together, ENEMY), split);
        assertEquals(Intent.REGROUP, next(pass(NATO, 130, QUIET, ISOLATED, ENEMY), rejoined).intent());
    }

    @Test void safeRallyAndLiveSquadmatesAndRecentContactAreRequired() {
        assertEquals(Intent.ADVANCE, first(pass(NATO, 5, QUIET, ISOLATED, null)).intent());
        for (Squad squad : new Squad[] {ALONE, new Squad(1, 0, Optional.empty()),
                new Squad(2, 1, Optional.of(RALLY))}) {
            assertEquals(Intent.ADVANCE, first(pass(NATO, 5, QUIET, squad, ENEMY)).intent());
        }
    }

    @Test void activeCaptureTimeAndTicketsInterruptRegrouping() {
        Decision prior = first(pass(NATO, 5, QUIET, ISOLATED, ENEMY));
        for (Objective point : new Objective[] {
                new Objective(SLOT, CENTER, false, Pressure.CAPTURING, 90, 12),
                new Objective(SLOT, CENTER, false, Pressure.CONTESTED, 90, 12),
                new Objective(SLOT, CENTER, false, Pressure.QUIET, 15, 12),
                new Objective(SLOT, CENTER, false, Pressure.QUIET, 90, 1)}) {
            Decision order = next(pass(NATO, 10, point, ISOLATED, ENEMY), prior);
            assertEquals(Intent.ADVANCE, order.intent());
            assertEquals(SLOT, order.destination());
        }
    }

    @Test void neitherFactionLeavesThePointToChaseOrRally() {
        for (Pressure pressure : Pressure.values()) {
            Objective point = new Objective(SLOT, CENTER, true, pressure, 90, 12);
            Decision attacker = first(pass(NATO, 5, point, ISOLATED, ENEMY));
            Contact enemy = new Contact(NATO.soldier(), ENEMY.position());
            Decision defender = first(pass(EDC, 5, point, ISOLATED, enemy));
            assertEquals(Intent.SECURE, attacker.intent());
            assertEquals(Intent.HOLD, defender.intent());
            assertEquals(SLOT, attacker.destination());
            assertEquals(SLOT, defender.destination());
        }
    }

    @Test void defendersCounterattackTheActivePointWithoutEnemyCoordinates() {
        for (Pressure pressure : new Pressure[] {Pressure.CAPTURING, Pressure.CONTESTED}) {
            Objective point = new Objective(SLOT, CENTER, false, pressure, 90, 12);
            Decision response = first(new Snapshot(EDC, 5, point, ALONE, Optional.empty(), false,
                    REVISION, Optional.of(new Assignment(EDC, REVISION, COVER))));
            assertEquals(Intent.COUNTERATTACK, response.intent());
            assertEquals(CENTER, response.destination());
            assertTrue(response.watch().isEmpty());
            assertEquals(Intent.RETURN, next(pass(EDC, 10, QUIET, ALONE, null), response).intent());
        }
    }

    @Test void onlyCurrentPersonalAdviceOverridesTheFallbackSlot() {
        for (Assignment advice : new Assignment[] {
                new Assignment(NATO, REVISION, COVER), new Assignment(NATO, REVISION - 1, COVER),
                new Assignment(EDC, REVISION, COVER),
                new Assignment(new Scope(MATCH, 1, NATO.soldier(), Role.ATTACKER), REVISION, COVER)}) {
            Decision order = first(new Snapshot(NATO, 5, QUIET, ALONE, Optional.empty(), false,
                    REVISION, Optional.of(advice)));
            boolean current = advice.scope().equals(NATO) && advice.revision() == REVISION;
            assertEquals(current ? COVER : SLOT, order.destination());
            assertEquals(SLOT, next(pass(NATO, 10, QUIET, ALONE, null), order).destination());
        }
    }

    @Test void blockedRouteDropsDetoursAndThrottlesRepathRequests() {
        Optional<Memory> memory = Optional.empty();
        for (int tick = 5; tick <= 30; tick += 5) {
            Snapshot input = new Snapshot(NATO, tick, QUIET, ISOLATED, Optional.of(ENEMY), true,
                    REVISION, Optional.of(new Assignment(NATO, REVISION, COVER)));
            Decision order = decide(input, memory);
            assertEquals(SLOT, order.destination());
            assertEquals(Intent.ADVANCE, order.intent());
            assertEquals(tick == 5 || tick == 25, order.requestRepath());
            memory = Optional.of(order.memory());
        }
        Decision resumed = decide(pass(NATO, 35, QUIET, ALONE, null), memory);
        assertFalse(resumed.requestRepath());
    }

    @Test void malformedInputsCannotBecomeOrders() {
        assertThrows(IllegalArgumentException.class, () -> new Point(Double.NaN, 64, 0));
        assertThrows(IllegalArgumentException.class, () -> new Squad(1, 2, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new Objective(SLOT, CENTER, false, Pressure.QUIET, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> pass(EDC, 5, QUIET, ALONE, ENEMY));
        assertThrows(IllegalArgumentException.class, () -> pass(NATO, -5, QUIET, ALONE, null));
    }
}
