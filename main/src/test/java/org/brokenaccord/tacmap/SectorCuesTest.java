package org.brokenaccord.tacmap;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import org.brokenaccord.tacmap.SectorCues.Cue;
import org.junit.jupiter.api.Test;

class SectorCuesTest {
    private static final double DELTA = 1e-9;
    private final SectorCues cues = new SectorCues();

    private Optional<Cue> observe(int sector, long now) {
        return cues.observe(sector, 3, false, now);
    }

    @Test
    void joiningARoundIsSilent() {
        assertTrue(observe(2, 0).isEmpty());
        assertTrue(cues.frame(0, false).isEmpty());
        assertFalse(cues.regrouping());
    }

    @Test
    void eachFrontChangeFiresOnce() {
        observe(1, 0);
        assertEquals(Optional.of(new Cue(1, 2, 3, 1_000)), observe(2, 1_000));
        assertTrue(observe(2, 1_250).isEmpty());
        assertTrue(observe(2, 60_000).isEmpty());
        assertEquals(Optional.of(new Cue(2, 3, 3, 61_000)), observe(3, 61_000));
    }

    @Test
    void repeatedPollsDoNotExtendTheCue() {
        observe(1, 0);
        observe(2, 1_000);
        observe(2, 5_900);
        assertTrue(cues.frame(5_999, false).isPresent());
        assertTrue(cues.frame(6_000, false).isEmpty());
    }

    @Test
    void ringSettlesAndFadesWithoutFlashing() {
        observe(1, 0);
        observe(2, 0);
        assertEquals(2.5, cues.frame(0, false).orElseThrow().scale(), DELTA);
        assertEquals(1, cues.frame(600, false).orElseThrow().scale(), DELTA);
        assertEquals(1, cues.frame(4_500, false).orElseThrow().opacity(), DELTA);
        assertEquals(0.5, cues.frame(4_750, false).orElseThrow().opacity(), DELTA);
        double scale = Double.MAX_VALUE;
        double opacity = 1;
        for (long now = 0; now < SectorCues.DURATION_MILLIS; now += 50) {
            var frame = cues.frame(now, false).orElseThrow();
            assertTrue(frame.scale() <= scale && frame.opacity() <= opacity);
            scale = frame.scale();
            opacity = frame.opacity();
        }
    }

    @Test
    void reducedMotionIsStaticForTheSameTime() {
        observe(1, 0);
        observe(2, 0);
        for (long now = 0; now < SectorCues.DURATION_MILLIS; now += 50) {
            var frame = cues.frame(now, true).orElseThrow();
            assertEquals(1, frame.scale());
            assertEquals(1, frame.opacity());
        }
        assertTrue(cues.frame(SectorCues.DURATION_MILLIS, true).isEmpty());
    }

    @Test
    void replayAfterResetAnnouncesEverySectorAgain() {
        observe(1, 0);
        observe(2, 1_000);
        cues.reset();
        assertTrue(cues.frame(1_001, false).isEmpty());
        assertFalse(cues.regrouping());
        assertTrue(observe(1, 2_000).isEmpty());
        assertEquals(Optional.of(new Cue(1, 2, 3, 3_000)), observe(2, 3_000));
    }

    @Test
    void missedSetupIsRecognizedAsAReplay() {
        observe(1, 0);
        observe(2, 1_000);
        assertTrue(observe(1, 2_000).isEmpty());
        assertTrue(cues.frame(2_000, false).isEmpty());
        assertFalse(cues.regrouping());
        assertTrue(observe(2, 3_000).isPresent());
    }

    @Test
    void anotherPlanStartsSilently() {
        observe(1, 0);
        assertTrue(cues.observe(2, 5, false, 1_000).isEmpty());
        assertFalse(cues.regrouping());
    }

    @Test
    void regroupEndsAtTheFirstArrival() {
        cues.observe(1, 3, true, 0);
        cues.observe(2, 3, false, 1_000);
        assertTrue(cues.regrouping());
        cues.observe(2, 3, false, 30_000);
        assertTrue(cues.regrouping());
        cues.observe(2, 3, true, 31_000);
        assertFalse(cues.regrouping());
        cues.observe(2, 3, false, 32_000);
        assertFalse(cues.regrouping());
    }

    @Test
    void invalidSectorsKeepTheRound() {
        observe(1, 0);
        assertTrue(observe(0, 100).isEmpty());
        assertTrue(observe(4, 200).isEmpty());
        assertEquals(Optional.of(new Cue(1, 2, 3, 300)), observe(2, 300));
    }
}
