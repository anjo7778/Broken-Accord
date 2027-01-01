package org.brokenaccord.client;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.PlayerGunPack;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.PlayerKitStore;
import org.brokenaccord.client.ui.BattleUi;

/** Menu preferences only. Issuance and final availability checks belong to the server. */
public final class PlayerLoadouts {
    private PlayerLoadouts() {}

    private static boolean rifles() {
        if (!ModList.get().isLoaded("tacz")) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return true; // Home has no world registries. Verify at deployment.
        var view = BattleUi.shownView();
        return view.ready() && view.rifleKits();
    }

    // Home can be open before a world's common pack is available. Check it again on deployment.
    private static PlayerKit available(PlayerKit kit) {
        return kit == null || Minecraft.getInstance().level == null ? kit : PlayerGunPack.effective(kit);
    }

    public static PlayerKit saved(Role role) {
        return available(PlayerKit.resolve(role, PlayerKitStore.local().snapshot().get(role), rifles()));
    }

    public static PlayerKit defaults(Role role) {
        return available(PlayerKit.resolve(role, null, rifles()));
    }

    public static List<PlayerKit> choices(Role role) {
        if (role != Role.NATO && QuickPlayClient.active()) return List.of();
        return PlayerKit.choices(role, rifles()).stream().filter(kit -> available(kit) == kit).toList();
    }

    public static boolean save(Role role, PlayerKit kit) {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread() || BattleClient.pending() || kit == null || !choices(role).contains(kit)) return false;
        if (mc.level != null) {
            var server = mc.getSingleplayerServer();
            if (server == null || server.isPublished() || mc.player == null || mc.player.isSpectator()
                    || BattleUi.shownView().role() == Role.SPECTATE) return false;
        }
        return PlayerKitStore.local().save(role, kit);
    }
}
