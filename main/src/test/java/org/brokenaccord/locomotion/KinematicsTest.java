package org.brokenaccord.locomotion;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class KinematicsTest {
    @Test void straightLegStandsOnTheGround() {
        Point ball = Kinematics.ball(Rig.PLAYER, Pose.Leg.REST);
        assertEquals(0, ball.x(), 1e-12);
        assertEquals(12, ball.y(), 1e-12);
        assertEquals(-2, ball.z(), 1e-12);
    }

    @Test void positivePitchSwingsBackAndPositiveRollSwingsRight() {
        assertTrue(Rotation.of(Joint.pitch(0.3)).apply(0, 1, 0).z() > 0);
        assertTrue(Rotation.of(new Joint(0, 0, 0.3)).apply(0, 1, 0).x() < 0);
    }

    @Test void solverReachesItsTargetWithTheFootAtTheRequestedAngle() {
        for (double x = -3; x <= 3; x += 1.5) {
            for (double y = 5; y <= 8; y += 1) {
                for (double z = -5; z <= 5; z += 1.25) {
                    for (double toe = 0; toe <= 0.8; toe += 0.4) {
                        Pose.Leg leg = Kinematics.solve(Rig.PLAYER, new Point(x, y, z), toe);
                        near(new Point(x, y, z), Kinematics.ankle(Rig.PLAYER, leg));
                        Point sole = Rotation.of(Joint.pitch(toe)).apply(0, 1.5, -2);
                        near(new Point(x, y, z).plus(sole), Kinematics.ball(Rig.PLAYER, leg));
                        assertTrue(leg.knee().pitch() > 0, "Knee bent backward");
                    }
                }
            }
        }
    }

    @Test void unreachableTargetsStayFinite() {
        for (Point target : new Point[] {new Point(0, 40, 0), new Point(0, 0, 0), new Point(9, 9, 9)}) {
            Pose.Leg leg = Kinematics.solve(Rig.PLAYER, target, 0.2);
            for (Joint joint : new Joint[] {leg.hip(), leg.knee(), leg.foot()}) {
                assertTrue(Double.isFinite(joint.pitch() + joint.yaw() + joint.roll()), target.toString());
            }
        }
    }

    @Test void rotationAnglesSurviveComposition() {
        Joint joint = new Joint(0.7, -0.4, 0.3);
        Joint back = Rotation.of(new Joint(-0.2, 0.5, 0.1)).inverse()
                .times(Rotation.of(new Joint(-0.2, 0.5, 0.1))).times(Rotation.of(joint)).joint();
        assertEquals(joint.pitch(), back.pitch(), 1e-12);
        assertEquals(joint.yaw(), back.yaw(), 1e-12);
        assertEquals(joint.roll(), back.roll(), 1e-12);
    }

    @Test void worldDisplacementFollowsMinecraftYaw() {
        assertMove(1, 0, Motion.fromWorld(0, 1, 0));
        assertMove(0, 1, Motion.fromWorld(-1, 0, 0));
        assertMove(1, 0, Motion.fromWorld(-1, 0, 90));
        assertMove(0, 1, Motion.fromWorld(0, -1, 90));
        assertMove(-1, 0, Motion.fromWorld(0, 1, 180));
    }

    @Test void invalidSizesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Rig(0, 4.5, 1.5, 2, 1.9, 5, 10, 12, 0.06));
        assertThrows(IllegalArgumentException.class, () -> new Rig(6, Double.NaN, 1.5, 2, 1.9, 5, 10, 12, 0.06));
    }

    private static void assertMove(double forward, double right, Motion motion) {
        assertEquals(forward, motion.forward(), 1e-12);
        assertEquals(right, motion.right(), 1e-12);
    }

    private static void near(Point expected, Point actual) {
        assertEquals(expected.x(), actual.x(), 1e-9);
        assertEquals(expected.y(), actual.y(), 1e-9);
        assertEquals(expected.z(), actual.z(), 1e-9);
    }
}
