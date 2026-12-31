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
        long kept = state.beginRespawn(id, true);
        assertTrue(state.finishRespawn(id, kept));
        assertFalse(state.pending(id));
        long lost = state.beginRespawn(UUID.fromString(id.toString()), false);
        assertTrue(state.arriving(id));
        assertFalse(state.pending(id));
        assertTrue(state.finishRespawn(id, lost));
        assertTrue(state.pending(id));
        state.leave(id);
        assertFalse(state.pending(id));
    }

    @Test void respawnCompletionIsSingleUseAndCannotCrossAnEnlistment() {
        Rifleman state = new Rifleman();
        UUID id = UUID.randomUUID();
        state.enlist(id);
        long old = state.beginRespawn(id, false);
        long current = state.beginRespawn(id, false);
        assertFalse(state.finishRespawn(id, old));
        assertFalse(state.finishRespawn(UUID.randomUUID(), current));
        assertTrue(state.arriving(id));
        assertTrue(state.finishRespawn(id, current));
        assertFalse(state.finishRespawn(id, current));
        long cancelled = state.beginRespawn(id, false);
        state.leave(id);
        state.enlist(id);
        assertFalse(state.arriving(id));
        assertFalse(state.finishRespawn(id, cancelled));
        assertTrue(state.pending(id));
    }

    @Test void compassUsesMinecraftAxes() {
        assertEquals("N", Rifleman.bearing(0, -20));
        assertEquals("SE", Rifleman.bearing(10, 10));
        assertEquals("W", Rifleman.bearing(-10, 0));
        assertEquals("NW", Rifleman.bearing(-8, -8));
    }
}
