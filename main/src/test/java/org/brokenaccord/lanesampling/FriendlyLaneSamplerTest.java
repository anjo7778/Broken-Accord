package org.brokenaccord.lanesampling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.brokenaccord.firelane.FireLaneGuard;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.firelane.LaneDecision.Action;
import org.brokenaccord.firelane.LaneDecision.Reason;
import org.brokenaccord.firelane.Point3;
import org.brokenaccord.lanesampling.AllySnapshot.Kind;
import org.brokenaccord.lanesampling.AllySnapshot.Presence;
import org.brokenaccord.lanesampling.Sampling.Issue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs the sampler together with the real guard. The shooter stands at the origin and aims 20 blocks along +x. */
class FriendlyLaneSamplerTest {
    private static final long NOW = 100;
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final UUID SHOOTER = new UUID(0, 1);
    private static final UUID ALLY = new UUID(0, 2);
    private static final Point3 ORIGIN = new Point3(0, 64, 0);
    private static final Point3 AIM = new Point3(20, 65, 0);
    private static final Point3 IN_LANE = new Point3(10, 64, 0);
    private static final Point3 BESIDE = new Point3(10, 64, 6);
    /** Clear for both weapons when standing still. Walking towards the lane meets only the slower arrow. */
    private static final Point3 NEAR = new Point3(10, 64, 3);
    private static final Point3 TOWARDS_LANE = new Point3(0, 0, -0.5);

    private final Map<UUID, AllySnapshot> snapshots = new HashMap<>();

    // Allied players and bots on either side

