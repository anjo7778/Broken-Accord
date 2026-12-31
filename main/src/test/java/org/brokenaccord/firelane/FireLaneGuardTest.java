package org.brokenaccord.firelane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.brokenaccord.firelane.LaneDecision.Action;
import org.brokenaccord.firelane.LaneDecision.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Lanes run along x: facing 1 is NATO attacking, facing -1 is EDC firing back. Flank is the ally's z side. */
class FireLaneGuardTest {
    private static final long NOW = 400;
    private static final UUID SHOOTER = new UUID(0, 1);
    private static final UUID ALLY = new UUID(0, 2);

    // Clear and blocked lanes

    @ParameterizedTest
    @CsvSource({"1,1", "1,-1", "-1,1", "-1,-1"})
    void allyWellOutsideTheLaneIsClear(int facing, int flank) {
        LaneDecision decision = check(shot(facing, 0), ally(10 * facing, 5 * flank, 0, 0));
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, decision);
        assertTrue(decision.mayFire());
        assertNull(decision.friendly());
    }

    @ParameterizedTest
    @ValueSource(ints = {1, -1})
    void allyInTheLaneWaitsAndIsNamed(int facing) {
        LaneDecision decision = check(shot(facing, 0), ally(10 * facing, 0, 0, 0));
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, decision);
        assertFalse(decision.mayFire());
        assertEquals(ALLY, decision.friendly());
    }

    @Test
    void shooterAloneIsClearEvenInsideOwnHitbox() {
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(shot(1, 0)));
    }

    @Test
    void anyOneOfSeveralAlliesCanBlock() {
        FriendlyBody aside = body(new UUID(0, 3), 8, 6, 0, 0);
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, check(shot(1, 0), aside, ally(10, 0, 0, 0)));
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, check(shot(1, 0), ally(10, 0, 0, 0), aside));
    }

    // Grazing. Binary fractions keep the boundary exact.

    @ParameterizedTest
    @CsvSource({"1,1", "1,-1", "-1,1", "-1,-1"})
    void touchingTheClearanceWaitsAndJustOutsideIsClear(int facing, int flank) {
        ShotSegment shot = new ShotSegment(new Point3(0, 1.5, 0), new Point3(20 * facing, 1.5, 0), 0, 0.25, 0, 0, 0);
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, check(shot, slab(10 * facing, flank, 0.25)));
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(shot, slab(10 * facing, flank, 0.2578125)));
    }

    @Test
    void clearanceGrowsWithDistance() {
        ShotSegment shot = new ShotSegment(new Point3(0, 1.5, 0), new Point3(20, 1.5, 0), 0, 0.1, 0.05, 0, 0);
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(shot, ally(2, 1.3, 0, 0)));
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, check(shot, ally(19, 1.3, 0, 0)));
    }

    // Moving allies. The shot takes 20 ticks, so it passes x = 10 at tick 10.

    @ParameterizedTest
    @CsvSource({"1,1", "1,-1", "-1,1", "-1,-1"})
    void allyCrossingIntoTheShotWaits(int facing, int flank) {
        assertResult(Action.WAIT, Reason.FRIENDLY_CROSSING,
                check(shot(facing, 20), ally(10 * facing, 2 * flank, 0, -0.2 * flank)));
    }

    @ParameterizedTest
    @CsvSource({"1,1", "1,-1", "-1,1", "-1,-1"})
    void allyMovingAwayFromTheLaneIsClear(int facing, int flank) {
        assertResult(Action.CLEAR, Reason.LANE_CLEAR,
                check(shot(facing, 20), ally(10 * facing, 2 * flank, 0, 0.2 * flank)));
    }

    @Test
    void allyWhoFinishesCrossingBeforeTheShotArrivesIsClear() {
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(shot(1, 20), ally(10, 2, 0, -1)));
    }

    @Test
    void allyStillInTheLaneWaitsEvenWhenLeaving() {
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, check(shot(1, 20), ally(10, 0, 0, 1)));
    }

    // Behind the target and behind the shooter

    @ParameterizedTest
    @ValueSource(ints = {1, -1})
    void allyBehindTheTargetIsClear(int facing) {
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(shot(facing, 0), ally(25 * facing, 0, 0, 0)));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, -1})
    void allyTouchingTheAimPointWaits(int facing) {
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, check(shot(facing, 0), ally(20.35 * facing, 0, 0, 0)));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, -1})
    void allyRunningBackPastTheTargetWaits(int facing) {
        assertResult(Action.WAIT, Reason.FRIENDLY_CROSSING,
                check(shot(facing, 20), ally(22 * facing, 0, -0.2 * facing, 0)));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, -1})
    void allyBehindTheShooterIsClear(int facing) {
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(shot(facing, 0), ally(-3 * facing, 0, 0, 0)));
    }

    // Stale, incomplete and invalid samples

    @ParameterizedTest
    @ValueSource(longs = {NOW - 1, NOW - 100, NOW + 1})
    void sampleFromAnotherTickRechecks(long tick) {
        LaneSample sample = new LaneSample(SHOOTER, tick, shot(1, 0), 1, List.of(shooter()));
        assertResult(Action.RECHECK, Reason.STALE_SAMPLE, FireLaneGuard.check(sample, NOW));
    }

    @Test
    void missingSampleOrShooterRechecks() {
        assertResult(Action.RECHECK, Reason.INVALID_SAMPLE, FireLaneGuard.check(null, NOW));
        assertResult(Action.RECHECK, Reason.INVALID_SAMPLE,
                FireLaneGuard.check(new LaneSample(null, NOW, shot(1, 0), 1, List.of(shooter())), NOW));
    }

    @Test
    void incompleteRosterRechecks() {
        assertResult(Action.RECHECK, Reason.INCOMPLETE_ROSTER, sample(2, List.of(shooter())));
        assertResult(Action.RECHECK, Reason.INCOMPLETE_ROSTER, sample(1, null));
        // The other side's roster, or one taken for a different soldier.
        assertResult(Action.RECHECK, Reason.INCOMPLETE_ROSTER, sample(1, List.of(ally(10, 5, 0, 0))));
    }

    @Test
    void rosterSizeIsBounded() {
        List<FriendlyBody> bodies = new ArrayList<>(List.of(shooter()));
        while (bodies.size() < FireLaneGuard.MAX_BODIES) bodies.add(body(new UUID(1, bodies.size()), 10, 5, 0, 0));
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, sample(bodies.size(), bodies));
        bodies.add(body(new UUID(2, 0), 10, 5, 0, 0));
        assertResult(Action.RECHECK, Reason.INCOMPLETE_ROSTER, sample(bodies.size(), bodies));
    }

    @Test
    void invalidFriendlyRechecksEvenWhenAnotherAllyBlocks() {
        FriendlyBody blocking = body(new UUID(0, 3), 10, 0, 0, 0);
        Point3 low = new Point3(9, 0, 4), high = new Point3(10, 2, 5);
        List<FriendlyBody> broken = List.of(
                new FriendlyBody(ALLY, null, high, Point3.ZERO),
                new FriendlyBody(ALLY, low, high, null),
                new FriendlyBody(ALLY, high, low, Point3.ZERO),
                new FriendlyBody(ALLY, low, low, Point3.ZERO),
                new FriendlyBody(ALLY, new Point3(Double.NaN, 0, 4), high, Point3.ZERO),
                new FriendlyBody(ALLY, low, new Point3(10, Double.POSITIVE_INFINITY, 5), Point3.ZERO),
                new FriendlyBody(ALLY, low, high, new Point3(0, 0, Double.NaN)),
                new FriendlyBody(ALLY, low, high, new Point3(50, 0, 0)));
        for (FriendlyBody body : broken) {
            LaneDecision decision = check(shot(1, 0), blocking, body);
            assertResult(Action.RECHECK, Reason.INVALID_FRIENDLY, decision);
            assertEquals(ALLY, decision.friendly());
        }
        assertResult(Action.RECHECK, Reason.INVALID_FRIENDLY, sample(2, Arrays.asList(shooter(), null)));
        assertResult(Action.RECHECK, Reason.INVALID_FRIENDLY,
                check(shot(1, 0), ally(10, 5, 0, 0), ally(12, 5, 0, 0)));
    }

    @Test
    void invalidShotRechecks() {
        Point3 start = new Point3(0, 1.5, 0), end = new Point3(20, 1.5, 0);
        List<ShotSegment> broken = Arrays.asList(null,
                new ShotSegment(null, end, 0, 0, 0, 0, 0),
                new ShotSegment(start, start, 0, 0, 0, 0, 0),
                new ShotSegment(start, new Point3(65, 1.5, 0), 0, 0, 0, 0, 0),
                new ShotSegment(start, new Point3(Double.NaN, 1.5, 0), 0, 0, 0, 0, 0),
                new ShotSegment(start, end, Double.NaN, 0, 0, 0, 0),
                new ShotSegment(start, end, -1, 0, 0, 0, 0),
                new ShotSegment(start, end, 0, -0.1, 0, 0, 0),
                ShotSegment.rifle(null, end), ShotSegment.rifle(start, start),
                ShotSegment.bow(start, null), ShotSegment.bow(start, start),
                ShotSegment.bow(start, new Point3(0, Double.NaN, 0)));
        for (ShotSegment shot : broken)
            assertResult(Action.RECHECK, Reason.INVALID_SHOT, check(shot));
    }

    @Test
    void sampleDoesNotFollowLaterRosterChanges() {
        List<FriendlyBody> source = new ArrayList<>(List.of(shooter(), ally(10, 0, 0, 0)));
        LaneSample sample = new LaneSample(SHOOTER, NOW, shot(1, 0), 2, source);
        source.clear();
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, FireLaneGuard.check(sample, NOW));
        assertThrows(UnsupportedOperationException.class, () -> sample.bodies().clear());
    }

    // Weapon lanes

    @ParameterizedTest
    @ValueSource(ints = {1, -1})
    void rifleCanFireShoulderToShoulder(int flank) {
        ShotSegment rifle = ShotSegment.rifle(new Point3(0, 1.6, 0), new Point3(20, 1, 0));
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(rifle, ally(0, 0.6 * flank, 0, 0)));
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, check(rifle, ally(3, 0, 0, 0)));
    }

    @Test
    void bowLaneFollowsTheNominalArrow() {
        ShotSegment bow = ShotSegment.bow(new Point3(0, 1.5, 0), new Point3(20, 1.5, 0));
        assertEquals(12, bow.flightTicks());
        assertEquals(0.615, bow.rise(), 0.01);
        assertEquals(0.620, bow.drop(), 0.01);
    }

    @Test
    void longBowShotCoversAnAllyBelowTheStraightLine() {
        Point3 start = new Point3(0, 10, 0), aim = new Point3(30, 10, 0);
        FriendlyBody below = new FriendlyBody(ALLY, new Point3(24.7, 6, -0.3), new Point3(25.3, 8, 0.3), Point3.ZERO);
        assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(ShotSegment.rifle(start, aim), below));
        assertResult(Action.WAIT, Reason.FRIENDLY_IN_LANE, check(ShotSegment.bow(start, aim), below));
    }

    @Test
    void steepBowShotsStillProduceAUsableLane() {
        Point3 start = new Point3(0, 10, 0);
        for (Point3 aim : List.of(new Point3(0, 40, 0), new Point3(1, 40, 0), new Point3(0, -15, 0)))
            assertResult(Action.CLEAR, Reason.LANE_CLEAR, check(ShotSegment.bow(start, aim)));
    }

    // Fixtures

    private static ShotSegment shot(int facing, double flightTicks) {
        return new ShotSegment(new Point3(0, 1.5, 0), new Point3(20 * facing, 1.5, 0), flightTicks, 0.1, 0, 0, 0);
    }

    private static FriendlyBody shooter() { return body(SHOOTER, 0, 0, 0, 0); }

    private static FriendlyBody ally(double x, double z, double vx, double vz) { return body(ALLY, x, z, vx, vz); }

    private static FriendlyBody body(UUID id, double x, double z, double vx, double vz) {
        return new FriendlyBody(id, new Point3(x - 0.3, 0, z - 0.3), new Point3(x + 0.3, 1.95, z + 0.3),
                new Point3(vx, 0, vz));
    }

    /** One-block-wide ally whose near face is exactly {@code gap} from the lane. */
    private static FriendlyBody slab(double x, int flank, double gap) {
        double near = gap * flank, far = (gap + 1) * flank;
        return new FriendlyBody(ALLY, new Point3(x - 0.5, 0, Math.min(near, far)),
                new Point3(x + 0.5, 2, Math.max(near, far)), Point3.ZERO);
    }

    private static LaneDecision check(ShotSegment shot, FriendlyBody... allies) {
        List<FriendlyBody> bodies = new ArrayList<>(List.of(shooter()));
        bodies.addAll(Arrays.asList(allies));
        return FireLaneGuard.check(new LaneSample(SHOOTER, NOW, shot, bodies.size(), bodies), NOW);
    }

    private static LaneDecision sample(int expected, List<FriendlyBody> bodies) {
        return FireLaneGuard.check(new LaneSample(SHOOTER, NOW, shot(1, 0), expected, bodies), NOW);
    }

    private static void assertResult(Action action, Reason reason, LaneDecision decision) {
        assertEquals(reason, decision.reason());
        assertEquals(action, decision.action());
    }
}
