package org.brokenaccord.infantry;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.brokenaccord.infantry.InfantryTactics.*;
import static org.junit.jupiter.api.Assertions.*;

final class SquadOrdersTest {
    private static final UUID MATCH = new UUID(0, 1);
    private static final UUID FIRST = new UUID(0, 2);
    private static final UUID SECOND = new UUID(0, 3);
    private static final Point CENTER = new Point(0, 64, 0);
    private static final Point COVER = new Point(3, 64, 1);
    private static final Point SLOT = new Point(-2, 64, 0);
    private static final Point RALLY = new Point(0, 64, -10);
    private static final Contact CONTACT = new Contact(new UUID(0, 4), new Point(7, 64, 0));

    private static Member member(UUID id, Role role, boolean blocked, Contact contact) {
        Scope scope = new Scope(MATCH, 0, id, role);
        Pressure pressure = role == Role.ATTACKER ? Pressure.QUIET : Pressure.CAPTURING;
        Objective point = new Objective(SLOT, CENTER, false, pressure, 90, 12);
        Squad squad = new Squad(1, 0, Optional.of(RALLY));
        Snapshot now = new Snapshot(scope, 5, point, squad, Optional.ofNullable(contact), blocked,
                7, Optional.of(new Assignment(scope, 7, COVER)));
        return new Member(now, Optional.empty());
    }

    @Test void separatedPairKeepsOneAdvancingRegardlessOfRosterOrder() {
        Member a = member(FIRST, Role.ATTACKER, false, CONTACT);
        Member b = member(SECOND, Role.ATTACKER, false, CONTACT);
        Map<UUID, Decision> orders = decideSquad(List.of(a, b));
        assertEquals(orders, decideSquad(List.of(b, a)));
        assertEquals(Intent.ADVANCE, orders.get(FIRST).intent());
        assertEquals(COVER, orders.get(FIRST).destination());
        assertEquals(Intent.REGROUP, orders.get(SECOND).intent());
        assertEquals(RALLY, orders.get(SECOND).destination());
        assertEquals(5L, orders.get(FIRST).memory().regroupStart());
        assertThrows(UnsupportedOperationException.class, () -> orders.remove(FIRST));
    }

    @Test void existingAdvanceLetsContactedMemberRallyWithoutSharingSightings() {
        Member a = member(FIRST, Role.ATTACKER, false, CONTACT);
        Member b = member(SECOND, Role.ATTACKER, false, null);
        var orders = decideSquad(List.of(a, b));
        assertEquals(Intent.REGROUP, orders.get(FIRST).intent());
        assertEquals(Intent.ADVANCE, orders.get(SECOND).intent());
        assertTrue(orders.get(SECOND).memory().lastSeen().isEmpty());
        assertTrue(orders.get(SECOND).watch().isEmpty());
    }

    @Test void blockedAttackerCannotStandInForAMobileAdvance() {
        Member a = member(FIRST, Role.ATTACKER, true, CONTACT);
        Member b = member(SECOND, Role.ATTACKER, false, CONTACT);
        var orders = decideSquad(List.of(a, b));
        assertTrue(orders.get(FIRST).requestRepath());
        assertEquals(SLOT, orders.get(FIRST).destination());
        assertEquals(Intent.ADVANCE, orders.get(SECOND).intent());
        assertEquals(COVER, orders.get(SECOND).destination());
    }

    @Test void oneDefenderCountersWhileAnotherUsesPersonalCover() {
        Member a = member(FIRST, Role.DEFENDER, false, null);
        Member b = member(SECOND, Role.DEFENDER, false, null);
        var orders = decideSquad(List.of(b, a));
        assertEquals(Intent.COUNTERATTACK, orders.get(FIRST).intent());
        assertEquals(CENTER, orders.get(FIRST).destination());
        assertEquals(Intent.RETURN, orders.get(SECOND).intent());
        assertEquals(COVER, orders.get(SECOND).destination());
        assertEquals(orders, decideSquad(List.of(a, b)));
    }

    @Test void blockedDefenderYieldsCenterAndStaleAdviceCannotDirectSupport() {
        Member a = member(FIRST, Role.DEFENDER, true, null);
        Member b = member(SECOND, Role.DEFENDER, false, null);
        var orders = decideSquad(List.of(a, b));
        assertEquals(CENTER, orders.get(SECOND).destination());
        assertTrue(orders.get(FIRST).requestRepath());
        assertEquals(SLOT, orders.get(FIRST).destination());

        Snapshot old = b.snapshot();
        Snapshot current = new Snapshot(old.scope(), old.tick(), old.objective(), old.squad(),
                old.visible(), false, 8, old.assignment());
        Member support = new Member(current, Optional.empty());
        var renewed = decideSquad(List.of(member(FIRST, Role.DEFENDER, false, null), support));
        assertEquals(SLOT, renewed.get(SECOND).destination());
    }

    @Test void rejectsIncompleteDuplicateAndMixedPasses() {
        Member a = member(FIRST, Role.ATTACKER, false, null);
        Member b = member(SECOND, Role.DEFENDER, false, null);
        Snapshot old = member(SECOND, Role.ATTACKER, false, null).snapshot();
        Snapshot later = new Snapshot(old.scope(), 10, old.objective(), old.squad(), old.visible(),
                false, 7, Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> decideSquad(List.of()));
        assertThrows(IllegalArgumentException.class, () -> decideSquad(List.of(a)));
        assertThrows(IllegalArgumentException.class, () -> decideSquad(List.of(a, a)));
        assertThrows(IllegalArgumentException.class, () -> decideSquad(List.of(a, b)));
        assertThrows(IllegalArgumentException.class,
                () -> decideSquad(List.of(a, new Member(later, Optional.empty()))));
    }
}
