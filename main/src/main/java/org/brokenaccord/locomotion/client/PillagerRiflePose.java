package org.brokenaccord.locomotion.client;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.item.ItemStack;

/**
 * Lets TaCZ's own default third-person handler pose the arms of a vanilla illager model that holds a TaCZ
 * rifle. TaCZ is optional and reached by reflection. Physical client and render thread only.
 *
 * <p>The renderer that owns the model decides which actors qualify and calls, per actor, {@link #restore()},
 * vanilla {@code setupAnim}, {@link #apply}, the gait, the draw with its layers, then in a finally block the
 * gait's restore followed by {@link #restore()}. Legs are never passed to TaCZ.
 */
public final class PillagerRiflePose {
    private static boolean warned;

    private final Held<ModelPart> held = new Held<>(new PartValues());

    public PillagerRiflePose() {}

    /**
     * Call straight after vanilla {@code setupAnim} for the same actor.
     *
     * @return true if TaCZ posed the arms. Otherwise the model is exactly as vanilla left it.
     */
    public boolean apply(Pillager actor, ModelPart root) {
        restore();
        if (actor == null || root == null || Installed.TACZ == null || !supported(actor)) return false;
        List<ModelPart> parts = parts(root);
        if (parts == null) return false;
        ItemStack stack = actor.getMainHandItem();
        try {
            return Installed.TACZ.pose(stack.getItem(), stack, actor, held, parts);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            // The model is already restored. A handler's out-of-memory or stack overflow is not ours to hide.
            if (failure.getCause() instanceof VirtualMachineError fatal) throw fatal;
            warn(failure);
            return false;
        }
    }

    /** Returns the model to the values it had before {@link #apply}. Safe to call at any time. */
    public void restore() {
        held.restore();
    }

    /** The handler assumes a right-handed actor on foot. Other vanilla arm poses belong to vanilla weapons. */
    private static boolean supported(Pillager actor) {
        return actor.isAlive() && actor.deathTime == 0 && !actor.isPassenger() && !actor.isSwimming()
                && !actor.onClimbable() && actor.getMainArm() == HumanoidArm.RIGHT
                && (actor.getPose() == Pose.STANDING || actor.getPose() == Pose.CROUCHING)
                && actor.getArmPose() == AbstractIllager.IllagerArmPose.NEUTRAL;
    }

    /** Right arm, left arm, body and head, in TaCZ's argument order. Null for an unsupported model. */
    private static List<ModelPart> parts(ModelPart root) {
        for (String name : new String[] {"right_arm", "left_arm", "body", "head", "arms"}) {
            if (!root.hasChild(name)) return null;
        }
        ModelPart right = root.getChild("right_arm"), left = root.getChild("left_arm");
        if (!right.visible || !left.visible || root.getChild("arms").visible
                || !shoulderAt(right, -5) || !shoulderAt(left, 5)) return null;
        return List.of(right, left, root.getChild("body"), root.getChild("head"));
    }

    private static boolean shoulderAt(ModelPart arm, float x) {
        PartPose rest = arm.getInitialPose();
        return Math.abs(rest.x - x) < 0.01 && Math.abs(rest.y - 2) < 0.01 && Math.abs(rest.z) < 0.01;
    }

    /** Once per session, so a TaCZ change shows in the log without flooding it. */
    private static void warn(Throwable failure) {
        if (warned) return;
        warned = true;
        LogUtils.getLogger().warn("TaCZ rifle pose unavailable, keeping vanilla arms", failure);
    }

    /** Resolved once, on the first apply. Holds classes and methods only, never gun data, handlers or actors. */
    private static final class Installed {
        static final Tacz TACZ = find();

        private static Tacz find() {
            ClassLoader loader = PillagerRiflePose.class.getClassLoader();
            Tacz.Types types = name -> Class.forName(name, false, loader);
            try {
                types.find(Tacz.API);
            } catch (ClassNotFoundException absent) {
                return null; // TaCZ is optional.
            } catch (LinkageError broken) {
                warn(broken);
                return null;
            }
            try {
                return Tacz.bind(types, ItemStack.class, ResourceLocation.class, LivingEntity.class, ModelPart.class);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError changed) {
                warn(changed);
                return null;
            }
        }
    }

    /** Every public mutable value of a part. */
    private static final class PartValues implements Held.Access<ModelPart> {
        @Override public void read(ModelPart part, float[] to, int at) {
            to[at] = part.x;
            to[at + 1] = part.y;
            to[at + 2] = part.z;
            to[at + 3] = part.xRot;
            to[at + 4] = part.yRot;
            to[at + 5] = part.zRot;
            to[at + 6] = part.xScale;
            to[at + 7] = part.yScale;
            to[at + 8] = part.zScale;
            to[at + 9] = part.visible ? 1 : 0;
            to[at + 10] = part.skipDraw ? 1 : 0;
        }

        @Override public void write(ModelPart part, float[] from, int at) {
            part.x = from[at];
            part.y = from[at + 1];
            part.z = from[at + 2];
            part.xRot = from[at + 3];
            part.yRot = from[at + 4];
            part.zRot = from[at + 5];
            part.xScale = from[at + 6];
            part.yScale = from[at + 7];
            part.zScale = from[at + 8];
            part.visible = from[at + 9] != 0;
            part.skipDraw = from[at + 10] != 0;
        }
    }

    // The two classes below have no Minecraft types, because the unit test classpath has no game client.

    /** The values to put back. Drops its part references on restore. */
    static final class Held<P> {
        static final int SIZE = 11;

