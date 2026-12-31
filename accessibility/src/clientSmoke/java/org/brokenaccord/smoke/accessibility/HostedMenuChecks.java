package org.brokenaccord.smoke.accessibility;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.client.InputType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.client.ui.*;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/**
 * Render-thread adjunct to HostedClientSmoke. No launch, world creation, mock replies or game loop here.
 * The driver supplies its validated title, menu binding, first setup snapshot and NATO acceptance.
 */
public final class HostedMenuChecks {
    private static final Logger LOG = LogUtils.getLogger();
    private record Size(int width, int height, int scale) {
        String id() { return width + "x" + height + "-g" + scale; }
    }
    // Finish both passes at the driver's original size. No scaled-down substitute for a failed row.
    private static final List<Size> SIZES = List.of(
            new Size(1280, 720, 3), new Size(1920, 1080, 4),
            new Size(1280, 960, 2), new Size(1280, 960, 3), new Size(1280, 960, 4),
            new Size(1280, 720, 2));
    private enum Phase {
        NEW, RESIZE, SCALE, LAYOUT, TITLE_FRAME, PLAY, PLAY_FRAME, PLAY_ESC,
        DEMO, SETUP_FRAME, DEPLOY, DEPLOY_FRAME, SETUP_BACK, WORLD_BACK,
        REOPEN, DEPLOY_ESC, SETUP_ESC, WORLD_ESC, RETURN, IDLE_READ, READY, DONE
    }
    private Phase phase = Phase.NEW;
    private int index, rendered, frames, enters, submissions;
    private long since;
    private View baseline;
    private CompletableFuture<Reply> reading;
    private AbstractWidget focused;
    private boolean confirming;
    private String unexpected;

    // Fail before forwarding an unintended write, even one which the server would have rejected.
    private final BattleGateway guard = new BattleGateway() {
        @Override public boolean pending() { return LIVE.pending(); }
        @Override public CompletableFuture<Reply> read() { return LIVE.read(); }
        @Override public CompletableFuture<Reply> submit(View preview, Action action, Settings settings) {
            if (!confirming || action != Action.NATO || submissions != 0) {
                unexpected = "unexpected submit " + action;
                throw failure(unexpected);
            }
            submissions++;
            return LIVE.submit(preview, action, settings);
        }
    };

    public boolean beginTitle(Minecraft mc) throws IOException {
        if (phase != Phase.NEW) return false;
        require(Boolean.getBoolean("brokenaccord.clientSmoke") && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "hosted Linux smoke only");
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        require(home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-") && mc.level == null
                && mc.screen instanceof BattleTitleScreen, "wrong client home or title");
        var window = mc.getWindow();
        require(!window.isFullscreen() && window.getWidth() == 1280 && window.getHeight() == 720
                && window.getGuiScale() == 2, "expected windowed 1280x720-g2");
        int limit = window.calculateScale(4, false);
        require(limit == 3, "unexpected scale limit " + limit);
        LOG.info("BA_CLIENT ACCESS UNSUPPORTED 1280x720-g4 calculatedMax={} separateCase=1920x1080-g4", limit);
        NeoForge.EVENT_BUS.addListener(this::afterFrame);
        BattleUi.connect(guard);
        next(Phase.RESIZE);
        return true;
    }

    public boolean beginSetup(View view) {
        if (phase != Phase.DEMO) return false;
        baseline = view;
        idle(view);
        index = 0;
        next(Phase.RESIZE);
        return true;
    }

    private void afterFrame(RenderFrameEvent.Post event) {
        if (Minecraft.getInstance().getOverlay() == null) rendered++;
    }

