package org.brokenaccord.client;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.QuickPlayMaps;
import org.brokenaccord.QuickPlaySession;
import org.brokenaccord.client.ui.BattleUi;

/** Client-thread handoff from a fresh local world to an unsubmitted deployment preview. */
public final class QuickPlayClient {
    private QuickPlayClient() {}

    private record Loading(QuickPlaySession session, Screen fallback) {}
    private record Bound(QuickPlaySession session, MinecraftServer server) {}
    private record Rotation(QuickPlaySession next, Screen result, BattleMenu.View preview,
                            CompletableFuture<BattleMenu.Reply> live) {}
    private record Exiting(MinecraftServer server, Screen home, QuickPlaySession next) {}

    private static Loading loading;
    private static MinecraftServer joining;
    private static CompletableFuture<Boolean> binding;
    private static Bound bound;
    private static Rotation rotation;
    private static Exiting exiting;

    public static boolean active() {
        return bound != null && Minecraft.getInstance().getSingleplayerServer() == bound.server();
    }

    public static BattleMenu.Role homeFaction() {
        return active() ? bound.session().map().homeFaction() : BattleMenu.Role.NONE;
    }

    public static String mapName() {
        return active() ? bound.session().map().title() : "";
    }

    public static Component start(Screen from, boolean next) {
        return start(from, next, List.of(QuickPlayMaps.FLAT));
    }

