package org.brokenaccord;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;

/** Check the loaded common pack, without a compile dependency or retaining any pack after reload. */
public final class PlayerGunPack {
    private PlayerGunPack() {}

    public static PlayerKit effective(PlayerKit kit) {
        if (kit == null || kit == PlayerKit.BOW || supports(kit)) return kit;
        // A missing optional model must not overwrite a saved preference or cross faction.
        var role = PlayerKit.choices(BattleMenu.Role.NATO, true).contains(kit)
                ? BattleMenu.Role.NATO : BattleMenu.Role.EDC;
        return PlayerKit.choices(role, true).stream().filter(PlayerGunPack::supports)
                .findFirst().orElse(PlayerKit.BOW);
    }

    static boolean supports(PlayerKit kit) {
        if (kit == PlayerKit.BOW) return true;
        Access access = Holder.API;
        if (access == null) return false;
        try {
            return access.supports(kit);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // Reload can leave a gun or its ammunition temporarily unavailable.
            return false;
        }
    }

    private static final class Holder {
        static final Access API = find();
        private static Access find() {
            if (!ModList.get().isLoaded("tacz")) return null;
            try {
                return new Access();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                BrokenAccord.LOG.warn("Could not check TaCZ player weapons", error);
                return null;
            }
        }
    }

    private static final class Access {
        private final Method gun, ammo, data, caliber, magazine, bolt, modes;

        Access() throws ReflectiveOperationException {
            Class<?> api = Class.forName("com.tacz.guns.api.TimelessAPI");
            gun = api.getMethod("getCommonGunIndex", ResourceLocation.class);
            ammo = api.getMethod("getCommonAmmoIndex", ResourceLocation.class);
            data = Class.forName("com.tacz.guns.resource.index.CommonGunIndex").getMethod("getGunData");
            Class<?> spec = data.getReturnType();
            caliber = spec.getMethod("getAmmoId");
            magazine = spec.getMethod("getAmmoAmount");
            bolt = spec.getMethod("getBolt");
            modes = spec.getMethod("getFireModeSet");
        }

        boolean supports(PlayerKit kit) throws ReflectiveOperationException {
            var id = ResourceLocation.fromNamespaceAndPath("tacz", kit.gunPath);
            var rounds = ResourceLocation.fromNamespaceAndPath("tacz", kit.ammoPath);
            Optional<?> index = (Optional<?>) gun.invoke(null, id);
            if (index.isEmpty() || ((Optional<?>) ammo.invoke(null, rounds)).isEmpty()) return false;
            Object spec = data.invoke(index.get());
            // The issued load uses one chambered round and 29 in the magazine.
            return rounds.equals(caliber.invoke(spec)) && Integer.valueOf(30).equals(magazine.invoke(spec))
                    && bolt.invoke(spec) instanceof Enum<?> type && type.name().equals("CLOSED_BOLT")
                    && modes.invoke(spec) instanceof List<?> allowed
                    && allowed.stream().anyMatch(value -> value instanceof Enum<?> mode && mode.name().equals("SEMI"));
        }
    }
}
