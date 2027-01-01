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
    }

    public interface LookProbe {
        void texture(Pillager actor, ResourceLocation texture, boolean custom);
        void reset(Pillager actor, boolean restored);
    }

    private static LookProbe looks;
    public static void observeLooks(LookProbe probe) {
        if (!SoldierRoster.SKINS || !Boolean.getBoolean("brokenaccord.clientSmoke"))
            throw new IllegalStateException("No appearance observer");
        looks = probe;
    }

    static final boolean HD1 = "hd1".equals(System.getProperty("brokenaccord.soldierDetail"));
    static final boolean PAIRED = HD1 || "control".equals(System.getProperty("brokenaccord.soldierDetail"));

    @FunctionalInterface
    public interface DetailProbe {
        /** Completed renderer calls only. Hosts count distinct live identities separately from additional passes. */
        void completed(Pillager actor, SoldierRoster.Member member, SoldierDetail detail, boolean changed, double distanceSq,
                       boolean live, Outcome gait, boolean riflePose, ResourceLocation texture);
    }

    private static DetailProbe probe;
    private static int rendererGeneration;
    private final int[] bakes = new int[3];

    public static int[] detailBakes() {
        var current = paired.get();
        if (current == null) throw new IllegalStateException("No detail renderer");
        return new int[]{rendererGeneration, current.bakes[0], current.bakes[1], current.bakes[2]};
    }
    private static java.lang.ref.WeakReference<RiflemanRenderer> paired = new java.lang.ref.WeakReference<>(null);
    private final PillagerLocomotion.History history = PAIRED ? new PillagerLocomotion.History() : null;
    private final EnumMap<Faction, StrideModel> distant = new EnumMap<>(Faction.class);
    private final java.util.IdentityHashMap<Pillager, Selection> selected = new java.util.IdentityHashMap<>();

    public static void observeDetail(DetailProbe next) {
        if (!PAIRED || !Boolean.getBoolean("brokenaccord.clientSmoke")) throw new IllegalStateException("No paired trial");
        probe = next;
    }

    public static int retainedDetail() {
        var renderer = paired.get();
        return renderer == null ? 0 : renderer.selected.size();
    }

    private static final class Selection {
        final java.util.UUID uuid;
        final SoldierRoster.Member identity;
        SoldierDetail last;
        double distanceSq;

        Selection(Pillager actor, SoldierRoster.Member member) {
            uuid = actor.getUUID();
            identity = member;
        }

        boolean matches(Pillager actor, SoldierRoster.Member member) {
            return member != null && uuid.equals(actor.getUUID()) && identity.id() == member.id()
                    && identity.match() == member.match() && identity.generation() == member.generation()
                    && identity.faction() == member.faction();
        }
    }

    static void cleanDetail(net.neoforged.neoforge.client.event.ClientTickEvent.Post event) {
        var renderer = paired.get();
        if (renderer == null || renderer.selected.isEmpty()) return;
        var mc = Minecraft.getInstance();
        var local = mc.getSingleplayerServer();
        if (mc.level == null || local == null) renderer.selected.clear();
        else renderer.selected.entrySet().removeIf(e -> {
            Pillager actor = e.getKey();
            return actor.level() != mc.level || mc.level.getEntity(actor.getId()) != actor
                    || !e.getValue().matches(actor, SoldierRoster.appearanceMember(local, actor));
        });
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
        gaitOnly = SoldierRoster.SKINS || !SoldierRoster.ENABLED ? null
                : new StrideModel(context.bakeLayer(ModelLayers.PILLAGER), null, null, history);
        if (PAIRED) rendererGeneration++;
        if (HD1) {
            for (var look : org.brokenaccord.client.soldiers.hd1.SoldierLook.values()) {
                models.put(look.faction(), new StrideModel(look.bake(context), look.texture(), SoldierDetail.NEAR, history));
                bakes[SoldierDetail.NEAR.ordinal()]++;
                distant.put(look.faction(), new StrideModel(look.bakeFar(context), look.texture(), SoldierDetail.FAR, history));
                bakes[SoldierDetail.FAR.ordinal()]++;
            }
        } else if (SoldierRoster.SKINS) {
            for (var look : SoldierLook.values()) {
                models.put(look.faction(), new StrideModel(look.bake(context), look.texture(), SoldierDetail.CONTROL, history));
                if (PAIRED) bakes[SoldierDetail.CONTROL.ordinal()]++;
            }
        }
        if (PAIRED) paired = new java.lang.ref.WeakReference<>(this);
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

    private static SoldierRoster.Member member(Pillager actor) {
        var mc = Minecraft.getInstance();
        return actor.level() == mc.level ? SoldierRoster.appearanceMember(mc.getSingleplayerServer(), actor) : null;
    }

    private StrideModel select(Pillager actor, SoldierRoster.Member member) {
        if (!SoldierRoster.SKINS) return gaitOnly != null && owned(actor) ? gaitOnly : null;
        if (member == null) return null;
        Faction side = switch (member.faction()) {
            case NATO -> Faction.NATO;
            case EDC -> Faction.EDC;
            default -> null;
        };
        if (side == null) return null;
        if (!PAIRED) return models.get(side);
        Selection state = selected.get(actor);
        if (state == null || !state.matches(actor, member)) {
            state = new Selection(actor, member);
            selected.put(actor, state);
        }
        state.distanceSq = entityRenderDispatcher.distanceToSqr(actor);
        if (!Double.isFinite(state.distanceSq) || state.distanceSq < 0.0)
            throw new IllegalStateException("Missing camera distance");
        if (!HD1) return models.get(side);
        // Preserve the final confirmed shape through the visible death. A body can also be first seen here.
        var detail = (member.fallen() || !actor.isAlive()) && state.last != null
                ? state.last : SoldierDetail.choose(state.last, state.distanceSq);
        return detail == SoldierDetail.FAR ? distant.get(side) : models.get(side);
    }

    @Override protected void renderNameTag(Pillager actor, Component text, PoseStack poses,
                                            MultiBufferSource buffers, int light, float partial) {
        Minecraft mc = Minecraft.getInstance();
        var viewer = mc.player;
        var server = mc.getSingleplayerServer();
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
        if (names != null && point != null)
            names.label(actor, viewer.getUUID(), viewer.getId(), viewing, subject,
                    actor.getPosition(partial).add(point).add(0, 0.5, 0), partial, outcome);
    }

    @Override public ResourceLocation getTextureLocation(Pillager actor) {
        // Supply a custom atlas only when the matching baked model is actually in use.
        StrideModel stride = drawing == actor && model instanceof StrideModel active ? active : null;
        boolean custom = stride != null && stride.texture != null;
        if (custom) stride.textured = true;
        ResourceLocation texture = custom ? stride.texture : super.getTextureLocation(actor);
        if (looks != null) looks.texture(actor, texture, custom);
        return texture;
    }

    @Override public void render(Pillager actor, float yaw, float partial, PoseStack poses,
                                 MultiBufferSource buffers, int light) {
        var previous = model;
        boolean eligible = previous == original && drawing == null;
        var member = eligible && SoldierRoster.SKINS ? member(actor) : null;
        var stride = eligible ? select(actor, member) : null;
        if (stride == null) {
            if (previous instanceof StrideModel) model = original;
            try {
                super.render(actor, yaw, partial, poses, buffers, light);
                if (observer != null) observer.sample(actor, model.root(), Stage.VANILLA,
                        previous == original ? Outcome.NOT_SOLDIER : Outcome.UNSUPPORTED_MODEL, BattleUi.reducedMotion());
            } finally {
                model = previous;
                if (looks != null && previous == original) looks.reset(actor, model == original && drawing == null);
            }
            return;
        }
        drawing = actor;
        model = stride;
        stride.partial = partial;
        stride.outcome = null;
        stride.sampled = false;
        stride.textured = false;
        stride.held = false;
        stride.observed = observer == null ? null : actor;
        try {
            super.render(actor, yaw, partial, poses, buffers, light);
        } finally {
            drawing = null;
            stride.observed = null;
            model = previous;
            try {
                stride.motion.restore();
                if (observer != null) observer.sample(actor, stride.root(), Stage.RESTORED, stride.outcome, stride.reduced);
            } finally {
                stride.rifle.restore();
                if (looks != null) looks.reset(actor, model == original && drawing == null);
                if (observer != null && stride.sampled)
                    observer.weapon(actor, stride.root(), WeaponStage.RETURNED, stride.held);
            }
        }
        if (PAIRED && member != null && stride.sampled && stride.textured && !actor.isInvisible() && !actor.isRemoved()) {
            var state = selected.get(actor);
            if (state == null || !state.matches(actor, member)) return;
            boolean live = !member.fallen() && actor.isAlive() && actor.level().getEntity(actor.getId()) == actor;
            boolean changed = live && state.last != null && state.last != stride.detail;
            state.last = stride.detail;
            if (probe != null) probe.completed(actor, member, stride.detail, changed, state.distanceSq,
                    live, stride.outcome, stride.held, stride.texture);
        }
    }

    private static final class StrideModel extends IllagerModel<Pillager> {
        final PillagerLocomotion motion;
        final PillagerRiflePose rifle = new PillagerRiflePose();
        boolean sampled, held;
        Pillager observed;
        float partial;
        boolean reduced;
        Outcome outcome;

        final ResourceLocation texture;
        final SoldierDetail detail;
        boolean textured;

        StrideModel(ModelPart root, ResourceLocation texture, SoldierDetail detail, PillagerLocomotion.History history) {
            super(root);
            this.texture = texture;
            this.detail = detail;
            motion = PAIRED ? new PillagerLocomotion(this, RiflemanRenderer::owned, history)
                    : new PillagerLocomotion(this, RiflemanRenderer::owned);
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
