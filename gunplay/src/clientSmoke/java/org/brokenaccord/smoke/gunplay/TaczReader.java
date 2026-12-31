package org.brokenaccord.smoke.gunplay;

import java.lang.reflect.Method;
import net.minecraft.world.item.ItemStack;

/**
 * Read-only view of a TaCZ gun stack. Never fires, draws, reloads or edits a gun.
 * These names were not checked against the pinned jar. A mismatch must fail the check.
 */
final class TaczReader {
    private final Method find, id, ammo, barrel, mode;

    TaczReader() {
        try {
            Class<?> gun = Class.forName("com.tacz.guns.api.item.IGun");
            find = gun.getMethod("getIGunOrNull", ItemStack.class);
            id = gun.getMethod("getGunId", ItemStack.class);
            ammo = gun.getMethod("getCurrentAmmoCount", ItemStack.class);
            barrel = gun.getMethod("hasBulletInBarrel", ItemStack.class);
            mode = gun.getMethod("getFireMode", ItemStack.class);
        } catch (ReflectiveOperationException | LinkageError error) {
            throw new IllegalStateException("TaCZ gun API not resolved, no firing result: " + error, error);
        }
    }

    /** Gun id, or an empty string for ammunition and anything else. */
    String gunId(ItemStack stack) {
        Object gun = stack.isEmpty() ? null : call(find, null, stack);
        return gun == null ? "" : String.valueOf(call(id, gun, stack));
    }

    /** Magazine plus chamber, so a different bolt type cannot hide a spent round. */
    int rounds(ItemStack stack) {
        Object gun = gun(stack);
        return ((Number) call(ammo, gun, stack)).intValue() + ((Boolean) call(barrel, gun, stack) ? 1 : 0);
    }

    String fireMode(ItemStack stack) {
        return String.valueOf(call(mode, gun(stack), stack));
    }

    private Object gun(ItemStack stack) {
        Object gun = call(find, null, stack);
        if (gun == null) throw new IllegalStateException("Expected a TaCZ gun, found " + stack);
        return gun;
    }

    private static Object call(Method method, Object target, ItemStack stack) {
        try {
            return method.invoke(target, stack);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("TaCZ read failed in " + method.getName(), error);
        }
    }
}
