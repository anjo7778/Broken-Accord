package org.brokenaccord;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class ReplacementRankingTest {
    @Test void blockedCampHasNoChoice() {
        var order = new ReplacementRanking(8);
        assertEquals(-1, order.best());
        assertFalse(order.clear());
        assertTrue(order.exhausted());
        assertFalse(order.capped());
    }

    @Test void firstClearPositionStopsImmediately() {
        var order = new ReplacementRanking(0);
        assertTrue(order.canScore());
        order.score(0, 0, Double.POSITIVE_INFINITY);
        assertTrue(order.clear());
        assertEquals(0, order.best());
        assertFalse(order.canScore());
        assertFalse(order.exhausted());
        assertFalse(order.capped());
        assertThrows(IllegalStateException.class, () -> order.score(0, 0, Double.POSITIVE_INFINITY));
    }

    @Test void clearAlternativeBeatsAnExposedCamp() {
        var order = new ReplacementRanking(8);
        order.score(7, 0, 10);
        order.score(1, 0, 900);
        order.score(0, 0, Double.POSITIVE_INFINITY);
        assertEquals(2, order.best());
        assertTrue(order.clear());
        assertFalse(order.capped());
    }

    @Test void fallbackMinimizesThreatsBeforeMaximizingNearestDistanceAndKeepsFirstTie() {
        var order = new ReplacementRanking(8);
        order.score(3, 0, 225);
        order.score(1, 0, 64);
        assertEquals(1, order.best());
        order.score(1, 0, 100);
        order.score(1, 0, 100);
        order.score(2, 0, 400);
        assertEquals(2, order.best());
        assertTrue(order.exhausted());
        assertFalse(order.clear());
    }

    @Test void unknownRayNeverProvesCover() {
        var order = new ReplacementRanking(8);
        order.score(0, 1, 625);
        assertFalse(order.clear());
        order.score(1, 0, 64);
        assertEquals(1, order.best());
        assertTrue(order.canScore());
    }

    @Test void entireNineByNineFootprintCanBeExhaustedAtTheLimit() {
        var order = new ReplacementRanking(8);
        for (int i = 0; i < 81; i++) {
            assertTrue(order.canScore());
            order.score(5, 0, 100 + i);
        }
        assertEquals(80, order.best());
        assertFalse(order.capped());
        assertTrue(order.exhausted());
        assertFalse(order.canScore());
        assertTrue(order.capped());
        assertFalse(order.exhausted());
    }

    @Test void fullCapacityScoresCompleteRostersWithinRayBudget() {
        var order = new ReplacementRanking(256);
        for (int i = 0; i < 8; i++) {
            assertTrue(order.canScore());
            order.score(256 - i, 0, 9);
        }
        assertFalse(order.canScore());
        assertEquals(7, order.best());
        assertTrue(order.capped());
        assertFalse(order.exhausted());
        assertThrows(IllegalStateException.class, () -> order.score(1, 0, 1));
    }

    @Test void rejectPartialMeasurements() {
        assertThrows(IllegalArgumentException.class, () -> new ReplacementRanking(257));
        var order = new ReplacementRanking(8);
        assertThrows(IllegalArgumentException.class, () -> order.score(0, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> order.score(1, 0, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> order.score(0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> order.score(1, 0, Double.POSITIVE_INFINITY));
        assertEquals(-1, order.best());
    }
}