        interface Access<P> {
            void read(P part, float[] to, int at);

            void write(P part, float[] from, int at);
        }

        private final Access<P> access;
        private final float[] now = new float[SIZE];
        private float[] saved = new float[0];
        private List<P> parts = List.of();

        Held(Access<P> access) { this.access = access; }

        void save(List<P> parts) {
            restore();
            if (saved.length < parts.size() * SIZE) saved = new float[parts.size() * SIZE];
            for (int i = 0; i < parts.size(); i++) access.read(parts.get(i), saved, i * SIZE);
            this.parts = parts;
        }

        boolean changed(int part) {
            access.read(parts.get(part), now, 0);
            return !Arrays.equals(now, 0, SIZE, saved, part * SIZE, (part + 1) * SIZE);
        }

        boolean finite() {
            for (P part : parts) {
                access.read(part, now, 0);
                for (float value : now) if (!Float.isFinite(value)) return false;
            }
            return true;
        }

        void restore() {
            for (int i = 0; i < parts.size(); i++) access.write(parts.get(i), saved, i * SIZE);
            parts = List.of();
        }
    }

    /** The TaCZ methods in use. Gun data and handlers are asked for each time, since a reload replaces them. */
    static final class Tacz {
        static final String API = "com.tacz.guns.api.TimelessAPI";
        static final String GUN = "com.tacz.guns.api.item.IGun";
        static final String OPERATOR = "com.tacz.guns.api.entity.IGunOperator";
        static final String MANAGER = "com.tacz.guns.api.client.other.ThirdPersonManager";
        static final String ANIMATION = "com.tacz.guns.api.client.other.IThirdPersonAnimation";

        interface Types {
            Class<?> find(String name) throws ClassNotFoundException;
        }

        private final Class<?> gun, operator, animation;
        private final Method gunId, gunIndex, gunDisplay, handler, aiming, hold, aim;
        private final Getter type = new Getter("getType");
        private final Getter animationName = new Getter("getThirdPersonAnimation");

        private Tacz(Types types, Class<?> stack, Class<?> id, Class<?> actor, Class<?> part)
                throws ReflectiveOperationException {
            Class<?> api = types.find(API);
            gun = types.find(GUN);
            operator = types.find(OPERATOR);
            animation = types.find(ANIMATION);
            gunId = gun.getMethod("getGunId", stack);
            gunIndex = api.getMethod("getCommonGunIndex", id);
            gunDisplay = api.getMethod("getGunDisplay", stack);
            handler = types.find(MANAGER).getMethod("getAnimation", String.class);
            aiming = operator.getMethod("getSynAimingProgress");
            hold = animation.getMethod("animateGunHold", actor, part, part, part, part);
            aim = animation.getMethod("animateGunAim", actor, part, part, part, part, float.class);
        }

        static Tacz bind(Types types, Class<?> stack, Class<?> id, Class<?> actor, Class<?> part)
                throws ReflectiveOperationException {
            return new Tacz(types, stack, id, actor, part);
        }

        /**
         * Poses the parts and leaves their old values in {@code held}. On false or an exception the parts are
         * already back to their old values.
         *
         * @param parts right arm, left arm, body and head
         */
        <P> boolean pose(Object item, Object stack, Object actor, Held<P> held, List<P> parts)
                throws ReflectiveOperationException {
            if (!gun.isInstance(item) || !operator.isInstance(actor)) return false;
            Object poser = defaultRifleHandler(item, stack);
            if (poser == null) return false;
            float progress = (float) aiming.invoke(actor);
            if (!(progress >= 0 && progress <= 1)) return false; // Also rejects NaN.

            boolean posed = false;
            held.save(parts);
            try {
                if (progress > 0) {
                    aim.invoke(poser, actor, parts.get(0), parts.get(1), parts.get(2), parts.get(3), progress);
                } else {
                    hold.invoke(poser, actor, parts.get(0), parts.get(1), parts.get(2), parts.get(3));
                }
                // An empty handler would otherwise be reported as a rifle pose.
                posed = held.changed(0) && held.changed(1) && held.finite();
                return posed;
            } finally {
                if (!posed) held.restore();
            }
        }

        /** Null unless the gun is registered as a rifle and its display selects the default handler. */
        private Object defaultRifleHandler(Object item, Object stack) throws ReflectiveOperationException {
            Object id = gunId.invoke(item, stack);
            if (id == null) return null;
            Object index = ((Optional<?>) gunIndex.invoke(null, id)).orElse(null);
            if (index == null || !"rifle".equals(type.read(index))) return null;
            Object display = ((Optional<?>) gunDisplay.invoke(null, stack)).orElse(null);
            if (display == null || !(animationName.read(display) instanceof String name)) return null;
            Object selected = handler.invoke(null, name);
            return animation.isInstance(selected) && selected == handler.invoke(null, "default") ? selected : null;
        }
    }

    /** A no-argument method looked up once per class, for TaCZ types that are only known from their instances. */
    static final class Getter extends ClassValue<Method> {
        private final String name;

        Getter(String name) { this.name = name; }

        @Override protected Method computeValue(Class<?> type) {
            try {
                return type.getMethod(name);
            } catch (NoSuchMethodException changed) {
                throw new IllegalStateException("No " + name + " on " + type.getName(), changed);
            }
        }

        Object read(Object owner) throws ReflectiveOperationException {
            return get(owner.getClass()).invoke(owner);
        }
    }
}
