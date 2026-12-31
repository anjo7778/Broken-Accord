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
import org.brokenaccord.locomotion.client.PillagerLocomotion.Outcome;

/** Opt-in only. The superclass owns all vanilla layers, including the held item. */
public final class RiflemanRenderer extends PillagerRenderer {
    public enum Stage { VANILLA, BEFORE, AFTER, RESTORED }
    public interface Probe {
        void sample(Pillager actor, ModelPart root, Stage stage, Outcome outcome, boolean reducedMotion);
        default boolean vanillaControl(Pillager actor) { return false; }
        default void hand(Pillager actor, net.minecraft.world.entity.HumanoidArm arm, PoseStack poses) {}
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
        stride.subject = actor;
        stride.partial = partial;
        stride.outcome = null;
        try {
            super.render(actor, yaw, partial, poses, buffers, light);
        } finally {
            model = previous;
            stride.subject = null;
            stride.motion.restore();
            if (observer != null) observer.sample(actor, stride.root(), Stage.RESTORED, stride.outcome, stride.reduced);
        }
    }

    private static final class StrideModel extends IllagerModel<Pillager> {
        final PillagerLocomotion motion = new PillagerLocomotion(this, RiflemanRenderer::owned);
        Pillager subject;
        float partial;
        boolean reduced;
        Outcome outcome;

        StrideModel(ModelPart root) { super(root); }

        // Hosted comparison only. Observe the hand transform used by the actual item layer.
        @Override public void translateToHand(net.minecraft.world.entity.HumanoidArm arm, PoseStack poses) {
            super.translateToHand(arm, poses);
            if (observer != null && subject != null) observer.hand(subject, arm, poses);
        }

        @Override public void setupAnim(Pillager actor, float swing, float strength, float age, float yaw, float pitch) {
            motion.restore();
            super.setupAnim(actor, swing, strength, age, yaw, pitch);
            reduced = BattleUi.reducedMotion();
            if (observer != null) observer.sample(actor, root(), Stage.BEFORE, null, reduced);
            outcome = observer != null && observer.vanillaControl(actor)
                    ? Outcome.VANILLA_STATE : motion.apply(actor, partial, reduced);
            if (observer != null) observer.sample(actor, root(), Stage.AFTER, outcome, reduced);
        }
    }
}
