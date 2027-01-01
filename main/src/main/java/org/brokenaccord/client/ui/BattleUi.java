package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Stage;

/**
 * Screen factory and the single connection point. Nothing here registers itself.
 * The main worker calls {@link #install} once from a client-only entry point.
 */
public final class BattleUi {
    private BattleUi() {}

    /** Only the two hosted detail profiles share a world seed. */
    static long demoSeed() {
        String variant = System.getProperty("brokenaccord.soldierDetail");
        if (("control".equals(variant) || "hd1".equals(variant))
                && variant.equals(System.getenv("BA_SOLDIER_DETAIL"))
                && Boolean.getBoolean("brokenaccord.clientSmoke")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && "true".equals(System.getenv("BA_GAIT"))
                && "rifle".equals(System.getenv("BA_GAIT_LOADOUT"))
                && "with-gait".equals(System.getenv("BA_SOLDIER_SKINS"))) return 2026123101L;
        return net.minecraft.world.level.levelgen.WorldOptions.randomSeed();
    }

    static final KeyMapping MENU_KEY = new KeyMapping("key.brokenaccord.battle_menu",
            InputConstants.KEY_B, KeyMapping.CATEGORY_MISC);

    private static boolean installed;
    private static boolean standardTitle;
    /** The player chose a world from the Broken Accord flow and it has not loaded yet. */
    private static boolean waitingForWorld;
    private static boolean openSetup;

    public static void install(IEventBus modBus) {
        if (installed) return;
        installed = true;
        BattleOptions.load();
        modBus.addListener(BattleUi::registerKeys);
        modBus.addListener(BattleUi::registerLayers);
        NeoForge.EVENT_BUS.addListener(BattleUi::screenOpening);
        NeoForge.EVENT_BUS.addListener(BattleUi::screenReady);
        NeoForge.EVENT_BUS.addListener(BattleUi::loggedIn);
        NeoForge.EVENT_BUS.addListener(BattleUi::loggedOut);
        NeoForge.EVENT_BUS.addListener(BattleUi::clientTick);
    }

    /** For a scripted client check. Normal play uses {@link BattleGateway#LIVE}. */
    public static void connect(BattleGateway gateway) { BattleFeed.connect(gateway); }

    /** Live presentation setting for the physical client's soldier renderer. */
    public static boolean reducedMotion() { return BattleOptions.reducedMotion; }

    /** The immutable view shared by the local screens and HUD. Does not request a new server read. */
    public static org.brokenaccord.BattleMenu.View shownView() { return BattleFeed.view(); }

    public static Screen title() { return new BattleTitleScreen(); }
    public static Screen setup(Screen parent) { return new BattleSetupScreen(parent); }

    /** The screen that matches the latest view. Opening it never submits anything. */
    public static Screen current(Screen parent) {
        return switch (BattleFeed.view().stage()) {
            case ACTIVE -> new BattlePauseScreen(parent);
            case RESULT -> new BattleResultScreen(parent, Role.NONE);
            case SETUP, UNAVAILABLE -> setup(parent);
        };
    }

    static Screen join(Screen parent) {
        return BattleFeed.view().stage() == Stage.ACTIVE ? new BattleDeployScreen(parent) : setup(parent);
    }

    static void waitForWorld() { waitingForWorld = true; }
    static void cancelWaiting() { waitingForWorld = false; }

    static void showStandardTitle() {
        standardTitle = true;
        Minecraft.getInstance().setScreen(new TitleScreen());
    }

    private static void registerKeys(RegisterKeyMappingsEvent event) { event.register(MENU_KEY); }

    private static void registerLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.BOSS_OVERLAY,
                ResourceLocation.fromNamespaceAndPath("brokenaccord", "battle_hud"), BattleHud::render);
    }

    private static void screenOpening(ScreenEvent.Opening event) {
        // Exact class only, so another mod's own title screen is left alone.
        Screen next = event.getNewScreen();
        if (next != null && next.getClass() == TitleScreen.class && BattleOptions.replaceTitle && !standardTitle)
            event.setNewScreen(new BattleTitleScreen());
    }

    private static void screenReady(ScreenEvent.Init.Post event) {
        Screen screen = event.getScreen();
        if (screen instanceof TitleScreen) {
            // A failed world load can land here. Do not open setup in some later world.
            cancelWaiting();
            event.addListener(Button.builder(BattleTheme.text("title.return", "Broken Accord"), button -> {
                standardTitle = false;
                Minecraft.getInstance().setScreen(new BattleTitleScreen());
            }).bounds(6, 6, 110, 20).build());
        } else if (screen instanceof PauseScreen && Minecraft.getInstance().hasSingleplayerServer()
                && event.getListenersList().stream().anyMatch(Button.class::isInstance)) {
            // The F3+Escape pause has no buttons and stays clear.
            event.addListener(Button.builder(BattleTheme.text("pause.open", "Broken Accord"),
                    button -> Minecraft.getInstance().setScreen(current(screen))).bounds(6, 6, 110, 20).build());
        }
    }

    private static void loggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        openSetup = waitingForWorld && Minecraft.getInstance().hasSingleplayerServer();
        waitingForWorld = false;
    }

    private static void loggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        // Also fires while the next world loads, so the pending world choice is kept.
        openSetup = false;
        BattleHud.clear();
    }

    private static void clientTick(ClientTickEvent.Post event) {
        BattleHud.tick();
        Minecraft mc = Minecraft.getInstance();
        boolean pressed = false;
        while (MENU_KEY.consumeClick()) pressed = true;
        if (mc.player == null || mc.screen != null || !mc.hasSingleplayerServer()) return;
        if (openSetup) {
            openSetup = false;
            mc.setScreen(setup(null));
        } else if (pressed) mc.setScreen(current(null));
    }
}