    @ParameterizedTest
    @CsvSource({"NATO,BOT", "NATO,PLAYER", "EDC,BOT", "EDC,PLAYER"})
    void allyInLaneHoldsBothWeapons(String side, Kind kind) {
        squad(side, kind, IN_LANE, Point3.ZERO);
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, rifle(side));
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, bow(side));
        assertEquals(ALLY, rifle(side).check(NOW).friendly());
    }

    @ParameterizedTest
    @CsvSource({"NATO,BOT", "NATO,PLAYER", "EDC,BOT", "EDC,PLAYER"})
    void allyBesideLaneAllowsBothWeapons(String side, Kind kind) {
        squad(side, kind, BESIDE, Point3.ZERO);
        assertClear(rifle(side));
        assertClear(bow(side));
        assertEquals(2, rifle(side).sample().expectedBodies());
    }

    @ParameterizedTest
    @CsvSource({"NATO,BOT", "NATO,PLAYER", "EDC,BOT", "EDC,PLAYER"})
    void crossingAllyHoldsBowButNotRifle(String side, Kind kind) {
        squad(side, kind, NEAR, TOWARDS_LANE);
        assertClear(rifle(side));
        assertDecision(Action.WAIT, Reason.FRIENDLY_CROSSING, bow(side));
    }

    // Motion sources

    @Test
    void botIgnoresReportedMovement() {
        squad("NATO", Kind.BOT, NEAR, Point3.ZERO);
        put(ALLY, Kind.BOT, "NATO", OVERWORLD, NOW, Presence.ACTIVE, NEAR, NEAR, TOWARDS_LANE);
        assertClear(bow("NATO"));
    }

    @Test
    void playerIgnoresPreviousPosition() {
        squad("NATO", Kind.PLAYER, NEAR, Point3.ZERO);
        put(ALLY, Kind.PLAYER, "NATO", OVERWORLD, NOW, Presence.ACTIVE, NEAR, new Point3(10, 64, 3.5), Point3.ZERO);
        assertClear(bow("NATO"));
    }

    @ParameterizedTest
    @CsvSource({"BOT,6", "BOT,NaN", "BOT,Infinity", "PLAYER,6", "PLAYER,NaN", "PLAYER,Infinity"})
    void impossibleMotionIsRefused(Kind kind, double speed) {
        squad("NATO", kind, BESIDE, new Point3(speed, 0, 0));
        assertRefused(Issue.MOTION_UNKNOWN, ALLY);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void missingMotionIsRefused(Kind kind) {
        squad("NATO", kind, BESIDE, Point3.ZERO);
        put(ALLY, kind, "NATO", OVERWORLD, NOW, Presence.ACTIVE, BESIDE, null, null);
        assertRefused(Issue.MOTION_UNKNOWN, ALLY);
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void terminalFallIsOrdinaryMotion(Kind kind) {
        squad("NATO", kind, new Point3(10, 64, 20), new Point3(0, -3.92, 0));
        assertClear(rifle("NATO"));
    }

    // Teleport and respawn

    @Test
    void teleportedBotIsRefusedUntilItsNextTickThenHolds() {
        squad("NATO", Kind.BOT, IN_LANE, new Point3(-30, 0, 0));
        assertRefused(Issue.MOTION_UNKNOWN, ALLY);
        ally("NATO", Kind.BOT, IN_LANE, Point3.ZERO);
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, rifle("NATO"));
    }

    @Test
    void shooterMotionIsIrrelevant() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        put(SHOOTER, Kind.BOT, "NATO", OVERWORLD, NOW, Presence.ACTIVE, ORIGIN,
                new Point3(500, 64, 0), null);
        assertClear(rifle("NATO"));
        assertClear(bow("NATO"));
    }

    @Test
    void respawnedPlayerCountsAgain() {
        squad("EDC", Kind.PLAYER, IN_LANE, Point3.ZERO);
        put(ALLY, Kind.PLAYER, "EDC", OVERWORLD, NOW, Presence.DEAD, IN_LANE, IN_LANE, Point3.ZERO);
        assertClear(rifle("EDC"));
        ally("EDC", Kind.PLAYER, IN_LANE, Point3.ZERO);
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, rifle("EDC"));
    }

    @Test
    void removedPlayerIsRefused() {
        squad("NATO", Kind.PLAYER, BESIDE, Point3.ZERO);
        put(ALLY, Kind.PLAYER, "NATO", OVERWORLD, NOW, Presence.REMOVED, BESIDE, BESIDE, Point3.ZERO);
        assertRefused(Issue.REPLACED_PLAYER, ALLY);
    }

    @Test
    void removedBotIsLeftOut() {
        squad("NATO", Kind.BOT, IN_LANE, Point3.ZERO);
        put(ALLY, Kind.BOT, "NATO", OVERWORLD, NOW, Presence.REMOVED, IN_LANE, IN_LANE, null);
        assertClear(rifle("NATO"));
    }

    // Presence and world

    @ParameterizedTest
    @EnumSource(value = Presence.class, names = {"DEAD", "SPECTATOR", "OFFLINE"})
    void absentPlayerIsLeftOut(Presence presence) {
        squad("NATO", Kind.PLAYER, IN_LANE, Point3.ZERO);
        put(ALLY, Kind.PLAYER, "NATO", OVERWORLD, NOW, presence, IN_LANE, IN_LANE, Point3.ZERO);
        assertClear(rifle("NATO"));
        assertClear(bow("NATO"));
        assertEquals(1, rifle("NATO").sample().expectedBodies());
    }

    @Test
    void offlineSnapshotNeedsNoPosition() {
        squad("NATO", Kind.PLAYER, IN_LANE, Point3.ZERO);
        snapshots.put(ALLY, AllySnapshot.offline(ALLY, "NATO", OVERWORLD, NOW));
        assertClear(rifle("NATO"));
    }

    @Test
    void allyInAnotherWorldIsLeftOut() {
        squad("NATO", Kind.PLAYER, IN_LANE, Point3.ZERO);
        put(ALLY, Kind.PLAYER, "NATO", NETHER, NOW, Presence.ACTIVE, IN_LANE, IN_LANE, Point3.ZERO);
        assertClear(rifle("NATO"));
    }

    @ParameterizedTest
    @EnumSource(value = Presence.class, names = {"DEAD", "SPECTATOR", "REMOVED"})
    void inactiveShooterIsRefused(Presence presence) {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        put(SHOOTER, Kind.BOT, "NATO", OVERWORLD, NOW, presence, ORIGIN, ORIGIN, null);
        assertRefused(Issue.SHOOTER_INACTIVE, SHOOTER);
    }

    @Test
    void shooterInAnotherWorldIsRefused() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        put(SHOOTER, Kind.BOT, "NATO", NETHER, NOW, Presence.ACTIVE, ORIGIN, ORIGIN, null);
        assertRefused(Issue.SHOOTER_INACTIVE, SHOOTER);
    }

    // Roster and tick consistency

    @Test
    void missingAllyIsRefused() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        snapshots.remove(ALLY);
        assertRefused(Issue.MISSING_ALLY, ALLY);
    }

    @Test
    void otherSideIsRefused() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        ally("EDC", Kind.BOT, BESIDE, Point3.ZERO);
        assertRefused(Issue.WRONG_SIDE, ALLY);
    }

    @Test
    void snapshotOfSomeoneElseIsRefused() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        snapshots.put(ALLY, snapshots.get(SHOOTER));
        assertRefused(Issue.INVALID_SNAPSHOT, ALLY);
    }

    @ParameterizedTest
    @ValueSource(longs = {NOW - 1, NOW + 1})
    void snapshotFromAnotherTickIsRefusedEvenIfDead(long tick) {
        squad("NATO", Kind.PLAYER, BESIDE, Point3.ZERO);
        put(ALLY, Kind.PLAYER, "NATO", OVERWORLD, tick, Presence.DEAD, BESIDE, BESIDE, Point3.ZERO);
        assertRefused(Issue.TICK_MISMATCH, ALLY);
    }

    @Test
    void sampleExpiresOnTheNextTick() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        Sampling sampling = rifle("NATO");
        assertClear(sampling);
        LaneDecision later = sampling.check(NOW + 1);
        assertEquals(Reason.STALE_SAMPLE, later.reason());
        assertFalse(later.mayFire());
    }

    @Test
    void duplicateMemberIsRefused() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        assertRefused(Issue.DUPLICATE_MEMBER, ALLY, roster("NATO", List.of(SHOOTER, ALLY, ALLY)));
    }

    @Test
    void unlistedShooterIsRefused() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        assertRefused(Issue.SHOOTER_NOT_LISTED, SHOOTER, roster("NATO", List.of(ALLY)));
    }

    @Test
    void unusableRosterIsRefused() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        assertRefused(Issue.INVALID_ROSTER, null, null);
        assertRefused(Issue.INVALID_ROSTER, null, roster(null, List.of(SHOOTER, ALLY)));
        assertRefused(Issue.INVALID_ROSTER, null, roster("NATO", null));
        assertRefused(Issue.INVALID_ROSTER, null, roster("NATO", Arrays.asList(SHOOTER, null)));
    }

    @Test
    void rosterIsCopied() {
        squad("NATO", Kind.BOT, IN_LANE, Point3.ZERO);
        List<UUID> members = new ArrayList<>(List.of(SHOOTER, ALLY));
        LaneRoster roster = roster("NATO", members);
        members.remove(ALLY);
        assertFalse(FriendlyLaneSampler.rifle(roster, snapshots::get, AIM).check(NOW).mayFire());
    }

    // Bounds

    @Test
    void largestRosterReadsEachMemberOnce() {
        List<UUID> members = largeRoster(FireLaneGuard.MAX_BODIES);
        List<UUID> reads = new ArrayList<>();
        Sampling sampling = FriendlyLaneSampler.rifle(roster("NATO", members), id -> {
            reads.add(id);
            return snapshots.get(id);
        }, AIM);
        assertClear(sampling);
        assertEquals(members, reads);
    }

    @Test
    void oversizeRosterIsRefusedWithoutReading() {
        List<UUID> members = largeRoster(FireLaneGuard.MAX_BODIES + 1);
        List<UUID> reads = new ArrayList<>();
        Sampling sampling = FriendlyLaneSampler.rifle(roster("NATO", members), id -> {
            reads.add(id);
            return snapshots.get(id);
        }, AIM);
        assertEquals(Issue.INVALID_ROSTER, sampling.issue());
        assertEquals(Action.RECHECK, sampling.check(NOW).action());
        assertTrue(reads.isEmpty());
    }

    // Separate rifle and bow samples

    @Test
    void eachWeaponUsesItsOwnLaunchPoint() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        Point3 eye = eye(ORIGIN);
        assertEquals(eye, rifle("NATO").sample().shot().start());
        assertEquals(new Point3(eye.x(), eye.y() - 0.1, eye.z()), bow("NATO").sample().shot().start());
    }

    @Test
    void bowSampleDoesNotReuseTheRifleReading() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        assertClear(rifle("NATO"));
        ally("NATO", Kind.BOT, IN_LANE, Point3.ZERO);
        assertDecision(Action.WAIT, Reason.FRIENDLY_IN_LANE, bow("NATO"));
    }

    // Left to the guard

    @Test
    void guardRejectsMissingAimEyeAndHitbox() {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        LaneRoster roster = roster("NATO", List.of(SHOOTER, ALLY));
        assertDecision(Action.RECHECK, Reason.INVALID_SHOT, FriendlyLaneSampler.rifle(roster, snapshots::get, null));
        assertDecision(Action.RECHECK, Reason.INVALID_SHOT, FriendlyLaneSampler.bow(roster, snapshots::get, null));

        AllySnapshot shooter = snapshots.get(SHOOTER);
        snapshots.put(SHOOTER, new AllySnapshot(SHOOTER, Kind.BOT, "NATO", OVERWORLD, NOW, Presence.ACTIVE,
                ORIGIN, null, shooter.min(), shooter.max(), ORIGIN, null));
        assertDecision(Action.RECHECK, Reason.INVALID_SHOT, rifle("NATO"));
        assertDecision(Action.RECHECK, Reason.INVALID_SHOT, bow("NATO"));

        snapshots.put(SHOOTER, shooter);
        snapshots.put(ALLY, new AllySnapshot(ALLY, Kind.BOT, "NATO", OVERWORLD, NOW, Presence.ACTIVE,
                BESIDE, eye(BESIDE), null, null, BESIDE, null));
        assertDecision(Action.RECHECK, Reason.INVALID_FRIENDLY, rifle("NATO"));
    }

    // Helpers

    private void squad(String side, Kind kind, Point3 at, Point3 velocity) {
        put(SHOOTER, Kind.BOT, side, OVERWORLD, NOW, Presence.ACTIVE, ORIGIN, ORIGIN, null);
        ally(side, kind, at, velocity);
    }

    /** Fills the motion source for this kind and puts a misleading zero in the other, as the server would. */
    private void ally(String side, Kind kind, Point3 at, Point3 velocity) {
        Point3 before = new Point3(at.x() - velocity.x(), at.y() - velocity.y(), at.z() - velocity.z());
        boolean player = kind == Kind.PLAYER;
        put(ALLY, kind, side, OVERWORLD, NOW, Presence.ACTIVE, at, player ? at : before,
                player ? velocity : Point3.ZERO);
    }

    private void put(UUID id, Kind kind, String side, String world, long tick, Presence presence,
                     Point3 at, Point3 previous, Point3 known) {
        snapshots.put(id, new AllySnapshot(id, kind, side, world, tick, presence, at, eye(at),
                new Point3(at.x() - 0.3, at.y(), at.z() - 0.3),
                new Point3(at.x() + 0.3, at.y() + 1.95, at.z() + 0.3), previous, known));
    }

    private static Point3 eye(Point3 feet) { return new Point3(feet.x(), feet.y() + 1.62, feet.z()); }

    private List<UUID> largeRoster(int size) {
        squad("NATO", Kind.BOT, BESIDE, Point3.ZERO);
        List<UUID> members = new ArrayList<>(List.of(SHOOTER));
        while (members.size() < size) {
            UUID id = new UUID(1, members.size());
            put(id, Kind.BOT, "NATO", OVERWORLD, NOW, Presence.ACTIVE, BESIDE, BESIDE, null);
            members.add(id);
        }
        return members;
    }

    private static LaneRoster roster(String side, List<UUID> members) {
        return new LaneRoster(SHOOTER, side, OVERWORLD, NOW, members);
    }

    private Sampling rifle(String side) {
        return FriendlyLaneSampler.rifle(roster(side, List.of(SHOOTER, ALLY)), snapshots::get, AIM);
    }

    private Sampling bow(String side) {
        return FriendlyLaneSampler.bow(roster(side, List.of(SHOOTER, ALLY)), snapshots::get, AIM);
    }

    private static void assertClear(Sampling sampling) {
        assertDecision(Action.CLEAR, Reason.LANE_CLEAR, sampling);
    }

    private static void assertDecision(Action action, Reason reason, Sampling sampling) {
        assertEquals(Issue.NONE, sampling.issue());
        LaneDecision decision = sampling.check(NOW);
        assertEquals(reason, decision.reason());
        assertEquals(action, decision.action());
    }

    private void assertRefused(Issue issue, UUID ally) {
        assertRefused(issue, ally, roster("NATO", List.of(SHOOTER, ALLY)));
    }

    private void assertRefused(Issue issue, UUID ally, LaneRoster roster) {
        for (Sampling sampling : List.of(FriendlyLaneSampler.rifle(roster, snapshots::get, AIM),
                FriendlyLaneSampler.bow(roster, snapshots::get, AIM))) {
            assertEquals(issue, sampling.issue());
            assertEquals(ally, sampling.ally());
            assertEquals(Action.RECHECK, sampling.check(NOW).action());
        }
    }
}
