package org.brokenaccord.locomotion;

import java.util.Objects;

/**
 * Walk and sprint animation for one soldier. Keep one instance per rendered entity and update it once
 * per frame on one thread. It reads displacement and returns joints. It never moves anything.
 *
 * <p>The stride advances with distance. A planted foot travels backward under the body exactly as fast
 * as the body travels forward, and the leg joints are solved from that foot position.
 */
public final class Locomotion {
    /** Longest integration step in seconds. Longer frames are divided so frame rate barely matters. */
    private static final double STEP = 1.0 / 120;
    private static final int MAX_STEPS = 240;
    /** A single update beyond this allowance is a teleport, whatever the caller reported. */
    private static final double TELEPORT_BLOCKS = 1, TELEPORT_SPEED = 12;
    /** Hip height the speed bands were tuned for, in blocks. */
    private static final double TUNED_HIP = 12 * 0.9375 / 16;
    private static final double SLOW = 1.3, WALK = 4.3, SPRINT = 5.6;
    private static final double BREATH_SECONDS = 4;

    private static final Pose.Arm CARRY_RIGHT =
            new Pose.Arm(new Joint(-0.35, -0.35, 0.12), Joint.pitch(-1.25));
    private static final Pose.Arm CARRY_LEFT =
            new Pose.Arm(new Joint(-0.80, 0.55, 0), Joint.pitch(-0.75));

    private final Rig rig;
    private Pose pose = Pose.REST;
    private boolean fresh = true;
    private double heldForward, heldRight;
    private double phase, breath;
    private double moving, speed, forward, right;
    /** Smoothed separately because a ratio of forward and right is undefined midway through a reversal. */
    private double lateral, backward;
    private double crouch, sprint, carry, reduced, torsoWeight, armWeight;

    public Locomotion() { this(Rig.PLAYER); }

    public Locomotion(Rig rig) { this.rig = Objects.requireNonNull(rig, "rig"); }

    /** Most recent pose, or {@link Pose#REST} before the first update and after a reset. */
    public Pose pose() { return pose; }

    /** Distance in blocks for a full right and left stride at the current smoothed speed. */
    public double strideBlocks() { return gait().strideBlocks(rig); }

    /** Forgets the stride. The next update starts from a settled stance with no blend from the old pose. */
    public void reset() {
        pose = Pose.REST;
        fresh = true;
        heldForward = heldRight = 0;
        phase = breath = 0;
        moving = speed = forward = right = lateral = backward = 0;
        crouch = sprint = carry = reduced = torsoWeight = armWeight = 0;
    }

    /**
     * Advances by one frame.
     *
     * @param seconds time since the previous update; displacement given with no time is held for the next one
     */
    public Pose update(double seconds, Motion motion) {
        if (motion.dead()) {
            reset();
            return pose;
        }
        double time = seconds > 0 && Double.isFinite(seconds) ? seconds : 0;
        double dForward = motion.forward() + heldForward;
        double dRight = motion.right() + heldRight;
        if (motion.teleported() || Math.hypot(dForward, dRight) > TELEPORT_BLOCKS + TELEPORT_SPEED * time) {
            reset();
            dForward = dRight = 0;
        }
        if (fresh) settle(motion);
        // Hand the arms over even on a frame with no elapsed time.
        if (motion.upperBody() == UpperBody.EXTERNAL) armWeight = 0;
        if (time == 0) {
            heldForward = dForward;
            heldRight = dRight;
        } else {
            heldForward = heldRight = 0;
            int steps = (int) Curves.clamp(Math.ceil(time / STEP - 1e-9), 1, MAX_STEPS);
            for (int i = 0; i < steps; i++) advance(time / steps, dForward / steps, dRight / steps, motion);
        }
        pose = evaluate();
        return pose;
    }

    private void settle(Motion motion) {
        fresh = false;
        crouch = motion.crouching() ? 1 : 0;
        sprint = sprinting(motion) ? 1 : 0;
        carry = motion.upperBody() == UpperBody.CARRY ? 1 : 0;
        reduced = motion.reducedMotion() ? 1 : 0;
        torsoWeight = armWeight = motion.upperBody() == UpperBody.EXTERNAL ? 0 : 1;
    }

    private static boolean sprinting(Motion motion) { return motion.sprinting() && !motion.crouching(); }

