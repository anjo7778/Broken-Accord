package org.brokenaccord.lanesampling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.firelane.LaneDecision.Action;
import org.brokenaccord.firelane.LaneDecision.Reason;
import org.brokenaccord.firelane.Point3;
import org.brokenaccord.firelane.ShotSegment;
import org.brokenaccord.lanesampling.AllySnapshot.Kind;
import org.brokenaccord.lanesampling.AllySnapshot.Presence;
import org.brokenaccord.lanesampling.Sampling.Issue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** Point-blank bow lane through the real guard. The arrow starts at (0, 65.52, 0). Allies are given by their feet. */
class BowFirstStepTest {
    private static final long NOW = 100;
    private static final double EPSILON = 1e-9;
    private static final String WORLD = "minecraft:overworld";
    private static final UUID SHOOTER = new UUID(0, 1);
    private static final UUID ALLY = new UUID(0, 2);
    private static final Point3 FEET = new Point3(0, 64, 0);
    /** Centre of a soldier standing 0.55 blocks away on the same floor. */
    private static final Point3 CLOSE = new Point3(0.55, 64.975, 0);
    private static final Point3 FAR = new Point3(20, 65, 0);
    /** Behind the close target, within the arrow's first tick. */
    private static final Point3 BEHIND = new Point3(1.9, 64, 0);
    private static final Point3 STILL = Point3.ZERO;

    private final Map<UUID, AllySnapshot> snapshots = new HashMap<>();

    // Near overshoot

