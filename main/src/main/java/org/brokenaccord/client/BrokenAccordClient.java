package org.brokenaccord.client;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.SoldierRoster;
import org.brokenaccord.client.ui.BattleUi;

/** Physical client only. The common entry point also runs in the headless GameTest harness. */
@Mod(value = "brokenaccord", dist = Dist.CLIENT)
public final class BrokenAccordClient {
    public BrokenAccordClient(IEventBus modBus) {
        BattleUi.install(modBus);
        NeoForge.EVENT_BUS.addListener(BrokenAccordClient::beforeLayer);
        boolean vanillaControl = Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.fieldVanilla");
        if (SoldierRoster.SKINS && !vanillaControl)
            modBus.addListener(org.brokenaccord.client.soldiers.SoldierLook::register);
        if (SoldierRoster.PUBLISH && !vanillaControl) modBus.addListener(RiflemanRenderer::register);
    }

    // Rendering only. No global HUD flag, input handler or inventory mutation to unwind.
    private static void beforeLayer(RenderGuiLayerEvent.Pre event) {
        if (!VanillaGuiLayers.HOTBAR.equals(event.getName())) return;
        var mc = Minecraft.getInstance();
        var server = mc.getSingleplayerServer();
        var player = mc.player;
        if (server == null || !server.isRunning() || server.isPublished() || mc.level == null
                || player == null || player.level() != mc.level || player.isRemoved()
                || !player.isAlive() || player.isCreative() || player.isSpectator()) return;
        var view = BattleUi.shownView();
        if (view.stage() == BattleMenu.Stage.ACTIVE && view.objective() != null && !view.spectatorCamera()
                && (view.role() == BattleMenu.Role.NATO || view.role() == BattleMenu.Role.EDC)
                && mc.level.dimension().location().toString().equals(view.dimension()))
            event.setCanceled(true);
    }
}
