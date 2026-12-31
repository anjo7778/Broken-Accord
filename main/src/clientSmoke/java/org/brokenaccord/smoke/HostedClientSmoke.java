package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Items;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.client.BattleClient;
import org.brokenaccord.smoke.accessibility.HostedMenuChecks;
import org.slf4j.Logger;

/** GitHub Actions development client only. Drives real widgets and observes the local server. */
@EventBusSubscriber(modid = "brokenaccord", value = Dist.CLIENT)
public final class HostedClientSmoke {
    private static final Logger LOG = LogUtils.getLogger();
    private enum Step { TITLE, PLAY, SETUP, SIDE, CONFIRM, ACTIVE, MENU, END, STOPPED, DONE }
    private static final Role[] ROLES = { Role.NATO, Role.EDC, Role.SPECTATE };
    private static final boolean MODS = Boolean.getBoolean("brokenaccord.expectCompat");
    private static final HostedMenuChecks ACCESS = new HostedMenuChecks();
    private static Step step = Step.TITLE;
    private static long started = Util.getMillis();
    private static long visibleSince;
    private static int run;
    private static KeyMapping menu;
    private static CompletableFuture<Reply> reading;
    private static int initialFree;

    private HostedClientSmoke() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!Boolean.getBoolean("brokenaccord.clientSmoke") || !"true".equals(System.getenv("GITHUB_ACTIONS"))
                || step == Step.DONE) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (Util.getMillis() - started > 180_000L) {
                throw new IllegalStateException("Timed out in " + step + " with screen " + mc.screen);
            }
            advance(mc, ROLES[run]);
        } catch (Exception e) {
            LOG.error("BA_CLIENT FAIL step={} run={} screen={} reason={}", step, run, mc.screen, e.toString(), e);
            try {
                capture(mc);
            } catch (Exception frameError) {
                LOG.warn("BA_CLIENT failure frame unavailable", frameError);
            }
            step = Step.DONE;
            mc.stop();
        }
    }

    private static void advance(Minecraft mc, Role role) throws IOException {
        if (run == 0 && ACCESS.tick(mc, menu)) return;
        switch (step) {
            case TITLE -> {
                if (!visible(mc, "BattleTitleScreen")) return;
                require(mc.gameDirectory.toPath().toRealPath().equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath()),
                        "Refusing to use a world outside the isolated client home");
                require(ModList.get().isLoaded("tacz") == MODS && ModList.get().isLoaded("activeragdoll") == MODS,
                        "Unexpected gameplay mods");
                menu = Arrays.stream(mc.options.keyMappings)
                        .filter(key -> "key.brokenaccord.battle_menu".equals(key.getName())).findFirst().orElseThrow();
                if (ACCESS.beginTitle(mc)) return;
                var conflicts = Arrays.stream(mc.options.keyMappings).filter(k -> k != menu && k.same(menu))
                        .map(KeyMapping::getName).toList();
                LOG.info("BA_CLIENT binding={} conflicts={}", menu.getDefaultKey().getName(), conflicts);
                press(mc, "Play Broken Accord", Step.PLAY);
            }
            case PLAY -> {
                if (visible(mc, "BattlePlayScreen")) press(mc, "Quick demo world", Step.SETUP);
            }
            case SETUP -> {
                if (!visible(mc, "BattleSetupScreen") || !paused(mc)) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.SETUP && view.role() == Role.NONE && view.route().size() == 2
                        && view.settings().equals(Settings.DEFAULT) && view.ragdoll() == MODS,
                        "Unexpected setup " + view);
                require(!mc.player.isCreative() && !mc.player.isSpectator(), "Expected Survival");
                if (run == 0 && ACCESS.beginSetup(view)) return;
                initialFree = view.freeSlots();
                press(mc, "Choose side", Step.SIDE);
            }
            case SIDE -> {
                if (!visible(mc, "BattleDeployScreen") || !paused(mc)) return;
                // Leave NATO selected by default on the first pass.
                if (role == Role.NATO) next(Step.CONFIRM);
                else press(mc, role == Role.EDC ? "EDC rifleman" : "Watch with HUD", Step.CONFIRM);
            }
            case CONFIRM -> {
                if (!visible(mc, "BattleDeployScreen") || !paused(mc)) return;
                press(mc, role == Role.SPECTATE ? "Watch with HUD" : "Deploy", Step.ACTIVE);
            }
            case ACTIVE -> {
                if (!visible(mc, "") || mc.isPaused() || mc.player == null) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.ACTIVE && view.role() == role && view.objective() != null
                        && !view.spectatorCamera(), "Unexpected deployment " + view);
                int expected = role == Role.SPECTATE ? 0 : 2;
                require(initialFree - view.freeSlots() == expected, "Unexpected issued slots " + view.freeSlots());
                if (expected > 0 && !kitVisible(mc)) return;
                if (run == 0) ACCESS.accepted();
                LOG.info("BA_CLIENT role={} sector={} issuedSlots={} pausedSetup=true", role, view.objective().sector(), expected);
                capture(mc);
                KeyMapping.click(menu.getDefaultKey());
                next(Step.MENU);
            }
            case MENU -> {
                if (visible(mc, "BattlePauseScreen") && paused(mc)) press(mc, "End battle...", Step.END);
            }
            case END -> {
                if (visible(mc, "BattleEndScreen") && paused(mc)) press(mc, "End battle", Step.STOPPED);
            }
            case STOPPED -> {
                if (!visible(mc, "") || mc.isPaused()) return;
                View view = read();
                if (view == null) return;
                require(view.stage() == Stage.SETUP && view.role() == Role.NONE && view.objective() == null,
                        "Battle did not stop " + view);
                if (++run < ROLES.length) {
                    KeyMapping.click(menu.getDefaultKey());
                    next(Step.SETUP);
                } else {
                    step = Step.DONE;
                    LOG.info("BA_CLIENT PASS compat={} roles=NATO,EDC,HUD stops=3", MODS);
                    mc.stop();
                }
            }
            case DONE -> { }
        }
    }

    private static boolean kitVisible(Minecraft mc) {
        int weapons = 0, supplies = 0;
        for (var stack : mc.player.getInventory().items) {
            if (stack.isEmpty()) continue;
            if (MODS) {
                if (!"tacz".equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace())) continue;
                if (stack.getCount() == 1) weapons++;
                if (stack.getCount() == 30) supplies++;
            } else {
                if (stack.is(Items.BOW)) weapons++;
                if (stack.is(Items.ARROW) && stack.getCount() == 32) supplies++;
            }
        }
        return weapons == run + 1 && supplies == run + 1;
    }

    private static View read() {
        if (reading == null) reading = BattleClient.read();
        Reply reply = reading.getNow(null);
        if (reply == null) return null;
        reading = null;
        require(reply.accepted(), reply.message());
        return reply.view();
    }

    private static boolean paused(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        return mc.isPaused() && server != null && server.isPaused();
    }

    private static boolean visible(Minecraft mc, String screen) {
        String current = mc.screen == null ? "" : mc.screen.getClass().getSimpleName();
        if (mc.getOverlay() != null || !screen.equals(current)) {
            visibleSince = 0;
            return false;
        }
        if (visibleSince == 0) visibleSince = Util.getMillis();
        return Util.getMillis() - visibleSince >= 1000;
    }

    private static void press(Minecraft mc, String label, Step following) throws IOException {
        AbstractButton chosen = null;
        for (var child : mc.screen.children()) {
            // Watching changes the confirm button to the same label as the role selector.
            // In that case the last matching button is the footer.
            if (child instanceof AbstractButton button && label.equals(button.getMessage().getString())) chosen = button;
        }
        if (chosen == null || chosen.getTooltip() != null || !chosen.active || !chosen.visible) return;
        capture(mc);
        if (run == 0 && (step == Step.TITLE || step == Step.PLAY || step == Step.SETUP || step == Step.CONFIRM)) {
            ACCESS.enter(mc, chosen);
        } else {
            require(mc.screen.mouseClicked(chosen.getX() + chosen.getWidth() / 2.0,
                    chosen.getY() + chosen.getHeight() / 2.0, 0), "Click not handled for " + label);
        }
        next(following);
    }

    private static void capture(Minecraft mc) throws IOException {
        Path output = Path.of(System.getenv("BA_CLIENT_HOME"), "frames", run + "-" + step + ".png");
        try (var frame = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            frame.writeToFile(output);
        }
    }

    private static void next(Step following) {
        step = following;
        visibleSince = 0;
        started = Util.getMillis();
        LOG.info("BA_CLIENT step={} run={}", step, run);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