    @ParameterizedTest
    @EnumSource(Kind.class)
    void allyBehindCloseTargetHoldsOnlyTheExtendedLane(Kind kind) {
        squad(kind, BEHIND, STILL);
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, rifle(CLOSE));
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, bow(CLOSE));
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, firstStep(CLOSE));
        assertEquals(ALLY, firstStep(CLOSE).check(NOW).friendly());
    }

    /** Offsets of sequence 293 in run 53007249913. */
    @Test
    void recordedOvershootHoldsButAllyBesideItDoesNot() {
        Point3 target = new Point3(0.093, 64.975, -0.535);
        squad(Kind.BOT, new Point3(0.077, 64, -1.819), STILL);
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, bow(target));
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, firstStep(target));
        squad(Kind.BOT, new Point3(1.6, 64, -1.819), STILL);
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, firstStep(target));
    }

    @Test
    void allyBetweenShooterAndTargetStillHolds() {
        squad(Kind.BOT, new Point3(0.5, 64, 0), STILL);
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, bow(CLOSE));
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, firstStep(CLOSE));
    }

    @ParameterizedTest
    @CsvSource({"1.9,1.2", "1.9,-1.2", "2.4,0", "-1.2,0"})
    void firesOnTheFirstSampleAfterTheAllyClears(double x, double z) {
        squad(Kind.BOT, BEHIND, STILL);
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, firstStep(CLOSE));
        squad(Kind.BOT, new Point3(x, 64, z), STILL);
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, firstStep(CLOSE));
    }

    // Shape of the lane

    @Test
    void laneIsOneTickAlongTheLaunchDirectionWithLiftAppliedOnce() {
        squad(Kind.BOT, BEHIND, STILL);
        ShotSegment standard = bow(CLOSE).sample().shot();
        ShotSegment shot = firstStep(CLOSE).sample().shot();
        double x = shot.end().x() - shot.start().x();
        double y = shot.end().y() - shot.start().y();
        double z = shot.end().z() - shot.start().z();
        assertEquals(1.9, Math.sqrt(x * x + y * y + z * z), EPSILON);
        // Aim falls 0.545 over 0.55 blocks. One lift adds 0.12 * 0.55.
        assertEquals((-0.545 + 0.066) / 0.55, y / x, EPSILON);
        assertEquals(0, z, EPSILON);

        assertEquals(standard.start(), shot.start());
        assertEquals(1, shot.flightTicks());
        assertEquals(standard.margin(), shot.margin());
        assertEquals(standard.spreadPerBlock(), shot.spreadPerBlock());
        assertEquals(0, shot.rise());
        assertEquals(0.066, shot.drop(), EPSILON);
    }

    /** The second and third targets are just inside and just outside the first tick. */
    @ParameterizedTest
    @CsvSource({"0.55,true", "1.8,true", "1.9,false", "2.5,false", "20,false"})
    void onlyTargetsWithinTheFirstTickAreExtended(double distance, boolean extended) {
        squad(Kind.BOT, BEHIND, STILL);
        Point3 aim = new Point3(distance, 65.52, 0);
        assertEquals(extended, !bow(aim).equals(firstStep(aim)));
    }

    @ParameterizedTest
    @CsvSource({"10,0,WAIT", "10,6,CLEAR", "24,0,CLEAR"})
    void farShotIsUnchanged(double x, double z, Action action) {
        squad(Kind.BOT, new Point3(x, 64, z), STILL);
        assertEquals(bow(FAR), firstStep(FAR));
        assertEquals(action, firstStep(FAR).check(NOW).action());
    }

    // Vertical

    @ParameterizedTest
    @CsvSource({"66.5,67.42,67.7,WAIT", "66.5,67.42,68.2,CLEAR", "64.6,63.62,61.5,WAIT", "64.6,63.62,61,CLEAR"})
    void verticalShotRunsOneTickStraightUpOrDown(double aimY, double endY, double allyFeet, Action action) {
        squad(Kind.BOT, new Point3(0, allyFeet, 0), STILL);
        Sampling sampling = firstStep(new Point3(0, aimY, 0));
        assertEquals(0, sampling.sample().shot().end().x(), EPSILON);
        assertEquals(endY, sampling.sample().shot().end().y(), EPSILON);
        assertEquals(0, sampling.sample().shot().end().z(), EPSILON);
        assertEquals(action, sampling.check(NOW).action());
    }

    // Motion

    @ParameterizedTest
    @EnumSource(Kind.class)
    void allyWalkingIntoTheOvershootHolds(Kind kind) {
        Point3 beside = new Point3(1.9, 64, 1.5);
        squad(kind, beside, new Point3(0, 0, -0.5));
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, bow(CLOSE));
        assertDecision(Action.WAIT, Reason.FRIENDLY_CROSSING, firstStep(CLOSE));
        squad(kind, beside, STILL);
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, firstStep(CLOSE));
        squad(kind, beside, new Point3(0, 0, 0.5));
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, firstStep(CLOSE));
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void unknownMotionIsRefused(Kind kind) {
        squad(kind, BEHIND, new Point3(6, 0, 0));
        assertRefused(Issue.MOTION_UNKNOWN, ALLY, roster(List.of(SHOOTER, ALLY)));
    }

    // Roster

    @Test
    void missingAllyIsRefused() {
        squad(Kind.BOT, BEHIND, STILL);
        snapshots.remove(ALLY);
        assertRefused(Issue.MISSING_ALLY, ALLY, roster(List.of(SHOOTER, ALLY)));
    }

    @Test
    void unusableRosterIsRefused() {
        squad(Kind.BOT, BEHIND, STILL);
        assertRefused(Issue.INVALID_ROSTER, null, null);
        assertRefused(Issue.INVALID_ROSTER, null, roster(null));
        assertRefused(Issue.INVALID_ROSTER, null, roster(Arrays.asList(SHOOTER, null)));
        assertRefused(Issue.DUPLICATE_MEMBER, ALLY, roster(List.of(SHOOTER, ALLY, ALLY)));
        assertRefused(Issue.SHOOTER_NOT_LISTED, SHOOTER, roster(List.of(ALLY)));
    }

    @Test
    void sampleExpiresOnTheNextTick() {
        squad(Kind.BOT, new Point3(1.9, 64, 6), STILL);
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, firstStep(CLOSE));
        LaneDecision later = firstStep(CLOSE).check(NOW + 1);
        assertEquals(Reason.STALE_SAMPLE, later.reason());
        assertFalse(later.mayFire());
    }

    // Invalid shots

    /** Not finite, on top of the launch point, too far away, or outside the world. */
    @ParameterizedTest
    @CsvSource({"NaN,65,0", "0.5,Infinity,0", "0,65.52,0", "65,65.52,0", "4e7,65,0"})
    void invalidAimIsRecheckedAsForTheStandardBow(double x, double y, double z) {
        squad(Kind.BOT, BEHIND, STILL);
        Point3 aim = new Point3(x, y, z);
        assertEquals(bow(aim), firstStep(aim));
        assertDecision(Action.RECHECK, Reason.INVALID_SHOT, firstStep(aim));
    }

    @Test
    void missingAimOrEyeIsRechecked() {
        squad(Kind.BOT, BEHIND, STILL);
        assertDecision(Action.RECHECK, Reason.INVALID_SHOT, firstStep(null));
        AllySnapshot shooter = snapshots.get(SHOOTER);
        snapshots.put(SHOOTER, new AllySnapshot(SHOOTER, Kind.BOT, "NATO", WORLD, NOW, Presence.ACTIVE,
                FEET, null, shooter.min(), shooter.max(), FEET, null));
        assertDecision(Action.RECHECK, Reason.INVALID_SHOT, firstStep(CLOSE));
    }

    // Helpers

    private void squad(Kind kind, Point3 at, Point3 velocity) {
        put(SHOOTER, Kind.BOT, FEET, STILL);
        put(ALLY, kind, at, velocity);
    }

    private void put(UUID id, Kind kind, Point3 at, Point3 velocity) {
        boolean player = kind == Kind.PLAYER;
        Point3 before = new Point3(at.x() - velocity.x(), at.y() - velocity.y(), at.z() - velocity.z());
        snapshots.put(id, new AllySnapshot(id, kind, "NATO", WORLD, NOW, Presence.ACTIVE, at,
                new Point3(at.x(), at.y() + 1.62, at.z()),
                new Point3(at.x() - 0.3, at.y(), at.z() - 0.3),
                new Point3(at.x() + 0.3, at.y() + 1.95, at.z() + 0.3),
                player ? at : before, player ? velocity : STILL));
    }

    private static LaneRoster roster(List<UUID> members) {
        return new LaneRoster(SHOOTER, "NATO", WORLD, NOW, members);
    }

    private Sampling rifle(Point3 aim) {
        return FriendlyLaneSampler.rifle(roster(List.of(SHOOTER, ALLY)), snapshots::get, aim);
    }

    private Sampling bow(Point3 aim) {
        return FriendlyLaneSampler.bow(roster(List.of(SHOOTER, ALLY)), snapshots::get, aim);
    }

    private Sampling firstStep(Point3 aim) {
        return FriendlyLaneSampler.bowFirstStep(roster(List.of(SHOOTER, ALLY)), snapshots::get, aim);
    }

    private static void assertDecision(Action action, Reason reason, Sampling sampling) {
        assertEquals(Issue.NONE, sampling.issue());
        LaneDecision decision = sampling.check(NOW);
        assertEquals(reason, decision.reason());
        assertEquals(action, decision.action());
    }

    private void assertRefused(Issue issue, UUID ally, LaneRoster roster) {
        Sampling sampling = FriendlyLaneSampler.bowFirstStep(roster, snapshots::get, CLOSE);
        assertEquals(issue, sampling.issue());
        assertEquals(ally, sampling.ally());
        assertEquals(Action.RECHECK, sampling.check(NOW).action());
    }
}
