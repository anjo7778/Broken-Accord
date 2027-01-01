package org.brokenaccord.client;

import org.junit.jupiter.api.Test;
import static org.brokenaccord.client.SoldierDetail.*;
import static org.junit.jupiter.api.Assertions.*;

final class SoldierDetailTest {
    @Test void scriptedDistanceBandsAndRespawn() {
        SoldierDetail last = null;
        SoldierDetail[] expected = {FAR, FAR, NEAR, NEAR, FAR};
        int index = 0;
        for (int range : new int[] {40, 28, 12, 28, 40}) {
            last = SoldierDetail.choose(last, range * range);
            assertEquals(expected[index++], last);
        }
        assertEquals(FAR, SoldierDetail.choose(null, 28 * 28));
        assertEquals(NEAR, SoldierDetail.choose(FAR, 576));
        assertEquals(FAR, SoldierDetail.choose(NEAR, 1024));
        assertEquals(NEAR, SoldierDetail.choose(NEAR, Math.nextDown(1024.0)));
        assertEquals(FAR, SoldierDetail.choose(FAR, Math.nextUp(576.0)));
    }

    @Test void invalidMeasurementsAreNotCrossings() {
        for (double distance : new double[] {-1, Double.NaN, Double.POSITIVE_INFINITY})
            assertThrows(IllegalArgumentException.class, () -> SoldierDetail.choose(null, distance));
        assertThrows(IllegalArgumentException.class, () -> SoldierDetail.choose(CONTROL, 360));
    }
}
