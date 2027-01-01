package org.brokenaccord.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.IllagerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.PillagerRenderer;
import java.util.EnumMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.ClientHooks;
import org.brokenaccord.BattleMenu.Role;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Pillager;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import org.brokenaccord.SoldierRoster;
import org.brokenaccord.client.soldiers.SoldierLook;
import org.brokenaccord.client.ui.BattleUi;
import org.brokenaccord.equipment.Faction;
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

    @FunctionalInterface
    public interface NameProbe {
        void label(Pillager actor, java.util.UUID viewer, int viewerId, Role viewing, Role subject,
                   Vec3 anchor, float partial, String outcome);
    }
    private static NameProbe names;

    public static void observeNames(NameProbe probe) {
        if (!SoldierRoster.LABELS || !Boolean.getBoolean("brokenaccord.clientSmoke"))
            throw new IllegalStateException("No hosted name observer");
        names = probe;
        labelFrame = 0;
    }

    // Temporary hosted tracing only. No synthetic shouldShowName calls or event writes.
    private static int labelFrame;

    public static void nextLabelFrame() {
        if (names != null) labelFrame++;
    }

    private static boolean tracing() {
        return names != null && labelFrame > 0 && labelFrame <= 48;
    }

    private static void trace(Pillager actor, String location, Object value) {
        com.mojang.logging.LogUtils.getLogger().info("BA_CLIENT LABEL_TRACE serial={} actor={} site={} value={}",
                labelFrame, actor.getId(), location, value);
    }

    public static void labelLiving(net.neoforged.neoforge.client.event.RenderLivingEvent<?, ?> event,
                                   String phase, boolean canceled) {
        if (!tracing() || !(event.getEntity() instanceof Pillager actor)) return;
        var viewer = Minecraft.getInstance().player;
        trace(actor, phase, "canceled=" + canceled + " renderer=" + event.getRenderer().getClass().getName()
                + " viewerWeapon=" + (viewer == null ? "-" : viewer.getMainHandItem().getItem())
                + " using=" + (viewer != null && viewer.isUsingItem())
                + " scoped=" + (viewer != null && viewer.isScoping())
                + " alive=" + actor.isAlive() + " removed=" + actor.isRemoved());
    }

    public static void labelEvent(net.neoforged.neoforge.client.event.RenderNameTagEvent event, String phase) {
        if (tracing() && event.getEntity() instanceof Pillager actor)
            trace(actor, phase, event.canRender() + " renderer=" + event.getEntityRenderer().getClass().getName()
                    + " empty=" + event.getContent().getString().isEmpty());
    }

    @Override protected boolean shouldShowName(Pillager actor) {
        boolean pass = super.shouldShowName(actor);
        if (tracing()) trace(actor, "SHOULD", pass);
        return pass;
    }

    private static Probe observer;
    private final IllagerModel<Pillager> original;
    private final StrideModel gaitOnly;
    private final EnumMap<Faction, StrideModel> models = new EnumMap<>(Faction.class);
    private Pillager drawing;

    static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(EntityType.PILLAGER, RiflemanRenderer::new);
    }

    private RiflemanRenderer(EntityRendererProvider.Context context) {
        super(context);
        original = model;
        // Keep a distinct model so a non-soldier never inherits a modified part, even in a nested draw.
        gaitOnly = SoldierRoster.SKINS || !SoldierRoster.ENABLED ? null : new StrideModel(context.bakeLayer(ModelLayers.PILLAGER), null);
        if (SoldierRoster.SKINS) {
            for (var look : SoldierLook.values())
                models.put(look.faction(), new StrideModel(look.bake(context), look));
        }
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

    private static Faction faction(Pillager actor) {
        var mc = Minecraft.getInstance();
        if (actor.level() != mc.level) return null;
        return switch (SoldierRoster.appearance(mc.getSingleplayerServer(), actor)) {
            case NATO -> Faction.NATO;
            case EDC -> Faction.EDC;
            default -> null;
        };
    }

    private StrideModel selected(Pillager actor) {
        if (!SoldierRoster.SKINS) return gaitOnly != null && owned(actor) ? gaitOnly : null;
        Faction side = faction(actor);
        return side == null ? null : models.get(side);
    }

    @Override protected void renderNameTag(Pillager actor, Component text, PoseStack poses,
                                            MultiBufferSource buffers, int light, float partial) {
        Minecraft mc = Minecraft.getInstance();
        var viewer = mc.player;
        var server = mc.getSingleplayerServer();
        if (tracing()) trace(actor, "NAME", "enabled=" + SoldierRoster.LABELS
                + " server=" + (server != null) + " viewer=" + (viewer == null ? -1 : viewer.getId())
                + " actorLevel=" + (actor.level() == mc.level)
                + " playerLevel=" + (viewer != null && viewer.level() == mc.level)
                + " removed=" + actor.isRemoved()
                + " indexed=" + (mc.level != null && mc.level.getEntity(actor.getId()) == actor));
        if (!SoldierRoster.LABELS || server == null || viewer == null || actor.level() != mc.level
                || viewer.level() != mc.level || actor.isRemoved() || mc.level.getEntity(actor.getId()) != actor) {
            super.renderNameTag(actor, text, poses, buffers, light, partial);
            return;
        }
        var decision = SoldierRoster.nameDecision(server, viewer, actor);
        Role viewing = decision.viewing();
        Role subject = decision.subject();
        Vec3 point = actor.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0, actor.getViewYRot(partial));
        String outcome;
        if (!decision.depthOnly()) {
            super.renderNameTag(actor, text, poses, buffers, light, partial);
            outcome = "VANILLA";
        } else if (point == null || !ClientHooks.isNameplateInRenderDistance(actor, entityRenderDispatcher.distanceToSqr(actor))) {
            outcome = "SUPPRESSED";
        } else {
            // One depth-tested pass, including the backdrop. Never emit the see-through text layer.
            poses.pushPose();
            try {
                poses.translate(point.x, point.y + 0.5, point.z);
                poses.mulPose(entityRenderDispatcher.cameraOrientation());
                poses.scale(0.025F, -0.025F, 0.025F);
                Font font = getFont();
                int background = (int)(mc.options.getBackgroundOpacity(0.25F) * 255.0F) << 24;
                font.drawInBatch(text, -font.width(text) / 2.0F, 0, 0xFFFFFFFF, false,
                        poses.last().pose(), buffers, Font.DisplayMode.NORMAL, background, light);
            } finally {
                poses.popPose();
            }
            outcome = "DEPTH_ONLY";
        }
        if (tracing()) trace(actor, "BRANCH", outcome + " attachment=" + (point != null)
                + " viewing=" + viewing + " subject=" + subject);
        if (names != null && point != null)
            names.label(actor, viewer.getUUID(), viewer.getId(), viewing, subject,
                    actor.getPosition(partial).add(point).add(0, 0.5, 0), partial, outcome);
    }

    @Override public ResourceLocation getTextureLocation(Pillager actor) {
        // Supply a custom atlas only when the matching baked model is actually in use.
        if (drawing == actor && model instanceof StrideModel active && active.look != null)
            return active.look.texture();
        return super.getTextureLocation(actor);
    }

    @Override public void render(Pillager actor, float yaw, float partial, PoseStack poses,
                                 MultiBufferSource buffers, int light) {
        if (tracing()) {
            var mc = Minecraft.getInstance();
            var player = mc.player;
            trace(actor, "ENTER", "viewer=" + (player == null ? -1 : player.getId())
                    + " viewerWeapon=" + (player == null ? "-" : player.getMainHandItem().getItem())
                    + " using=" + (player != null && player.isUsingItem())
                    + " scoped=" + (player != null && player.isScoping())
                    + " viewerTeam=" + (player == null || player.getTeam() == null ? "-" : player.getTeam().getName())
                    + " team=" + (actor.getTeam() == null ? "-" : actor.getTeam().getName())
                    + " nameVisible=" + actor.isCustomNameVisible() + " custom=" + actor.hasCustomName()
                    + " show=" + actor.shouldShowName() + " invisible=" + (player != null && actor.isInvisibleTo(player))
                    + " hideGui=" + mc.options.hideGui + " camera=" + (mc.getCameraEntity() == actor)
                    + " attached=" + (actor.getAttachments().getNullable(EntityAttachment.NAME_TAG, 0,
                            actor.getViewYRot(partial)) != null));
        }
        var previous = model;
        var stride = previous == original && drawing == null ? selected(actor) : null;
        if (stride == null) {
            if (previous instanceof StrideModel) model = original;
            try {
                if (tracing()) trace(actor, "SUPER_BEFORE", "original");
                super.render(actor, yaw, partial, poses, buffers, light);
                if (tracing()) trace(actor, "SUPER_AFTER", "original");
                if (observer != null) observer.sample(actor, model.root(), Stage.VANILLA,
                        previous == original ? Outcome.NOT_SOLDIER : Outcome.UNSUPPORTED_MODEL, BattleUi.reducedMotion());
            } finally {
                model = previous;
            }
            return;
        }
        drawing = actor;
        model = stride;
        stride.partial = partial;
        stride.outcome = null;
        stride.sampled = false;
        stride.held = false;
        stride.observed = observer == null ? null : actor;
        try {
            if (tracing()) trace(actor, "SUPER_BEFORE", "stride");
            super.render(actor, yaw, partial, poses, buffers, light);
            if (tracing()) trace(actor, "SUPER_AFTER", "stride");
        } finally {
            drawing = null;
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

        final SoldierLook look;

        StrideModel(ModelPart root, SoldierLook look) {
            super(root);
            this.look = look;
        }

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
            held = SoldierRoster.ENABLED && rifle.apply(actor, root());
            if (observer != null) observer.weapon(actor, root(), WeaponStage.DRAW, held);
            if (observer != null) observer.sample(actor, root(), Stage.BEFORE, null, reduced);
            outcome = SoldierRoster.ENABLED ? motion.apply(actor, partial, reduced) : Outcome.VANILLA_STATE;
            if (observer != null) observer.sample(actor, root(), Stage.AFTER, outcome, reduced);
        }
    }
}
