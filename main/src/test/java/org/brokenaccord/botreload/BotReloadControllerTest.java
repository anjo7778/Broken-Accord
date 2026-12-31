package org.brokenaccord.botreload;

import static org.junit.jupiter.api.Assertions.*;

import org.brokenaccord.botreload.BotReloadController.Failure;
import org.brokenaccord.botreload.BotReloadController.Phase;
import org.junit.jupiter.api.Test;

/** Controller rules against a scripted gun. This says nothing about whether TaCZ reloads for a bot. */
class BotReloadControllerTest {
    private static final int START = 5, TIMEOUT = 20;

    private static final class FakeGun implements ReloadAdapter {
        long tick;
        Object stack = new Object();
        int capacity = 30, magazine, chamber, reserve, requests;
        boolean reloading, accepts = true;
        RuntimeException readError, requestError;

        FakeGun(int magazine, int chamber, int reserve) {
            this.magazine = magazine;
            this.chamber = chamber;
            this.reserve = reserve;
        }

        @Override public Observation observe() {
            if (readError != null) throw readError;
            return new Observation(tick, stack, "tacz:m4a1", capacity, magazine, chamber, reserve, reloading, accepts);
        }

        @Override public void requestReload() {
            requests++;
            if (requestError != null) throw requestError;
        }

        void fire() {
            if (magazine > 0) magazine--;
            else if (chamber > 0) chamber--;
            else throw new AssertionError("Fired an empty gun");
        }

        void feed() {
            int moved = Math.min(reserve, capacity - magazine);
            reserve -= moved;
            magazine += moved;
            if (chamber == 0 && magazine > 0) {
                magazine--;
                chamber = 1;
            }
        }
    }

    private static BotReloadController controller(FakeGun gun) {
        return new BotReloadController(gun, START, TIMEOUT);
    }

    private static Phase step(BotReloadController controller, FakeGun gun) {
        gun.tick++;
        return controller.update(false);
    }

    /** Request a reload and let the native state appear. */
    private static BotReloadController started(FakeGun gun) {
        var controller = controller(gun);
        assertEquals(Phase.RELOADING, controller.update(true));
        gun.reloading = true;
        assertEquals(Phase.RELOADING, step(controller, gun));
        return controller;
    }

    private static Phase finish(BotReloadController controller, FakeGun gun) {
        gun.feed();
        assertEquals(Phase.RELOADING, step(controller, gun));
        gun.reloading = false;
        return step(controller, gun);
    }

    private static void assertFailed(Failure expected, BotReloadController controller) {
        assertEquals(Phase.FAILED, controller.phase());
        assertEquals(expected, controller.failure(), controller.detail());
        assertFalse(controller.canShoot());
        assertFalse(controller.detail().isEmpty());
    }

    @Test void emptyReloadTakesEveryRoundFromReserve() {
        var gun = new FakeGun(0, 0, 45);
        var controller = started(gun);
        assertEquals(Phase.READY, finish(controller, gun));
        assertTrue(controller.canShoot());
        var reload = controller.lastReload().orElseThrow();
        assertEquals(30, reload.rounds());
        assertEquals(3, reload.ticks());
        assertEquals(29, reload.after().magazine());
        assertEquals(1, reload.after().chamber());
        assertEquals(15, reload.after().reserve());
    }

    @Test void topUpKeepsChamberedRound() {
        var gun = new FakeGun(10, 1, 45);
        var controller = started(gun);
        assertEquals(Phase.READY, finish(controller, gun));
        var reload = controller.lastReload().orElseThrow();
        assertEquals(20, reload.rounds());
        assertEquals(31, reload.after().loaded());
        assertEquals(25, reload.after().reserve());
    }

    @Test void shotsNeverExceedStartingRounds() {
        var gun = new FakeGun(29, 1, 40);
        var controller = controller(gun);
        int shots = 0;
        controller.update(false);
        for (int i = 0; i < 500 && controller.phase() != Phase.DEPLETED; i++) {
            if (controller.canShoot()) {
                gun.fire();
                shots++;
            } else if (controller.phase() == Phase.RELOADING) {
                if (gun.reloading) gun.feed();
                gun.reloading = !gun.reloading;
            }
            step(controller, gun);
        }
        assertEquals(Phase.DEPLETED, controller.phase(), controller.detail());
        assertEquals(70, shots);
        assertEquals(2, controller.completed());
        assertEquals(2, gun.requests);
        assertEquals(10, controller.lastReload().orElseThrow().rounds());
    }

