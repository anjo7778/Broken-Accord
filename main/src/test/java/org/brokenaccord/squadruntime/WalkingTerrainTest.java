package org.brokenaccord.squadruntime;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.coversampling.CoverSampler.Fill;
import org.brokenaccord.coversampling.CoverSampler.Walk;
import org.brokenaccord.infantry.InfantryTactics;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WalkingTerrainTest {
    private static final Point START = new Point(0, 0, 0);
    private static final Point END = new Point(2, 0, 0);
    private static final Bounds BOUNDS = new Bounds(new Point(-16, -3, -16), new Point(16, 5, 16));
    private final Map<Point, Fill> changed = new HashMap<>();
    private final WalkingTerrain ground = new WalkingTerrain(BOUNDS, 25, p ->
            Optional.ofNullable(changed.getOrDefault(p, p.y() == -1 ? Fill.SOLID : Fill.CLEAR)));

    @Test void walksAroundHighWallAndReportsActualLength() {
        changed.put(new Point(1, 0, 0), Fill.SOLID);
        changed.put(new Point(1, 1, 0), Fill.SOLID);
        assertEquals(new Walk(true, 4, 25), ground.walk(START, END).orElseThrow());
        assertEquals(1, ground.paths());
    }

    @Test void oneBlockStepNeedsJumpClearance() {
        changed.put(new Point(1, 0, 0), Fill.SOLID);
        assertEquals(new Walk(true, 2, 25), ground.walk(START, END).orElseThrow());
        changed.put(new Point(0, 2, 0), Fill.SOLID);
        var next = new WalkingTerrain(BOUNDS, 30, p ->
                Optional.of(changed.getOrDefault(p, p.y() == -1 ? Fill.SOLID : Fill.CLEAR)));
        assertEquals(new Walk(true, 4, 30), next.walk(START, END).orElseThrow());
    }

    @Test void unknownStripCannotBecomeAnUnreachableClaimOrAPartialSuccess() {
        var missing = new WalkingTerrain(BOUNDS, 5, p -> p.x() == 1 ? Optional.empty()
                : Optional.of(p.y() == -1 ? Fill.SOLID : Fill.CLEAR));
        assertTrue(missing.walk(START, END).isEmpty());
        assertTrue(missing.walk(START, new Point(1, 0, 0)).isEmpty());
    }

    @Test void tooLongOrWrongHeightNeverCountsAsReached() {
        assertFalse(ground.walk(START, new Point(11, 0, 0)).orElseThrow().reachable());
        assertTrue(ground.walk(START, new Point(2, 1, 0)).isEmpty());
        assertEquals(new Walk(true, 0, 25), ground.walk(START, START).orElseThrow());
    }

    @Test void boundsAndSurveyCacheLimitBlockReads() {
        assertTrue(ground.read(new Point(17, 0, 0)).isEmpty());
        assertFalse(ground.stillSafe(new Point(0, 5, 0)));
        assertEquals(0, ground.probes());
        assertTrue(ground.stands(END));
        assertTrue(ground.stands(END));
        assertEquals(3, ground.probes());
        changed.put(END, Fill.UNSAFE);
        assertFalse(ground.stillSafe(END));
    }

    @Test void unsafeAndMissingFloorsBothRejectArrival() {
        changed.put(new Point(0, -1, 0), Fill.UNSAFE);
        changed.put(new Point(2, -1, 0), null);
        assertFalse(ground.stillSafe(START));
        assertFalse(ground.stillSafe(END));
        assertTrue(ground.walk(START, END).isEmpty());
    }

    @Test void recoveryIsLocalFlatAndExcludesHazards() {
        changed.put(END, Fill.UNSAFE);
        var sample = ground.recovery(new InfantryTactics.Point(-0.1, 0, 0.5)).orElseThrow();
        assertEquals(25, sample.observed());
        var safe = sample.terrain().standable();
        assertEquals(17 * 17 - 1, safe.size());
        assertTrue(safe.contains(new Point(-9, 0, 0)));
        assertFalse(safe.contains(new Point(8, 0, 0)));
        assertFalse(safe.contains(END));
        assertTrue(ground.probes() <= 3 * 17 * 17);
    }
}
