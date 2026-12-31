package org.brokenaccord.locomotion;

import static org.brokenaccord.locomotion.Drive.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class RigidPoseTest {
    /** Ground in vanilla model coordinates: 12 units of torso above 12 units of leg. */
    private static final double GROUND = 24;

    private static final List<Motion> GAITS = List.of(Motion.moved(SNEAK, 0), Motion.moved(WALK, 0),
            Motion.moved(SPRINT, 0).withSprinting(true), Motion.moved(-WALK, 0), Motion.moved(0, WALK));

    @Test void restMatchesVanillaPivots() {
        RigidPose rigid = RigidPose.from(RIG, Pose.REST);
        assertFalse(rigid.active());
        near(0, 0, 0, rigid.neck());
        near(-5, 2, 0, rigid.rightShoulder());
        near(5, 2, 0, rigid.leftShoulder());
        near(-1.9, 12, 0, rigid.rightHip());
        near(1.9, 12, 0, rigid.leftHip());
        for (Joint joint : List.of(rigid.body(), rigid.rightArm(), rigid.leftArm(), rigid.rightLeg(), rigid.leftLeg())) {
            assertEquals(0, Math.abs(joint.pitch()) + Math.abs(joint.yaw()) + Math.abs(joint.roll()), 1e-9);
        }
    }

    @Test void lowerFootRestsOnTheGround() {
        for (Motion velocity : GAITS) {
            Locomotion locomotion = settled(velocity);
            for (int i = 0; i < 400; i++) {
                RigidPose rigid = RigidPose.from(RIG, frame(locomotion, velocity, 1.0 / 240));
                double lowest = Math.max(sole(rigid.rightHip(), rigid.rightLeg()).y(),
                        sole(rigid.leftHip(), rigid.leftLeg()).y());
                assertEquals(GROUND, lowest, 1e-9, velocity.toString());
            }
        }
    }

    @Test void stanceDoesNotSlideHorizontally() {
        for (Motion velocity : GAITS) {
            Locomotion locomotion = settled(velocity);
            Pose previous = locomotion.pose();
            int compared = 0;
            for (int i = 0; i < 400; i++) {
                Pose next = frame(locomotion, velocity, 1.0 / 240);
                if (planted(previous, previous.rightLeg()) && planted(next, next.rightLeg())) {
                    RigidPose from = RigidPose.from(RIG, previous), to = RigidPose.from(RIG, next);
                    Point a = sole(from.rightHip(), from.rightLeg()), b = sole(to.rightHip(), to.rightLeg());
                    assertEquals(velocity.forward() / 240 / RIG.blocksPerUnit(), b.z() - a.z(), 1e-3);
                    assertEquals(velocity.right() / 240 / RIG.blocksPerUnit(), b.x() - a.x(), 1e-3);
                    compared++;
                }
                previous = next;
            }
            assertTrue(compared > 30, velocity.toString());
        }
    }

    @Test void externalUpperBodyLeavesTorsoPivotsAtRest() {
        Motion velocity = Motion.moved(WALK, 0).withUpperBody(UpperBody.EXTERNAL);
        Locomotion locomotion = settled(velocity);
        for (int i = 0; i < 200; i++) {
            RigidPose rigid = RigidPose.from(RIG, frame(locomotion, velocity, 1.0 / 240));
            near(0, 0, 0, rigid.neck());
            near(-5, 2, 0, rigid.rightShoulder());
            near(5, 2, 0, rigid.leftShoulder());
            assertEquals(Joint.ZERO, rigid.body());
            assertEquals(0.0, rigid.armWeight());
        }
    }

    private static Point sole(Point hip, Joint leg) {
        return hip.plus(Rotation.of(leg).apply(0, RIG.hipHeight(), 0));
    }

    private static void near(double x, double y, double z, Point actual) {
        assertEquals(x, actual.x(), 1e-9);
        assertEquals(y, actual.y(), 1e-9);
        assertEquals(z, actual.z(), 1e-9);
    }
}