    private void advance(double time, double dForward, double dRight, Motion motion) {
        double distance = Math.hypot(dForward, dRight);
        double actual = distance / time;
        double aimForward = distance > 0 ? dForward / distance : forward;
        double aimRight = distance > 0 ? dRight / distance : right;
        double aimLateral = distance > 0 ? aimRight * aimRight : lateral;
        double aimBackward = distance > 0 ? (aimForward < 0 ? aimForward * aimForward : 0) : backward;
        if (moving < 1e-3 && distance > 0) {
            // Nothing is visible yet, so start in the real direction instead of turning toward it.
            speed = actual;
            forward = aimForward;
            right = aimRight;
            lateral = aimLateral;
            backward = aimBackward;
        }
        double before = 1 / gait().strideBlocks(rig);

        moving = Curves.approach(moving, motion.airborne() ? 0 : Curves.smooth(0.1, 0.7, actual), time, 0.08);
        speed = Curves.approach(speed, actual, time, 0.10);
        forward = Curves.approach(forward, aimForward, time, 0.08);
        right = Curves.approach(right, aimRight, time, 0.08);
        lateral = Curves.approach(lateral, aimLateral, time, 0.08);
        backward = Curves.approach(backward, aimBackward, time, 0.08);
        crouch = Curves.approach(crouch, motion.crouching() ? 1 : 0, time, 0.07);
        sprint = Curves.approach(sprint, sprinting(motion) ? 1 : 0, time, 0.12);
        reduced = Curves.approach(reduced, motion.reducedMotion() ? 1 : 0, time, 0.10);

        boolean external = motion.upperBody() == UpperBody.EXTERNAL;
        if (!external) carry = Curves.approach(carry, motion.upperBody() == UpperBody.CARRY ? 1 : 0, time, 0.10);
        torsoWeight = Curves.ramp(torsoWeight, external ? 0 : 1, time, 0.12);
        if (!external) armWeight = Curves.ramp(armWeight, 1, time, 0.15);

        if (!motion.airborne()) {
            double after = 1 / gait().strideBlocks(rig);
            phase = wrap(phase + distance * (before + after) / 2);
        }
        breath = wrap(breath + time / BREATH_SECONDS);
    }

    private static double wrap(double cycle) { return cycle - Math.floor(cycle); }

    /** Stride shape at the current blend. Lengths are model units along the travel direction. */
    private record Gait(double stance, double duty, double jog, double fast) {
        double strideBlocks(Rig rig) { return stance * rig.blocksPerUnit() / duty; }
    }

    private Gait gait() {
        double hip = rig.hipHeight();
        double scaled = speed * TUNED_HIP / (hip * rig.blocksPerUnit());
        double jog = Curves.smooth(SLOW, WALK, scaled);
        double fast = Curves.smooth(WALK, SPRINT, scaled);
        double stance = hip * (0.60 + 0.28 * jog + 0.12 * fast)
                * (1 - 0.20 * backward - 0.45 * lateral) * (1 - 0.20 * crouch);
        double duty = (0.60 - 0.24 * jog - 0.06 * fast) * (1 - 0.15 * lateral);
        return new Gait(stance, duty, jog, fast);
    }

    /** Foot path values shared by both legs for one pose. */
    private record Path(double front, double back, double duty, double lift, double toe, double widen, double drop) {}