    /** Return true while the driver must leave its step, captures and futures alone. */
    public boolean tick(Minecraft mc, KeyMapping menu) throws IOException {
        if (unexpected != null) throw failure(unexpected);
        if (phase == Phase.NEW || phase == Phase.DEMO || phase == Phase.READY || phase == Phase.DONE) return false;
        Size s = SIZES.get(index);
        var w = mc.getWindow();
        if (Util.getMillis() - since > 20_000) throw failure("timeout screen=" + mc.screen
                + " actual=" + w.getWidth() + "x" + w.getHeight() + " scale=" + w.getGuiScale());
        if (mc.getOverlay() != null || rendered == 0) return true;
        require(!guard.pending(), "pending write during navigation");
        switch (phase) {
            case RESIZE -> {
                LOG.info("BA_CLIENT ACCESS begin={} case={}", baseline == null ? "title" : "world", s.id());
                if (w.getWidth() != s.width || w.getHeight() != s.height)
                    GLFW.glfwSetWindowSize(w.getWindow(), s.width, s.height);
                next(Phase.SCALE);
            }
            case SCALE -> {
                if (w.getWidth() != s.width || w.getHeight() != s.height) return true;
                require(w.calculateScale(s.scale, false) == s.scale, "unsupported target scale");
                mc.options.guiScale().set(s.scale);
                mc.resizeDisplay();
                next(Phase.LAYOUT);
            }
            case LAYOUT -> {
                if (baseline == null) {
                    screen(mc, BattleTitleScreen.class);
                    checkLayout(mc, "Play Broken Accord", "Minecraft Worlds", "Settings", "Mods",
                            "Standard title screen", "Quit");
                    escape(mc);
                    screen(mc, BattleTitleScreen.class);
                    focus(mc, "Play Broken Accord");
                    next(Phase.TITLE_FRAME);
                } else {
                    screen(mc, BattleSetupScreen.class);
                    if (!ready(mc, "Choose side")) return true;
                    checkLayout(mc, "Bots per side: 8", "NATO tickets: 30", "Seconds per sector: 120",
                            null, "Back", "Refresh", "Choose side");
                    focus(mc, "Choose side");
                    next(Phase.SETUP_FRAME);
                }
            }
            case TITLE_FRAME -> {
                frame(mc, "title");
                enterFocused(mc);
                next(Phase.PLAY);
            }
            case PLAY -> {
                screen(mc, BattlePlayScreen.class);
                checkLayout(mc, "Choose a world", "Create a world", "Quick demo world", null, "Back");
                focus(mc, "Back");
                next(Phase.PLAY_FRAME);
            }
            case PLAY_FRAME -> {
                frame(mc, "play");
                enterFocused(mc);
                screen(mc, BattleTitleScreen.class);
                press(mc, "Play Broken Accord");
                next(Phase.PLAY_ESC);
            }
            case PLAY_ESC -> {
                screen(mc, BattlePlayScreen.class);
                escape(mc);
                screen(mc, BattleTitleScreen.class);
                require(mc.level == null && mc.getSingleplayerServer() == null, "world opened before demo");
                finishRow(Phase.DEMO);
            }
            case SETUP_FRAME -> {
                frame(mc, "setup");
                enterFocused(mc);
                next(Phase.DEPLOY);
            }
            case DEPLOY -> {
                screen(mc, BattleDeployScreen.class);
                if (!ready(mc, "Deploy")) return true;
                checkLayout(mc, "NATO rifleman", "EDC rifleman", "Watch with HUD", null, "Back", "Refresh", "Deploy");
                press(mc, "EDC rifleman");
                screen(mc, BattleDeployScreen.class);
                require(details(mc).contains("Defend: hold"), "EDC selection did not change preview");
                focus(mc, "Deploy");
                next(Phase.DEPLOY_FRAME);
            }
            case DEPLOY_FRAME -> {
                frame(mc, "deploy");
                press(mc, "Back");
                next(Phase.SETUP_BACK);
            }
            case SETUP_BACK -> {
                screen(mc, BattleSetupScreen.class);
                press(mc, "Back");
                next(Phase.WORLD_BACK);
            }
            case WORLD_BACK, WORLD_ESC -> {
                require(mc.screen == null && mc.player != null && mc.level != null, "expected return to world");
                if (mc.isPaused() || !readIdle()) return true;
                KeyMapping.click(menu.getDefaultKey());
                next(phase == Phase.WORLD_BACK ? Phase.REOPEN : Phase.RETURN);
            }
            case REOPEN -> {
                if (mc.screen == null) return true;
                screen(mc, BattleSetupScreen.class);
                if (!ready(mc, "Choose side")) return true;
                press(mc, "Choose side");
                next(Phase.DEPLOY_ESC);
            }
            case DEPLOY_ESC -> {
                screen(mc, BattleDeployScreen.class);
                if (!ready(mc, "Deploy")) return true;
                require(details(mc).contains("Attack: capture"), "expected default NATO after reopening");
                focus(mc, "Deploy");
                escape(mc);
                next(Phase.SETUP_ESC);
            }
            case SETUP_ESC -> {
                screen(mc, BattleSetupScreen.class);
                escape(mc);
                next(Phase.WORLD_ESC);
            }
            case RETURN -> {
                if (mc.screen == null) return true;
                screen(mc, BattleSetupScreen.class);
                if (ready(mc, "Choose side")) next(Phase.IDLE_READ);
            }
            case IDLE_READ -> {
                screen(mc, BattleSetupScreen.class);
                if (readIdle()) finishRow(Phase.READY);
            }
            default -> throw failure("invalid phase");
        }
        return true;
    }

