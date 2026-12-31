package org.brokenaccord.smoke.editor;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.client.InputType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.client.editor.BattlefieldEditorScreen;
import org.brokenaccord.client.editor.EditorGateway;
import org.brokenaccord.client.editor.EditorGateway.*;
import org.brokenaccord.client.ui.BattleTitleScreen;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/** Driven only by HostedClientSmoke on its ordinary title pass. No listener or live gateway. */
public final class HostedEditorChecks {
    private static final Logger LOG = LogUtils.getLogger();
    private static final BattlefieldPlan SEED = BattlefieldPlan.checkpointToVillage(
            "minecraft:overworld", new Point(0, 64, 0), Facing.NORTH);
    private static final BattlefieldPlan OTHER = new BattlefieldPlan(
            "Replacement", SEED.dimension(), SEED.bounds(), SEED.sectors());
    private static final Preset PRESET = new Preset(new UUID(0, 1), OTHER.name());
    private static final List<String> PAGES = List.of("Plan", "Sector", "Bounds", "NATO", "EDC", "Review");

    private enum Phase {
        NEW, SHRINK, PAGES, REJECT, RETRY, STALE, CHECK_STALE, LEAVE, REOPEN,
        INCOMPLETE, RESTORE, RESET, ACCEPT, DISCARD, RETURNED, DONE
    }

    private Phase phase = Phase.NEW;
    private long started;
    private int page;
    private Screen parent;
    private BattlefieldEditorScreen editor;
    private MemoryGateway gateway;

    // Count attempts even if the screen catches a synchronous exception from submit().
    private final class MemoryGateway implements EditorGateway {
        private long revision = 1;
        private final List<Request> attempts = new ArrayList<>();
        private CompletableFuture<Reply> pending;
        private Request expected;

        @Override public Access access() {
            return new Access(revision, Set.of(Action.PREVIEW, Action.LOAD), List.of(PRESET), "Read only");
        }

        @Override public CompletableFuture<Reply> submit(Request request) {
            attempts.add(request);
            if (pending != null || !request.equals(expected))
                throw new IllegalStateException("Unexpected editor request " + request.action());
            expected = null;
            pending = new CompletableFuture<>();
            return pending;
        }

        void expect(Action action) {
            require(expected == null && pending == null, "previous request unresolved");
            expected = new Request(action, revision, SEED,
                    action == Action.LOAD ? Optional.of(PRESET.id()) : Optional.empty());
        }

        void reply(Reply reply) {
            require(pending != null && pending.complete(reply), "missing or repeated completion");
            pending = null;
        }

        void check(int count, boolean busy) {
            require(attempts.size() == count && expected == null && (pending != null) == busy,
                    "unexpected submission count or pending state " + attempts.stream().map(Request::action).toList());
        }
    }

    public boolean beginTitle(Minecraft mc) throws IOException {
        if (phase == Phase.DONE) return false;
        require(phase == Phase.NEW && Boolean.getBoolean("brokenaccord.clientSmoke")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && !"true".equals(System.getenv("BA_ISOLATED_SCENE")), "ordinary hosted Linux clients only");
        Path home = mc.gameDirectory.toPath().toRealPath();
        require(home.equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-")
                && mc.screen instanceof BattleTitleScreen, "unexpected client home or parent");
        noWorld(mc);
        dimensions(mc, 720, 2);
        SEED.requireValid();
        OTHER.requireValid();
        started = Util.getMillis();
        parent = mc.screen;
        open(mc);
        GLFW.glfwSetWindowSize(mc.getWindow().getWindow(), 1280, 960);
        phase = Phase.SHRINK;
        return true;
    }

