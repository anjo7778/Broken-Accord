package org.brokenaccord;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.brokenaccord.smoke.gunplay.MovementRifle;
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
    private boolean remapped;

    MovementControls(Minecraft mc, MovementRifle rifle, boolean movement) {
        this.mc = mc;
        this.rifle = rifle;
        var o = mc.options;
        changed = List.of(o.keyDrop, o.keyInventory, o.keySprint);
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
        mc.options.keySprint.setKey(key(Button.SPRINT));
        KeyMapping.resetMapping();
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
            int mods = (down && b == Button.PRONE || b != Button.PRONE && held.contains(Button.PRONE))
                    ? GLFW_MOD_CONTROL : 0;
            if (down && b == Button.CROUCH || b != Button.CROUCH && held.contains(Button.CROUCH))
                mods |= GLFW_MOD_SHIFT;
            mc.keyboardHandler.keyPress(mc.getWindow().getWindow(), b.code, glfwGetKeyScancode(b.code),
                    down ? GLFW_PRESS : GLFW_RELEASE, mods);
        }
        BrokenAccord.LOG.info("BA_CLIENT MOVEMENT INPUT button={} down={}", b, down);
    }

    void verifyReleased() {
        var down = Arrays.stream(mc.options.keyMappings).filter(KeyMapping::isDown).map(KeyMapping::getName).toList();
        if (!held.isEmpty() || !down.isEmpty()) throw new IllegalStateException("Stuck keys " + held + " " + down);
    }

    void close(boolean failed) {
        try {
            try { hold(); }
            finally { rifle.release(mc); }
        } finally {
            if (failed) KeyMapping.releaseAll();
            if (remapped) {
                for (var k : changed) k.setKey(k.getDefaultKey());
                KeyMapping.resetMapping();
                remapped = false;
                if (!changed.stream().allMatch(KeyMapping::isDefault))
                    throw new IllegalStateException("Bindings not restored");
            }
        }
    }
}
