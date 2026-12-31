package org.brokenaccord.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.IllagerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.PillagerRenderer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Pillager;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import org.brokenaccord.SoldierRoster;
import org.brokenaccord.client.ui.BattleUi;
import org.brokenaccord.locomotion.client.PillagerLocomotion;
import org.brokenaccord.locomotion.client.PillagerRiflePose;
import org.brokenaccord.locomotion.client.PillagerLocomotion.Outcome;

/** Opt-in only. The superclass owns all vanilla layers, including the held item. */
public final class RiflemanRenderer extends PillagerRenderer {
    public enum Stage { VANILLA, BEFORE, AFTER, RESTORED }
    public enum WeaponStage { ORIGINAL, DRAW, RETURNED }
    public interface Probe {
        void sample(Pillager actor, ModelPart root, Stage stage, Outcome outcome, boolean reducedMotion);
        default void weapon(Pillager actor, ModelPart root, WeaponStage stage, boolean applied) {}
        default void hand(Pillager actor, ModelPart root, org.joml.Matrix4fc transform) {}
    }

    private static Probe observer;
    private final IllagerModel<Pillager> original;
    private final StrideModel stride;

    static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(EntityType.PILLAGER, RiflemanRenderer::new);
    }

    private RiflemanRenderer(EntityRendererProvider.Context context) {
        super(context);
        original = model;
        // Keep a distinct model so a non-soldier never inherits a modified part, even in a nested draw.
        stride = new StrideModel(context.bakeLayer(ModelLayers.PILLAGER));
    }

    /** Optional render-thread observations for the hosted client only. */
    public static void observe(Probe probe) {
        if (!Boolean.getBoolean("brokenaccord.clientSmoke")) throw new IllegalStateException("No client observer");
        observer = probe;
    }

    private static boolean owned(Pillager actor) {
        var mc = Minecraft.getInstance();
        return actor.level() == mc.level && SoldierRoster.contains(mc.getSingleplayerServer(), actor);
    }

    @Override public void render(Pillager actor, float yaw, float partial, PoseStack poses,
                                 MultiBufferSource buffers, int light) {
        var previous = model;
        if (previous != original || !owned(actor)) {
            if (previous == stride) model = original;
            try {
                super.render(actor, yaw, partial, poses, buffers, light);
                if (observer != null) observer.sample(actor, model.root(), Stage.VANILLA,
                        previous == original ? Outcome.NOT_SOLDIER : Outcome.UNSUPPORTED_MODEL, BattleUi.reducedMotion());
            } finally {
                model = previous;
            }
            return;
        }
        model = stride;
        stride.partial = partial;
        stride.outcome = null;
        stride.sampled = false;
        stride.held = false;
        stride.observed = observer == null ? null : actor;
        try {
            super.render(actor, yaw, partial, poses, buffers, light);
        } finally {
            stride.observed = null;
            model = previous;
            try {
                stride.motion.restore();
                if (observer != null) observer.sample(actor, stride.root(), Stage.RESTORED, stride.outcome, stride.reduced);
            } finally {
                stride.rifle.restore();
                if (observer != null && stride.sampled)
                    observer.weapon(actor, stride.root(), WeaponStage.RETURNED, stride.held);
            }
        }
    }

    private static final class StrideModel extends IllagerModel<Pillager> {
        final PillagerLocomotion motion = new PillagerLocomotion(this, RiflemanRenderer::owned);
        final PillagerRiflePose rifle = new PillagerRiflePose();
        boolean sampled, held;
        Pillager observed;
        float partial;
        boolean reduced;
        Outcome outcome;

        StrideModel(ModelPart root) { super(root); }

        @Override public void translateToHand(net.minecraft.world.entity.HumanoidArm side, PoseStack poses) {
            super.translateToHand(side, poses);
            if (observer != null && observed != null && side == net.minecraft.world.entity.HumanoidArm.RIGHT)
                observer.hand(observed, root(), new org.joml.Matrix4f(poses.last().pose()));
        }

        @Override public void setupAnim(Pillager actor, float swing, float strength, float age, float yaw, float pitch) {
            try {
                motion.restore();
            } finally {
                rifle.restore();
            }
            super.setupAnim(actor, swing, strength, age, yaw, pitch);
            reduced = BattleUi.reducedMotion();
            sampled = true;
            if (observer != null) observer.weapon(actor, root(), WeaponStage.ORIGINAL, false);
            held = rifle.apply(actor, root());
            if (observer != null) observer.weapon(actor, root(), WeaponStage.DRAW, held);
            if (observer != null) observer.sample(actor, root(), Stage.BEFORE, null, reduced);
            outcome = motion.apply(actor, partial, reduced);
            if (observer != null) observer.sample(actor, root(), Stage.AFTER, outcome, reduced);
        }
    }
}
