package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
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
import org.brokenaccord.client.QuickPlayClient;

/**
 * Screen factory and the single connection point. Nothing here registers itself.
 * The main worker calls {@link #install} once from a client-only entry point.
 */
public final class BattleUi {
    private BattleUi() {}

    static final KeyMapping MENU_KEY = new KeyMapping("key.brokenaccord.battle_menu",
            InputConstants.KEY_B, KeyMapping.CATEGORY_MISC);

    private static boolean installed;
    private static boolean standardTitle;
    /** The player chose a world from the Broken Accord flow and it has not loaded yet. */
    private static boolean waitingForWorld;
    private static boolean openSetup;
    private static Button respawnEditor;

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

    /** Build once per role and shown loadout. The caller owns this copy and must discard it on world change. */
    public static net.minecraft.world.item.ItemStack previewWeapon(Role role) {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) throw new IllegalStateException("Preview weapons on the client thread");
        var server = mc.getSingleplayerServer();
        var view = shownView();
        if (server == null || server.isPublished() || mc.level == null || mc.player == null
                || mc.player.level() != mc.level || !view.ready()
                || !mc.level.dimension().location().toString().equals(view.dimension()))
            return net.minecraft.world.item.ItemStack.EMPTY;
        return org.brokenaccord.Weapons.preview(view, role, mc.level.registryAccess());
    }

    public static Screen title() { return new BattleTitleScreen(); }
    public static Component startQuickPlay(Screen returnTo) {
        cancelWaiting();
        return QuickPlayClient.start(returnTo, false);
    }
    public static Component nextQuickMatch(Screen returnTo) { return QuickPlayClient.start(returnTo, true); }
    public static boolean quickPlay() { return QuickPlayClient.active(); }
    public static String quickMapName() { return QuickPlayClient.mapName(); }
    public static void leaveQuickPlay() { QuickPlayClient.leave(); }

    /** Set the notice after added(), which clears messages from a previous visit. */
    public static void quickNotice(Screen page, Component reason) {
        if (Minecraft.getInstance().screen == page && page instanceof BattleScreen battle) battle.say(reason);
    }

    public static Screen setup(Screen parent) {
        return quickPlay() ? new BattleDeployScreen(parent) : new BattleSetupScreen(parent);
    }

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
        QuickPlayClient.returned(screen, screen instanceof TitleScreen || screen instanceof BattleTitleScreen);
        respawnEditor = null;
        if (screen instanceof DeathScreen) {
            addRespawnEditor(event, screen);
        } else if (screen instanceof TitleScreen) {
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

    private static Role fallenRole(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        var view = shownView();
        if (server == null || server.isPublished() || mc.player == null || mc.level == null
                || !mc.player.isDeadOrDying() || mc.player.isSpectator() || mc.player.isCreative()
                || mc.player.level() != mc.level || !mc.level.dimension().location().toString().equals(view.dimension())
                || view.stage() != Stage.ACTIVE || view.spectatorCamera() || BattleFeed.pending()) return Role.NONE;
        return view.role() == Role.NATO || view.role() == Role.EDC ? view.role() : Role.NONE;
    }

    private static void addRespawnEditor(ScreenEvent.Init.Post event, Screen parent) {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.hasSingleplayerServer() || mc.player == null || mc.player.isSpectator()) return;
        var label = Component.translatable("deathScreen.respawn").getString();
        for (var child : event.getListenersList()) {
            if (!(child instanceof Button respawn) || !respawn.getMessage().getString().equals(label)) continue;
            int x = respawn.getX(), y = respawn.getY() - 22, width = respawn.getWidth();
            if (x < 0 || y < 0 || x + width > parent.width) return;
            for (var other : event.getListenersList()) {
                if (other instanceof net.minecraft.client.gui.components.AbstractWidget w && w.visible
                        && w.getX() < x + width && w.getX() + w.getWidth() > x
                        && w.getY() < y + 18 && w.getY() + w.getHeight() > y) return;
            }
            Button editor = Button.builder(BattleTheme.text("respawn.edit", "Edit Loadout"), button -> {
                Role role = fallenRole(mc);
                if (mc.screen == parent && role != Role.NONE)
                    mc.setScreen(BattleLoadoutScreen.forRespawn(parent, role));
            }).bounds(x, y, width, 18).build();
            editor.active = editor.visible = false;
            respawnEditor = editor;
            event.addListener(editor);
            BattleFeed.request();
            return;
        }
    }

    private static void loggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        QuickPlayClient.loggedIn(Minecraft.getInstance());
        openSetup = waitingForWorld && Minecraft.getInstance().hasSingleplayerServer();
        waitingForWorld = false;
    }

    private static void loggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        // Also fires while the next world loads, so the pending world choice is kept.
        openSetup = false;
        QuickPlayClient.loggedOut();
        BattleHud.clear();
    }

    private static void clientTick(ClientTickEvent.Post event) {
        BattleHud.tick();
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.screen instanceof DeathScreen)) respawnEditor = null;
        else if (respawnEditor != null)
            respawnEditor.active = respawnEditor.visible = fallenRole(mc) != Role.NONE;
        boolean pressed = false;
        while (MENU_KEY.consumeClick()) pressed = true;
        if (QuickPlayClient.tick(mc)) return;
        if (mc.player == null || mc.screen != null || !mc.hasSingleplayerServer()) return;
        if (openSetup) {
            openSetup = false;
            mc.setScreen(setup(null));
        } else if (pressed) mc.setScreen(current(null));
    }
}