    @Test void emptyGunWithoutReserveIsDepletedWithoutRequest() {
        var gun = new FakeGun(0, 0, 0);
        var controller = controller(gun);
        assertEquals(Phase.DEPLETED, controller.update(true));
        assertFalse(controller.canShoot());
        gun.reserve = 30;
        assertEquals(Phase.DEPLETED, step(controller, gun));
        assertEquals(0, gun.requests);
        assertEquals(Failure.NONE, controller.failure());
    }

    @Test void topUpIsIgnoredWhenFullOrOutOfReserve() {
        for (var gun : new FakeGun[] {new FakeGun(30, 1, 30), new FakeGun(5, 1, 0)}) {
            var controller = controller(gun);
            assertEquals(Phase.READY, controller.update(true));
            assertTrue(controller.canShoot());
            assertEquals(0, gun.requests);
        }
    }

    @Test void wholeCycleMakesOneRequestAndBlocksShots() {
        var gun = new FakeGun(10, 1, 45);
        var controller = started(gun);
        for (int i = 0; i < 10; i++) {
            gun.tick++;
            assertEquals(Phase.RELOADING, controller.update(true));
            assertFalse(controller.canShoot());
        }
        assertEquals(Phase.READY, finish(controller, gun));
        assertEquals(1, gun.requests);
        assertEquals(1, controller.requests());
    }

    @Test void repeatedTickDoesNothing() {
        var gun = new FakeGun(10, 1, 45);
        var controller = controller(gun);
        assertEquals(Phase.READY, controller.update(false));
        assertEquals(Phase.READY, controller.update(true));
        assertEquals(0, gun.requests);
    }

    @Test void shootingIsBlockedBeforeFirstObservation() {
        assertFalse(controller(new FakeGun(29, 1, 30)).canShoot());
    }

    @Test void busyOperatorDelaysTheOnlyRequest() {
        var gun = new FakeGun(0, 0, 30);
        gun.accepts = false;
        var controller = controller(gun);
        assertEquals(Phase.WAITING, controller.update(false));
        assertEquals(Phase.WAITING, step(controller, gun));
        assertEquals(0, gun.requests);
        gun.accepts = true;
        assertEquals(Phase.RELOADING, step(controller, gun));
        assertEquals(1, gun.requests);
    }

    @Test void busyOperatorIsBounded() {
        var gun = new FakeGun(0, 0, 30);
        gun.accepts = false;
        var controller = controller(gun);
        controller.update(false);
        for (int i = 1; i < START; i++) assertEquals(Phase.WAITING, step(controller, gun));
        step(controller, gun);
        assertFailed(Failure.OPERATOR_BUSY, controller);
        assertEquals(0, gun.requests);
    }

    @Test void ignoredRequestFailsWithoutRetry() {
        var gun = new FakeGun(0, 0, 30);
        var controller = controller(gun);
        controller.update(false);
        for (int i = 1; i < START; i++) assertEquals(Phase.RELOADING, step(controller, gun));
        step(controller, gun);
        assertFailed(Failure.NEVER_STARTED, controller);
        step(controller, gun);
        assertEquals(1, gun.requests);
    }

    @Test void stuckReloadTimesOut() {
        var gun = new FakeGun(0, 0, 30);
        var controller = started(gun);
        while (gun.tick < TIMEOUT) assertEquals(Phase.RELOADING, step(controller, gun));
        step(controller, gun);
        assertFailed(Failure.TIMED_OUT, controller);
    }

    @Test void skippedUpdatesStillCountTowardTimeout() {
        var gun = new FakeGun(0, 0, 30);
        var controller = started(gun);
        gun.feed();
        gun.reloading = false;
        gun.tick = TIMEOUT + 1;
        controller.update(false);
        assertFailed(Failure.TIMED_OUT, controller);
    }

    @Test void replacementGunWithSameIdFails() {
        for (boolean during : new boolean[] {false, true}) {
            var gun = new FakeGun(10, 1, 45);
            var controller = during ? started(gun) : controller(gun);
            if (!during) controller.update(false);
            gun.stack = new Object();
            step(controller, gun);
            assertFailed(Failure.GUN_CHANGED, controller);
        }
    }