    private Pose evaluate() {
        Gait gait = gait();
        double hip = rig.hipHeight();
        double ahead = Math.max(forward, 0);
        double calm = 1 - reduced;

        double stance = gait.stance() * moving;
        double front = stance * (0.50 - 0.08 * ahead);
        double back = stance - front;
        double lift = hip * (0.075 + 0.065 * gait.jog() + 0.11 * sprint * gait.jog()) * (1 - 0.4 * reduced) * moving;
        double toe = (0.35 + 0.20 * gait.jog() + 0.15 * gait.fast()) * ahead * moving;
        double widen = hip * 0.125 * lateral * moving;
        double bob = hip * 0.045 * gait.jog() * moving * calm * torsoWeight
                * (0.5 + 0.5 * Math.cos(4 * Math.PI * (phase - gait.duty() / 2)));
        double drop = reachDrop(front, back, toe, widen) + hip * 0.18 * crouch + bob;
        Path path = new Path(front, back, gait.duty(), lift, toe, widen, drop);

        double beat = Math.cos(2 * Math.PI * phase) * forward;
        double lean = (0.04 + 0.07 * gait.jog() + 0.13 * sprint) * (forward > 0 ? forward : 0.4 * forward);
        double pitch = lean * moving * (1 - 0.5 * reduced) + 0.35 * crouch
                + 0.012 * Math.sin(2 * Math.PI * breath) * (1 - 0.7 * moving) * calm;
        double yaw = (0.05 + 0.06 * gait.jog() + 0.05 * sprint) * beat * moving * calm;
        double roll = -0.06 * right * moving * (1 - 0.5 * reduced);
        Joint torso = torsoWeight == 0 ? Joint.ZERO
                : new Joint(pitch * torsoWeight, yaw * torsoWeight, roll * torsoWeight);

        Pose.Arm rightArm = Pose.Arm.REST, leftArm = Pose.Arm.REST;
        if (armWeight > 0) {
            double swing = (0.18 + 0.35 * gait.jog() + 0.35 * sprint) * moving * (1 - 0.65 * reduced);
            double bend = 0.15 + (0.35 * gait.jog() + 0.95 * sprint) * moving;
            double sway = 0.04 * Math.sin(4 * Math.PI * phase) * moving * calm;
            rightArm = arm(swing, beat, bend, -0.6 * pitch, 0.05, CARRY_RIGHT, sway);
            leftArm = arm(swing, -beat, bend, -0.6 * pitch, -0.05, CARRY_LEFT, sway);
        }
        return new Pose(true, phase, drop, torso, torsoWeight,
                leg(path, phase, -1), leg(path, wrap(phase + 0.5), 1), rightArm, leftArm, armWeight);
    }

    /** Lowest pelvis drop that lets the leg reach both ends of the planted part of the stride. */
    private double reachDrop(double front, double back, double toe, double widen) {
        double reach = (rig.thigh() + rig.shin()) * Curves.mix(Kinematics.SOFT_REACH, 0.98, moving);
        double side = Math.abs(right), along = Math.abs(forward);
        Point rolled = ankleFromBall(toe);
        double touchdown = drop(reach, along * front, side * front + widen, rig.ankleHeight());
        double pushOff = drop(reach, along * back + rolled.z() - rig.ankleToBall(), side * back + widen, -rolled.y());
        return Math.max(touchdown, pushOff);
    }

    private double drop(double reach, double z, double x, double ankleHeight) {
        return rig.hipHeight() - ankleHeight - Math.sqrt(Math.max(0, reach * reach - x * x - z * z));
    }

    /** Ankle relative to the ball of the foot when the heel is raised by {@code toe} radians. */
    private Point ankleFromBall(double toe) {
        double sin = Math.sin(toe), cos = Math.cos(toe);
        return new Point(0,
                -(rig.ankleHeight() * cos + rig.ankleToBall() * sin),
                rig.ankleToBall() * cos - rig.ankleHeight() * sin);
    }

    /** @param side negative for the right leg, positive for the left, matching model X */
    private Pose.Leg leg(Path path, double cycle, int side) {
        double along, height, toe;
        double stance = path.front() + path.back();
        if (cycle < path.duty()) {
            double planted = cycle / path.duty();
            along = path.front() - stance * planted;
            height = 0;
            toe = path.toe() * Curves.smooth(0.5, 1, planted);
        } else {
            double swing = (cycle - path.duty()) / (1 - path.duty());
            // Leave and meet the ground already moving backward, within a limit on overshoot.
            double slope = -stance * Math.min((1 - path.duty()) / path.duty(), 1.2);
            along = -path.back() + stance * swing * swing * (3 - 2 * swing)
                    + slope * swing * (1 - swing) * (1 - 2 * swing);
            double arc = Math.sin(Math.PI * swing);
            height = path.lift() * arc * arc;
            toe = path.toe() * (1 - Curves.smooth(0, 0.8, swing));
        }
        Point ball = new Point(side * path.widen() - along * right,
                rig.hipHeight() - path.drop() - height,
                -along * forward - rig.ankleToBall());
        return Kinematics.solve(rig, ball.plus(ankleFromBall(toe)), toe);
    }

    private Pose.Arm arm(double swing, double beat, double bend, double level, double spread,
                         Pose.Arm carried, double sway) {
        Joint free = new Joint(swing * beat + level, 0, spread);
        double freeElbow = -(bend + 0.35 * swing * (1 - beat) / 2);
        Joint held = new Joint(carried.shoulder().pitch() + sway, carried.shoulder().yaw(), carried.shoulder().roll());
        return new Pose.Arm(Joint.mix(free, held, carry),
                Joint.pitch(Curves.mix(freeElbow, carried.elbow().pitch(), carry)));
    }
}
