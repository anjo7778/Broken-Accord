package org.brokenaccord.tacmap;

import static org.junit.jupiter.api.Assertions.*;

import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.tacmap.Heading.Compass;
import org.junit.jupiter.api.Test;

class RegroupTest {
    private static final double DELTA = 1e-6;
    /** Center of the block is -99.5, -199.5. */
    private static final Sector VILLAGE = new Sector("Village", new Point(-100, 70, -200), Facing.NORTH, 6);

    private static Regroup from(double x, double y, double z, float yaw) {
        return Regroup.toward(VILLAGE, new LocalPlayer(x, y, z, yaw)).orElseThrow();
    }

    @Test
    void attackerFromTheLastSectorIsSentNorth() {
        Regroup regroup = from(-99.5, 64, -167.5, 180);
        assertEquals(0, regroup.bearing(), DELTA);
        assertEquals(0, regroup.turn(), DELTA);
        assertEquals(32, regroup.distance(), DELTA);
        assertEquals(26, regroup.distanceToZone(), DELTA);
        assertEquals(6, regroup.height(), DELTA);
        assertEquals(Compass.N, regroup.compass());
    }

    @Test
    void bearingCoversEverySideOfANegativeObjective() {
        assertEquals(90, from(-109.5, 70, -199.5, 0).bearing(), DELTA);
        assertEquals(180, from(-99.5, 70, -209.5, 0).bearing(), DELTA);
        assertEquals(270, from(-89.5, 70, -199.5, 0).bearing(), DELTA);
        assertEquals(Compass.SW, from(-89.5, 70, -209.5, 0).compass());
    }

    @Test
    void turnIsRelativeToThePlayer() {
        // Yaw 0 looks south while the objective is due east, then due west.
        assertEquals(-90, from(-109.5, 70, -199.5, 0).turn(), DELTA);
        assertEquals(90, from(-89.5, 70, -199.5, 0).turn(), DELTA);
        assertEquals(180, from(-99.5, 70, -167.5, 0).turn(), DELTA);
    }

    @Test
    void centerPointsAheadAndZoneDistanceStopsAtZero() {
        Regroup center = from(-99.5, 70, -199.5, -90);
        assertEquals(90, center.bearing(), DELTA);
        assertEquals(0, center.turn(), DELTA);
        assertEquals(0, center.distanceToZone(), DELTA);
        assertEquals(0, from(-96.5, 70, -199.5, 0).distanceToZone(), DELTA);
    }

    @Test
    void invalidPlayerHasNoGuidance() {
        assertTrue(Regroup.toward(VILLAGE, new LocalPlayer(0, Double.NaN, 0, 0)).isEmpty());
    }

    @Test
    void headingsWrapWithoutReaching360() {
        assertEquals(180, Heading.fromYaw(0), DELTA);
        assertEquals(270, Heading.fromYaw(90), DELTA);
        assertEquals(90, Heading.fromYaw(-90), DELTA);
        assertEquals(180, Heading.fromYaw(720), DELTA);
        assertEquals(0.0, Heading.normalize(-1e-20));
        assertEquals(0.0, Heading.normalize(-360));
        assertEquals(20, Heading.turn(350, 10), DELTA);
        assertEquals(-20, Heading.turn(10, 350), DELTA);
        assertEquals(Compass.N, Compass.of(350));
        assertEquals(Compass.NE, Compass.of(45));
        assertEquals(Compass.NW, Compass.of(-45));
    }

    @Test
    void planFacingsUseTheSameHeadings() {
        assertEquals(Heading.toward(0, -1), Heading.of(Facing.NORTH), DELTA);
        assertEquals(Heading.toward(1, 0), Heading.of(Facing.EAST), DELTA);
        assertEquals(Heading.toward(0, 1), Heading.of(Facing.SOUTH), DELTA);
        assertEquals(Heading.toward(-1, 0), Heading.of(Facing.WEST), DELTA);
    }
}
