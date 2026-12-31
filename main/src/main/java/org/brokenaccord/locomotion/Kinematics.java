package org.brokenaccord.locomotion;

/** Converts between leg joints and foot positions. Positions are relative to that leg's hip pivot. */
public final class Kinematics {
    /** Fraction of the leg beyond which extension eases off, so a knee never snaps straight. */
    static final double SOFT_REACH = 0.994;

    private Kinematics() {}

    public static Point ankle(Rig rig, Pose.Leg leg) {
        Rotation hip = Rotation.of(leg.hip());
        Rotation shin = hip.times(Rotation.of(leg.knee()));
        return hip.apply(0, rig.thigh(), 0).plus(shin.apply(0, rig.shin(), 0));
    }

    /** Sole contact under the ball of the foot. */
    public static Point ball(Rig rig, Pose.Leg leg) {
        Rotation foot = Rotation.of(leg.hip()).times(Rotation.of(leg.knee())).times(Rotation.of(leg.foot()));
        return ankle(rig, leg).plus(foot.apply(0, rig.ankleHeight(), -rig.ankleToBall()));
    }

    /** Height of the ball of the foot above flat ground, in model units. */
    public static double ballHeight(Rig rig, Pose pose, Pose.Leg leg) {
        return rig.hipHeight() - pose.pelvisDrop() - ball(rig, leg).y();
    }

    /**
     * Two-bone solution with the knee bending forward. {@code footPitch} is the foot's angle to the
     * ground, so the foot stays level sideways however the leg is spread.
     */
    static Pose.Leg solve(Rig rig, Point ankle, double footPitch) {
        double thigh = rig.thigh(), shin = rig.shin();
        double roll = Math.atan2(-ankle.x(), ankle.y());
        double down = Math.hypot(ankle.x(), ankle.y());
        double distance = Math.hypot(down, ankle.z());

        double full = thigh + shin;
        double soft = full * SOFT_REACH;
        if (distance > soft) {
            double spare = full - soft;
            distance = soft + spare * (1 - Math.exp(-(distance - soft) / spare));
        }
        distance = Math.max(distance, Math.abs(thigh - shin) + full * 0.01);

        double cosine = (distance * distance - thigh * thigh - shin * shin) / (2 * thigh * shin);
        double knee = Math.acos(Curves.clamp(cosine, -1, 1));
        double hip = Math.atan2(ankle.z(), down)
                - Math.atan2(shin * Math.sin(knee), thigh + shin * Math.cos(knee));

        Rotation lowerLeg = Rotation.of(new Joint(hip + knee, 0, roll));
        Joint foot = lowerLeg.inverse().times(Rotation.of(Joint.pitch(footPitch))).joint();
        return new Pose.Leg(new Joint(hip, 0, roll), Joint.pitch(knee), foot);
    }
}
