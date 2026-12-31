package org.brokenaccord;

import com.mojang.blaze3d.platform.InputConstants;
import com.sun.jna.Function;
import com.sun.jna.NativeLibrary;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.brokenaccord.smoke.gunplay.MovementRifle;
import org.lwjgl.glfw.GLFWNativeX11;
import static org.lwjgl.glfw.GLFW.*;

/** Temporary bindings in the private client. No Options.save, direct pose flags or movement packets. */
final class MovementControls {
    enum Button {
        FORWARD(GLFW_KEY_W), SPRINT(GLFW_KEY_RIGHT_BRACKET), CROUCH(GLFW_KEY_LEFT_SHIFT),
        LEFT(GLFW_KEY_Q), RIGHT(GLFW_KEY_E), PRONE(GLFW_KEY_LEFT_CONTROL), CRAWL(GLFW_KEY_C),
        AIM(-1), FIRE(-2);
        final int code;
        Button(int code) { this.code = code; }
    }

    private final Minecraft mc;
    private final MovementRifle rifle;
    private final EnumSet<Button> held = EnumSet.noneOf(Button.class);
    private final List<KeyMapping> changed;
    private final KeyMapping crawl;
    private final Pointer display;
    private final Function keyEvent, sync, queryKeys;
    private boolean remapped;

    MovementControls(Minecraft mc, MovementRifle rifle, boolean movement) {
        this.mc = mc;
        this.rifle = rifle;
        // Only the hosted launcher creates this private xvfb-run display. Reuse GLFW's
        // connection on its client thread so callback and polled states see one key.
        if (!"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !"Linux".equals(System.getenv("RUNNER_OS"))
                || !System.getenv().getOrDefault("DISPLAY", "").matches(":[0-9]+(\\.0)?")
                || !System.getenv().getOrDefault("XAUTHORITY", "").contains("/xvfb-run."))
            throw new IllegalStateException("Expected isolated xvfb-run display");
        long x11 = GLFWNativeX11.glfwGetX11Display();
        if (x11 == 0) throw new IllegalStateException("Expected X11");
        display = new Pointer(x11);
        var xtest = NativeLibrary.getInstance("libXtst.so.6");
        var xlib = NativeLibrary.getInstance("libX11.so.6");
        int[] major = new int[1], minor = new int[1];
        if (xtest.getFunction("XTestQueryExtension").invokeInt(new Object[]{
                display, new int[1], new int[1], major, minor}) == 0)
            throw new IllegalStateException("XTEST unavailable on private display");
        keyEvent = xtest.getFunction("XTestFakeKeyEvent");
        sync = xlib.getFunction("XSync");
        queryKeys = xlib.getFunction("XQueryKeymap");
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT X11 xtest={}.{} glfw=true", major[0], minor[0]);
        verifyDisplayReleased();
        var o = mc.options;
        changed = List.of(o.keyDrop, o.keyInventory, o.keySprint, o.keySaveHotbarActivator);
        for (var k : o.keyMappings) {
            if (k.getName().contains("tacz") || changed.contains(k))
                BrokenAccord.LOG.info("BA_CLIENT MOVEMENT KEY name={} binding={}", k.getName(), k.saveString());
        }
        requireBinding(o.keyUp, Button.FORWARD);
        requireBinding(o.keyShift, Button.CROUCH);
        requireBinding(o.keyDrop, Button.LEFT);
        requireBinding(o.keyInventory, Button.RIGHT);
        requireBinding(o.keySprint, Button.PRONE);
        String prefix = "key.tacz_lean_crawl.";
        requireMapping("key.tacz.crawl.desc", Button.CRAWL, true);
        var onC = Arrays.stream(o.keyMappings).filter(k -> key(Button.CRAWL).equals(k.getKey())).toList();
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT C_BINDINGS keys={}", onC.stream().map(KeyMapping::getName).toList());
        // The Creative toolbar modifier is registered even in Survival. Preserve the
        // initial pair for the trace and isolate the TaCZ binding for both profiles.
        requireBinding(o.keySaveHotbarActivator, Button.CRAWL);
        crawl = Arrays.stream(o.keyMappings).filter(k -> "key.tacz.crawl.desc".equals(k.getName()))
                .findFirst().orElseThrow();
        if (onC.size() != 2 || onC.getFirst() != o.keySaveHotbarActivator || onC.getLast() != crawl
                || !"key.saveToolbarActivator".equals(o.keySaveHotbarActivator.getName()))
            throw new IllegalStateException("Unexpected default C bindings");
        requireMapping(prefix + "lean_left", Button.LEFT, movement);
        requireMapping(prefix + "lean_right", Button.RIGHT, movement);
        requireMapping(prefix + "prone", Button.PRONE, movement);
        if (Arrays.stream(o.keyMappings).anyMatch(k -> k.getKey().equals(key(Button.SPRINT))))
            throw new IllegalStateException("No free sprint binding");
    }

    private static InputConstants.Key key(Button b) {
        return InputConstants.Type.KEYSYM.getOrCreate(b.code);
    }

    private void requireMapping(String name, Button b, boolean expected) {
        var bindings = Arrays.stream(mc.options.keyMappings).filter(k -> k.getName().equals(name)).toList();
        if (bindings.size() != (expected ? 1 : 0)) throw new IllegalStateException("Binding count " + name);
        if (expected) requireBinding(bindings.getFirst(), b);
        else BrokenAccord.LOG.info("BA_CLIENT MOVEMENT UNSUPPORTED binding={} reason=absent", name);
    }

