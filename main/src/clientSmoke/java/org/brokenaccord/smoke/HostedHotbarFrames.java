package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.client.ui.BattleUi;
import org.lwjgl.glfw.GLFW;

/** Trial only. Every image belongs to one actual GUI pass. Never cancel events from this observer. */
public final class HostedHotbarFrames {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static final List<ResourceLocation> LAYERS = List.of(VanillaGuiLayers.HOTBAR,
            VanillaGuiLayers.PLAYER_HEALTH, VanillaGuiLayers.CROSSHAIR, VanillaGuiLayers.CHAT);
    private record Want(String name, Stage stage, Role role, boolean hud, String screen, boolean spectator,
                        UUID player, int id) {}
    private final int[][] counts = new int[4][3];
    private Want want;
    private int serial, total, settled;
    private boolean armed, compact, complete;
    private Throwable failure;

    int total() { return total; }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("Hotbar " + message);
    }

    private static boolean hud() throws ReflectiveOperationException {
        var field = Class.forName("org.brokenaccord.client.ui.BattleOptions").getDeclaredField("hud");
        check(field.trySetAccessible(), "cannot read HUD");
        return field.getBoolean(null);
    }

    boolean pair(Minecraft mc, String tag, Stage stage, Role role, boolean hud, String screen, boolean spectator) {
        if (failure != null) throw new IllegalStateException("Hotbar frame failed", failure);
        if (want == null) {
            check(mc.player != null, "no viewer");
            want = new Want(tag, stage, role, hud, screen, spectator, mc.player.getUUID(), mc.player.getId());
            compact = false;
            settled = 0;
        }
        check(tag.equals(want.name), "changed request");
        if (complete) {
            complete = false;
            settled = 0;
            if (compact) {
                want = null;
                return true;
            }
            compact = true;
        }
        var window = mc.getWindow();
        int height = compact ? 960 : 720, scale = compact ? 4 : 2;
        if (window.getWidth() != 1280 || window.getHeight() != height) {
            GLFW.glfwSetWindowSize(window.getWindow(), 1280, height);
        } else if (window.getGuiScale() != scale) {
            check(window.calculateScale(scale, false) == scale, "unsupported GUI scale");
            mc.options.guiScale().set(scale);
            mc.resizeDisplay();
        }
        return false;
    }

    @SubscribeEvent
    public void begin(RenderFrameEvent.Pre e) {
        serial++;
        armed = false;
        for (int[] layer : counts) java.util.Arrays.fill(layer, 0);
        if (want == null || failure != null || complete) return;
        var mc = Minecraft.getInstance();
        var w = mc.getWindow();
        if (w.getWidth() != 1280 || w.getHeight() != (compact ? 960 : 720)
                || w.getGuiScale() != (compact ? 4 : 2) || mc.getOverlay() != null) {
            settled = 0;
            return;
        }
        if (++settled < 3) return;
        armed = true;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void pre(RenderGuiLayerEvent.Pre e) {
        if (!armed && edge == null) return;
        int i = LAYERS.indexOf(e.getName());
        if (i < 0) return;
        counts[i][0]++;
        if (e.isCanceled()) counts[i][1]++;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void post(RenderGuiLayerEvent.Post e) {
        if (!armed && edge == null) return;
        int i = LAYERS.indexOf(e.getName());
        if (i >= 0) counts[i][2]++;
    }

    private String layer(int i) {
        return counts[i][0] + "/" + counts[i][1] + "/" + counts[i][2];
    }

    private String edge;
    private Player former;
    private int sample;
    private boolean savedUnexpected;

    void transition(String tag, Player player) {
        check(edge == null && want == null, "overlapping transition");
        former = player;
        edge = tag;
        sample = 0;
        savedUnexpected = false;
    }

    void settled() {
        check(edge != null && sample > 0, "missing first world frame");
        edge = null;
        former = null;
    }

    private void observeEdge() throws Exception {
        var mc = Minecraft.getInstance();
        var p = mc.player;
        if (p == null || p == former || !p.isAlive() || mc.level == null || mc.getCameraEntity() != p
                || mc.screen != null || mc.getOverlay() != null || mc.options.hideGui) return;
        long stamp = System.nanoTime();
        check(++sample <= 240, "transition frame cap");
        var view = BattleUi.shownView();
        String file = "-", digest = "-";
        boolean unexpected = !layer(0).equals(edge.equals("reentry") ? "1/0/1" : "1/1/0");
        if (sample == 1 || unexpected && !savedUnexpected) {
            savedUnexpected |= unexpected;
            file = "first-" + edge + "-" + serial + ".png";
            var path = mc.gameDirectory.toPath().resolve("frames").resolve(file);
            check(Files.notExists(path), "repeated transition frame");
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                image.writeToFile(path);
            }
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
        }
        LOG.info("BA_CLIENT HOTBAR EDGE tag={} seq={} serial={} ns={} stage={} role={} viewer={} id={} hud={} "
                + "bar={} health={} crosshair={} chat={} gui={}x{} level={} viewDimension={} file={} sha={}",
                edge, sample, serial, stamp, view.stage(), view.role(), p.getUUID(), p.getId(), hud(),
                layer(0), layer(1), layer(2), layer(3), mc.getWindow().getGuiScaledWidth(),
                mc.getWindow().getGuiScaledHeight(), mc.level.dimension().location(),
                view.dimension().isEmpty() ? "-" : view.dimension(), file, digest);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void save(RenderFrameEvent.Post e) {
        if (failure != null) return;
        try {
            if (edge != null) observeEdge();
            if (!armed) return;
            armed = false;
            var mc = Minecraft.getInstance();
            var p = mc.player;
            var view = BattleUi.shownView();
            var w = mc.getWindow();
            String screen = mc.screen == null ? "world" : mc.screen.getClass().getSimpleName();
            check(!mc.options.hideGui && !mc.getDebugOverlay().showDebugScreen() && mc.getOverlay() == null
                    && p != null && p.isAlive() && p.getUUID().equals(want.player) && p.getId() == want.id
                    && p.isSpectator() == want.spectator && !p.isCreative() && mc.getCameraEntity() == p
                    && mc.options.getCameraType().isFirstPerson() && hud() == want.hud && screen.equals(want.screen)
                    && view.stage() == want.stage && view.role() == want.role
                    && mc.level.dimension().location().toString().equals(view.dimension()), "frame identity " + want);
            String size = compact ? "compact" : "wide";
            String file = want.name + "-" + size + ".png";
            var path = mc.gameDirectory.toPath().resolve("frames").resolve(file);
            check(Files.notExists(path), "duplicate " + file);
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                check(image.getWidth() == 1280 && image.getHeight() == (compact ? 960 : 720)
                        && w.getGuiScaledWidth() == (compact ? 320 : 640)
                        && w.getGuiScaledHeight() == (compact ? 240 : 360), "wrong dimensions");
                image.writeToFile(path);
            }
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
            LOG.info("BA_CLIENT HOTBAR FRAME serial={} file={} sha={} gui={}x{} stage={} role={} hud={} screen={} "
                    + "viewer={} id={} spectator={} selected={} bar={} health={} crosshair={} chat={}",
                    serial, file, digest, w.getGuiScaledWidth(), w.getGuiScaledHeight(), want.stage, want.role,
                    want.hud, screen, want.player, want.id, want.spectator, p.getInventory().selected,
                    layer(0), layer(1), layer(2), layer(3));
            boolean hidden = want.stage == Stage.ACTIVE && (want.role == Role.NATO || want.role == Role.EDC);
            check(layer(0).equals(hidden ? "1/1/0" : "1/0/1"), "wrong HOTBAR dispatch " + file);
            check((layer(1).equals("1/0/1") || want.spectator && layer(1).equals("0/0/0"))
                    && layer(3).equals("1/0/1"), "health or chat canceled");
            // TaCZ may replace the crosshair. Report actual dispatch and retain its original for review.
            check(counts[2][0] == 1 && counts[2][1] + counts[2][2] == 1, "crosshair missing");
            total++;
            complete = true;
        } catch (Exception | LinkageError error) {
            failure = error;
        }
    }

    private record Stock(int slot, String main, String contents) {}
    private static String stack(ItemStack item) {
        if (item.isEmpty()) return "-";
        var text = BuiltInRegistries.ITEM.getKey(item.getItem()) + "*" + item.getCount();
        if (!text.startsWith("tacz:")) return text;
        try {
            var gunApi = Class.forName("com.tacz.guns.api.item.IGun");
            var gun = gunApi.getMethod("getIGunOrNull", ItemStack.class).invoke(null, item);
            if (gun != null)
                return text + "@" + gunApi.getMethod("getGunId", ItemStack.class).invoke(gun, item)
                        + "/" + gunApi.getMethod("getCurrentAmmoCount", ItemStack.class).invoke(gun, item)
                        + "/" + gunApi.getMethod("hasBulletInBarrel", ItemStack.class).invoke(gun, item);
            var ammoApi = Class.forName("com.tacz.guns.api.item.IAmmo");
            var ammo = ammoApi.getMethod("getIAmmoOrNull", ItemStack.class).invoke(null, item);
            if (ammo != null) return text + "@" + ammoApi.getMethod("getAmmoId", ItemStack.class).invoke(ammo, item);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot inspect TaCZ stack", error);
        }
        return text;
    }

    private static Stock read(Player p) {
        check(p != null && p.isAlive() && !p.isSpectator(), "missing active owner");
        var inventory = p.getInventory();
        var items = new java.util.StringJoiner(",");
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var entry = inventory.getItem(i);
            if (!entry.isEmpty()) items.add(i + "=" + stack(entry));
        }
        return new Stock(inventory.selected, stack(p.getMainHandItem()), items.toString());
    }

    private record Receipt(Object body, long match, int id, Stock stock) {}
    private Receipt pinned;
    private Player localBody;
    private Object localLevel;
    private net.minecraft.server.MinecraftServer session;
    private CompletableFuture<Receipt> pending;
    private long deadline;
    private int input, acknowledged;
    private static final String[] STEPS = {"before", "numberAway", "wheelUp", "wheelDown", "numberBack"};

    private void bounded(Minecraft mc, Role role, int slot) {
        check(System.nanoTime() < deadline, role + " step=" + STEPS[input] + " expected=" + slot
                + " client=" + mc.player.getInventory().selected + " server=" + acknowledged);
    }

    boolean prepare(Minecraft mc, Role role) {
        int first = role == Role.NATO ? 0 : 2;
        if (localBody == null) {
            localBody = mc.player;
            localLevel = mc.level;
            session = mc.getSingleplayerServer();
            deadline = System.nanoTime() + 8_000_000_000L;
            acknowledged = -1;
            check(localBody.getInventory().selected == 0, "unexpected selected slot before " + role);
            if (first != 0) number(mc, first);
        }
        check(mc.player == localBody && mc.level == localLevel && session == mc.getSingleplayerServer(), "lost deployment");
        bounded(mc, role, first);
        if (mc.player.getInventory().selected != first || mc.player.getMainHandItem().isEmpty()
                || mc.player.getInventory().getItem(first + 1).isEmpty()) return false;
        boolean compat = Boolean.getBoolean("brokenaccord.expectCompat");
        var gun = stack(mc.player.getMainHandItem());
        var reserve = stack(mc.player.getInventory().getItem(first + 1));
        check(compat ? gun.contains(role == Role.NATO ? "@tacz:m4a1/" : "@tacz:ak47/")
                && reserve.contains(role == Role.NATO ? "*30@tacz:556x45" : "*30@tacz:762x39")
                : gun.equals("minecraft:bow*1") && reserve.equals("minecraft:arrow*32"), "wrong initial gun or reserve");
        deadline = 0;
        return true;
    }

    boolean selection(Minecraft mc, Role role) {
        var server = mc.getSingleplayerServer();
        check(server != null && server == session && !server.isPublished() && mc.screen == null && !mc.isPaused()
                && BattleUi.shownView().stage() == Stage.ACTIVE && BattleUi.shownView().role() == role
                && mc.player == localBody && mc.level == localLevel && mc.player.isAlive(), "input lost session");
        var owner = mc.player.getUUID();
        int first = role == Role.NATO ? 0 : 2;
        int expected = first + input % 2;
        if (deadline == 0) deadline = System.nanoTime() + 5_000_000_000L;
        bounded(mc, role, expected);
        if (pending == null) {
            pending = server.submit(() -> {
                var p = server.getPlayerList().getPlayer(owner);
                long match = org.brokenaccord.BrokenAccord.profileCounters(server.overworld()).getOrDefault("matchId", 0L);
                check(match > 0 && p != null && p.level() == server.overworld(), "missing match or owner");
                return new Receipt(p, match, p.getId(), read(p));
            });
            return false;
        }
        if (!pending.isDone()) return false;
        var receipt = pending.join();
        pending = null;
        if (pinned == null) pinned = receipt;
        check(receipt.body == pinned.body && receipt.match == pinned.match && receipt.id == mc.player.getId(),
                "server body or match changed");
        var actual = receipt.stock;
        acknowledged = actual.slot;
        var local = read(mc.player);
        check(pinned.stock.contents.equals(actual.contents) && pinned.stock.contents.equals(local.contents),
                "inventory changed during selection");
        if (actual.slot != expected || local.slot != expected) return false;
        check(local.equals(actual) && !local.main.equals("-")
                && pinned.stock.main.equals(local.main) == (expected == first), "held item mismatch");
        LOG.info("BA_CLIENT HOTBAR INPUT role={} step={} viewer={} id={} match={} client={} server={} held={} inventory={}",
                role, STEPS[input], owner, receipt.id, receipt.match, local.slot, actual.slot, local.main, local.contents);
        deadline = 0;
        if (++input == STEPS.length) {
            input = 0;
            pinned = null;
            localBody = null;
            localLevel = null;
            session = null;
            return true;
        }
        if (input == 1 || input == 4) number(mc, first + input % 2);
        else try {
            var wheel = net.minecraft.client.MouseHandler.class.getDeclaredMethod("onScroll",
                    long.class, double.class, double.class);
            check(wheel.trySetAccessible(), "no scroll callback");
            wheel.invoke(mc.mouseHandler, mc.getWindow().getWindow(), 0.0, input == 2 ? 1.0 : -1.0);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot drive scroll input", error);
        }
        return false;
    }

    private static void number(Minecraft mc, int slot) {
        try {
            var key = net.minecraft.client.KeyboardHandler.class.getDeclaredMethod("keyPress",
                    long.class, int.class, int.class, int.class, int.class);
            check(key.trySetAccessible(), "no keyboard callback");
            int code = GLFW.GLFW_KEY_1 + slot;
            int scan = GLFW.glfwGetKeyScancode(code);
            long window = mc.getWindow().getWindow();
            key.invoke(mc.keyboardHandler, window, code, scan, GLFW.GLFW_PRESS, 0);
            key.invoke(mc.keyboardHandler, window, code, scan, GLFW.GLFW_RELEASE, 0);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot drive hotbar number input", error);
        }
    }
}
