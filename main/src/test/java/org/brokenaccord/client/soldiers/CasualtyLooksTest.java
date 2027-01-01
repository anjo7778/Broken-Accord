package org.brokenaccord.client.soldiers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.IdentityHashMap;
import org.brokenaccord.equipment.Faction;
import org.junit.jupiter.api.Test;

class CasualtyLooksTest {
    /** Equal like two entities that shared a network id. */
    private record Actor(int id) {}

    private final CasualtyLooks<Actor> looks = new CasualtyLooks<>(new IdentityHashMap<>());

    @Test
    void neverGuessesASide() {
        assertNull(looks.resolve(new Actor(1), null, false));
        assertNull(looks.resolve(new Actor(1), null, true));
    }

    @Test
    void keepsTheSideWhileFalling() {
        Actor soldier = new Actor(1);
        assertEquals(Faction.EDC, looks.resolve(soldier, Faction.EDC, false));
        assertEquals(Faction.EDC, looks.resolve(soldier, null, true));
        assertEquals(Faction.EDC, looks.resolve(soldier, null, true));
    }

    @Test
    void forgetsALivingActorThatLeftTheRoster() {
        Actor soldier = new Actor(1);
        looks.resolve(soldier, Faction.NATO, false);
        assertNull(looks.resolve(soldier, null, false));
        assertNull(looks.resolve(soldier, null, true));
    }

    @Test
    void aReusedNetworkIdInheritsNothing() {
        looks.resolve(new Actor(1), Faction.NATO, false);
        assertNull(looks.resolve(new Actor(1), null, true));
    }
}
