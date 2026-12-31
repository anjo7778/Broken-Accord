package org.brokenaccord.locomotion;

import java.util.List;

/** Shared test driver. A "velocity" motion holds blocks per second in its forward and right fields. */
final class Drive {
    static final Rig RIG = Rig.PLAYER;
    static final double WALK = 4.317, SPRINT = 5.612, SNEAK = 1.3;

    private Drive() {}

    static Pose frame(Locomotion locomotion, Motion velocity, double seconds) {
        return locomotion.update(seconds,
                velocity.withMove(velocity.forward() * seconds, velocity.right() * seconds));
    }

    static Pose run(Locomotion locomotion, Motion velocity, double seconds, int fps) {
        Pose pose = locomotion.pose();
        long frames = Math.round(seconds * fps);
        for (long i = 0; i < frames; i++) pose = frame(locomotion, velocity, 1.0 / fps);
        return pose;
    }

    /** An animation whose blends have finished at this velocity. */
    static Locomotion settled(Motion velocity) {
        Locomotion locomotion = new Locomotion(RIG);
        run(locomotion, velocity, 4, 60);
        return locomotion;
    }

    static List<Joint> legs(Pose pose) {
        return List.of(pose.rightLeg().hip(), pose.rightLeg().knee(), pose.rightLeg().foot(),
                pose.leftLeg().hip(), pose.leftLeg().knee(), pose.leftLeg().foot());
    }

    static List<Joint> upper(Pose pose) {
        return List.of(pose.torso(), pose.rightArm().shoulder(), pose.rightArm().elbow(),
                pose.leftArm().shoulder(), pose.leftArm().elbow());
    }

    /** Largest difference in any angle, in radians. */
    static double difference(List<Joint> a, List<Joint> b) {
        double worst = 0;
        for (int i = 0; i < a.size(); i++) {
            worst = Math.max(worst, Math.abs(a.get(i).pitch() - b.get(i).pitch()));
            worst = Math.max(worst, Math.abs(a.get(i).yaw() - b.get(i).yaw()));
            worst = Math.max(worst, Math.abs(a.get(i).roll() - b.get(i).roll()));
        }
        return worst;
    }

    static boolean planted(Pose pose, Pose.Leg leg) {
        return Kinematics.ballHeight(RIG, pose, leg) < 1e-7;
    }
}
