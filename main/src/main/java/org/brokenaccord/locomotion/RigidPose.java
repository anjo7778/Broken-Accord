package org.brokenaccord.locomotion;

/**
 * A segmented pose collapsed onto one-piece vanilla limbs. Every rotation is absolute in model space,
 * because vanilla arms and legs are siblings of the body, not children of it.
 *
 * <p>Pivots are in vanilla model coordinates: origin at the resting neck, hips at Y equal to the leg
 * length for {@link Rig#PLAYER}. {@code neck} is the pivot for both the body and the head. The head's
 * rotation belongs to the caller. Ignore the arm rotations by {@code armWeight}, as in {@link Pose}.
 */
public record RigidPose(boolean active, Point neck, Point rightShoulder, Point leftShoulder,
                        Point rightHip, Point leftHip, Joint body, Joint rightArm, Joint leftArm,
                        Joint rightLeg, Joint leftLeg, double armWeight) {

    /**
     * Straight legs cannot fold, so the pelvis height is recalculated to rest the lower foot on the
     * ground instead of using {@link Pose#pelvisDrop()}. That bounce fades out with the torso weight.
     */
    public static RigidPose from(Rig rig, Pose pose) {
        Joint rightLeg = leg(rig, pose.rightLeg());
        Joint leftLeg = leg(rig, pose.leftLeg());
        double length = rig.hipHeight();
        double drop = length * (1 - Math.max(upright(rightLeg), upright(leftLeg))) * pose.torsoWeight();

        Point pelvis = new Point(0, rig.neckHeight() + drop, 0);
        Rotation torso = Rotation.of(pose.torso());
        return new RigidPose(pose.active(),
                pelvis.plus(torso.apply(0, -rig.neckHeight(), 0)),
                pelvis.plus(torso.apply(-rig.shoulderHalfWidth(), -rig.shoulderHeight(), 0)),
                pelvis.plus(torso.apply(rig.shoulderHalfWidth(), -rig.shoulderHeight(), 0)),
                pelvis.plus(new Point(-rig.hipHalfWidth(), 0, 0)),
                pelvis.plus(new Point(rig.hipHalfWidth(), 0, 0)),
                pose.torso(), arm(torso, pose.rightArm()), arm(torso, pose.leftArm()),
                rightLeg, leftLeg, pose.armWeight());
    }

    /** Vertical share of a unit limb with this rotation. */
    private static double upright(Joint joint) { return Math.cos(joint.pitch()) * Math.cos(joint.roll()); }

    /** Puts the sole at the same horizontal position as the segmented foot, keeping stance planted. */
    private static Joint leg(Rig rig, Pose.Leg leg) {
        Point ball = Kinematics.ball(rig, leg);
        double length = rig.hipHeight();
        double pitch = Math.asin(Curves.clamp((ball.z() + rig.ankleToBall()) / length, -1, 1));
        double across = length * Math.max(Math.cos(pitch), 1e-6);
        return new Joint(pitch, 0, Math.asin(Curves.clamp(-ball.x() / across, -1, 1)));
    }

    /** Aims the straight arm at the bent arm's hand, assuming upper arm and forearm are equal in length. */
    private static Joint arm(Rotation torso, Pose.Arm arm) {
        return torso.times(Rotation.of(arm.shoulder()))
                .times(Rotation.of(Joint.pitch(arm.elbow().pitch() / 2))).joint();
    }
}