    private static void requireBinding(KeyMapping k, Button b) {
        if (!k.isDefault() || !key(b).equals(k.getKey()))
            throw new IllegalStateException("Unexpected binding " + k.getName() + " " + k.saveString());
    }

    void prepare() {
        remapped = true;
        mc.options.keyDrop.setKey(InputConstants.UNKNOWN);
        mc.options.keyInventory.setKey(InputConstants.UNKNOWN);
        mc.options.keySaveHotbarActivator.setKey(InputConstants.UNKNOWN);
        mc.options.keySprint.setKey(key(Button.SPRINT));
        KeyMapping.resetMapping();
        var effective = Arrays.stream(mc.options.keyMappings).filter(k -> key(Button.CRAWL).equals(k.getKey())).toList();
        if (effective.size() != 1 || effective.getFirst() != crawl)
            throw new IllegalStateException("Ambiguous effective C binding");
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT C_EFFECTIVE keys={}", effective.stream().map(KeyMapping::getName).toList());
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT REMAP drop=unbound inventory=unbound sprint={} persisted=false",
                mc.options.keySprint.saveString());
    }

    void hold(Button... wanted) {
        var next = EnumSet.noneOf(Button.class);
        next.addAll(List.of(wanted));
        for (Button b : held.clone()) if (!next.contains(b)) {
            send(b, false);
            held.remove(b);
        }
        for (Button b : wanted) if (held.add(b)) send(b, true);
    }

    private void send(Button b, boolean down) {
        if (b == Button.AIM) rifle.sight(mc, down);
        else if (b == Button.FIRE) rifle.fire(mc, down);
        else {
            int scan = glfwGetKeyScancode(b.code);
            if (scan < 8 || scan > 255 || down && (!mc.isWindowActive() || mc.screen != null
                    || !mc.mouseHandler.isMouseGrabbed() || mc.getOverlay() != null))
                throw new IllegalStateException("Invalid scan or lost input focus " + b);
            if (keyEvent.invokeInt(new Object[]{display, scan, down ? 1 : 0, new NativeLong(0)}) == 0)
                throw new IllegalStateException("XTEST rejected " + b);
            sync.invokeInt(new Object[]{display, 0});
        }
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT INPUT button={} down={}", b, down);
    }

    // The window loop pumps X11 after the client tick. A single tick or even multiple
    // catch-up ticks may precede delivery. Never count a hold until GLFW sees it.
    boolean delivered() {
        long window = mc.getWindow().getWindow();
        for (var b : Button.values()) {
            if (b.code < 0) continue;
            if ((glfwGetKey(window, b.code) == GLFW_PRESS) != held.contains(b)) return false;
        }
        return true;
    }

    boolean crawlMappingDown() {
        requireBinding(crawl, Button.CRAWL);
        return crawl.isDown();
    }

    void report(String phase) {
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT READBACK phase={} glfw={} held={} shiftMapping={} clientPose={} shiftDown={} crouch={}",
                phase, delivered(), held, mc.options.keyShift.isDown(), mc.player.getPose(),
                mc.player.isShiftKeyDown(), mc.player.isCrouching());
    }

    void verifyReleased() {
        verifyDisplayReleased();
        var down = Arrays.stream(mc.options.keyMappings).filter(KeyMapping::isDown).map(KeyMapping::getName).toList();
        if (!delivered() || !held.isEmpty() || !down.isEmpty())
            throw new IllegalStateException("Stuck keys " + held + " " + down);
    }

    // XQueryKeymap is synchronous even on abort, before GLFW has pumped its next
    // window events. Only check the fixed test keys on this subprocess's Xvfb.
    private void verifyDisplayReleased() {
        byte[] state = new byte[32];
        if (queryKeys.invokeInt(new Object[]{display, state}) == 0)
            throw new IllegalStateException("Unable to confirm X11 release");
        for (var b : Button.values()) {
            if (b.code < 0) continue;
            int scan = glfwGetKeyScancode(b.code);
            if (scan < 8 || scan > 255 || (state[scan / 8] & (1 << (scan % 8))) != 0)
                throw new IllegalStateException("Unexpected X11 key state " + b);
        }
    }

    void close(boolean failed) {
        try {
            try {
                // A rejected release must not suppress any of the other key-up events.
                RuntimeException problem = null;
                for (Button b : held.clone()) {
                    try {
                        send(b, false);
                        held.remove(b);
                    } catch (RuntimeException e) {
                        if (problem == null) problem = e;
                        else problem.addSuppressed(e);
                    }
                }
                verifyDisplayReleased();
                BrokenAccord.LOG.info("BA_CLIENT MOVEMENT X11 released=true abort={}", failed);
                if (problem != null) throw problem;
            } finally { rifle.release(mc); }
        } finally {
            if (failed) KeyMapping.releaseAll();
            if (remapped) {
                for (var k : changed) k.setKey(k.getDefaultKey());
                KeyMapping.resetMapping();
                remapped = false;
                if (!changed.stream().allMatch(KeyMapping::isDefault))
                    throw new IllegalStateException("Bindings not restored");
                requireBinding(mc.options.keySaveHotbarActivator, Button.CRAWL);
                requireBinding(crawl, Button.CRAWL);
            }
        }
    }
}
