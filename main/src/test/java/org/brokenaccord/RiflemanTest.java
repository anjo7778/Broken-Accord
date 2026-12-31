package org.brokenaccord;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class RiflemanTest {
    @Test void emptySelectedSlotTakesPriorityAndExistingItemsAreSkipped() {
        boolean[] slots = {false, true, false, true};
        assertEquals(new Rifleman.Slots(3, 1), Rifleman.slots(3, slots));
        assertEquals(new Rifleman.Slots(1, 3), Rifleman.slots(0, slots));
        assertNull(Rifleman.slots(0, new boolean[] {true, false}));
        assertNull(Rifleman.slots(1, new boolean[] {false, false}));
    }

    @Test void oneKitPerLifeAcrossRejoinAndRespawn() {
        Rifleman state = new Rifleman();
        UUID id = UUID.randomUUID();
        assertFalse(state.pending(id));
        state.enlist(id);
        assertTrue(state.pending(id));
        state.issued(id);
        state.leave(id);
        state.enlist(id);
        assertFalse(state.pending(id));
        state.respawn(id, true);
        assertFalse(state.pending(id));
        state.respawn(UUID.fromString(id.toString()), false);
        assertTrue(state.pending(id));
        state.leave(id);
        assertFalse(state.pending(id));
    }

    @Test void compassUsesMinecraftAxes() {
        assertEquals("N", Rifleman.bearing(0, -20));
        assertEquals("SE", Rifleman.bearing(10, 10));
        assertEquals("W", Rifleman.bearing(-10, 0));
        assertEquals("NW", Rifleman.bearing(-8, -8));
    }
}
