package org.brokenaccord;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.brokenaccord.ShotPolicy.Action.*;

final class ShotPolicyTest {
    @Test void cooldownAndDrawCannotExhaustRetries() {
        ShotPolicy policy = new ShotPolicy();
        for (int i = 0; i < 100; i++) {
            assertEquals(WAIT, policy.accept("IS_DRAWING"));
            assertEquals(WAIT, policy.accept("COOL_DOWN"));
        }
        assertEquals(FIRED, policy.accept("SUCCESS"));
    }

    @Test void recoverableActionsAreDistinctFromFailure() {
        ShotPolicy policy = new ShotPolicy();
        assertEquals(DRAW, policy.accept("NOT_DRAW"));
        assertEquals(BOLT, policy.accept("NEED_BOLT"));
        assertEquals(RESUPPLY, policy.accept("NO_AMMO"));
        for (int i = 0; i < 20; i++) {
            assertEquals(WAIT, policy.accept("IS_RELOADING"));
            assertEquals(WAIT, policy.accept("IS_BOLTING"));
            assertEquals(WAIT, policy.accept("FORGE_EVENT_CANCEL"));
        }
        assertEquals(FIRED, policy.accept("SUCCESS"));
    }

    @Test void persistentFailureIsIsolatedToOneSoldier() {
        ShotPolicy faulty = new ShotPolicy(), other = new ShotPolicy();
        for (int i = 0; i < 11; i++) assertEquals(WAIT, faulty.accept("UNKNOWN_FAIL"));
        assertEquals(FIRED, faulty.accept("SUCCESS"));
        for (int i = 0; i < 11; i++) assertEquals(WAIT, faulty.accept("NOT_GUN"));
        assertEquals(FALLBACK, faulty.accept("NOT_GUN"));
        assertEquals(WAIT, other.accept("NOT_GUN"));
        assertEquals(FIRED, other.accept("SUCCESS"));
    }
}
