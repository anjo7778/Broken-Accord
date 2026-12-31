package org.brokenaccord;

import java.util.Arrays;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.monster.AbstractIllager;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.item.ItemStack;

/** Only for the hosted TaCZ-only comparison. No animation registration or actor state writes. */
final class HostedRifleHold {
    private record Part(float x, float y, float z, float pitch, float yaw, float roll) {
        Part(ModelPart p) { this(p.x, p.y, p.z, p.xRot, p.yRot, p.zRot); }

        void restore(ModelPart p) {
            p.x = x;
            p.y = y;
            p.z = z;
            p.xRot = pitch;
            p.yRot = yaw;
            p.zRot = roll;
        }

        boolean finite() {
            return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z)
                    && Float.isFinite(pitch) && Float.isFinite(yaw) && Float.isFinite(roll);
        }
    }

    private final ModelPart[] parts;
    private final Part[] original;
    private final Pillager actor;
    private final int sequence;
    private final boolean control;

    private Part[] read() {
        return Arrays.stream(parts).map(Part::new).toArray(Part[]::new);
    }

    HostedRifleHold(Pillager actor, ModelPart root, int sequence, boolean control) {
        this.actor = actor;
        this.sequence = sequence;
        this.control = control;
        parts = new ModelPart[] {root.getChild("right_arm"), root.getChild("left_arm"),
                root.getChild("body"), root.getChild("head")};
        original = read();
    }

    boolean apply() {
        if (!"rifle".equals(System.getenv("BA_GAIT_LOADOUT")) || !Boolean.getBoolean("brokenaccord.clientSmoke")
                || Minecraft.getInstance().isPaused() || actor.getMainArm() != HumanoidArm.RIGHT
                || actor.getPose() != Pose.STANDING || !actor.isAlive() || actor.isPassenger() || actor.isSwimming()
                || actor.onClimbable() || actor.getArmPose() != AbstractIllager.IllagerArmPose.NEUTRAL) return false;
        try {
            // Mirror TaCZ's third-person selection using its actual display, not a weapon-name guess.
            var api = Class.forName("com.tacz.guns.api.TimelessAPI");
            var manager = Class.forName("com.tacz.guns.api.client.other.ThirdPersonManager");
            var animation = Class.forName("com.tacz.guns.api.client.other.IThirdPersonAnimation");
            var operator = Class.forName("com.tacz.guns.api.entity.IGunOperator");
            Object display = ((Optional<?>) api.getMethod("getGunDisplay", ItemStack.class)
                    .invoke(null, actor.getMainHandItem())).orElseThrow();
            String name = (String) display.getClass().getMethod("getThirdPersonAnimation").invoke(display);
            var get = manager.getMethod("getAnimation", String.class);
            Object handler = get.invoke(null, name);
            float progress = (float) operator.getMethod("getSynAimingProgress").invoke(actor);
            if (!animation.isInstance(handler) || handler != get.invoke(null, "default")
                    || !Float.isFinite(progress) || progress < 0 || progress > 1) return false;
            if (!control) {
                Class<ModelPart> part = ModelPart.class;
                if (progress > 0) {
                    animation.getMethod("animateGunAim", LivingEntity.class, part, part, part, part, float.class)
                            .invoke(handler, actor, parts[0], parts[1], parts[2], parts[3], progress);
                } else {
                    animation.getMethod("animateGunHold", LivingEntity.class, part, part, part, part)
                            .invoke(handler, actor, parts[0], parts[1], parts[2], parts[3]);
                }
            }
            Part[] after = read();
            boolean right = !original[0].equals(after[0]);
            boolean left = !original[1].equals(after[1]);
            boolean valid = right == !control && left == !control && original[2].equals(after[2])
                    && original[3].equals(after[3]) && Arrays.stream(after).allMatch(Part::finite);
            BrokenAccord.LOG.info("BA_CLIENT AIM HOLD seq={} uuid={} control={} mode={} progress={} display={} defaultHandler=true pitchBefore={},{} pitchAfter={},{} rightChanged={} leftChanged={} valid={}",
                    sequence, actor.getUUID(), control, control ? "OFF" : progress > 0 ? "AIM" : "HOLD",
                    progress, name, original[0].pitch(), original[1].pitch(), after[0].pitch(), after[1].pitch(),
                    right, left, valid);
            return valid;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            BrokenAccord.LOG.warn("BA_CLIENT AIM UNAVAILABLE seq={} type={}", sequence, failure.getClass().getSimpleName());
            return false;
        }
    }

    boolean restore() {
        boolean untouched = !control || Arrays.equals(original, read());
        for (int i = 0; i < parts.length; i++) original[i].restore(parts[i]);
        boolean ok = untouched && Arrays.equals(original, read());
        BrokenAccord.LOG.info("BA_CLIENT AIM RETURN seq={} uuid={} control={} restored={}", sequence, actor.getUUID(), control, ok);
        return ok;
    }
}