    /** Replace just the four forward mouse clicks of run zero. Preserve the driver's original captures. */
    public void enter(Minecraft mc, AbstractButton chosen) {
        String expected = switch (enters) {
            case 0 -> "Play Broken Accord";
            case 1 -> "Quick demo world";
            case 2 -> "Choose side";
            case 3 -> "Deploy";
            default -> throw failure("extra forward activation");
        };
        require(phase == (enters < 2 ? Phase.DEMO : Phase.READY), "incomplete matrix");
        require(button(mc, expected) == chosen, "unexpected forward target " + expected);
        focus(mc, expected);
        confirming = enters == 3;
        try {
            enterFocused(mc);
            require(submissions == (confirming ? 1 : 0), "incorrect write count");
            enters++;
        } finally {
            confirming = false;
        }
    }

    /** Called after Main has observed ACTIVE NATO and its issued kit. */
    public void accepted() {
        require(phase == Phase.READY && enters == 4 && submissions == 1 && unexpected == null
                && frames == 4 * SIZES.size(), "missing evidence or confirmation");
        BattleUi.connect(BattleGateway.LIVE);
        next(Phase.DONE);
        LOG.info("BA_CLIENT ACCESS PASS cases=6 frames=24 cancellations=12 earlyWrites=0 natoEnter=1");
    }

    private void finishRow(Phase end) {
        require(submissions == 0, "early deployment");
        LOG.info("BA_CLIENT ACCESS checked={} case={} back=true escape=true",
                baseline == null ? "title" : "world", SIZES.get(index).id());
        if (index + 1 == SIZES.size()) next(end);
        else {
            index++;
            next(Phase.RESIZE);
        }
    }

    private boolean readIdle() {
        if (reading == null) reading = BattleGateway.LIVE.read();
        Reply reply = reading.getNow(null);
        if (reply == null) return false;
        reading = null;
        require(reply.accepted(), "idle read rejected");
        idle(reply.view());
        return true;
    }

    private void idle(View v) {
        require(submissions == 0 && v.stage() == Stage.SETUP && v.role() == Role.NONE
                && v.objective() == null && v.result() == null && v.revision().equals(baseline.revision())
                && v.dimension().equals(baseline.dimension()) && v.freeSlots() == baseline.freeSlots()
                && v.settings().equals(baseline.settings()), "battle, role or inventory changed before confirmation");
    }

    private void screen(Minecraft mc, Class<? extends Screen> type) {
        require(type.isInstance(mc.screen), "expected " + type.getSimpleName() + " got " + mc.screen);
        Size s = SIZES.get(index);
        var w = mc.getWindow();
        require(w.getWidth() == s.width && w.getHeight() == s.height && w.getGuiScale() == s.scale
                && mc.screen.width == Math.ceilDiv(s.width, s.scale)
                && mc.screen.height == Math.ceilDiv(s.height, s.scale), "framebuffer or scaled screen mismatch");
    }

