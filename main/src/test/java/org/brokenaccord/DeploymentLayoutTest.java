package org.brokenaccord;

import java.util.HashSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DeploymentLayoutTest {
    @Test void everyLargeCampFitsAndLeavesThePlayerAFrontRankPosition() {
        assertEquals(5, DeploymentLayout.columns(8));
        assertEquals(5, DeploymentLayout.columns(32));
        assertEquals(29, DeploymentLayout.columns(256));
        for (int bots = 33; bots <= BattleMenu.MAX_BOTS_PER_SIDE; bots++) {
            int width = DeploymentLayout.columns(bots);
            assertTrue(width <= DeploymentLayout.MAX_COLUMNS && width % 2 == 1);
            var occupied = new HashSet<Integer>();
            occupied.add(width / 2);
            for (int slot = 0; slot < bots; slot++) {
                int cell = DeploymentLayout.cell(slot, width);
                assertTrue(occupied.add(cell));
                assertTrue(cell / width < DeploymentLayout.MAX_ROWS);
                assertTrue(Math.abs((cell % width - width / 2) * 2) <= 28);
            }
            assertEquals(bots + 1, occupied.size());
        }
    }
}
