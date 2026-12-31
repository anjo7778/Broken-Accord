package org.brokenaccord.smoke.gunplay;

import java.lang.reflect.Method;
import java.util.Arrays;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

/** Share the gunplay trial's actual mouse callback and read-only TaCZ stack reader. */
public final class MovementRifle {
    private final WeaponInput sight = new WeaponInput();
    private final WeaponInput trigger = new WeaponInput();
    private final TaczReader reader = new TaczReader();
    private final Method progress;
    private final KeyMapping shoot;

    public MovementRifle(Minecraft mc) {
        try {
            progress = Class.forName("com.tacz.guns.api.entity.IGunOperator").getMethod("getSynAimingProgress");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Missing TaCZ aim observation", e);
        }
        shoot = Arrays.stream(mc.options.keyMappings).filter(k -> k.getName().equals("key.tacz.shoot.desc"))
                .findFirst().orElseThrow();
        if (shoot.getDefaultKey().getValue() != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || mc.options.keyUse.getDefaultKey().getValue() != GLFW.GLFW_MOUSE_BUTTON_RIGHT)
            throw new IllegalStateException("Unexpected mouse layout");
    }

    public int rounds(ItemStack held) {
        if (held.getCount() != 1 || !"tacz:m4a1".equals(reader.gunId(held)) || !"SEMI".equals(reader.fireMode(held)))
            throw new IllegalStateException("Lost issued semi-auto M4A1");
        return reader.rounds(held);
    }

    public float aim(LivingEntity holder) {
        try {
            return ((Number) progress.invoke(holder)).floatValue();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot measure TaCZ aim", e);
        }
    }

    public void sight(Minecraft mc, boolean down) {
        if (down) sight.press(mc, mc.options.keyUse);
        else sight.release(mc);
    }

    public void fire(Minecraft mc, boolean down) {
        if (down) trigger.press(mc, shoot);
        else trigger.release(mc);
    }

    public void release(Minecraft mc) {
        try { trigger.release(mc); }
        finally { sight.release(mc); }
    }
}
