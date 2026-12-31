package org.brokenaccord.locomotion.client;

import org.brokenaccord.locomotion.Locomotion;
import org.brokenaccord.locomotion.Motion;
import org.brokenaccord.locomotion.Pose;
import org.brokenaccord.locomotion.Rig;
import org.brokenaccord.locomotion.RigidPose;
import org.brokenaccord.locomotion.UpperBody;

/**
 * Stride of one rendered soldier, fed with interpolated render positions. It has no Minecraft types, so
 * plain unit tests can run it. The upper body is always {@link UpperBody#EXTERNAL}: vanilla or TaCZ has
 * already posed the arms, and leaning the torso would pull it away from them.
 */
final class SoldierGait {
    /** Vanilla illager: player proportions, except that the hips are 2 units from the centre. */
    static final Rig RIG = new Rig(6, 4.5, 1.5, 2, 2, 5, 10, 12, 0.9375 / 16);
    /**
     * Units the upper body lowers when crouching. One-piece legs cannot fold, so the coat slides down over
     * them instead. Its hem rests at 20.5 and the ground is at 24.
     */
    static final double CROUCH_SINK = 3;

    private static final double SINK_PER_SECOND = CROUCH_SINK / 0.15;
    /** A soldier returning to view replays at most this much time, which bounds the cost of a camera turn. */
    private static final double LONGEST_GAP = 0.5;
    /** Blocks per second. Clients spread a short teleport over a few ticks, which looks like extreme speed. */
    private static final double FASTEST = 14;

    private final Locomotion locomotion = new Locomotion(RIG);
    private RigidPose pose = RigidPose.from(RIG, Pose.REST);
    private double time = Double.NaN, x, z, sink;

    RigidPose pose() { return pose; }

    /** The pose before it is collapsed onto one-piece legs. It keeps the foot lift that {@link #pose()} loses. */
    Pose segmented() { return locomotion.pose(); }

    /** Current distance to lower the head, body and arms together, in model units. */
    double sink() { return sink; }

    /** Samples one render pass without the sprint flag or reduced motion. The stride still follows speed. */
    void update(double seconds, double x, double z, double bodyYaw, boolean crouching, boolean airborne) {
        update(seconds, x, z, bodyYaw, crouching, airborne, false, false);
    }

    /**
     * Samples one render pass. A pass at the same or an earlier time, such as a shadow or preview pass,
     * keeps the current pose.
     *
     * @param seconds   the entity's own tick clock, which is also what the positions are interpolated on
     * @param sprinting the entity's sprint flag, which {@link Locomotion} ignores while crouching
     */
    void update(double seconds, double x, double z, double bodyYaw, boolean crouching, boolean airborne,
                boolean sprinting, boolean reducedMotion) {
        boolean first = Double.isNaN(time);
        double elapsed = first ? 0 : seconds - time;
        if (!first && !(elapsed > 0)) return;

        double kept = Math.min(elapsed, LONGEST_GAP);
        double share = first ? 0 : kept / elapsed;
        double dx = first ? 0 : (x - this.x) * share;
        double dz = first ? 0 : (z - this.z) * share;
        time = seconds;
        this.x = x;
        this.z = z;

        double target = crouching ? CROUCH_SINK : 0;
        double step = first ? CROUCH_SINK : SINK_PER_SECOND * kept;
        sink = sink < target ? Math.min(target, sink + step) : Math.max(target, sink - step);

        Motion motion = Motion.fromWorld(dx, dz, bodyYaw)
                .withUpperBody(UpperBody.EXTERNAL)
                .withCrouching(crouching)
                .withSprinting(sprinting)
                .withAirborne(airborne)
                .withReducedMotion(reducedMotion)
                .withTeleported(Math.hypot(dx, dz) > FASTEST * kept);
        pose = RigidPose.from(RIG, locomotion.update(kept, motion));
    }
}
