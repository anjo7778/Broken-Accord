package org.brokenaccord.integration;

import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import org.brokenaccord.client.ui.BattleTitleScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Startup evidence only. The two providers must never share this client. */
@EventBusSubscriber(modid = "brokenaccord", value = Dist.CLIENT)
public final class ProviderStartup {
    private static int ticks, title;
    private static boolean done;

    private static String version(String id) {
        return ModList.get().getModContainerById(id).orElseThrow().getModInfo().getVersion().toString()
                .replaceAll("[^A-Za-z0-9._+-]", "_");
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (done || !Boolean.getBoolean("brokenaccord.providerAudit")) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null || mc.player != null || mc.getSingleplayerServer() != null) {
            done = true;
            System.out.println("BA_PROVIDER FAIL client_state");
            mc.stop();
            return;
        }
        if (++ticks > 2400) {
            done = true;
            System.out.println("BA_PROVIDER FAIL " + (mc.getOverlay() != null ? "overlay_timeout" : "title_timeout"));
            mc.stop();
            return;
        }
        // BattleUi replaces the vanilla title in a fresh default profile.
        if (!(mc.screen instanceof BattleTitleScreen) || mc.getOverlay() != null) {
            title = 0;
            return;
        }
        if (++title < 20) return;
        done = true;
        try {
            ModList mods = ModList.get();
            boolean isolated = mc.gameDirectory.toPath().toRealPath()
                    .equals(Path.of(System.getenv("BA_PROVIDER_HOME")).toRealPath());
            if (!isolated || mods.isLoaded("activeragdoll") || mods.isLoaded("brokenaccord_trauma")
                    || mods.isLoaded("brokenaccord_performance") || !mods.isLoaded("brokenaccord")
                    || !mods.isLoaded("tacz") || !mods.isLoaded("ragdollified")) {
                System.out.println("BA_PROVIDER FAIL profile");
                return;
            }
            System.out.println("BA_PROVIDER TITLE ticks=20 main=" + version("brokenaccord")
                    + " tacz=" + version("tacz") + " ragdollified=" + version("ragdollified")
                    + " gore=false trauma=false world=false");
        } catch (IOException ex) {
            System.out.println("BA_PROVIDER FAIL home");
        } finally {
            mc.stop();
        }
    }
}
