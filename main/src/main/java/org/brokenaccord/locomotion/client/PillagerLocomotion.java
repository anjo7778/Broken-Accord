package org.brokenaccord.locomotion.client;

import com.google.common.collect.MapMaker;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import net.minecraft.client.model.IllagerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.monster.Pillager;
import org.brokenaccord.locomotion.Joint;
import org.brokenaccord.locomotion.RigidPose;

/**
 * Puts the locomotion stride on the legs of a vanilla illager model. Physical client and render thread
 * only. It registers nothing: the renderer that owns the model creates one adapter for it and calls, per
 * entity, {@link #restore()}, vanilla {@code setupAnim}, {@link #apply}, the draw with its layers, then
 * {@link #restore()} again in a finally block.
 *
 * <p>One model draws every pillager and vanilla never resets part heights, so a missed restore would show
 * on unrelated pillagers. Arm rotations are never written.
 */
public final class PillagerLocomotion {
    /** What happened to one render pass, so a trial can tell the feature from its fallback. */
    public enum Outcome {
        APPLIED,
        /** Not identified as a Broken Accord soldier. */
        NOT_SOLDIER,
        /** Dead, riding, or in a pose other than standing and crouching. Vanilla keeps the model. */
        VANILLA_STATE,
        /** The model lacks the vanilla illager parts or leg pivots. Vanilla keeps the model. */
        UNSUPPORTED_MODEL
    }

    /**
     * Stride and crouch progress of each soldier, without any model state. A renderer that swaps models for
     * the same soldier, such as near and far detail, creates one history and gives it to every adapter, so
     * the stride carries on across the swap. Create it with the renderer and never keep it in a static field.
     */
    public static final class History {
        /** Weak identity keys. Entity equality uses the network id, which a respawned entity can share. */
        private final Map<Pillager, SoldierGait> gaits = new MapMaker().weakKeys().makeMap();
    }

    private final Predicate<? super Pillager> soldiers;
    /** Null when the model is unsupported. Always private to this adapter's model. */
    private final Limbs limbs;
    private final Map<Pillager, SoldierGait> gaits;

    /**
     * For a renderer with a single soldier model. The history is private to this adapter.
     *
     * @param soldiers true only for an entity the server has identified as a Broken Accord soldier. The
     *                 client sees a plain {@link Pillager}, never the server's soldier class.
     */
    public PillagerLocomotion(IllagerModel<?> model, Predicate<? super Pillager> soldiers) {
        this(model, soldiers, new History());
    }

    /**
     * For a renderer that may draw the same soldier with different models.
     *
     * @param soldiers as in {@link #PillagerLocomotion(IllagerModel, Predicate)}
     * @param history  shared by all adapters of one renderer
     */
    public PillagerLocomotion(IllagerModel<?> model, Predicate<? super Pillager> soldiers, History history) {
        this.soldiers = Objects.requireNonNull(soldiers, "soldiers");
        this.gaits = Objects.requireNonNull(history, "history").gaits;
        this.limbs = Limbs.find(model.root());
    }

    /** Same as {@link #apply(Pillager, float, boolean)} with full motion. */
    public Outcome apply(Pillager entity, float partialTick) {
        return apply(entity, partialTick, false);
    }

    /**
     * Call straight after vanilla {@code setupAnim} for the same entity, with the render partial tick.
     *
     * @param reducedMotion the viewer's setting, read by the caller. It may change between frames.
     */
    public Outcome apply(Pillager entity, float partialTick, boolean reducedMotion) {
        restore();
        if (!soldiers.test(entity)) return Outcome.NOT_SOLDIER;
        if (limbs == null) return Outcome.UNSUPPORTED_MODEL;
        if (!onFoot(entity)) {
            gaits.remove(entity);
            return Outcome.VANILLA_STATE;
        }
        SoldierGait gait = gaits.computeIfAbsent(entity, key -> new SoldierGait());
        gait.update((entity.tickCount + (double) partialTick) / 20,
                Mth.lerp(partialTick, entity.xOld, entity.getX()),
                Mth.lerp(partialTick, entity.zOld, entity.getZ()),
                Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot),
                entity.isCrouching(), !entity.onGround(), entity.isSprinting(), reducedMotion);
        limbs.write(gait.pose(), (float) gait.sink());
        return Outcome.APPLIED;
    }

    /** Returns the shared model to the values it had before {@link #apply}. Safe to call at any time. */
    public void restore() {
        if (limbs != null) limbs.restore();
    }

    private static boolean onFoot(Pillager entity) {
        return !entity.isDeadOrDying() && entity.deathTime == 0 && !entity.isPassenger()
                && (entity.getPose() == Pose.STANDING || entity.getPose() == Pose.CROUCHING);
    }

    /** The parts this adapter may change, with the values to put back. */
    private static final class Limbs {
        /** Includes the crossed arms. Held items and head layers follow these parts, not the model root. */
        private static final String[] UPPER = {"head", "body", "arms", "right_arm", "left_arm"};

        private final ModelPart rightLeg, leftLeg;
        private final ModelPart[] upper = new ModelPart[UPPER.length];
        private final float[] heights = new float[UPPER.length];
        private final float[] rotations = new float[6];
        private boolean held;

        private Limbs(ModelPart root) {
            rightLeg = root.getChild("right_leg");
            leftLeg = root.getChild("left_leg");
            for (int i = 0; i < UPPER.length; i++) upper[i] = root.getChild(UPPER[i]);
        }

        static Limbs find(ModelPart root) {
            for (String name : UPPER) if (!root.hasChild(name)) return null;
            if (!root.hasChild("right_leg") || !root.hasChild("left_leg")) return null;
            Limbs limbs = new Limbs(root);
            double hip = SoldierGait.RIG.hipHalfWidth();
            return hipAt(limbs.rightLeg, -hip) && hipAt(limbs.leftLeg, hip) ? limbs : null;
        }

        private static boolean hipAt(ModelPart leg, double x) {
            PartPose rest = leg.getInitialPose();
            return Math.abs(rest.x - x) < 0.01 && Math.abs(rest.z) < 0.01
                    && Math.abs(rest.y - SoldierGait.RIG.neckHeight()) < 0.01;
        }

        void write(RigidPose pose, float sink) {
            save(rightLeg, 0);
            save(leftLeg, 3);
            for (int i = 0; i < upper.length; i++) heights[i] = upper[i].y;
            held = true;
            // Leg pivots stay put: with an external upper body, RigidPose keeps them at rest.
            turn(rightLeg, pose.rightLeg());
            turn(leftLeg, pose.leftLeg());
            for (ModelPart part : upper) part.y += sink;
        }

        void restore() {
            if (!held) return;
            held = false;
            load(rightLeg, 0);
            load(leftLeg, 3);
            for (int i = 0; i < upper.length; i++) upper[i].y = heights[i];
        }

        private void save(ModelPart leg, int at) {
            rotations[at] = leg.xRot;
            rotations[at + 1] = leg.yRot;
            rotations[at + 2] = leg.zRot;
        }

        private void load(ModelPart leg, int at) {
            leg.xRot = rotations[at];
            leg.yRot = rotations[at + 1];
            leg.zRot = rotations[at + 2];
        }

        private static void turn(ModelPart leg, Joint joint) {
            leg.xRot = (float) joint.pitch();
            leg.yRot = (float) joint.yaw();
            leg.zRot = (float) joint.roll();
        }
    }
}
