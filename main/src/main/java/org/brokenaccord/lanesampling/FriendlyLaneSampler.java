package org.brokenaccord.lanesampling;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.brokenaccord.firelane.FriendlyBody;
import org.brokenaccord.firelane.LaneSample;
import org.brokenaccord.firelane.Point3;
import org.brokenaccord.firelane.ShotSegment;
import org.brokenaccord.lanesampling.AllySnapshot.Kind;
import org.brokenaccord.lanesampling.AllySnapshot.Presence;
import org.brokenaccord.lanesampling.Sampling.Issue;

/**
 * Turns Main's roster into a guard sample. Stateless and read-only: each call reads every listed member at
 * most once, looks up nobody else, and never fires, aims or searches for targets.
 *
 * <p>Members who cannot be hit here (dead, spectating, offline, in another world) are left out. Anything
 * unexplained refuses the whole sample, because a gap in the roster could hide an ally in the lane.
 */
public final class FriendlyLaneSampler {
    /** A vanilla arrow starts this far below its owner's eye. */
    private static final double ARROW_BELOW_EYE = 0.1;
    // Keep equal to Soldier.arrow and the private values in ShotSegment.
    private static final double BOW_LIFT = 0.12;
    private static final double BOW_SPEED = 1.9;

    private FriendlyLaneSampler() {}

    /**
     * Lane from the shooter's eye, for the rifle only.
     *
     * @param snapshots current snapshot for a member, or null if unknown
     * @param aim       aim point the soldier already has
     */
    public static Sampling rifle(LaneRoster roster, Function<UUID, AllySnapshot> snapshots, Point3 aim) {
        return sample(roster, snapshots, eye -> ShotSegment.rifle(eye, aim));
    }

    /** Lane from the arrow's launch point, for the bow only. Parameters as for {@link #rifle}. */
    public static Sampling bow(LaneRoster roster, Function<UUID, AllySnapshot> snapshots, Point3 aim) {
        return sample(roster, snapshots, eye -> ShotSegment.bow(arrowStart(eye), aim));
    }

    /**
     * Bow lane for a point-blank target, which a new arrow can pass during its first tick. If that tick ends
     * beyond the aim point, the lane runs to the end of it. Otherwise this is the same as {@link #bow}.
     *
     * <p>Use it only when the arrow starts inside the target's hitbox inflated by 0.3. A target further away
     * normally stops the arrow, so the longer lane would hold fire for no reason.
     */
    public static Sampling bowFirstStep(LaneRoster roster, Function<UUID, AllySnapshot> snapshots, Point3 aim) {
        return sample(roster, snapshots, eye -> throughFirstStep(ShotSegment.bow(arrowStart(eye), aim)));
    }

    private static Point3 arrowStart(Point3 eye) {
        return eye == null ? null : new Point3(eye.x(), eye.y() - ARROW_BELOW_EYE, eye.z());
    }

    private static ShotSegment throughFirstStep(ShotSegment shot) {
        // Whole ticks until the arrow is level with the aim point. NaN marks a shot the guard will reject.
        if (shot.flightTicks() != 1) return shot;
        Point3 start = shot.start(), aim = shot.end();
        double x = aim.x() - start.x(), z = aim.z() - start.z();
        double lift = Math.hypot(x, z) * BOW_LIFT;
        double y = aim.y() - start.y() + lift;
        double scale = BOW_SPEED / Math.sqrt(x * x + y * y + z * z);
        Point3 end = new Point3(start.x() + x * scale, start.y() + y * scale, start.z() + z * scale);
        // The lane now follows the launch direction, so lift is already in it and nothing rises above it.
        // The line to the aim point runs below it by at most the lift.
        return new ShotSegment(start, end, shot.flightTicks(), shot.margin(), shot.spreadPerBlock(), 0, lift);
    }

    private static Sampling sample(LaneRoster roster, Function<UUID, AllySnapshot> snapshots,
                                   Function<Point3, ShotSegment> lane) {
        if (roster == null || snapshots == null || !roster.usable())
            return Sampling.refused(Issue.INVALID_ROSTER, null);
        Set<UUID> seen = new HashSet<>();
        List<FriendlyBody> bodies = new ArrayList<>();
        int expected = roster.members().size();
        AllySnapshot shooter = null;
        for (UUID id : roster.members()) {
            if (!seen.add(id)) return Sampling.refused(Issue.DUPLICATE_MEMBER, id);
            boolean self = id.equals(roster.shooter());
            AllySnapshot ally = snapshots.apply(id);
            Issue issue = problem(roster, id, ally);
            if (issue != Issue.NONE) return Sampling.refused(issue, id);
            if (ally.presence() != Presence.ACTIVE || !ally.world().equals(roster.world())) {
                if (self) return Sampling.refused(Issue.SHOOTER_INACTIVE, id);
                expected--;
                continue;
            }
            // The guard ignores the shooter's own body, so its motion cannot matter.
            Point3 motion = self ? Point3.ZERO : AllyMotion.perTick(ally);
            if (motion == null) return Sampling.refused(Issue.MOTION_UNKNOWN, id);
            if (self) shooter = ally;
            bodies.add(new FriendlyBody(id, ally.min(), ally.max(), motion));
        }
        if (shooter == null) return Sampling.refused(Issue.SHOOTER_NOT_LISTED, roster.shooter());
        return new Sampling(new LaneSample(roster.shooter(), roster.tick(), lane.apply(shooter.eye()),
                expected, bodies), Issue.NONE, null);
    }

    private static Issue problem(LaneRoster roster, UUID id, AllySnapshot ally) {
        if (ally == null) return Issue.MISSING_ALLY;
        if (!id.equals(ally.id()) || ally.kind() == null || ally.world() == null || ally.presence() == null)
            return Issue.INVALID_SNAPSHOT;
        if (!roster.side().equals(ally.side())) return Issue.WRONG_SIDE;
        // Checked before presence: an old "dead" or "elsewhere" may no longer be true.
        if (ally.tick() != roster.tick()) return Issue.TICK_MISMATCH;
        // A removed bot is gone for good. A removed player may have a live replacement with the same UUID.
        if (ally.presence() == Presence.REMOVED && ally.kind() == Kind.PLAYER) return Issue.REPLACED_PLAYER;
        return Issue.NONE;
    }
}
