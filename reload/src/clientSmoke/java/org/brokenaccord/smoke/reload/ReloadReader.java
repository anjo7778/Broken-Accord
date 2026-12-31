package org.brokenaccord.smoke.reload;

import java.lang.reflect.Method;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

/**
 * Read-only view of TaCZ guns, loose ammunition and reload state. Never reloads or edits anything.
 * These names were not checked against the pinned jar. A mismatch must fail the check.
 */
final class ReloadReader {
    private final Method findGun, gunId, magazine, chamber, findAmmo, ammoId;
    private final Method operator, reloadState, stateType, reloading;

    ReloadReader() {
        try {
            String api = "com.tacz.guns.api.";
            Class<?> gun = Class.forName(api + "item.IGun");
            findGun = gun.getMethod("getIGunOrNull", ItemStack.class);
            gunId = gun.getMethod("getGunId", ItemStack.class);
            magazine = gun.getMethod("getCurrentAmmoCount", ItemStack.class);
            chamber = gun.getMethod("hasBulletInBarrel", ItemStack.class);
            Class<?> ammo = Class.forName(api + "item.IAmmo");
            findAmmo = ammo.getMethod("getIAmmoOrNull", ItemStack.class);
            ammoId = ammo.getMethod("getAmmoId", ItemStack.class);
            Class<?> op = Class.forName(api + "entity.IGunOperator");
            operator = op.getMethod("fromLivingEntity", LivingEntity.class);
            reloadState = op.getMethod("getSynReloadState");
            stateType = reloadState.getReturnType().getMethod("getStateType");
            reloading = stateType.getReturnType().getMethod("isReloading");
        } catch (ReflectiveOperationException | LinkageError error) {
            throw new IllegalStateException("TaCZ reload API not resolved, no reload result: " + error, error);
        }
    }

    /** Gun id, or an empty string for ammunition and anything else. */
    String gunId(ItemStack stack) {
        Object gun = stack.isEmpty() ? null : call(findGun, null, stack);
        return gun == null ? "" : String.valueOf(call(gunId, gun, stack));
    }

    /** Loose ammunition id, or an empty string for guns and anything else. */
    String ammoId(ItemStack stack) {
        Object ammo = stack.isEmpty() ? null : call(findAmmo, null, stack);
        return ammo == null ? "" : String.valueOf(call(ammoId, ammo, stack));
    }

    int magazine(ItemStack stack) {
        return ((Number) call(magazine, gun(stack), stack)).intValue();
    }

    int chamber(ItemStack stack) {
        return (Boolean) call(chamber, gun(stack), stack) ? 1 : 0;
    }

    /** TaCZ's own server-side state, so an ammunition change alone cannot pass as a reload. */
    boolean reloading(LivingEntity shooter) {
        return (Boolean) call(reloading, call(stateType, call(reloadState, call(operator, null, shooter))));
    }

    private Object gun(ItemStack stack) {
        Object gun = call(findGun, null, stack);
        if (gun == null) throw new IllegalStateException("Expected a TaCZ gun, found " + stack);
        return gun;
    }

    private static Object call(Method method, Object target, Object... arguments) {
        try {
            return method.invoke(target, arguments);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("TaCZ read failed in " + method.getName(), error);
        }
    }
}