    /** Yield the existing TITLE step until the exact parent and original window have returned. */
    public boolean tick(Minecraft mc) {
        if (phase == Phase.NEW || phase == Phase.DONE) return false;
        noWorld(mc);
        require(Util.getMillis() - started < 30_000, "timeout on " + mc.screen);
        if (mc.getOverlay() != null) return true;
        if (phase != Phase.REOPEN && phase != Phase.RETURNED)
            require(mc.screen == editor, "editor replaced by " + mc.screen);

        switch (phase) {
            case SHRINK -> {
                if (!scale(mc, 960, 4)) return true;
                phase = Phase.PAGES;
            }
            case PAGES -> {
                dimensions(mc, 960, 4);
                String name = PAGES.get(page);
                layout(mc, name);
                if (page == 0) {
                    press(mc, "Remove");
                    dialog(mc, "Remove sector");
                    press(mc, "Cancel");
                    require(button("Next").active, "cancel removed sector");
                }
                if (++page < PAGES.size()) {
                    press(mc, PAGES.get(page));
                } else {
                    press(mc, "Load");
                    dialog(mc, "Load preset");
                    escape();
                    gateway.check(0, false);
                    review(true);
                    gateway.expect(Action.PREVIEW);
                    Button preview = press(mc, "Preview");
                    repeat(mc, preview, 1);
                    phase = Phase.REJECT;
                }
            }
            case REJECT -> {
                gateway.check(1, true);
                review(false);
                gateway.reply(new Notice("Preview refused"));
                phase = Phase.RETRY;
            }
            case RETRY -> {
                review(true);
                gateway.check(1, false);
                Button load = load(mc);
                repeat(mc, load, 2);
                gateway.revision++;
                phase = Phase.STALE;
            }
            case STALE -> {
                gateway.check(2, true);
                review(false);
                gateway.reply(new Loaded("Stale", OTHER));
                phase = Phase.CHECK_STALE;
            }
            case CHECK_STALE -> {
                review(true);
                plan(mc, SEED);
                LOG.info("BA_CLIENT EDITOR rejected=preview stale=load draft=unchanged duplicates=2");
                press(mc, "Review");
                load(mc);
                phase = Phase.LEAVE;
            }
            case LEAVE -> {
                gateway.check(3, true);
                review(false);
                escape();
                require(mc.screen == parent, "clean Escape did not return to title");
                phase = Phase.REOPEN;
            }
            case REOPEN -> {
                require(mc.screen == parent, "parent lost before reopening");
                MemoryGateway old = gateway;
                open(mc);
                old.reply(new Loaded("Too late", OTHER));
                old.check(3, false);
                phase = Phase.INCOMPLETE;
            }
            case INCOMPLETE -> {
                dimensions(mc, 960, 4);
                require(field("Plan name").getValue().equals(SEED.name()), "late load escaped closed editor");
                press(mc, "Sector");
                EditBox x = field("X");
                focus(mc, x);
                require(x.getValue().equals("0"), "unexpected seed X");
                editor.keyPressed(GLFW.GLFW_KEY_END, 0, 0);
                require(editor.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0) && editor.charTyped('-', 0),
                        "incomplete signed coordinate input failed");
                incomplete();
                GLFW.glfwSetWindowSize(mc.getWindow().getWindow(), 1280, 720);
                phase = Phase.RESTORE;
            }
            case RESTORE -> {
                if (!scale(mc, 720, 2)) return true;
                phase = Phase.RESET;
            }
            case RESET -> {
                dimensions(mc, 720, 2);
                incomplete();
                press(mc, "Back");
                dialog(mc, "Discard draft");
                press(mc, "Cancel");
                incomplete();
                press(mc, "Reset input");
                require(field("X").getValue().equals("0") && !button("Reset input").active,
                        "reset did not restore last readable X");
                gateway.check(0, false);
                LOG.info("BA_CLIENT EDITOR resize=320x240->640x360 incomplete=preserved cancel=kept reset=0");
                press(mc, "Review");
                load(mc);
                phase = Phase.ACCEPT;
            }
            case ACCEPT -> {
                gateway.check(1, true);
                review(false);
                gateway.reply(new Loaded("Current", OTHER));
                phase = Phase.DISCARD;
            }
            case DISCARD -> {
                review(true);
                plan(mc, OTHER);
                escape();
                dialog(mc, "Discard draft");
                escape();
                require(field("Plan name").getValue().equals(OTHER.name()), "Escape discarded edits");
                press(mc, "Back");
                dialog(mc, "Discard draft");
                press(mc, "Discard draft");
                require(mc.screen == parent, "discard did not return to title");
                phase = Phase.RETURNED;
            }
            case RETURNED -> {
                require(mc.screen == parent, "wrong final title");
                dimensions(mc, 720, 2);
                gateway.check(1, false);
                LOG.info("BA_CLIENT EDITOR late=ignored current=loaded escape=returned discard=returned");
                LOG.info("BA_CLIENT EDITOR PASS pages=6 gui=320x240 resize=640x360 rejected=1 stale=1 late=1 duplicates=2 writes=0 returns=2");
                phase = Phase.DONE;
                parent = null;
                editor = null;
                gateway = null;
            }
            default -> throw new IllegalStateException("Invalid editor phase " + phase);
        }
        return true;
    }

    private void open(Minecraft mc) {
        gateway = new MemoryGateway();
        editor = new BattlefieldEditorScreen(parent, SEED, gateway);
        mc.setScreen(editor);
        require(mc.screen == editor, "editor did not open");
        gateway.check(0, false);
    }

    private void noWorld(Minecraft mc) {
        require(mc.isSameThread() && mc.level == null && mc.player == null && mc.getSingleplayerServer() == null,
                "expected client thread without a world");
    }

    private boolean scale(Minecraft mc, int height, int scale) {
        var w = mc.getWindow();
        if (w.getWidth() != 1280 || w.getHeight() != height) return false;
        require(w.calculateScale(scale, false) == scale, "unsupported GUI scale " + scale);
        mc.options.guiScale().set(scale);
        mc.resizeDisplay();
        return true;
    }

    private void dimensions(Minecraft mc, int height, int scale) {
        var w = mc.getWindow();
        require(!w.isFullscreen() && w.getWidth() == 1280 && w.getHeight() == height
                && w.getGuiScale() == scale && mc.options.guiScale().get() == scale
                && mc.screen.width == 1280 / scale && mc.screen.height == height / scale,
                "unexpected window " + w.getWidth() + "x" + w.getHeight() + " scale=" + w.getGuiScale());
    }

    private void incomplete() {
        require(field("X").getValue().equals("-") && button("Reset input").active
                && !button("Review").active && !button("Next").active, "lost incomplete coordinate or edit lock");
    }

    private void plan(Minecraft mc, BattlefieldPlan expected) {
        press(mc, "Plan");
        require(field("Plan name").getValue().equals(expected.name()), "unexpected plan after load");
    }

    private Button load(Minecraft mc) {
        Button load = press(mc, "Load");
        dialog(mc, "Load preset");
        gateway.expect(Action.LOAD);
        press(mc, "Load preset");
        return load;
    }

    // Replay the very same queued action after the form has rebuilt. A second blind Enter
    // could instead hit Back. The real callback must independently enforce the pending lock.
    private void repeat(Minecraft mc, Button original, int count) {
        gateway.check(count, true);
        review(false);
        original.onPress();
        gateway.check(count, true);
        review(false);
        cycle(mc, List.of("Back"));
    }

    private void review(boolean ready) {
        require(!button("Save").active && !button("Apply").active && button("Back").active
                && button("Load").active == ready && button("Preview").active == ready
                && button("Plan").active == ready, "wrong Review action availability");
    }

    private void dialog(Minecraft mc, String action) {
        require(editor.children().size() == 2, "unexpected confirmation controls");
        cycle(mc, List.of("Cancel", action));
    }

    private void layout(Minecraft mc, String name) {
        require(!button(name).active && !button("Prev").active, "wrong page or selection " + name);
        List<String> order = new ArrayList<>(PAGES);
        order.remove(name);
        order.add("Next");
        switch (name) {
            case "Plan" -> order.addAll(List.of("Plan name", "Add after", "Remove", "Later"));
            case "Sector" -> order.addAll(List.of("Sector name", "X", "Y", "Z", "Radius", "NORTH"));
            case "Bounds" -> order.addAll(List.of("Min X", "Min Y", "Min Z", "Max X", "Max Y", "Max Z"));
            case "NATO", "EDC" -> order.addAll(List.of("Gap", "Right", "Up", "Columns", "Rows"));
            case "Review" -> review(true);
            default -> throw new IllegalStateException(name);
        }
        order.add("Back");
        if (name.equals("Review")) order.addAll(List.of("Preview", "Load"));
        cycle(mc, order);
        LOG.info("BA_CLIENT EDITOR page={} gui=320x240 stops={} wrapped=true", name, order.size());
    }

    private void cycle(Minecraft mc, List<String> order) {
        List<AbstractWidget> visible = new ArrayList<>();
        List<AbstractWidget> stops = new ArrayList<>();
        for (var child : editor.children()) {
            require(child instanceof Button || child instanceof EditBox, "unknown control");
            AbstractWidget a = (AbstractWidget) child;
            if (!a.visible) continue;
            String label = a.getMessage().getString();
            require(a.getWidth() > 0 && a.getHeight() > 0 && a.getX() >= 0 && a.getY() >= 0
                    && a.getX() + a.getWidth() <= editor.width && a.getY() + a.getHeight() <= editor.height,
                    "outside viewport " + label);
            for (AbstractWidget b : visible) {
                require(a.getX() >= b.getX() + b.getWidth() || b.getX() >= a.getX() + a.getWidth()
                        || a.getY() >= b.getY() + b.getHeight() || b.getY() >= a.getY() + a.getHeight(),
                        "overlap " + label + " and " + b.getMessage().getString());
            }
            visible.add(a);
            if (a.active) stops.add(a);
        }
        var actual = stops.stream().map(a -> a.getMessage().getString()).toList();
        require(actual.equals(order), "unexpected active controls " + actual + " expected " + order);
        tab(mc);
        int first = stops.indexOf(editor.getFocused());
        require(first >= 0, "Tab landed on unavailable widget");
        for (int i = 0; i <= stops.size(); i++) {
            if (i > 0) tab(mc);
            AbstractWidget expected = stops.get((first + i) % stops.size());
            require(editor.getFocused() == expected, "expected Tab on " + expected.getMessage().getString());
            for (var child : editor.children())
                require(child.isFocused() == (child == expected), "nonexclusive focus at " + i);
        }
    }

    private <T extends AbstractWidget> T widget(Class<T> type, String label) {
        for (var child : editor.children()) {
            if (type.isInstance(child)) {
                T widget = type.cast(child);
                if (widget.visible && label.equals(widget.getMessage().getString())) return widget;
            }
        }
        throw new IllegalStateException("EDITOR " + phase + " missing " + label);
    }

    private Button button(String label) { return widget(Button.class, label); }
    private EditBox field(String label) { return widget(EditBox.class, label); }

    private void tab(Minecraft mc) {
        mc.setLastInputType(InputType.KEYBOARD_TAB);
        editor.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
        require(mc.screen == editor && editor.getFocused() != null, "Tab left editor or lost focus");
    }

    private void focus(Minecraft mc, AbstractWidget target) {
        require(mc.screen == editor && target.active, "unavailable target " + target.getMessage().getString());
        for (int i = 0; i < editor.children().size(); i++) {
            tab(mc);
            if (editor.getFocused() == target && target.isFocused()) return;
        }
        throw new IllegalStateException("EDITOR " + phase + " unreachable " + target.getMessage().getString());
    }

    private Button press(Minecraft mc, String label) {
        Button target = button(label);
        focus(mc, target);
        require(editor.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Enter unhandled for " + label);
        return target;
    }

    private void escape() {
        require(editor.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0), "Escape unhandled");
    }

    private void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("EDITOR " + phase + " page=" + page + " " + reason);
    }
}
