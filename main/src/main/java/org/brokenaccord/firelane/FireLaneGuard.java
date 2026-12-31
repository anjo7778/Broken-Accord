package org.brokenaccord.firelane;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.brokenaccord.firelane.LaneDecision.Action;
import org.brokenaccord.firelane.LaneDecision.Reason;

/** Stateless pre-shot check, linear in the number of teammates. It only answers; it never fires, aims or retargets. */
public final class FireLaneGuard {
    public static final int MAX_BODIES = 512;
    /** Allows for launch order and uneven projectile speed when leading a moving ally. */
    private static final double TIMING_SLACK_TICKS = 1;

    private FireLaneGuard() {}

    /** @param nowTick the same clock used for {@link LaneSample#tick()}, read immediately before firing */
    public static LaneDecision check(LaneSample sample, long nowTick) {
        if (sample == null || sample.shooter() == null) return recheck(Reason.INVALID_SAMPLE, null);
        if (sample.tick() != nowTick) return recheck(Reason.STALE_SAMPLE, null);
        ShotSegment shot = sample.shot();
        if (shot == null || !shot.valid()) return recheck(Reason.INVALID_SHOT, null);
        List<FriendlyBody> bodies = sample.bodies();
        if (bodies == null || bodies.size() > MAX_BODIES || bodies.size() != sample.expectedBodies())
            return recheck(Reason.INCOMPLETE_ROSTER, null);

        // Validate everyone first, so the answer does not depend on roster order.
        Set<UUID> seen = new HashSet<>();
        for (FriendlyBody body : bodies) {
            if (body == null || body.id() == null) return recheck(Reason.INVALID_FRIENDLY, null);
            if (!seen.add(body.id())) return recheck(Reason.INVALID_FRIENDLY, body.id());
            if (!body.id().equals(sample.shooter()) && !body.valid())
                return recheck(Reason.INVALID_FRIENDLY, body.id());
        }
        // A roster without the shooter belongs to another soldier or the other side.
        if (!seen.contains(sample.shooter())) return recheck(Reason.INCOMPLETE_ROSTER, null);

        for (FriendlyBody body : bodies) {
            if (body.id().equals(sample.shooter())) continue;
            Reason blocked = blocked(shot, body);
            if (blocked != null) return new LaneDecision(Action.WAIT, blocked, body.id());
        }
        return new LaneDecision(Action.CLEAR, Reason.LANE_CLEAR, null);
    }

    private static LaneDecision recheck(Reason reason, UUID friendly) {
        return new LaneDecision(Action.RECHECK, reason, friendly);
    }

    private static Reason blocked(ShotSegment shot, FriendlyBody body) {
        Point3 path = shot.end().minus(shot.start());
        Point3 travel = body.velocity().times(shot.flightTicks());
        double length = path.length();
        Point3 size = body.max().minus(body.min());
        Point3 centre = body.min().minus(size.times(-0.5));

        // Clearance at the furthest point along the lane where this body could be met.
        double along = centre.minus(shot.start()).dot(path) / length;
        double furthest = Math.max(0, Math.min(length, along + size.length() / 2 + travel.length()));
        double pad = shot.margin() + shot.spreadPerBlock() * furthest;
        double padX = pad + Math.abs(body.velocity().x()) * TIMING_SLACK_TICKS;
        double padY = pad + Math.abs(body.velocity().y()) * TIMING_SLACK_TICKS;
        double padZ = pad + Math.abs(body.velocity().z()) * TIMING_SLACK_TICKS;
        // A path below the straight segment reaches bodies below it, so drop extends the box upward.
        Point3 min = new Point3(body.min().x() - padX, body.min().y() - padY - shot.rise(), body.min().z() - padZ);
        Point3 max = new Point3(body.max().x() + padX, body.max().y() + padY + shot.drop(), body.max().z() + padZ);

        // The current position always counts: an ally in the lane may stop.
        if (touches(shot.start(), path, min, max)) return Reason.FRIENDLY_IN_LANE;
        // In the ally's frame the shot is still a straight segment, so one more test covers the whole flight.
        if (touches(shot.start(), path.minus(travel), min, max)) return Reason.FRIENDLY_CROSSING;
        return null;
    }

    /** Closed segment against closed box. Touching a face, edge or corner counts. */
    private static boolean touches(Point3 start, Point3 path, Point3 min, Point3 max) {
        double[] s = {start.x(), start.y(), start.z()};
        double[] d = {path.x(), path.y(), path.z()};
        double[] lo = {min.x(), min.y(), min.z()};
        double[] hi = {max.x(), max.y(), max.z()};
        double enter = 0, leave = 1;
        for (int axis = 0; axis < 3; axis++) {
            if (d[axis] == 0) {
                if (s[axis] < lo[axis] || s[axis] > hi[axis]) return false;
                continue;
            }
            double a = (lo[axis] - s[axis]) / d[axis];
            double b = (hi[axis] - s[axis]) / d[axis];
            enter = Math.max(enter, Math.min(a, b));
            leave = Math.min(leave, Math.max(a, b));
            if (enter > leave) return false;
        }
        return true;
    }
}
