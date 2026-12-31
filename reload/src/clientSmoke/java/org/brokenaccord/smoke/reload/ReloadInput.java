package org.brokenaccord.smoke.reload;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * Sends one synthetic key through Minecraft's keyboard handler, which also posts NeoForge's
 * InputEvent.Key. Render thread only. The gunplay equivalent is private to its package.
 * This does not exercise a physical keyboard, X11 or GLFW's own event queue.
 */
final class ReloadInput {
    private InputConstants.Key held;

    void press(Minecraft mc, KeyMapping mapping) {
        if (held != null) throw new IllegalStateException("A key is already held: " + held.getName());
        if (!mapping.isDefault() || mapping.getDefaultKey().getType() != InputConstants.Type.KEYSYM) {
            throw new IllegalStateException("Expected the default keyboard binding for " + mapping.getName());
        }
        // Record first so that a handler exception still leads to a release.
        held = mapping.getDefaultKey();
        send(mc, held, GLFW.GLFW_PRESS);
    }

    void release(Minecraft mc) {
        if (held == null) return;
        InputConstants.Key key = held;
        held = null;
        send(mc, key, GLFW.GLFW_RELEASE);
    }

    /** Safe to repeat. Clears the mappings even if a screen or a handler swallowed the release. */
    void cleanup(Minecraft mc) {
        try {
            release(mc);
        } finally {
            KeyMapping.releaseAll();
        }
    }

    private static void send(Minecraft mc, InputConstants.Key key, int action) {
        mc.keyboardHandler.keyPress(mc.getWindow().getWindow(), key.getValue(),
                GLFW.glfwGetKeyScancode(key.getValue()), action, 0);
    }
}
