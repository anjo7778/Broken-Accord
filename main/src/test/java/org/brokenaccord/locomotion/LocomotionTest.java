package org.brokenaccord.locomotion;

import static org.brokenaccord.locomotion.Drive.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class LocomotionTest {
    private static final Motion FORWARD_WALK = Motion.moved(WALK, 0);
    private static final Motion FORWARD_SPRINT = Motion.moved(SPRINT, 0).withSprinting(true);

    private static final List<Motion> GAITS = List.of(
            Motion.moved(SNEAK, 0),
            Motion.moved(SNEAK, 0).withCrouching(true),
            FORWARD_WALK,
            FORWARD_WALK.withReducedMotion(true),
            FORWARD_WALK.withUpperBody(UpperBody.EXTERNAL),
            FORWARD_SPRINT,
            Motion.moved(-WALK, 0),
            Motion.moved(0, WALK),
            Motion.moved(0, -WALK),
            Motion.moved(3, 3),
            Motion.moved(-3, 3));

    @Test void stanceFootStaysFixedToTheGround() {
        for (Motion velocity : GAITS) {
            Locomotion locomotion = settled(velocity);
            Pose previous = locomotion.pose();
            int[] compared = new int[2];
            for (int i = 0; i < 600; i++) {
                Pose next = frame(locomotion, velocity, 1.0 / 240);
                for (int side = 0; side < 2; side++) {
                    Pose.Leg from = side == 0 ? previous.rightLeg() : previous.leftLeg();
                    Pose.Leg to = side == 0 ? next.rightLeg() : next.leftLeg();
                    if (!planted(previous, from) || !planted(next, to)) continue;
                    Point a = Kinematics.ball(RIG, from), b = Kinematics.ball(RIG, to);
                    double unitsPerBlock = 1 / RIG.blocksPerUnit();
                    // Forward is -Z and right is -X, so the ground moves toward +Z and +X.
                    assertEquals(velocity.forward() / 240 * unitsPerBlock, b.z() - a.z(), 1e-3, velocity.toString());
                    assertEquals(velocity.right() / 240 * unitsPerBlock, b.x() - a.x(), 1e-3, velocity.toString());
                    compared[side]++;
                }
                previous = next;
            }
            assertTrue(compared[0] > 50 && compared[1] > 50, "Too little stance for " + velocity);
        }
    }

    @Test void feetNeverPassThroughTheGround() {
        for (Motion velocity : GAITS) {
            Locomotion locomotion = settled(velocity);
            for (int i = 0; i < 600; i++) {
                Pose pose = frame(locomotion, velocity, 1.0 / 240);
                assertTrue(Kinematics.ballHeight(RIG, pose, pose.rightLeg()) > -1e-9, velocity.toString());
                assertTrue(Kinematics.ballHeight(RIG, pose, pose.leftLeg()) > -1e-9, velocity.toString());
                assertTrue(pose.rightLeg().knee().pitch() >= 0 && pose.leftLeg().knee().pitch() >= 0);
            }
        }
    }

    @Test void touchdownsAlternate() {
        for (Motion velocity : GAITS) {
            Locomotion locomotion = settled(velocity);
            Pose previous = locomotion.pose();
            int last = -1, count = 0;
            for (int i = 0; i < 960; i++) {
                Pose next = frame(locomotion, velocity, 1.0 / 240);
                boolean right = !planted(previous, previous.rightLeg()) && planted(next, next.rightLeg());
                boolean left = !planted(previous, previous.leftLeg()) && planted(next, next.leftLeg());
                assertFalse(right && left, "Both feet landed together");
                if (right || left) {
                    int side = right ? 0 : 1;
                    assertNotEquals(last, side, "The same foot landed twice");
                    last = side;
                    count++;
                }
                previous = next;
            }
            assertTrue(count >= 6, "Only " + count + " steps for " + velocity);
        }
    }

    @Test void slowWalkKeepsSupportAndSprintHasFlight() {
        Motion slow = Motion.moved(SNEAK, 0);
        Locomotion walking = settled(slow);
        Locomotion sprinting = settled(FORWARD_SPRINT);
        boolean flight = false;
        for (int i = 0; i < 600; i++) {
            Pose walk = frame(walking, slow, 1.0 / 240);
            assertTrue(planted(walk, walk.rightLeg()) || planted(walk, walk.leftLeg()));
            Pose run = frame(sprinting, FORWARD_SPRINT, 1.0 / 240);
            flight |= !planted(run, run.rightLeg()) && !planted(run, run.leftLeg());
        }
        assertTrue(flight);
    }

    @Test void halfAStrideMirrorsTheBody() {
        for (Motion base : List.of(FORWARD_WALK, FORWARD_SPRINT, Motion.moved(-WALK, 0))) {
            // Reduced motion removes breathing, which follows time instead of distance.
            Motion velocity = base.withReducedMotion(true);
            Locomotion locomotion = settled(velocity);
            for (int i = 0; i < 20; i++) {
                Pose first = frame(locomotion, velocity, 0.013);
                Pose second = frame(locomotion, velocity,
                        locomotion.strideBlocks() / 2 / Math.abs(velocity.forward()));
                assertEquals(0, difference(
                        List.of(first.rightLeg().hip(), first.rightLeg().knee(), first.rightLeg().foot(),
                                first.rightArm().shoulder(), first.rightArm().elbow(), first.torso()),
                        List.of(second.leftLeg().mirrored().hip(), second.leftLeg().mirrored().knee(),
                                second.leftLeg().mirrored().foot(), second.leftArm().mirrored().shoulder(),
                                second.leftArm().mirrored().elbow(), second.torso().mirrored())), 1e-6);
            }
        }
    }

    @Test void leftAndRightTravelAreMirrored() {
        Motion toRight = Motion.moved(0, WALK), toLeft = Motion.moved(0, -WALK);
        Locomotion right = settled(toRight), left = settled(toLeft);
        frame(left, toLeft, left.strideBlocks() / 2 / WALK);
        for (int i = 0; i < 100; i++) {
            Pose a = frame(right, toRight, 0.01), b = frame(left, toLeft, 0.01);
            Pose.Leg mirrored = b.leftLeg().mirrored();
            assertEquals(0, difference(
                    List.of(a.rightLeg().hip(), a.rightLeg().knee(), a.rightLeg().foot()),
                    List.of(mirrored.hip(), mirrored.knee(), mirrored.foot())), 1e-6);
        }
    }

    @Test void transitionsAreContinuous() {
        List<Motion> script = List.of(
                Motion.IDLE, FORWARD_WALK, FORWARD_SPRINT, FORWARD_WALK.withUpperBody(UpperBody.CARRY),
                Motion.moved(SNEAK, 0).withCrouching(true), Motion.IDLE.withCrouching(true),
                Motion.moved(-WALK, 0), Motion.moved(0, WALK), Motion.moved(0, -WALK),
                FORWARD_WALK.withReducedMotion(true), FORWARD_WALK.withAirborne(true), Motion.IDLE);
        Locomotion locomotion = new Locomotion(RIG);
        Pose previous = frame(locomotion, Motion.IDLE, 1.0 / 2000);
        for (Motion velocity : script) {
            for (int i = 0; i < 1300; i++) {
                Pose next = frame(locomotion, velocity, 1.0 / 2000);
                String where = velocity + " frame " + i;
                assertTrue(difference(legs(previous), legs(next)) < 0.1, where);
                assertTrue(difference(upper(previous), upper(next)) < 0.02, where);
                assertEquals(previous.pelvisDrop(), next.pelvisDrop(), 0.1, where);
                previous = next;
            }
        }
    }

    @Test void frameRateBarelyChangesTheResult() {
        List<Motion> script = List.of(FORWARD_WALK, FORWARD_SPRINT, Motion.moved(-3, 2),
                Motion.moved(SNEAK, 0).withCrouching(true));
        Pose reference = play(script, 240);
        for (int fps : new int[] {20, 30, 60, 144}) {
            Pose pose = play(script, fps);
            double gap = Math.abs(pose.phase() - reference.phase());
            assertEquals(0, Math.min(gap, 1 - gap), 1e-3, fps + " fps phase");
            assertEquals(0, difference(legs(reference), legs(pose)), 0.05, fps + " fps legs");
            assertEquals(0, difference(upper(reference), upper(pose)), 0.05, fps + " fps upper body");
        }
    }

    private static Pose play(List<Motion> script, int fps) {
        Locomotion locomotion = new Locomotion(RIG);
        for (Motion velocity : script) run(locomotion, velocity, 1, fps);
        return locomotion.pose();
    }

    @Test void stoppingSettlesIntoALevelStance() {
        Locomotion locomotion = settled(FORWARD_SPRINT);
        Pose pose = run(locomotion, Motion.IDLE, 2, 60);
        for (Pose.Leg leg : List.of(pose.rightLeg(), pose.leftLeg())) {
            Point ball = Kinematics.ball(RIG, leg);
            assertEquals(0, ball.x(), 1e-3);
            assertEquals(-RIG.ankleToBall(), ball.z(), 1e-3);
            assertEquals(0, Kinematics.ballHeight(RIG, pose, leg), 1e-3);
        }
        double phase = pose.phase();
        assertEquals(phase, run(locomotion, Motion.IDLE, 1, 60).phase(), "Standing still must not step");
    }

    @Test void crouchLowersThePelvisAndBendsTheKnees() {
        Pose standing = settled(Motion.IDLE).pose();
        Pose crouched = settled(Motion.IDLE.withCrouching(true)).pose();
        assertTrue(crouched.pelvisDrop() > standing.pelvisDrop() + 2);
        assertTrue(crouched.rightLeg().knee().pitch() > standing.rightLeg().knee().pitch() + 0.5);
        assertTrue(planted(crouched, crouched.rightLeg()) && planted(crouched, crouched.leftLeg()));
    }

    @Test void teleportStartsFromAFreshStance() {
        Pose expected = frame(new Locomotion(RIG), Motion.IDLE, 1.0 / 60);
        Locomotion undeclared = settled(FORWARD_SPRINT);
        assertEquals(expected, undeclared.update(1.0 / 60, Motion.moved(50, 0)));
        Locomotion declared = settled(FORWARD_SPRINT);
        assertEquals(expected, declared.update(1.0 / 60, Motion.moved(0.05, 0).withTeleported(true)));
        Locomotion broken = settled(FORWARD_SPRINT);
        assertEquals(expected, broken.update(1.0 / 60, Motion.moved(Double.NaN, 0)));
    }

    @Test void aLongFrameIsNotATeleport() {
        Locomotion locomotion = settled(FORWARD_SPRINT);
        double lean = locomotion.pose().torso().pitch();
        // A reset would drop the sprint lean and need several frames to rebuild it.
        assertEquals(lean, frame(locomotion, FORWARD_SPRINT, 0.75).torso().pitch(), 0.02);
        assertTrue(lean > 0.15);
    }

    @Test void deathReleasesTheModelAndRevivalStartsClean() {
        Locomotion locomotion = settled(FORWARD_SPRINT);
        assertEquals(Pose.REST, locomotion.update(1.0 / 60, FORWARD_SPRINT.withMove(0.09, 0).withDead(true)));
        assertFalse(locomotion.pose().active());
        assertEquals(frame(new Locomotion(RIG), Motion.IDLE, 1.0 / 60), frame(locomotion, Motion.IDLE, 1.0 / 60));
    }

    @Test void externalUpperBodyIsReleasedWhileLegsContinue() {
        Motion carry = FORWARD_WALK.withUpperBody(UpperBody.CARRY).withReducedMotion(true);
        Motion aiming = carry.withUpperBody(UpperBody.EXTERNAL);
        Locomotion carrying = settled(carry), external = settled(carry);

        assertEquals(0.0, external.update(0, aiming.withMove(0, 0)).armWeight());
        for (int i = 0; i < 60; i++) {
            Pose a = frame(carrying, carry, 1.0 / 60), b = frame(external, aiming, 1.0 / 60);
            assertEquals(0.0, b.armWeight());
            assertEquals(Pose.Arm.REST, b.rightArm());
            assertEquals(Pose.Arm.REST, b.leftArm());
            if (i >= 10) assertEquals(Joint.ZERO, b.torso());
            assertEquals(0, difference(legs(a), legs(b)), 1e-9);
        }
        assertEquals(1.0, run(external, carry, 0.5, 60).armWeight());
    }

    @Test void reducedMotionRemovesBounceAndTwist() {
        Motion velocity = FORWARD_WALK.withReducedMotion(true);
        Locomotion locomotion = settled(velocity);
        double drop = locomotion.pose().pelvisDrop();
        for (int i = 0; i < 240; i++) {
            Pose pose = frame(locomotion, velocity, 1.0 / 240);
            assertEquals(drop, pose.pelvisDrop(), 1e-6);
            assertEquals(0, pose.torso().yaw(), 1e-9);
        }
    }

    @Test void displacementWithoutTimeIsHeldForTheNextFrame() {
        Locomotion whole = settled(FORWARD_WALK), split = settled(FORWARD_WALK);
        double blocks = WALK / 60;
        Pose expected = whole.update(1.0 / 60, Motion.moved(blocks, 0));
        split.update(0, Motion.moved(blocks / 2, 0));
        Pose actual = split.update(1.0 / 60, Motion.moved(blocks / 2, 0));
        assertEquals(expected.phase(), actual.phase(), 1e-9);
    }
}
