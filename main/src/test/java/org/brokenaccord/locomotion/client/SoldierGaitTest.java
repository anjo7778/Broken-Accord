package org.brokenaccord.locomotion.client;

import static org.junit.jupiter.api.Assertions.*;

import org.brokenaccord.locomotion.Joint;
import org.brokenaccord.locomotion.Locomotion;
import org.brokenaccord.locomotion.Motion;
import org.brokenaccord.locomotion.Point;
import org.brokenaccord.locomotion.Pose;
import org.brokenaccord.locomotion.RigidPose;
import org.brokenaccord.locomotion.UpperBody;
import org.junit.jupiter.api.Test;

class SoldierGaitTest {
    private static final double WALK = 4.3, SPRINT = 5.6, YAW = 37, FRAME = 1.0 / 60;

    /** Walks a gait along its own facing through world coordinates, away from the origin. */
    private static final class Walker {
        final SoldierGait gait = new SoldierGait();
        double seconds = 100, x = 1000, z = -500;

        Walker() { sample(false); }

        void sample(boolean crouching) { gait.update(seconds, x, z, YAW, crouching, false); }

        void go(double time, double speed, boolean crouching) {
            move(time, speed);
            sample(crouching);
        }

        void go(double time, double speed, boolean crouching, boolean sprinting, boolean reducedMotion) {
            move(time, speed);
            gait.update(seconds, x, z, YAW, crouching, false, sprinting, reducedMotion);
        }

        private void move(double time, double speed) {
            seconds += time;
            x -= Math.sin(Math.toRadians(YAW)) * speed * time;
            z += Math.cos(Math.toRadians(YAW)) * speed * time;
        }

        void walk(int frames) { for (int i = 0; i < frames; i++) go(FRAME, WALK, false); }
    }

    @Test void firstPassStandsOnTheVanillaHips() {
        RigidPose pose = new Walker().gait.pose();
        assertTrue(pose.active());
        near(-2, 12, 0, pose.rightHip());
        near(2, 12, 0, pose.leftHip());
        still(pose);
    }

    @Test void worldPositionsDriveTheSameStrideAsBodyDisplacement() {
        Walker walker = new Walker();
        Locomotion direct = new Locomotion(SoldierGait.RIG);
        Motion motion = Motion.moved(WALK * FRAME, 0).withUpperBody(UpperBody.EXTERNAL);
        direct.update(0, motion.withMove(0, 0));
        double widest = 0;
        for (int i = 0; i < 180; i++) {
            walker.walk(1);
            same(RigidPose.from(SoldierGait.RIG, direct.update(FRAME, motion)), walker.gait.pose());
            widest = Math.max(widest, Math.abs(walker.gait.pose().rightLeg().pitch()));
        }
        assertTrue(widest > 0.3, "The legs barely moved: " + widest);
    }

    @Test void extraRenderPassesDoNotAdvanceTheStride() {
        Walker once = new Walker(), repeated = new Walker();
        for (int i = 0; i < 90; i++) {
            once.walk(1);
            repeated.walk(1);
            // A shadow pass at the same time, then a pass on an older partial tick.
            repeated.sample(false);
            repeated.gait.update(repeated.seconds - 0.01, repeated.x + 0.04, repeated.z, YAW + 90, false, false);
            assertEquals(once.gait.pose(), repeated.gait.pose());
        }
    }

    @Test void torsoAndArmsStayWithTheirOwner() {
        Walker walker = new Walker();
        for (int i = 0; i < 240; i++) {
            walker.go(FRAME, i < 120 ? WALK : 5.8, false);
            RigidPose pose = walker.gait.pose();
            assertEquals(0.0, pose.armWeight());
            assertEquals(Joint.ZERO, pose.body());
            near(0, 0, 0, pose.neck());
            near(-5, 2, 0, pose.rightShoulder());
            near(5, 2, 0, pose.leftShoulder());
            near(-2, 12, 0, pose.rightHip());
            near(2, 12, 0, pose.leftHip());
            assertEquals(0.0, walker.gait.sink());
        }
    }

    @Test void crouchLowersTheUpperBodySmoothlyAndFullyReleasesIt() {
        Walker walker = new Walker();
        double previous = 0;
        for (int i = 0; i < 30; i++) {
            walker.go(FRAME, 1.3, true);
            double sink = walker.gait.sink();
            assertTrue(sink >= previous && sink - previous < 0.5, "Jump at frame " + i);
            previous = sink;
        }
        assertEquals(SoldierGait.CROUCH_SINK, previous);
        assertTrue(20.5 + previous < 24, "The coat would reach the ground");
        for (int i = 0; i < 30; i++) walker.go(FRAME, 1.3, false);
        assertEquals(0.0, walker.gait.sink());
    }

    @Test void interpolatedTeleportDoesNotSpinTheLegs() {
        Walker walker = new Walker();
        walker.walk(60);
        // Ten blocks spread over three ticks at 144 fps, well below a block per frame.
        for (int i = 0; i < 21; i++) {
            walker.go(1.0 / 144, 10 / 0.15, false);
            still(walker.gait.pose());
        }
    }

