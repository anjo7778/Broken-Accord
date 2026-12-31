package org.brokenaccord.trauma;

import java.util.UUID;
import org.brokenaccord.trauma.ImpactBudget.Hit;
import org.brokenaccord.trauma.ImpactBudget.Limits;
import org.junit.jupiter.api.Test;

import static org.brokenaccord.trauma.ImpactBudget.*;
import static org.brokenaccord.trauma.ImpactBudget.Decision.*;
import static org.junit.jupiter.api.Assertions.*;

final class ImpactBudgetTest {
    private static final Limits ON = new Limits(true, 8, 12, 24, 96, 96);
    private static final Limits OFF = new Limits(false, 8, 12, 24, 96, 96);
    private final ImpactBudget budget = new ImpactBudget();

    private static Hit hit(int shot, int target) {
        return new Hit(new UUID(1, shot), new UUID(2, target));
    }

    @Test void onlyMatchingProjectileAndDamageKeys() {
        assertTrue(supports("minecraft:arrow", "minecraft:arrow"));
        assertTrue(supports("tacz:bullet", "tacz:bullet"));
        assertTrue(supports("tacz:bullet", "tacz:bullet_ignore_armor"));
        assertFalse(supports("minecraft:arrow", "tacz:bullet"));
        assertFalse(supports("tacz:bullet", "minecraft:arrow"));
        assertFalse(supports("tacz:bullet", "minecraft:explosion"));
        assertFalse(supports("other:bullet", "tacz:bullet"));
        assertFalse(supports("minecraft:trident", "minecraft:arrow"));
        assertFalse(supports("tacz:bullet", ""));
    }

    @Test void onlyPositiveOpposingDamageWhenEnabled() {
        for (float invalid : new float[] {0, -0f, -2, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY})
            assertFalse(eligible(invalid, true, ON));
        assertFalse(eligible(4, false, ON));
        assertFalse(eligible(4, true, OFF));
        assertTrue(eligible(0.01f, true, ON));
        assertTrue(eligible(20, true, ON));
    }

    @Test void splitDoesNotConsumeAnotherBurstOrHidePenetrationOrFollowUp() {
        assertEquals(new Result(EMIT, 8), budget.admit(80, hit(3, 4), ON));
        assertEquals(new Result(DUPLICATE, 0), budget.admit(80, hit(3, 4), ON));
        assertEquals(new Result(EMIT, 8), budget.admit(80, hit(3, 5), ON));
        assertEquals(new Result(EMIT, 8), budget.admit(80, hit(6, 4), ON));
        assertEquals(DUPLICATE, budget.admit(81, hit(3, 4), ON).decision());
        assertEquals(3, budget.tracked());
    }

    @Test void exactTickAndRollingLimitsWithPartialBurst() {
        var limits = new Limits(true, 8, 12, 10, 13, 8);
        assertEquals(8, budget.admit(15, hit(1, 2), limits).count());
        assertEquals(2, budget.admit(15, hit(2, 2), limits).count());
        assertEquals(LIMIT, budget.admit(15, hit(3, 2), limits).decision());
        assertEquals(3, budget.admit(16, hit(4, 2), limits).count());
        assertEquals(LIMIT, budget.admit(34, hit(5, 2), limits).decision());
        assertEquals(8, budget.admit(35, hit(6, 2), limits).count());
        assertEquals(2, budget.admit(35, hit(7, 2), limits).count());
        assertEquals(3, budget.admit(36, hit(8, 2), limits).count());
        budget.advance(56);
        assertEquals(0, budget.tracked());
    }

    @Test void rejectedFloodCannotGrowHistory() {
        var limits = new Limits(true, 1, 2, 64, 320, 256);
        for (int tick = 0; tick < 42; tick++) {
            for (int victim = 0; victim < 500; victim++) budget.admit(tick, hit(tick, victim), limits);
            assertTrue(budget.tracked() <= 320);
        }
        assertEquals(320, budget.tracked());
        budget.advance(61);
        assertEquals(0, budget.tracked());
    }

    @Test void clientTickLiveCapAndExpiredBacklogAreIndependent() {
        assertEquals(0, visibleCount(OFF, 8, 0, 0, 0));
        assertEquals(0, visibleCount(ON, 8, -1, 0, 0));
        assertEquals(8, visibleCount(ON, 8, 11, 0, 0));
        assertEquals(0, visibleCount(ON, 8, 12, 0, 0));
        assertEquals(3, visibleCount(ON, 8, 0, 21, 41));
        assertEquals(2, visibleCount(ON, 8, 0, 0, 94));
        assertEquals(0, visibleCount(ON, 8, 0, 24, 40));
        assertEquals(0, visibleCount(ON, 8, 0, 0, 96));
    }
}