    @Test void reserveThatIsNotSpentFails() {
        var gun = new FakeGun(0, 0, 30);
        var controller = started(gun);
        gun.magazine = 29;
        gun.chamber = 1;
        step(controller, gun);
        assertFailed(Failure.AMMO_CREATED, controller);
    }

    @Test void refillOutsideReloadFails() {
        var gun = new FakeGun(10, 1, 30);
        var controller = controller(gun);
        controller.update(false);
        gun.reserve++;
        gun.fire(); // The total alone would hide this extra round.
        step(controller, gun);
        assertFailed(Failure.AMMO_CREATED, controller);
    }

    @Test void shotDuringReloadFails() {
        var gun = new FakeGun(10, 1, 30);
        var controller = started(gun);
        gun.fire();
        step(controller, gun);
        assertFailed(Failure.ROUNDS_LOST, controller);
    }

    @Test void lostReserveFails() {
        var gun = new FakeGun(10, 1, 30);
        var controller = controller(gun);
        controller.update(false);
        gun.reserve--;
        step(controller, gun);
        assertFailed(Failure.ROUNDS_LOST, controller);
    }

    @Test void chamberedRoundCannotMoveToMagazine() {
        var gun = new FakeGun(10, 1, 30);
        var controller = started(gun);
        gun.magazine++;
        gun.chamber = 0;
        step(controller, gun);
        assertFailed(Failure.CHAMBER_LOST, controller);
    }

    @Test void interruptedReloadFailsWithoutLosingRounds() {
        var gun = new FakeGun(10, 1, 30);
        var controller = started(gun);
        gun.reloading = false;
        step(controller, gun);
        assertFailed(Failure.INTERRUPTED, controller);
        assertEquals(41, gun.observe().total());
    }

    @Test void partialFillFails() {
        var gun = new FakeGun(10, 1, 30);
        var controller = started(gun);
        gun.magazine += 5;
        gun.reserve -= 5;
        gun.reloading = false;
        step(controller, gun);
        assertFailed(Failure.WRONG_FILL, controller);
    }

    @Test void ammunitionChangeWithoutNativeStateIsNotAReload() {
        var gun = new FakeGun(0, 0, 30);
        var controller = controller(gun);
        controller.update(false);
        gun.feed();
        step(controller, gun);
        assertFailed(Failure.NO_NATIVE_STATE, controller);
        assertEquals(0, controller.completed());
    }

    @Test void unrequestedReloadFails() {
        var gun = new FakeGun(10, 1, 30);
        gun.reloading = true;
        var controller = controller(gun);
        controller.update(false);
        assertFailed(Failure.UNREQUESTED_RELOAD, controller);
        assertEquals(0, gun.requests);
    }

    @Test void adapterErrorsAreExplicit() {
        var unreadable = new FakeGun(10, 1, 30);
        unreadable.readError = new IllegalStateException("no TaCZ");
        var first = controller(unreadable);
        first.update(false);
        assertFailed(Failure.OBSERVATION_ERROR, first);

        var refusing = new FakeGun(0, 0, 30);
        refusing.requestError = new IllegalStateException("refused");
        var second = controller(refusing);
        second.update(false);
        assertFailed(Failure.REQUEST_ERROR, second);
        assertTrue(second.detail().contains("refused"));
    }

    @Test void impossibleReadingsFail() {
        for (var gun : new FakeGun[] {new FakeGun(31, 0, 0), new FakeGun(5, 2, 0), new FakeGun(5, 1, -1)}) {
            var controller = controller(gun);
            controller.update(false);
            assertFailed(Failure.OBSERVATION_ERROR, controller);
        }
    }

    @Test void clockCannotRunBackwards() {
        var gun = new FakeGun(10, 1, 30);
        gun.tick = 10;
        var controller = controller(gun);
        controller.update(false);
        gun.tick = 9;
        controller.update(false);
        assertFailed(Failure.CLOCK_REVERSED, controller);
    }

    @Test void limitsMustBeBounded() {
        var gun = new FakeGun(10, 1, 30);
        assertThrows(IllegalArgumentException.class, () -> new BotReloadController(gun, 0, 20));
        assertThrows(IllegalArgumentException.class, () -> new BotReloadController(gun, 5, 4));
    }
}