    @Test void returningToViewReplaysOnlyAShortGap() {
        Walker hidden = new Walker(), brief = new Walker();
        hidden.walk(60);
        brief.walk(60);
        hidden.go(5, WALK, false);
        brief.go(0.5, WALK, false);
        same(brief.gait.pose(), hidden.gait.pose());
    }

    @Test void sprintFlagMatchesDirectMotion() { flagsMatchDirectMotion(SPRINT, true, false); }

    @Test void reducedMotionMatchesDirectMotion() { flagsMatchDirectMotion(WALK, false, true); }

    @Test void crouchOverridesTheSprintFlag() {
        Walker crouched = new Walker(), both = new Walker();
        for (int i = 0; i < 120; i++) {
            crouched.go(FRAME, WALK, true, false, false);
            both.go(FRAME, WALK, true, true, false);
            assertEquals(crouched.gait.segmented(), both.gait.segmented());
            assertEquals(crouched.gait.sink(), both.gait.sink());
        }
        assertEquals(SoldierGait.CROUCH_SINK, both.gait.sink());
    }

    @Test void unflaggedSoldiersKeepTheSpeedBasedStride() {
        Walker shortForm = new Walker(), explicit = new Walker();
        Locomotion direct = new Locomotion(SoldierGait.RIG);
        Motion motion = Motion.moved(SPRINT * FRAME, 0).withUpperBody(UpperBody.EXTERNAL);
        direct.update(0, motion.withMove(0, 0));
        for (int i = 0; i < 180; i++) {
            shortForm.go(FRAME, SPRINT, false);
            explicit.go(FRAME, SPRINT, false, false, false);
            assertEquals(explicit.gait.segmented(), shortForm.gait.segmented());
            same(direct.update(FRAME, motion), shortForm.gait.segmented());
        }
    }

    /**
     * Turns the flags on for 1.5 seconds and off again, checking every frame against {@link Locomotion}.
     * Segmented poses are compared because one-piece legs drop the foot lift, which is what the flags change.
     */
    private static void flagsMatchDirectMotion(double speed, boolean sprinting, boolean reducedMotion) {
        Walker flagged = new Walker(), plain = new Walker();
        Locomotion direct = new Locomotion(SoldierGait.RIG);
        Motion unflagged = Motion.moved(speed * FRAME, 0).withUpperBody(UpperBody.EXTERNAL);
        direct.update(0, unflagged.withMove(0, 0));
        double effect = 0;
        for (int i = 0; i < 180; i++) {
            boolean on = i < 90;
            flagged.go(FRAME, speed, false, on && sprinting, on && reducedMotion);
            plain.go(FRAME, speed, false);
            Motion motion = unflagged.withSprinting(on && sprinting).withReducedMotion(on && reducedMotion);
            Pose expected = direct.update(FRAME, motion), actual = flagged.gait.segmented();
            same(expected, actual);
            same(RigidPose.from(SoldierGait.RIG, expected), flagged.gait.pose());
            assertEquals(Joint.ZERO, actual.torso());
            assertEquals(0.0, actual.armWeight());
            if (on) {
                effect = Math.max(effect, Math.abs(actual.rightLeg().knee().pitch()
                        - plain.gait.segmented().rightLeg().knee().pitch()));
            }
        }
        assertTrue(effect > 0.1, "The flag did not reach the stride: " + effect);
    }

    private static void same(Pose expected, Pose actual) {
        assertEquals(expected.pelvisDrop(), actual.pelvisDrop(), 1e-6);
        same(expected.rightLeg(), actual.rightLeg());
        same(expected.leftLeg(), actual.leftLeg());
    }

    private static void same(Pose.Leg expected, Pose.Leg actual) {
        near(expected.hip(), actual.hip());
        near(expected.knee(), actual.knee());
        near(expected.foot(), actual.foot());
    }

    private static void still(RigidPose pose) {
        for (Joint leg : new Joint[] {pose.rightLeg(), pose.leftLeg()}) {
            assertEquals(0, Math.abs(leg.pitch()) + Math.abs(leg.yaw()) + Math.abs(leg.roll()), 1e-3);
        }
    }

    private static void same(RigidPose expected, RigidPose actual) {
        near(expected.rightLeg(), actual.rightLeg());
        near(expected.leftLeg(), actual.leftLeg());
    }

    private static void near(Joint expected, Joint actual) {
        assertEquals(expected.pitch(), actual.pitch(), 1e-6);
        assertEquals(expected.yaw(), actual.yaw(), 1e-6);
        assertEquals(expected.roll(), actual.roll(), 1e-6);
    }

    private static void near(double x, double y, double z, Point actual) {
        assertEquals(x, actual.x(), 1e-9);
        assertEquals(y, actual.y(), 1e-9);
        assertEquals(z, actual.z(), 1e-9);
    }
}
