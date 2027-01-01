package org.brokenaccord.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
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
        NeoForge.EVENT_BUS.addListener(BrokenAccordClient::replacement);
        NeoForge.EVENT_BUS.addListener(BrokenAccordClient::logout);
        boolean vanillaControl = Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.fieldVanilla");
        if (RiflemanRenderer.PAIRED) {
            if (vanillaControl || !SoldierRoster.SKINS || !SoldierRoster.ENABLED || !Boolean.getBoolean("brokenaccord.clientSmoke")
                    || !"true".equals(System.getenv("GITHUB_ACTIONS"))
                    || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                    || !"true".equals(System.getenv("BA_ISOLATED_SCENE")))
                throw new IllegalStateException("Detail comparison requires the isolated hosted skins and gait trial");
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(RiflemanRenderer::cleanDetail);
        }
        if (SoldierRoster.SKINS && !vanillaControl) {
            if (RiflemanRenderer.HD1)
                modBus.addListener(org.brokenaccord.client.soldiers.hd1.SoldierLook::register);
            else modBus.addListener(org.brokenaccord.client.soldiers.SoldierLook::register);
        }
        if (SoldierRoster.PUBLISH && !vanillaControl) modBus.addListener(RiflemanRenderer::register);
    }

    // The feed invalidates its view while it reads the new character. Bridge only the
    // actual local death replacement, never another login or a dimension transition.
    private static java.lang.ref.WeakReference<net.minecraft.client.player.LocalPlayer> arriving =
            new java.lang.ref.WeakReference<>(null);
    private static long expires;
    private static BattleMenu.View previous;

    private static boolean deployed(BattleMenu.View view, net.minecraft.client.player.LocalPlayer player) {
        return view.stage() == BattleMenu.Stage.ACTIVE && view.objective() != null && !view.spectatorCamera()
                && (view.role() == BattleMenu.Role.NATO || view.role() == BattleMenu.Role.EDC)
                && player.level().dimension().location().toString().equals(view.dimension());
    }

    private static void replacement(ClientPlayerNetworkEvent.Clone event) {
        arriving.clear();
        previous = null;
        var old = event.getOldPlayer();
        var next = event.getNewPlayer();
        var view = BattleUi.shownView();
        if (!old.isDeadOrDying() || old.level() != next.level() || !old.getUUID().equals(next.getUUID())
                || !deployed(view, old)) return;
        arriving = new java.lang.ref.WeakReference<>(next);
        previous = view;
        expires = net.minecraft.Util.getMillis() + 1000;
    }

    private static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        arriving.clear();
        previous = null;
    }

    // Rendering only. No global HUD flag, input handler or inventory mutation to unwind.
    private static void beforeLayer(RenderGuiLayerEvent.Pre event) {
        if (!VanillaGuiLayers.HOTBAR.equals(event.getName())) return;
        var mc = net.minecraft.client.Minecraft.getInstance();
        var server = mc.getSingleplayerServer();
        var player = mc.player;
        if (server == null || !server.isRunning() || server.isPublished() || mc.level == null
                || player == null || player.level() != mc.level || player.isRemoved()
                || !player.isAlive() || player.isCreative() || player.isSpectator()) return;
        var view = BattleUi.shownView();
        if (previous != null && (player != arriving.get() || net.minecraft.Util.getMillis() >= expires
                || view != previous && view.ready())) {
            arriving.clear();
            previous = null;
        }
        if (deployed(view, player) || !view.ready() && previous != null) event.setCanceled(true);
    }
}
