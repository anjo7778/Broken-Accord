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
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.fml.ModList;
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
        TERRAIN_LOAD, TERRAIN_SETUP, TERRAIN_DRAW, TERRAIN_DEPLOY, TERRAIN_EXIT, TERRAIN_RESTORE, TERRAIN_CLEAN, TERRAIN_DONE,
        POINTER_MOVE, POINTER_WAIT, POINTER_SETUP, POINTER_DEPLOY,
        POINTER_SCALE, POINTER_SLOT, POINTER_WATCH,
        NEW, RESIZE, SCALE, LAYOUT, TITLE_FRAME, STILL, STILL_AGAIN, CUSTOM_FOCUS, CUSTOM, PLAY_FRAME,
        PLAY_SCROLL, PLAY_DOWN, PLAY_UP, PLAY_PAGE, PLAY_WHEEL, PLAY_END, PLAY_TOP, PLAY_ESC,
        DEMO, SETUP_FRAME, DEPLOY, SHOW_WATCH, INSPECT_EDC, INSPECT_OTHER, RETURN_EDC,
        REST, TURN, TILT, DRAG, RESET, EDC_READY, NATO_READY,
        INSPECT_NATO, RETURN_NATO, FINAL_OPEN, FINAL_INSPECT, FINAL_RETURN, SETUP_BACK, WORLD_BACK,
        REOPEN, DEPLOY_ESC, SETUP_ESC, WORLD_ESC, RETURN, IDLE_READ, READY, DONE
    }
    private Phase phase = Phase.NEW;
    private int index, rendered, frames, enters, submissions;
    private long since;
    private int ticks;
    private boolean listening, firstHome;
    private long firstStarted;
    private long stillStarted;
    private Role displayed;
    private boolean gunView;
    private float restYaw, restPitch;
    private int rotations;
    private final java.util.EnumMap<Role, ItemStack> displayedSlots = new java.util.EnumMap<>(Role.class);
    private static final String FIGURE = "Soldier preview, appearance only";
    private static final String MODEL = "Weapon view";
    private View baseline;
    private final List<ItemStack> originalSlots = new ArrayList<>();
    private String natoPreview;
    private int inspectedStacks;
    private CompletableFuture<Reply> reading;
    private AbstractWidget focused;
    private boolean confirming, inspectedBeforeSubmit;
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
        require(firstHome && !BattleUi.reducedMotion(), "missing initial Home or unexpected motion setting");
        BattleUi.connect(guard);
        for (Role role : Role.values())
            require(BattleUi.previewWeapon(role).isEmpty(), "preview issued outside a world");
        next(Phase.RESIZE);
        return true;
    }

    public boolean beginSetup(View view) {
        if (phase != Phase.DEMO) return false;
        baseline = view;
        var inv = Minecraft.getInstance().player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) originalSlots.add(inv.getItem(i).copy());
        idle(view);
        index = 0;
        next(Phase.RESIZE);
        return true;
    }

    private void beforeFrame(RenderFrameEvent.Pre event) {
        if (firstHome || phase != Phase.NEW) return;
        var mc = Minecraft.getInstance();
        firstStarted = mc.screen instanceof BattleTitleScreen && mc.getOverlay() == null && mc.level == null
                ? System.nanoTime() : 0L;
    }

    private void afterFrame(RenderFrameEvent.Post event) {
        long renderEnd = System.nanoTime();
        var mc = Minecraft.getInstance();
        if (mc.getOverlay() != null || phase == Phase.DONE) return;
        rendered++;
        if (firstHome || phase != Phase.NEW || firstStarted == 0L
                || !(mc.screen instanceof BattleTitleScreen) || mc.level != null) return;
        try {
            var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
            require(home.equals(mc.gameDirectory.toPath().toRealPath())
                    && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                    && home.getFileName().toString().startsWith("ba-client-")
                    && mc.getWindow().getGuiScale() == 2, "unexpected initial Home");
            save(mc, new Size(1280, 720, 2), "firsthome");
            firstHome = true;
            LOG.info("BA_CLIENT FIRST_HOME width=1280 height=720 scale=2 frameUs={}",
                    (renderEnd - firstStarted) / 1000);
        } catch (IOException | RuntimeException err) {
            unexpected = "initial Home " + err.getClass().getSimpleName();
        }
    }

    /** Return true while the driver must leave its step, captures and futures alone. */
    public boolean tick(Minecraft mc, KeyMapping menu) throws IOException {
        if (phase == Phase.NEW && !listening) {
            require(Boolean.getBoolean("brokenaccord.clientSmoke") && "true".equals(System.getenv("GITHUB_ACTIONS"))
                    && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                    && "Linux".equals(System.getenv("RUNNER_OS")) && "false".equals(System.getenv("BA_ISOLATED_SCENE")),
                    "ordinary hosted client only");
            NeoForge.EVENT_BUS.addListener(this::beforeFrame);
            NeoForge.EVENT_BUS.addListener(this::afterFrame);
            listening = true;
        }
        if (unexpected != null) throw failure(unexpected);
        if (phase == Phase.READY && enters == 3 && !inspectedBeforeSubmit) next(Phase.FINAL_OPEN);
        if (phase == Phase.NEW || phase == Phase.DEMO || phase == Phase.READY || phase == Phase.DONE) return false;
        Size s = SIZES.get(index);
        var w = mc.getWindow();
        if (Util.getMillis() - since > (phase == Phase.TERRAIN_SETUP || phase == Phase.TERRAIN_CLEAN
                || phase == Phase.POINTER_WAIT || phase == Phase.POINTER_SETUP ? 45_000 : 20_000)) throw failure("timeout screen=" + mc.screen
                + " actual=" + w.getWidth() + "x" + w.getHeight() + " scale=" + w.getGuiScale());
        if (mc.getOverlay() != null || rendered == 0) return true;
        ticks++;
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
                    AbstractButton quick = button(mc, "Play Breakthrough");
                    boolean initial = mc.screen.getFocused() != null;
                    if (!initial) tab(mc);
                    require(mc.screen.getFocused() == quick && quick.isFocused() && quick.active
                            && quick.visible && quick.getTooltip() == null, "first focus must be Play Breakthrough");
                    LOG.info("BA_CLIENT ACCESS first={} action=quick via={}", s.id(), initial ? "initial" : "tab");
                    checkLayout(mc, "Play Breakthrough", "Custom Games", "Minecraft Worlds", "Settings", "Mods",
                            "Standard title screen", "Quit");
                    escape(mc);
                    screen(mc, BattleTitleScreen.class);
                    focus(mc, "Play Breakthrough");
                    next(Phase.TITLE_FRAME);
                } else {
                    screen(mc, BattleSetupScreen.class);
                    if (!ready(mc, "Choose side")) return true;
                    checkLayout(mc, "Bots per side: 8", "NATO tickets: 30", mc.screen.width == 320 ? "Sector seconds: 120" : "Seconds per sector: 120",
                            null, "Back", "Refresh", "Choose side");
                    focus(mc, "Choose side");
                    next(Phase.SETUP_FRAME);
                }
            }
            case TITLE_FRAME -> {
                require(!BattleUi.reducedMotion(), "default motion was not restored");
                frame(mc, "title");
                motion(true);
                next(Phase.STILL);
            }
            case STILL -> {
                frame(mc, "still");
                stillStarted = System.nanoTime();
                next(Phase.STILL_AGAIN);
            }
            case STILL_AGAIN -> {
                long elapsed = System.nanoTime() - stillStarted;
                if (elapsed < 2_000_000_000L) return true;
                require(BattleUi.reducedMotion() && rendered >= 2, "insufficient reduced frames");
                LOG.info("BA_CLIENT ACCESS still case={} intervalMs={} frames={} fps={}",
                        s.id(), elapsed / 1_000_000, rendered, rendered * 1_000_000_000.0 / elapsed);
                frame(mc, "stillagain");
                motion(false);
                focus(mc, "Custom Games");
                next(Phase.CUSTOM_FOCUS);
            }
            case CUSTOM_FOCUS -> {
                frame(mc, "customfocus");
                enterFocused(mc);
                screen(mc, BattlePlayScreen.class);
                next(Phase.CUSTOM);
            }
            case CUSTOM -> {
                screen(mc, BattlePlayScreen.class);
                checkLayout(mc, "Choose a world", "Create a world", "Quick demo world", null, "Back");
                focus(mc, "Back");
                next(Phase.PLAY_FRAME);
            }
            case PLAY_FRAME -> {
                frame(mc, "play");
                enterFocused(mc);
                screen(mc, BattleTitleScreen.class);
                var custom = button(mc, "Custom Games");
                mc.setLastInputType(InputType.MOUSE);
                require(custom.active && custom.visible && custom.getTooltip() == null
                        && mc.screen.mouseClicked(custom.getX() + custom.getWidth() / 2.0,
                        custom.getY() + custom.getHeight() / 2.0, 0), "Custom Games click unhandled");
                screen(mc, BattlePlayScreen.class);
                next(Phase.PLAY_SCROLL);
            }
            case PLAY_SCROLL -> {
                screen(mc, BattlePlayScreen.class);
                require(mc.level == null && mc.getSingleplayerServer() == null, "world opened on Custom Game");
                focusInstructions(mc);
                var message = focused.getMessage().getString();
                require(message.startsWith("Back up existing worlds first.")
                        && message.endsWith("You can delete Broken Accord Demo from Minecraft Worlds when finished."),
                        "missing warning or deletion instructions");
                int lines = mc.font.split(focused.getMessage(), focused.getWidth() - 14).size();
                require(lines > 0 && lines <= 96, "unexpected instruction length");
                // The three formerly clipped layouts must have more lines than fit.
                boolean narrow = s.height / s.scale <= 270;
                overflow = scrollKey(mc, GLFW.GLFW_KEY_DOWN);
                require(overflow || !narrow, "compact instructions did not scroll");
                if (!overflow) {
                    require(mc.screen.getFocused() == button(mc, "Back"), "Down did not leave a fitting box");
                    focusInstructions(mc);
                }
                next(Phase.PLAY_DOWN);
            }
            case PLAY_DOWN -> {
                scrollFrame(mc, "scrolldown");
                if (overflow) require(scrollKey(mc, GLFW.GLFW_KEY_UP), "Up did not reverse Down");
                next(Phase.PLAY_UP);
            }
            case PLAY_UP -> {
                scrollFrame(mc, "scrollup");
                require(scrollKey(mc, GLFW.GLFW_KEY_PAGE_DOWN) == overflow, "Page Down mismatch");
                next(Phase.PLAY_PAGE);
            }
            case PLAY_PAGE -> {
                scrollFrame(mc, "scrollpage");
                require(scrollKey(mc, GLFW.GLFW_KEY_PAGE_UP) == overflow, "Page Up mismatch");
                require(!scrollKey(mc, GLFW.GLFW_KEY_PAGE_UP), "page did not return to warning");
                // Four fractional inputs must accumulate. The inverse wheel action must also be effective.
                if (overflow) wheel(mc, -0.25, 4);
                next(Phase.PLAY_WHEEL);
            }
            case PLAY_WHEEL -> {
                scrollFrame(mc, "scrollwheel");
                if (overflow) {
                    require(wheel(mc, 1.0, 1), "fractional wheel did not move");
                    require(!wheel(mc, 1.0, 1), "inverse wheel did not reach start");
                    require(wheel(mc, -1.0, 1), "wheel did not advance");
                }
                pages(mc, GLFW.GLFW_KEY_PAGE_DOWN);
                next(Phase.PLAY_END);
            }
            case PLAY_END -> {
                scrollFrame(mc, "scrollend");
                require(!scrollKey(mc, GLFW.GLFW_KEY_DOWN) && mc.screen.getFocused() == button(mc, "Back"),
                        "focus trapped at bottom of Custom Game");
                focusInstructions(mc);
                require((pages(mc, GLFW.GLFW_KEY_PAGE_UP) > 0) == overflow, "lost scroll position on focus");
                next(Phase.PLAY_TOP);
            }
            case PLAY_TOP -> {
                scrollFrame(mc, "scrolltop");
                require(!scrollKey(mc, GLFW.GLFW_KEY_UP)
                        && mc.screen.getFocused() == button(mc, "Quick demo world"), "focus trapped at top");
                LOG.info("BA_CLIENT ACCESS scroll={} overflow={} arrows=true pages=true wheel={} ends=true frames=6 world=false",
                        s.id(), overflow, overflow ? "fractional" : "fits");
                next(Phase.PLAY_ESC);
            }
            case PLAY_ESC -> {
                screen(mc, BattlePlayScreen.class);
                escape(mc);
                screen(mc, BattleTitleScreen.class);
                LOG.info("BA_CLIENT ACCESS direct={} custom=enter,mouse return=back,escape", s.id());
                require(mc.level == null && mc.getSingleplayerServer() == null, "world opened before demo");
                finishRow(Phase.DEMO);
            }
            case SETUP_FRAME -> {
                if (ticks < 12) return true;
                require(baseline.route().equals(BattleUi.shownView().route()), "changed setup geography");
                terrain("setup");
                frame(mc, "setup");
                motion(true);
                enterFocused(mc);
                next(Phase.DEPLOY);
            }
            case DEPLOY -> {
                screen(mc, BattleDeployScreen.class);
                if (!ready(mc, "Deploy")) return true;
                checkLayout(mc, "NATO rifleman", "EDC rifleman", "Watch with HUD", slot(Role.NATO),
                        null, FIGURE, "Back", "Refresh", "Deploy");
                selected(mc, Role.NATO, false);
                startTurn(mc, Role.NATO, false);
            }
            case SHOW_WATCH -> {
                frame(mc, "spectate");
                press(mc, "EDC rifleman");
                selected(mc, Role.EDC, false);
                startTurn(mc, Role.EDC, false);
            }
            case INSPECT_EDC, INSPECT_OTHER -> {
                Role side = phase == Phase.INSPECT_EDC ? Role.EDC : Role.NATO;
                weapon(mc, side);
                if (!widget(mc, 2).visible && Util.getMillis() - since < 5_000) return true;
                checkLayout(mc, "NATO rifleman", "EDC rifleman", MODEL, null, "Back", "Reset view");
                detached(mc, side);
                startTurn(mc, side, true);
            }
            case REST, TURN, TILT, DRAG, RESET -> {
                if (gunView) weapon(mc, displayed);
                else selected(mc, displayed, false);
                // Give each faction its full first model retry window before judging it.
                if (phase == Phase.REST && !gunView && index == 0 && Util.getMillis() - since < 5_100)
                    return true;
                turn(mc);
            }
            case RETURN_EDC, EDC_READY -> {
                selected(mc, Role.EDC, true);
                if (!ready(mc, "Deploy")) {
                    if (phase == Phase.EDC_READY) next(Phase.RETURN_EDC);
                    return true;
                }
                // A view reply may have arrived since the last draw. Require a frame after readiness.
                if (phase == Phase.RETURN_EDC) {
                    next(Phase.EDC_READY);
                    return true;
                }
                focused = slotWidget(mc);
                frame(mc, "slotback");
                motion(false);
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
                if (phase == Phase.WORLD_BACK) {
                    require(!BattleUi.reducedMotion() && mc.getCameraEntity() == mc.player
                            && mc.options.getCameraType().isFirstPerson() && !mc.options.hideGui, "world view leaked");
                    save(mc, s, "world");
                }
                if (phase == Phase.WORLD_ESC && index == SIZES.size() - 1) {
                    changeTerrain(mc, false);
                    next(Phase.TERRAIN_LOAD);
                    return true;
                }
                KeyMapping.click(menu.getDefaultKey());
                next(phase == Phase.WORLD_BACK ? Phase.REOPEN : Phase.RETURN);
            }
            case TERRAIN_LOAD, TERRAIN_RESTORE -> {
                boolean restore = phase == Phase.TERRAIN_RESTORE;
                require(mc.screen == null && mc.player != null && mc.level != null, "terrain world lost");
                if (mc.isPaused() || !terrainTask.isDone()) return true;
                terrainTask.join();
                if (ticks < 30 || !landmarksVisible(mc, restore)) return true;
                var missing = missingCells(mc);
                if (ticks % 60 == 0)
                    LOG.info("BA_CLIENT TERRAIN wait={} distance={} missing={} chunks={}", phase,
                            mc.options.renderDistance().get(), missing.cardinality(), mc.level.getChunkSource().getLoadedChunksCount());
                if (restore != missing.isEmpty()) return true;
                if (!readIdle()) return true;
                absent = missing;
                loaded = mc.level.getChunkSource().getLoadedChunksCount();
                LOG.info("BA_CLIENT TERRAIN open={} distance={} missing={} chunks={}", phase,
                        mc.options.renderDistance().get(), absent.cardinality(), loaded);
                KeyMapping.click(menu.getDefaultKey());
                next(restore ? Phase.TERRAIN_CLEAN : Phase.TERRAIN_SETUP);
            }
            case TERRAIN_SETUP, TERRAIN_CLEAN -> {
                if (mc.screen == null) return true;
                screen(mc, BattleSetupScreen.class);
                boolean clean = phase == Phase.TERRAIN_CLEAN;
                if (ticks % 100 == 0) LOG.info("BA_CLIENT TERRAIN map={} cursor={} unknown={} expected={} wait={}",
                        phase, observe("BattleTerrain", null, "cursor"), observe("BattleTerrain", null, "unknown"),
                        absent.cardinality(), observe("BattleTerrain", null, "wait"));
                if (!ready(mc, "Choose side") || !terrainMatches(mc, clean)) return true;
                next(clean ? Phase.TERRAIN_DONE : Phase.TERRAIN_DRAW);
            }
            case TERRAIN_DRAW -> {
                require(terrainMatches(mc, false), "terrain changed before setup capture");
                terrainShot(mc, "terrainsetup");
                press(mc, "Choose side");
                next(Phase.TERRAIN_DEPLOY);
            }
            case TERRAIN_DEPLOY -> {
                screen(mc, BattleDeployScreen.class);
                if (!ready(mc, "Deploy") || ticks < 12 || !terrainMatches(mc, false)) return true;
                selected(mc, Role.NATO, false);
                terrainShot(mc, "terraindeploy");
                escape(mc);
                screen(mc, BattleSetupScreen.class);
                escape(mc);
                next(Phase.TERRAIN_EXIT);
            }
            case TERRAIN_EXIT -> {
                if (mc.isPaused() || mc.screen != null) return true;
                changeTerrain(mc, true);
                next(Phase.TERRAIN_RESTORE);
            }
            case TERRAIN_DONE -> {
                require(terrainMatches(mc, true) && mc.options.renderDistance().get() == oldDistance,
                        "terrain restoration or distance mismatch");
                LOG.info("BA_CLIENT TERRAIN PASS frames=2 restored=true distance={} earlyWrites={} extraCancel=1",
                        oldDistance, submissions);
                escape(mc);
                next(Phase.POINTER_MOVE);
            }
            case POINTER_MOVE -> {
                if (mc.isPaused() || mc.screen != null) return true;
                if (pointerStep == LARGE_POSES || pointerStep == POSES) {
                    index = SIZES.size() - (pointerStep == POSES ? 1 : 2);
                    Size target = SIZES.get(index);
                    GLFW.glfwSetWindowSize(w.getWindow(), target.width, target.height);
                    next(Phase.POINTER_SCALE);
                    return true;
                }
                mc.options.renderDistance().set(pointerStep < POSES ? 8 : oldDistance);
                mc.options.broadcastOptions();
                positionPointer(mc);
                next(Phase.POINTER_WAIT);
            }
            case POINTER_SCALE -> {
                if (w.getWidth() != s.width || w.getHeight() != s.height || mc.isPaused() || mc.screen != null)
                    return true;
                require(w.calculateScale(s.scale, false) == s.scale, "unsupported pointer scale");
                mc.options.guiScale().set(s.scale);
                mc.resizeDisplay();
                mc.options.renderDistance().set(pointerStep < POSES ? 8 : oldDistance);
                mc.options.broadcastOptions();
                positionPointer(mc);
                next(Phase.POINTER_WAIT);
            }
            case POINTER_WAIT -> {
                if (mc.isPaused() || mc.screen != null || !terrainTask.isDone()) return true;
                terrainTask.join();
                if (ticks < (routeEdit(pointerStep) ? 30 : 6) || !pointerReady(mc)) return true;
                KeyMapping.click(menu.getDefaultKey());
                next(Phase.POINTER_SETUP);
            }
            case POINTER_SETUP -> {
                if (mc.screen == null) return true;
                screen(mc, BattleSetupScreen.class);
                if (!ready(mc, "Choose side")) return true;
                if (pointerStep == POSES) {
                    if (!south.route().equals(BattleUi.shownView().route())
                            || !baseline.revision().equals(BattleUi.shownView().revision())) return true;
                    require(mc.options.renderDistance().get() == oldDistance && w.getGuiScale() == 2
                            && w.getWidth() == 1280 && w.getHeight() == 720 && mc.getCameraEntity() == mc.player
                            && mc.options.getCameraType().isFirstPerson() && !mc.options.hideGui && atPose(mc)
                            && !BattleUi.reducedMotion(), "pointer view not restored");
                    require(centered == 3 * SIZES.size() && submissions == 0, "missing centered or early submission");
                    require(compactFrames == 32 && pointerCanceled == POSES && frames == 251,
                            "compact frames or cancellations missing");
                    LOG.info("BA_CLIENT POINTER PASS frames=80 restored=true distance={} earlyWrites={} extraCancel=32",
                            oldDistance, submissions);
                    LOG.info("BA_CLIENT COMPACT PASS cases=8 frames=32 labels=true cache=true viewRestored=true earlyWrites=0");
                    next(Phase.IDLE_READ);
                } else if (pointerSample(mc, false)) {
                    press(mc, "Choose side");
                    next(Phase.POINTER_DEPLOY);
                }
            }
            case POINTER_DEPLOY -> {
                screen(mc, BattleDeployScreen.class);
                if (!ready(mc, "Deploy") || !pointerSample(mc, true)) return true;
                selected(mc, Role.NATO, false);
                if (compact(pointerStep)) {
                    focus(mc, slot(Role.NATO));
                    next(Phase.POINTER_SLOT);
                } else closePointer(mc);
            }
            case POINTER_SLOT -> {
                selected(mc, Role.NATO, true);
                if (!ready(mc, "Deploy") || !pointerSample(mc, true)) return true;
                press(mc, "Watch with HUD");
                next(Phase.POINTER_WATCH);
            }
            case POINTER_WATCH -> {
                screen(mc, BattleDeployScreen.class);
                if (!ready(mc, "Watch with HUD")) return true;
                require(!slotWidget(mc).visible && !widget(mc, 5).visible
                        && mc.screen.getFocused() == widget(mc, 2), "compact spectator focus or weapon");
                if (!pointerSample(mc, true)) return true;
                press(mc, "NATO rifleman");
                selected(mc, Role.NATO, false);
                closePointer(mc);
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
                selected(mc, Role.NATO, false);
                press(mc, slot(Role.NATO));
                next(Phase.INSPECT_NATO);
            }
            case INSPECT_NATO, FINAL_INSPECT -> {
                weapon(mc, Role.NATO);
                press(mc, "EDC rifleman");
                weapon(mc, Role.EDC);
                escape(mc);
                next(phase == Phase.INSPECT_NATO ? Phase.RETURN_NATO : Phase.FINAL_RETURN);
            }
            case FINAL_OPEN -> {
                screen(mc, BattleDeployScreen.class);
                if (!ready(mc, "Deploy")) return true;
                selected(mc, Role.NATO, false);
                press(mc, slot(Role.NATO));
                next(Phase.FINAL_INSPECT);
            }
            case FINAL_RETURN -> {
                selected(mc, Role.NATO, true);
                if (!ready(mc, "Deploy") || !readIdle()) return true;
                unchangedInventory(mc, ItemStack.EMPTY, ItemStack.EMPTY);
                inspectedBeforeSubmit = true;
                next(Phase.READY);
            }
            case RETURN_NATO, NATO_READY -> {
                selected(mc, Role.NATO, true);
                if (!ready(mc, "Deploy")) {
                    if (phase == Phase.NATO_READY) next(Phase.RETURN_NATO);
                    return true;
                }
                if (phase == Phase.RETURN_NATO) {
                    next(Phase.NATO_READY);
                    return true;
                }
                focused = slotWidget(mc);
                frame(mc, "slotescape");
                LOG.info("BA_CLIENT ACCESS weapons case={} spectatorHidden=true edcBack=true natoEscape=true slotFocus=true", s.id());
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
            case 0 -> "Custom Games";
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
                && inspectedBeforeSubmit && firstHome && !BattleUi.reducedMotion()
                && scrollFrames == 6 * SIZES.size()
                && rotations == 4 * SIZES.size() && frames == 3 + 28 * SIZES.size() + 2 * LARGE_POSES + compactFrames, "missing evidence or confirmation");
        var stack = Minecraft.getInstance().player.getMainHandItem();
        String issued;
        if (ModList.get().isLoaded("tacz")) {
            try {
                var api = Class.forName("com.tacz.guns.api.item.IGun");
                var gun = api.getMethod("getIGunOrNull", ItemStack.class).invoke(null, stack);
                require(gun != null, "missing NATO rifle");
                issued = api.getMethod("getGunId", ItemStack.class).invoke(gun, stack).toString();
                require(issued.equals("tacz:m4a1"), "inspected EDC weapon replaced the selected NATO kit");
            } catch (ReflectiveOperationException e) {
                throw failure("cannot inspect issued rifle " + e.getClass().getSimpleName());
            }
        } else {
            require(stack.is(Items.BOW), "missing NATO bow");
            issued = "minecraft:bow";
        }
        require(inspectedStacks == 2 * SIZES.size() && issued.equals(natoPreview),
                "missing inspection or different issued primary");
        LOG.info("BA_CLIENT ACCESS selected=NATO inspected=EDC submitted=NATO issued={}", issued);
        BattleUi.connect(BattleGateway.LIVE);
        next(Phase.DONE);
        LOG.info("BA_CLIENT ACCESS PASS cases=6 frames=251 cancellations=45 earlyWrites=0 natoEnter=1");
    }

    private void unchangedInventory(Minecraft mc, ItemStack one, ItemStack two) {
        var inv = mc.player.getInventory();
        require(originalSlots.size() == inv.getContainerSize(), "inventory size changed");
        for (int i = 0; i < originalSlots.size(); i++) {
            ItemStack live = inv.getItem(i);
            require(ItemStack.matches(originalSlots.get(i), live), "inventory changed at " + i);
            if (!live.isEmpty()) require(live != one && live != two, "preview borrowed live slot " + i);
        }
    }

    private void detached(Minecraft mc, Role role) {
        ItemStack a = displayedSlots.get(role);
        ItemStack b = BattleUi.previewWeapon(role);
        ItemStack c = BattleUi.previewWeapon(role);
        var cache = (java.util.Map<?, ?>) observe("BattlePreview", null, "BUILT");
        require(a != null && cache.get(role) == a && !a.isEmpty() && a.getCount() == 1
                && a != b && b != c && a != c && ItemStack.matches(b, c) && a.getItem() == b.getItem(),
                "missing, shared or inconsistent preview for " + role);
        unchangedInventory(mc, a, b);
        unchangedInventory(mc, c, ItemStack.EMPTY);
        var entries = (List<?>) observe("BattleWeaponModel", null, "CACHE");
        require(entries.stream().anyMatch(entry -> ItemStack.isSameItemSameComponents(a,
                (ItemStack) observe("BattleWeaponModel$Entry", entry, "stack"))
                && observe("BattleWeaponModel$Entry", entry, "fit") != null), "missing measured weapon model");
        boolean rifles = ModList.get().isLoaded("tacz");
        require(BattleUi.shownView().rifleKits() == rifles, "incorrect loadout mode");
        String id;
        if (rifles) {
            try {
                var api = Class.forName("com.tacz.guns.api.item.IGun");
                var gun = api.getMethod("getIGunOrNull", ItemStack.class).invoke(null, a);
                require(gun != null, "missing preview gun");
                id = api.getMethod("getGunId", ItemStack.class).invoke(gun, a).toString();
                require(id.equals(role == Role.NATO ? "tacz:m4a1" : "tacz:ak47")
                        && id.equals(api.getMethod("getGunId", ItemStack.class).invoke(gun, b).toString())
                        && Integer.valueOf(29).equals(api.getMethod("getCurrentAmmoCount", ItemStack.class).invoke(gun, a))
                        && Boolean.TRUE.equals(api.getMethod("hasBulletInBarrel", ItemStack.class).invoke(gun, a)),
                        "wrong faction, magazine or chamber for " + role);
            } catch (ReflectiveOperationException e) {
                throw failure("cannot inspect preview " + e.getClass().getSimpleName());
            }
        } else {
            require(a.is(Items.BOW) && !a.isDamaged(), "missing intact bow preview");
            id = "minecraft:bow";
        }
        if (role == Role.NATO) natoPreview = id;
        inspectedStacks++;
        LOG.info("BA_CLIENT ACCESS preview case={} side={} id={} detached=true slots={}",
                SIZES.get(index).id(), role, id, originalSlots.size());
    }

    private void finishRow(Phase end) {
        displayedSlots.clear();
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
        unchangedInventory(Minecraft.getInstance(), ItemStack.EMPTY, ItemStack.EMPTY);
        return true;
    }

    private void idle(View v) {
        require(submissions == 0 && v.stage() == Stage.SETUP && v.role() == Role.NONE
                && v.objective() == null && v.result() == null && v.revision().equals(baseline.revision())
                && v.dimension().equals(baseline.dimension()) && v.freeSlots() == baseline.freeSlots()
                && v.settings().equals(baseline.settings()), "battle, role or inventory changed before confirmation");
    }

    // The fixture uses the real presentation flag in memory. The driver's later Settings
    // pass owns the file and requires that no preferences have been saved yet.
    private void motion(boolean reduced) {
        try {
            var flag = Class.forName("org.brokenaccord.client.ui.BattleOptions").getDeclaredField("reducedMotion");
            flag.setAccessible(true);
            flag.setBoolean(null, reduced);
            require(BattleUi.reducedMotion() == reduced, "wrong motion mode");
        } catch (ReflectiveOperationException e) {
            throw failure("cannot select motion mode");
        }
    }

    private AbstractWidget widget(Minecraft mc, int i) {
        return (AbstractWidget) mc.screen.children().get(i);
    }

    // Observe the screen's live data without requesting a model, a map sample or a chunk.
    private Object observe(String owner, Object object, String name) {
        try {
            var field = Class.forName("org.brokenaccord.client.ui." + owner).getDeclaredField(name);
            field.setAccessible(true);
            return field.get(object);
        } catch (ReflectiveOperationException e) {
            throw failure("missing observation " + owner + "." + name);
        }
    }

    // Only after all ordinary cancellations, in the driver's private, fresh flat Quick Demo.
    // All edits are on the integrated server. The client observes packets and the real menu cache.
    private record Mark(BlockPos pos, BlockState original, BlockState varied) {}
    private final List<Mark> marks = new ArrayList<>();
    private CompletableFuture<Void> terrainTask;
    private int oldDistance, loaded;
    private java.util.BitSet absent;
    private int[] setupHeights, setupColors;

    // Six-size matrix uses the untouched demo. Then pin each route with real commands so
    // the preview does not rotate or translate with the owner. Keep the original 24 poses.
    private static final int LARGE_POSES = 24, POSES = LARGE_POSES + 8;
    private static final List<String> COMPACT = List.of("on", "near", "clear", "second");
    private int compactFrames, pointerCanceled;

    private static boolean compact(int step) { return step >= LARGE_POSES && step < POSES; }
    private static boolean eastRoute(int step) { return step >= 12 && step < 24 || step >= 28 && step < POSES; }
    private static boolean routeEdit(int step) {
        return step == 0 || step == 12 || step == LARGE_POSES || step == 28 || step == POSES;
    }

    private void closePointer(Minecraft mc) {
        escape(mc);
        screen(mc, BattleSetupScreen.class);
        escape(mc);
        require(mc.screen == null && submissions == 0 && !guard.pending(), "pointer cancellation");
        pointerCanceled++;
        pointerStep++;
        next(Phase.POINTER_MOVE);
    }

    private static int heading(int step) {
        return compact(step) ? (eastRoute(step) ? 1 : 0) : step % 4;
    }
    private static final List<String> FACINGS = List.of("south", "east", "north", "west");
    private static final List<String> RANGES = List.of("on", "near", "clear");
    private int centered;

    private static net.minecraft.world.phys.Vec3 pose(Point a, int step) {
        if (compact(step)) {
            boolean east = eastRoute(step);
            int along = step % 4 == 3 ? 32 : 0;
            int across = switch (step % 4) { case 1 -> 2; case 2 -> 12; default -> 0; };
            return new net.minecraft.world.phys.Vec3(a.x() + 0.5 + (east ? along : across), a.y(),
                    a.z() + 0.5 + (east ? across : along));
        }
        int offset = switch (step / 4 % 3) { case 0 -> 0; case 1 -> 2; default -> 12; };
        return new net.minecraft.world.phys.Vec3(a.x() + 0.5 + (step < 12 ? offset : 0), a.y(),
                a.z() + 0.5 + (step >= 12 ? offset : 0));
    }

    private int pointerStep;
    private View south;
    private net.minecraft.world.phys.Vec3 southPosition;
    private float southYaw, southPitch;
    private int[] pointerHeights, pointerColors;

    // Restricted to the disposable, cheat-enabled custom demo after the restored south trial.
    private void positionPointer(Minecraft mc) throws IOException {
        var server = mc.getSingleplayerServer();
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        require(firstHome && enters == 2 && submissions == 0 && server != null && !server.isPublished()
                && server.isSingleplayer() && mc.player != null && mc.level != null
                && server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toRealPath()
                        .startsWith(home.resolve("saves")), "wrong pointer demo");
        if (pointerStep == 0) {
            south = baseline;
            southPosition = mc.player.position();
            southYaw = mc.player.getYRot();
            southPitch = mc.player.getXRot();
        }
        var owner = mc.player.getUUID();
        Point a = south.route().getFirst();
        int step = pointerStep;
        boolean east = eastRoute(step);
        var target = step == POSES ? southPosition : pose(a, step);
        float yaw = step == POSES ? southYaw : -90 * heading(step);
        terrainTask = CompletableFuture.runAsync(() -> {
            var player = server.getPlayerList().getPlayer(owner);
            var level = server.overworld();
            require(player != null && player.level() == level && server.getPlayerCount() == 1
                    && server.isSingleplayerOwner(player.getGameProfile()) && player.isAlive()
                    && player.createCommandSourceStack().hasPermission(2), "east demo owner required");
            var commands = server.getCommands();
            if (step != 0 && routeEdit(step))
                commands.performPrefixedCommand(player.createCommandSourceStack(), "ba reset");
            if (step != POSES && routeEdit(step)) {
                for (int offset : new int[] {0, 32}) {
                    player.teleportTo(level, a.x() + 0.5 + (east ? offset : 0), a.y(),
                            a.z() + 0.5 + (east ? 0 : offset), east ? -90 : 0, 0);
                    commands.performPrefixedCommand(player.createCommandSourceStack(), "ba sector 6");
                }
            }
            player.teleportTo(level, target.x, target.y, target.z, yaw, step == POSES ? southPitch : 0);
            require(player.position().distanceToSqr(target) < 0.0001 && player.getDirection().getName()
                    .equals(step == POSES ? a.facing() : FACINGS.get(heading(step))), "server pointer pose");
        }, server);
    }

    private boolean atPose(Minecraft mc) {
        var destination = pointerStep == POSES ? southPosition : pose(south.route().getFirst(), pointerStep);
        float yaw = pointerStep == POSES ? southYaw : -90 * heading(pointerStep);
        return mc.player != null && mc.player.position().distanceToSqr(destination) < 0.0001
                && Math.abs(net.minecraft.util.Mth.wrapDegrees(mc.player.getYRot() - yaw)) < 0.1
                && Math.abs(mc.player.getXRot() - (pointerStep == POSES ? southPitch : 0)) < 0.1;
    }

    private boolean pointerReady(Minecraft mc) {
        Point a = south.route().getFirst();
        boolean east = eastRoute(pointerStep);
        if (mc.level == null || !atPose(mc)) return false;
        if (pointerStep < POSES) {
            int missing = missingCells(mc, a.x() - (east ? 48 : 64), a.z() - (east ? 64 : 48)).cardinality();
            if (ticks % 80 == 0) LOG.info("BA_CLIENT POINTER wait={} missing={} distance={} owner={} yaw={}",
                    pointerStep, missing, mc.options.renderDistance().get(), mc.player.position(), mc.player.getYRot());
            if (missing != 0) return false;
        }
        if (reading == null) reading = BattleGateway.LIVE.read();
        Reply reply = reading.getNow(null);
        if (reply == null) return false;
        reading = null;
        var expected = east ? List.of(new Point(a.x(), a.y(), a.z(), "east", 6),
                new Point(a.x() + 32, a.y(), a.z(), "east", 6)) : south.route();
        View actual = reply.view();
        require(reply.accepted() && actual.route().equals(expected)
                && actual.dimension().equals(south.dimension()) && actual.freeSlots() == south.freeSlots()
                && actual.settings().equals(south.settings()), "pointer geometry or setup changed");
        require(actual.revision().equals(baseline.revision()) == !routeEdit(pointerStep),
                "only route edits may change the demo revision");
        baseline = actual;
        idle(actual);
        unchangedInventory(mc, ItemStack.EMPTY, ItemStack.EMPTY);
        return true;
    }

    private boolean pointerSample(Minecraft mc, boolean deploy) throws IOException {
        Point first = baseline.route().getFirst();
        boolean east = eastRoute(pointerStep);
        if (ticks < 12 || !baseline.revision().equals(BattleUi.shownView().revision())
                || !baseline.route().equals(BattleUi.shownView().route())
                || !baseline.route().equals(observe("BattleTerrain", null, "route"))
                || (int) observe("BattleTerrain", null, "cursor") != 0
                || (int) observe("BattleTerrain", null, "unknown") != 0) return false;
        require((int) observe("BattleTerrain", null, "west") == first.x() - (east ? 48 : 64)
                && (int) observe("BattleTerrain", null, "north") == first.z() - (east ? 64 : 48)
                && (int) observe("BattleTerrain", null, "step") == 1, "pointer bounds");
        int[] heights = (int[]) observe("BattleTerrain", null, "HEIGHTS");
        int[] colors = (int[]) observe("BattleTerrain", null, "COLORS");
        require(heights.length == 16384 && java.util.Arrays.stream(heights).noneMatch(h -> h == Integer.MIN_VALUE),
                "incomplete pointer terrain");
        if (!deploy) {
            pointerHeights = heights.clone();
            pointerColors = colors.clone();
        } else {
            require(java.util.Arrays.equals(pointerHeights, heights) && java.util.Arrays.equals(pointerColors, colors),
                    "pointer deployment terrain differs");
        }
        require(atPose(mc), "owner moved before pointer capture");
        idle(BattleUi.shownView());
        unchangedInventory(mc, ItemStack.EMPTY, ItemStack.EMPTY);
        String page;
        if (compact(pointerStep)) {
            require(mc.screen.width == 320 && mc.screen.height == 240 && mc.getWindow().getGuiScale() == 4,
                    "compact dimensions");
            if (!deploy) {
                String description = details(mc);
                require(description.contains("1. Checkpoint") && description.contains("2. Village"), "route labels");
            }
            String state = switch (phase) {
                case POINTER_SETUP -> "setup";
                case POINTER_DEPLOY -> "deploy";
                case POINTER_SLOT -> "slot";
                case POINTER_WATCH -> "spectate";
                default -> throw failure("invalid compact frame");
            };
            page = "compact" + first.facing() + COMPACT.get(pointerStep % 4) + state;
            compactFrames++;
        } else {
            page = "pointer" + first.facing() + RANGES.get(pointerStep / 4 % 3)
                    + FACINGS.get(pointerStep % 4) + (deploy ? "deploy" : "setup");
        }
        save(mc, SIZES.get(index), page);
        LOG.info("BA_CLIENT POINTER page={} owner={} yaw={} route={} earlyWrites={}", page,
                mc.player.position(), mc.player.getYRot(), baseline.route(), submissions);
        return true;
    }

    private void changeTerrain(Minecraft mc, boolean restore) throws IOException {
        var server = mc.getSingleplayerServer();
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        require(firstHome && enters == 2 && submissions == 0 && server != null && !server.isPublished()
                && server.isSingleplayer() && mc.player != null && mc.level != null
                && server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toRealPath()
                        .startsWith(home.resolve("saves")), "wrong terrain save");
        Point first = baseline.route().getFirst();
        if (!restore) {
            require(marks.isEmpty() && first.facing().equals("south"), "expected flat south demo");
            oldDistance = mc.options.renderDistance().get();
            require(oldDistance == 5, "unexpected starting render distance");
            BlockPos base = new BlockPos(first.x(), first.y() - 1, first.z());
            // A bend to the west, a contained shallow pond east and raised steps northwest.
            for (int z = -6; z <= 23; z++) for (int x = -19; x <= -14; x++)
                marks.add(new Mark(base.offset(x, 0, z), Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT_PATH.defaultBlockState()));
            for (int z = 18; z <= 23; z++) for (int x = -13; x <= 4; x++)
                marks.add(new Mark(base.offset(x, 0, z), Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT_PATH.defaultBlockState()));
            for (int z = 5; z <= 17; z++) for (int x = 9; x <= 23; x++)
                marks.add(new Mark(base.offset(x, 0, z), Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.WATER.defaultBlockState()));
            for (int x = -20; x < 1; x++) for (int z = -20; z <= -11; z++)
                for (int y = 1; y <= 1 + (x + 20) / 7; y++)
                    marks.add(new Mark(base.offset(x, y, z), Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState()));
        }
        mc.options.renderDistance().set(restore ? oldDistance : 2);
        mc.options.broadcastOptions();
        terrainTask = CompletableFuture.runAsync(() -> {
            var level = server.overworld();
            for (var mark : marks) {
                var p = mark.pos();
                var chunk = level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4);
                require(chunk != null && chunk.getBlockState(p).equals(restore ? mark.varied() : mark.original()),
                        "terrain precondition " + p);
            }
            for (var mark : marks)
                require(level.setBlock(mark.pos(), restore ? mark.original() : mark.varied(), 2), "terrain edit");
            // A covered grass block can turn to dirt during the short unpaused interval.
            if (restore) for (var mark : marks) {
                var p = mark.pos();
                if (p.getY() == first.y() && mark.varied().is(Blocks.STONE)
                        && level.getBlockState(p.below()).is(Blocks.DIRT))
                    level.setBlock(p.below(), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
            }
            LOG.info("BA_CLIENT TERRAIN blocks={} restore={} origin={}", marks.size(), restore, first);
        }, server);
    }

    private boolean landmarksVisible(Minecraft mc, boolean restore) {
        for (var mark : marks) {
            var p = mark.pos();
            var chunk = mc.level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4);
            if (chunk == null || !chunk.getBlockState(p).equals(restore ? mark.original() : mark.varied())) return false;
        }
        return true;
    }

    private java.util.BitSet missingCells(Minecraft mc) {
        Point first = baseline.route().getFirst();
        return missingCells(mc, first.x() - 64, first.z() - 48);
    }

    private java.util.BitSet missingCells(Minecraft mc, int west, int north) {
        var missing = new java.util.BitSet(16384);
        for (int z = 0; z < 128;) {
            int endZ = Math.min(128, z + 16 - ((north + z) & 15));
            for (int x = 0; x < 128;) {
                int endX = Math.min(128, x + 16 - ((west + x) & 15));
                var chunk = mc.level.getChunkSource().getChunkNow((west + x) >> 4, (north + z) >> 4);
                if (chunk == null || chunk.isEmpty())
                    for (int row = z; row < endZ; row++) missing.set(row * 128 + x, row * 128 + endX);
                x = endX;
            }
            z = endZ;
        }
        return missing;
    }

    private boolean terrainMatches(Minecraft mc, boolean clean) {
        Point first = baseline.route().getFirst();
        if (!baseline.route().equals(BattleUi.shownView().route())
                || !baseline.route().equals(observe("BattleTerrain", null, "route"))
                || (int) observe("BattleTerrain", null, "cursor") != 0
                || (int) observe("BattleTerrain", null, "unknown") != absent.cardinality()) return false;
        require((int) observe("BattleTerrain", null, "west") == first.x() - 64
                && (int) observe("BattleTerrain", null, "north") == first.z() - 48
                && (int) observe("BattleTerrain", null, "step") == 1, "terrain bounds mismatch");
        if (!clean) require(mc.level.getChunkSource().getLoadedChunksCount() == loaded
                && absent.equals(missingCells(mc)), "loaded chunk set changed during paused map");
        int[] heights = (int[]) observe("BattleTerrain", null, "HEIGHTS");
        int[] colors = (int[]) observe("BattleTerrain", null, "COLORS");
        int path = 0, pond = 0, stairs = 0;
        for (int i = 0; i < heights.length; i++) {
            if (absent.get(i) != (heights[i] == Integer.MIN_VALUE)) return false;
            if (absent.get(i)) continue;
            int x = i % 128 - 64, z = i / 128 - 48, y = first.y() - 1;
            if (!clean && x >= -20 && x <= 0 && z >= -20 && z <= -11) {
                y += 1 + (x + 20) / 7;
                stairs++;
            } else if (!clean && ((x >= -19 && x <= -14 && z >= -6 && z <= 23)
                    || (x >= -13 && x <= 4 && z >= 18 && z <= 23))) {
                if (colors[i] != 0xD3B27C) return false;
                path++;
            } else if (!clean && x >= 9 && x <= 23 && z >= 5 && z <= 17) {
                int color = colors[i];
                if ((color & 255) <= Math.max(color >> 16 & 255, color >> 8 & 255)) return false;
                pond++;
            }
            if (heights[i] != y) return false;
        }
        return clean || path == 288 && pond == 195 && stairs == 210;
    }

    private void terrainShot(Minecraft mc, String page) throws IOException {
        int[] heights = (int[]) observe("BattleTerrain", null, "HEIGHTS");
        int[] colors = (int[]) observe("BattleTerrain", null, "COLORS");
        if (setupHeights == null) {
            setupHeights = heights.clone();
            setupColors = colors.clone();
        } else {
            require(java.util.Arrays.equals(setupHeights, heights) && java.util.Arrays.equals(setupColors, colors),
                    "different deployment surface");
        }
        save(mc, SIZES.get(index), page);
        LOG.info("BA_CLIENT TERRAIN page={} known={} unknown={} chunks={} path=288 pond=195 stairs=210 route={}",
                page, heights.length - absent.cardinality(), absent.cardinality(), loaded, baseline.route());
    }

    private void terrain(String page) {
        var player = Minecraft.getInstance().player;
        var first = baseline.route().getFirst();
        require(player != null && first.facing().equals("south")
                && player.position().distanceToSqr(pose(first, 0)) < 0.0001, "owner not centered at point 1");
        LOG.info("BA_CLIENT POINTER centered={} page={} owner={} yaw={}", SIZES.get(index).id(), page,
                player.position(), player.getYRot());
        centered++;
        int[] heights = (int[]) observe("BattleTerrain", null, "HEIGHTS");
        int known = 0;
        for (int height : heights) if (height != Integer.MIN_VALUE) known++;
        require(heights.length == 128 * 128 && known > 0
                && baseline.route().equals(observe("BattleTerrain", null, "route")), "empty or unrelated terrain");
        LOG.info("BA_CLIENT ACCESS terrain case={} page={} ticks={} known={} unknown={} west={} north={} step={} route={}",
                SIZES.get(index).id(), page, ticks, known, heights.length - known,
                observe("BattleTerrain", null, "west"), observe("BattleTerrain", null, "north"),
                observe("BattleTerrain", null, "step"), baseline.route());
    }

    private float angle(String name) {
        try {
            var f = focused.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.getFloat(focused);
        } catch (ReflectiveOperationException e) {
            throw failure("cannot observe rendered angle " + name);
        }
    }

    private void startTurn(Minecraft mc, Role side, boolean gun) {
        var target = widget(mc, gun ? 2 : 5);
        require(target.getClass().getSimpleName().equals("BattleTurntable") && target.active && target.visible
                && target.getMessage().getString().equals(gun ? MODEL : FIGURE), "missing 3D control");
        for (int i = 0; i < mc.screen.children().size() && mc.screen.getFocused() != target; i++) tab(mc);
        require(mc.screen.getFocused() == target && target.isFocused(), "turntable unreachable");
        focused = target;
        displayed = side;
        gunView = gun;
        next(Phase.REST);
    }

    private void key(Minecraft mc, int code, int count) {
        for (int i = 0; i < count; i++) {
            require(mc.screen.getFocused() == focused && mc.screen.keyPressed(code, 0, 0), "turn key " + code);
            mc.screen.keyReleased(code, 0, 0);
        }
    }

    private void drag(Minecraft mc) {
        double x = focused.getX() + focused.getWidth() * 0.70;
        double y = focused.getY() + focused.getHeight() * 0.40;
        double dx = -Math.min(86.0, focused.getWidth() * 0.50);
        double dy = Math.min(30.0, focused.getHeight() * 0.35);
        require(mc.screen.mouseClicked(x, y, 0), "turntable click");
        try {
            require(mc.screen.mouseDragged(x + dx, y + dy, 0, dx, dy), "turntable drag");
        } finally {
            mc.screen.mouseReleased(x + dx, y + dy, 0);
        }
        require(mc.screen.getFocused() == focused && !mc.screen.isDragging(), "drag capture leaked");
        next(Phase.DRAG);
    }

    private void turn(Minecraft mc) throws IOException {
        require(BattleUi.reducedMotion() && baseline.route().equals(BattleUi.shownView().route())
                && focused == widget(mc, gunView ? 2 : 5) && focused.active && focused.visible,
                "lost preview or changed route");
        String page = (gunView ? "weapon" : "soldier") + (displayed == Role.NATO ? "nato" : "edc");
        String label = switch (phase) {
            case REST -> "";
            case TURN -> "key";
            case TILT -> "tilt";
            case DRAG -> "drag";
            case RESET -> "reset";
            default -> throw failure("unexpected rotation step");
        };
        frame(mc, page + label);
        float yaw = angle("shownYaw"), pitch = angle("shownPitch");
        if (phase == Phase.REST) {
            if (!gunView) {
                terrain(page);
                var stack = (ItemStack) observe("BattleSlot", slotWidget(mc), "weapon");
                require(!stack.isEmpty(), "empty soldier primary");
                displayedSlots.put(displayed, stack);
            }
            restYaw = yaw;
            restPitch = pitch;
        }
        float dy = yaw - restYaw, dp = pitch - restPitch;
        LOG.info("BA_CLIENT ACCESS model case={} frame={} x={} y={} w={} h={} yaw={} pitch={} reduced=true",
                SIZES.get(index).id(), page + label, focused.getX(), focused.getY(), focused.getWidth(),
                focused.getHeight(), yaw, pitch);
        switch (phase) {
            case REST -> {
                key(mc, GLFW.GLFW_KEY_RIGHT, 3);
                next(Phase.TURN);
            }
            case TURN -> {
                require(Math.abs(dy - Math.PI / 4) < 0.002 && Math.abs(dp) < 0.002, "wrong keyboard rotation");
                if (gunView) {
                    key(mc, GLFW.GLFW_KEY_UP, 2);
                    next(Phase.TILT);
                } else drag(mc);
            }
            case TILT -> {
                require(Math.abs(dp + Math.PI / 12) < 0.002, "wrong keyboard pitch");
                drag(mc);
            }
            case DRAG -> {
                require(dy < Math.PI / 4 - 0.2 && (gunView ? dp > -0.1 : Math.abs(dp) < 0.002),
                        "no pointer rotation");
                key(mc, GLFW.GLFW_KEY_R, 1);
                next(Phase.RESET);
            }
            case RESET -> {
                require(Math.abs(dy) < 0.002 && Math.abs(dp) < 0.002, "view did not reset");
                rotations++;
                if (gunView) {
                    press(mc, "Reset view");
                    if (displayed == Role.EDC) {
                        press(mc, "NATO rifleman");
                        next(Phase.INSPECT_OTHER);
                    } else {
                        press(mc, "Back");
                        next(Phase.RETURN_EDC);
                    }
                } else if (displayed == Role.NATO) {
                    press(mc, "Watch with HUD");
                    var hidden = slotWidget(mc);
                    var soldier = widget(mc, 5);
                    require(!hidden.visible && !soldier.visible, "armed spectator");
                    require(BattleUi.previewWeapon(Role.SPECTATE).isEmpty()
                            && BattleUi.previewWeapon(Role.NONE).isEmpty(), "unarmed role got a preview");
                    int[] order = {4, 6, 7, 8, 0, 1, 2};
                    for (int child : order) {
                        tab(mc);
                        require(mc.screen.getFocused() == widget(mc, child)
                                && !hidden.isFocused() && !soldier.isFocused(), "spectator tab order");
                    }
                    focused = widget(mc, 2);
                    next(Phase.SHOW_WATCH);
                } else {
                    press(mc, slot(Role.EDC));
                    next(Phase.INSPECT_EDC);
                }
            }
            default -> throw failure("invalid rotation step");
        }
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

    private String slot(Role role) {
        String value = role == Role.NATO ? baseline.natoWeapon() : baseline.edcWeapon();
        require(!value.isBlank(), "server did not name the issued weapon");
        return Component.translatable("brokenaccord.ui.slot.value",
                Component.translatable("brokenaccord.ui.slot.primary"), value).getString();
    }

    private AbstractButton slotWidget(Minecraft mc) {
        var child = mc.screen.children().get(3);
        require(child instanceof AbstractButton && child.getClass().getSimpleName().equals("BattleSlot"),
                "expected primary weapon after spectator");
        return (AbstractButton)child;
    }

    private void selected(Minecraft mc, Role role, boolean returning) {
        screen(mc, BattleDeployScreen.class);
        var weapon = slotWidget(mc);
        require(weapon.visible && weapon.active && weapon.getMessage().getString().equals(slot(role))
                && details(mc).contains(role == Role.NATO ? "Attack: capture" : "Defend: hold"),
                "selected role or weapon changed");
        require(!returning || mc.screen.getFocused() == weapon && weapon.isFocused(), "slot focus lost");
        require(submissions == 0 && !guard.pending(), "early submit while inspecting");
    }

    private void weapon(Minecraft mc, Role role) {
        require(mc.screen != null && mc.screen.getClass().getSimpleName().equals("BattleWeaponScreen"),
                "expected primary weapon inspection");
        String expected = Component.translatable("brokenaccord.ui.weapon.issued",
                Component.translatable(role == Role.NATO ? "brokenaccord.ui.role.nato" : "brokenaccord.ui.role.edc")).getString();
        require(details(mc).contains(expected) && submissions == 0 && !guard.pending(),
                "weapon page changed the role or submitted a deployment");
    }

    private int scrollFrames;
    private boolean overflow;

    private void focusInstructions(Minecraft mc) {
        for (int i = 0; i < mc.screen.children().size(); i++) {
            tab(mc);
            if (mc.screen.getFocused() instanceof AbstractWidget box && isDetails(box) && box.isFocused()) {
                focused = box;
                return;
            }
        }
        throw failure("cannot focus Custom Game instructions");
    }

    private boolean scrollKey(Minecraft mc, int key) {
        var page = mc.screen;
        require(page instanceof BattlePlayScreen && page.getFocused() == focused, "lost scrolling focus");
        mc.setLastInputType(InputType.KEYBOARD_ARROW);
        boolean consumed = page.keyPressed(key, 0, 0);
        require(mc.screen == page && mc.level == null && mc.getSingleplayerServer() == null,
                "key left Custom Game");
        return consumed && page.getFocused() == focused;
    }

    private int pages(Minecraft mc, int key) {
        int count = 0;
        while (scrollKey(mc, key)) require(++count <= 96, "scroll did not reach boundary");
        require(mc.screen.getFocused() == focused, "page key changed focus");
        return count;
    }

    private boolean wheel(Minecraft mc, double delta, int count) {
        mc.setLastInputType(InputType.MOUSE);
        var page = mc.screen;
        double x = focused.getX() + focused.getWidth() * 0.5;
        double y = focused.getY() + focused.getHeight() * 0.5;
        boolean moved = false;
        for (int i = 0; i < count; i++) moved |= page.mouseScrolled(x, y, 0.0, delta);
        require(mc.screen == page && page.getFocused() == focused && mc.level == null
                && mc.getSingleplayerServer() == null, "wheel left Custom Game");
        return moved;
    }

    private void scrollFrame(Minecraft mc, String name) throws IOException {
        screen(mc, BattlePlayScreen.class);
        require(mc.screen.getFocused() == focused && focused.isFocused() && isDetails(focused)
                && mc.level == null && mc.getSingleplayerServer() == null, "lost instructions before capture");
        capture(mc, SIZES.get(index), name);
        scrollFrames++;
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
        save(mc, s, name);
    }

    private void save(Minecraft mc, Size s, String name) throws IOException {
        capture(mc, s, name);
        frames++;
    }

    private void capture(Minecraft mc, Size s, String name) throws IOException {
        Path path = mc.gameDirectory.toPath().resolve("frames").resolve("access-" + s.id() + "-" + name + ".png");
        require(java.nio.file.Files.notExists(path), "duplicate frame " + name);
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image.getWidth() == s.width && image.getHeight() == s.height, "wrong capture size");
            image.writeToFile(path);
        }
    }

    private void next(Phase next) {
        phase = next;
        since = Util.getMillis();
        rendered = 0;
        ticks = 0;
    }

    private IllegalStateException failure(String reason) {
        return new IllegalStateException("ACCESS " + SIZES.get(index).id() + " " + phase + " " + reason);
    }

    private void require(boolean condition, String reason) {
        if (!condition) throw failure(reason);
    }
}
