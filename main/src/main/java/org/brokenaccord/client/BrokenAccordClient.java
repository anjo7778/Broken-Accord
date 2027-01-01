package org.brokenaccord.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import org.brokenaccord.SoldierRoster;
import org.brokenaccord.client.ui.BattleUi;

/** Physical client only. The common entry point also runs in the headless GameTest harness. */
@Mod(value = "brokenaccord", dist = Dist.CLIENT)
public final class BrokenAccordClient {
    public BrokenAccordClient(IEventBus modBus) {
        BattleUi.install(modBus);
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
}
