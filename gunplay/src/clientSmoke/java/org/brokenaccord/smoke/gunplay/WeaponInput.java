package org.brokenaccord.smoke.gunplay;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWMouseButtonCallback;

/**
 * Sends synthetic buttons and keys into Minecraft's own input handlers. Render thread only.
 * Setting a KeyMapping alone would skip NeoForge's InputEvent.MouseButton, which semi-automatic
 * guns may listen to. This does not exercise a physical device, X11 or GLFW's own event queue.
 */
final class WeaponInput {
    private final Set<InputConstants.Key> held = new LinkedHashSet<>();

    void press(Minecraft mc, KeyMapping mapping) {
        if (!mapping.isDefault()) throw new IllegalStateException("Expected the default binding for " + mapping.getName());
        InputConstants.Key key = mapping.getDefaultKey();
        // Record first so that a handler exception still leads to a release.
        held.add(key);
        send(mc, key, GLFW.GLFW_PRESS);
    }

    void release(Minecraft mc) {
        for (InputConstants.Key key : List.copyOf(held)) {
            send(mc, key, GLFW.GLFW_RELEASE);
            held.remove(key);
        }
    }

    /** Safe to repeat. Clears the mappings even if a screen or a handler swallowed the release. */
    void cleanup(Minecraft mc) {
        try {
            release(mc);
        } finally {
            held.clear();
            KeyMapping.releaseAll();
        }
    }

    private static void send(Minecraft mc, InputConstants.Key key, int action) {
        long window = mc.getWindow().getWindow();
        switch (key.getType()) {
            case MOUSE -> {
                // GLFW only exposes the installed callback by replacing it. Put it back before use.
                GLFWMouseButtonCallback installed = GLFW.glfwSetMouseButtonCallback(window, null);
                if (installed == null) throw new IllegalStateException("Minecraft has no mouse button callback");
                GLFW.glfwSetMouseButtonCallback(window, installed);
                installed.invoke(window, key.getValue(), action, 0);
            }
            case KEYSYM -> mc.keyboardHandler.keyPress(window, key.getValue(),
                    GLFW.glfwGetKeyScancode(key.getValue()), action, 0);
            default -> throw new IllegalStateException("Unsupported binding " + key.getName());
        }
    }
}
