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
        if (SoldierRoster.SKINS && !vanillaControl)
            modBus.addListener(org.brokenaccord.client.soldiers.SoldierLook::register);
        if (SoldierRoster.PUBLISH && !vanillaControl) modBus.addListener(RiflemanRenderer::register);
    }
}
