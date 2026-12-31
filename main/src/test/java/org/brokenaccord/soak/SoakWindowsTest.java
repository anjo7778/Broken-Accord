package org.brokenaccord.soak;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class SoakWindowsTest {
    private long nanos;
    private final SoakWindows observer = new SoakWindows(() -> nanos);
    private void at(long ms) { nanos = ms * 1_000_000L; }

    @Test void measuresNearestRankAndHeapWithoutCountingFirstFrame() {
        observer.startRound();
        observer.frame(false);
        for (int i = 1; i <= 20; i++) {
            at(i * 50L - (i == 20 ? 20 : 2));
            observer.preTick();
            at(i * 50L);
            observer.frame(false);
            var result = observer.postTick(i == 5 ? 800 : 100, i == 20);
            if (i < 20) assertTrue(result.isEmpty());
            else assertEquals(new SoakWindows.Sample(0, 1000, 20, 20, 800, 2.0, 50.0), result.getFirst());
        }
    }

    @Test void mergesShortTailAndKeepsCrossBoundaryFrameExactlyOnce() {
        observer.startRound();
        observer.frame(false);
        for (int i = 1; i <= 201; i++) {
            at(i * 50L - 2);
            observer.preTick();
            at(i * 50L);
            observer.frame(false);
            var result = observer.postTick(i, i == 201);
            if (i == 201) {
                assertEquals(2, result.size());
                assertEquals(new SoakWindows.Sample(0, 5000, 100, 100, 100, 2, 50), result.getFirst());
                assertEquals(new SoakWindows.Sample(5000, 10050, 101, 101, 201, 2, 50), result.getLast());
            }
        }
    }

    @Test void excludesRestartAndIgnoresFramesOutsideBattle() {
        at(400);
        observer.frame(true);
        observer.startRound();
        observer.preTick();
        observer.frame(false);
        at(450);
        observer.frame(false);
        var initial = observer.postTick(100, true);
        at(3450);
        observer.startRound();
        observer.preTick();
        observer.frame(false);
        nanos += 1_000_001;
        observer.frame(false);
        var second = observer.postTick(100, true);
        assertEquals(50, initial.getFirst().toMs());
        assertEquals(new SoakWindows.Sample(3050, 3051, 1, 1, 100, 1.1, 1.1), second.getFirst());
        at(64000);
        assertThrows(IllegalStateException.class, observer::startRound);
    }

    @Test void requiresUnpausedFramesAndMatchedServerEvents() {
        observer.startRound();
        assertThrows(IllegalStateException.class, observer::startRound);
        assertThrows(IllegalStateException.class, () -> observer.frame(true));
        assertThrows(IllegalStateException.class, () -> observer.postTick(10, false));
        observer.preTick();
        assertThrows(IllegalStateException.class, observer::preTick);
        at(1);
        assertThrows(IllegalStateException.class, () -> observer.postTick(10, true));
    }

    @Test void rejectsBackwardsClockAndLongStalls() {
        observer.startRound();
        at(1);
        observer.preTick();
        at(0);
        assertThrows(IllegalStateException.class, () -> observer.frame(false));
        at(15001);
        assertThrows(IllegalStateException.class, () -> observer.postTick(1, true));
    }
}