    // The catalogue contains generation recipes, never existing saves. An empty catalogue
    // must fail before closing the previous world or creating a folder.
    static Component start(Screen from, boolean next, List<QuickPlayMaps> eligible) {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread() || from == null || mc.screen != from || loading != null || exiting != null
                || rotation != null || BattleClient.pending())
            return Component.literal("Wait for the current action to finish.");
        if (next) {
            if (!active() || bound.server().isPublished() || mc.level == null || mc.player == null
                    || BattleUi.shownView().stage() != BattleMenu.Stage.RESULT)
                return Component.literal("Finish the current Quick Play match first.");
        } else if (mc.level != null || mc.player != null || mc.getSingleplayerServer() != null) {
            return Component.literal("Return to Home before starting Quick Play.");
        }
        // A fresh Play action starts a new rotation. Only Next Match carries the actual prior map.
        var previous = next ? bound.session().map() : null;
        var map = QuickPlayMaps.choose(eligible, previous, ThreadLocalRandom.current());
        if (map.isEmpty()) return retry("empty", next);
        QuickPlaySession request;
        try {
            request = QuickPlaySession.prepare(map.get(), mc.getLevelSource().getBaseDir(), WorldOptions.randomSeed());
        } catch (IOException | SecurityException error) {
            LogUtils.getLogger().warn("Quick Play could not reserve a new save name", error);
            return retry("reserve", next);
        }
        if (next) {
            rotation = new Rotation(request, from, BattleUi.shownView(), BattleClient.read());
            return Component.empty();
        }
        return create(mc, request, from);
    }

    private static Component retry(String problem, boolean next) {
        return Component.translatable("brokenaccord.ui.quick." + problem,
                Component.translatable(next ? "brokenaccord.ui.result.next" : "brokenaccord.ui.title.quick"));
    }

    private static Component create(Minecraft mc, QuickPlaySession request, Screen fallback) {
        if (mc.level != null || mc.player != null || mc.getSingleplayerServer() != null || !request.unused())
            return retry("unsafe", false);
        var rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        var settings = new LevelSettings(request.folder(), GameType.SURVIVAL, false, Difficulty.NORMAL, false,
                rules, WorldDataConfiguration.DEFAULT);
        loading = new Loading(request, fallback);
        try {
            mc.createWorldOpenFlows().createFreshLevel(request.folder(), settings,
                    new WorldOptions(request.seed(), false, false),
                    registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                            .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), fallback);
            return Component.empty();
        } catch (RuntimeException error) {
            cancelLoading();
            LogUtils.getLogger().warn("Quick Play world creation failed", error);
            return retry("load", false);
        }
    }

    public static void returned(Screen screen, boolean home) {
        // Returning to the caller or Home after a cancelled load must never arm a later manual login.
        if (loading != null && (screen == loading.fallback() || home && joining == null)) {
            cancelLoading();
            BattleUi.quickNotice(screen, retry("cancel", false));
        }
    }

    private static void cancelLoading() {
        loading = null;
        joining = null;
        binding = null;
    }

    public static void loggedIn(Minecraft mc) {
        if (loading == null) return;
        joining = mc.getSingleplayerServer();
        if (joining == null) cancelLoading();
    }

    public static void loggedOut() {
        bound = null;
        rotation = null;
        // Minecraft also clears the old client level before a fresh login.
        if (joining != null) cancelLoading();
    }

    public static void leave() {
        var mc = Minecraft.getInstance();
        if (mc.isSameThread() && active() && mc.level != null && !BattleClient.pending())
            exit(mc, null);
    }

    private static void exit(Minecraft mc, QuickPlaySession next) {
        var old = bound.server();
        var home = BattleUi.title();
        bound = null;
        rotation = null;
        mc.level.disconnect();
        mc.disconnect(home);
        mc.setScreen(home);
        if (next != null) exiting = new Exiting(old, home, next);
    }

    private static void notice(Minecraft mc, Screen back, Component reason) {
        mc.setScreen(new AlertScreen(() -> mc.setScreen(back), Component.literal("Quick Play"), reason));
    }

    /** Return true while this flow owns navigation. Never wait on the integrated server from this thread. */
    public static boolean tick(Minecraft mc) {
        if (rotation != null) {
            Rotation waiting = rotation;
            if (!active() || mc.screen != waiting.result()) {
                rotation = null;
                return true;
            }
            if (!waiting.live().isDone()) return true;
            rotation = null;
            var reply = waiting.live().getNow(null);
            if (reply == null || !reply.accepted() || reply.view().stage() != BattleMenu.Stage.RESULT
                    || !waiting.preview().revision().equals(reply.view().revision()) || BattleClient.pending()
                    || mc.level == null || bound.server().isPublished()) {
                notice(mc, waiting.result(), Component.literal("The match changed. Check the result before continuing."));
            } else exit(mc, waiting.next());
            return true;
        }
        if (exiting != null) {
            Exiting waiting = exiting;
            if (mc.screen != waiting.home() || mc.level != null || mc.player != null) {
                exiting = null;
                return true;
            }
            if (!waiting.server().isStopped() || mc.getSingleplayerServer() != null) return true;
            exiting = null;
            Component problem = create(mc, waiting.next(), waiting.home());
            if (!problem.getString().isEmpty()) {
                mc.setScreen(waiting.home());
                BattleUi.quickNotice(waiting.home(), problem);
            }
            return true;
        }
        if (loading == null) return false;
        if (joining == null) return true;
        if (mc.getSingleplayerServer() != joining || !joining.isRunning() || joining.isPublished()) {
            cancelLoading();
            return true;
        }
        if (mc.player == null || mc.level == null || mc.screen != null || mc.getOverlay() != null) return true;
        if (binding == null) {
            var request = loading.session();
            var server = joining;
            var owner = mc.player.getUUID();
            binding = server.submit(() -> request.bind(server, owner)).exceptionally(error -> {
                LogUtils.getLogger().warn("Quick Play binding failed", error);
                return false;
            });
            return true;
        }
        if (!binding.isDone()) return true;
        if (!binding.getNow(false)) {
            cancelLoading();
            // Never drop a failed Quick Play request into the custom world editor.
            Screen home = BattleUi.title();
            mc.level.disconnect();
            mc.disconnect(home);
            mc.setScreen(home);
            BattleUi.quickNotice(home, retry("verify", false));
            return true;
        }
        bound = new Bound(loading.session(), joining);
        cancelLoading();
        // The old world's HUD snapshot may still be retiring. Always open a fresh draft.
        mc.setScreen(BattleUi.setup(null));
        return true;
    }
}
