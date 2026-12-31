package org.brokenaccord.locomotion;

/**
 * One sampled pose for a segmented model. Hips and torso are children of the pelvis, shoulders are
 * children of the torso, and each knee, foot and elbow is a child of the segment above it.
 *
 * @param active false when dead or never updated, so the caller should leave its model alone
 * @param phase right foot cycle from 0 (touchdown) up to 1; the left foot is half a cycle away
 * @param pelvisDrop model units to lower the pelvis, carrying the whole body, from standing height
 * @param torsoWeight share of torso motion already applied to {@code torso}; zero means exactly still
 * @param armWeight blend from the caller's own arm pose (0) to these arms (1)
 */
public record Pose(boolean active, double phase, double pelvisDrop, Joint torso, double torsoWeight,
                   Leg rightLeg, Leg leftLeg, Arm rightArm, Arm leftArm, double armWeight) {
    public record Leg(Joint hip, Joint knee, Joint foot) {
        public static final Leg REST = new Leg(Joint.ZERO, Joint.ZERO, Joint.ZERO);

        public Leg mirrored() { return new Leg(hip.mirrored(), knee.mirrored(), foot.mirrored()); }
    }

    public record Arm(Joint shoulder, Joint elbow) {
        public static final Arm REST = new Arm(Joint.ZERO, Joint.ZERO);

        public Arm mirrored() { return new Arm(shoulder.mirrored(), elbow.mirrored()); }
    }

    /** Bind pose with no claim on the model. */
    public static final Pose REST =
            new Pose(false, 0, 0, Joint.ZERO, 0, Leg.REST, Leg.REST, Arm.REST, Arm.REST, 0);
}