    // A null label denotes the scrolling text box. Its live contents depend on the server.
    private void checkLayout(Minecraft mc, String... labels) {
        Screen ui = mc.screen;
        List<AbstractWidget> widgets = new ArrayList<>();
        for (var child : ui.children()) {
            require(child instanceof AbstractWidget, "unknown focus target");
            AbstractWidget a = (AbstractWidget) child;
            int i = widgets.size();
            require(i < labels.length && a.visible && a.active, "unexpected or unavailable widget " + i);
            String actual = a.getMessage().getString();
            require(labels[i] == null ? isDetails(a) && !actual.isBlank() : labels[i].equals(actual),
                    "unexpected control at index " + i);
            require(a.getWidth() > 0 && a.getHeight() > 0 && a.getX() >= 0 && a.getY() >= 0
                    && a.getX() + a.getWidth() <= ui.width && a.getY() + a.getHeight() <= ui.height,
                    "widget outside viewport at index " + i);
            for (AbstractWidget b : widgets) {
                require(a.getX() >= b.getX() + b.getWidth() || b.getX() >= a.getX() + a.getWidth()
                        || a.getY() >= b.getY() + b.getHeight() || b.getY() >= a.getY() + a.getHeight(),
                        "overlap between indices " + widgets.indexOf(b) + " and " + i);
            }
            widgets.add(a);
        }
        require(widgets.size() == labels.length, "missing controls");
        tab(mc);
        int first = widgets.indexOf(ui.getFocused());
        require(first >= 0, "Tab did not enter screen");
        for (int i = 0; i <= widgets.size(); i++) {
            if (i > 0) tab(mc);
            int expected = (first + i) % widgets.size();
            for (int j = 0; j < widgets.size(); j++) {
                AbstractWidget a = widgets.get(j);
                require((ui.getFocused() == a) == (j == expected) && a.isFocused() == (j == expected),
                        "Tab order or focus mismatch, expected index " + expected + " at step " + i);
            }
        }
        LOG.info("BA_CLIENT ACCESS layout={} screen={} gui={}x{} tabStops={} wrapped=true",
                SIZES.get(index).id(), ui.getClass().getSimpleName(), ui.width, ui.height, widgets.size());
    }

    private static boolean isDetails(AbstractWidget a) {
        return "BattleTextBox".equals(a.getClass().getSimpleName());
    }

    private String details(Minecraft mc) {
        for (var child : mc.screen.children())
            if (child instanceof AbstractWidget a && isDetails(a)) return a.getMessage().getString();
        throw failure("missing preview");
    }

    private AbstractButton button(Minecraft mc, String label) {
        for (var child : mc.screen.children())
            if (child instanceof AbstractButton a && label.equals(a.getMessage().getString())) return a;
        throw failure("missing button " + label);
    }

    private boolean ready(Minecraft mc, String label) {
        var server = mc.getSingleplayerServer();
        return mc.isPaused() && server != null && server.isPaused() && button(mc, label).getTooltip() == null;
    }

    private void tab(Minecraft mc) {
        Screen ui = mc.screen;
        mc.setLastInputType(InputType.KEYBOARD_TAB);
        // Screen can move focus while returning false. Check the actual focus path instead.
        ui.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
        require(mc.screen == ui && ui.getFocused() != null, "Tab left screen or lost focus");
    }

    private void focus(Minecraft mc, String label) {
        AbstractButton target = button(mc, label);
        for (int i = 0; i < mc.screen.children().size(); i++) {
            tab(mc);
            if (mc.screen.getFocused() == target && target.isFocused()) {
                focused = target;
                return;
            }
        }
        throw failure("Tab could not reach " + label);
    }

    private void enterFocused(Minecraft mc) {
        require(focused != null && mc.screen.getFocused() == focused && focused.isFocused()
                && focused.visible && focused.active && focused.getTooltip() == null, "lost or blocked Enter target");
        require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Enter unhandled");
    }

    private void press(Minecraft mc, String label) {
        focus(mc, label);
        enterFocused(mc);
    }

    private void escape(Minecraft mc) {
        mc.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
    }

    private void frame(Minecraft mc, String name) throws IOException {
        Size s = SIZES.get(index);
        require(focused != null && mc.screen.getFocused() == focused && focused.isFocused(), "lost focus before frame");
        Path path = mc.gameDirectory.toPath().resolve("frames").resolve("access-" + s.id() + "-" + name + ".png");
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image.getWidth() == s.width && image.getHeight() == s.height, "wrong capture size");
            image.writeToFile(path);
        }
        frames++;
    }

    private void next(Phase next) {
        phase = next;
        since = Util.getMillis();
        rendered = 0;
    }

    private IllegalStateException failure(String reason) {
        return new IllegalStateException("ACCESS " + SIZES.get(index).id() + " " + phase + " " + reason);
    }

    private void require(boolean condition, String reason) {
        if (!condition) throw failure(reason);
    }
}
