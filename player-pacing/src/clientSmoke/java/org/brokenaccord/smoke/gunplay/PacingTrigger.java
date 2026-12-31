package org.brokenaccord.smoke.gunplay;

import java.util.Arrays;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

/** Reuse the existing hosted gunplay input path without starting a second scene or changing kits. */
public final class PacingTrigger {
    private final WeaponInput input = new WeaponInput();
    private final TaczReader reader = new TaczReader();
    private final KeyMapping trigger;
    private boolean held;

    public PacingTrigger(Minecraft mc) {
        var bindings = Arrays.stream(mc.options.keyMappings)
                .filter(key -> key.getName().equals("key.tacz.shoot.desc")).toList();
        if (bindings.size() != 1) throw new IllegalStateException("Missing unique TaCZ trigger");
        trigger = bindings.getFirst();
        if (!released(mc)) throw new IllegalStateException("Trigger already held");
    }

    public int rounds(ItemStack rifle) {
        if (!"SEMI".equals(reader.fireMode(rifle))) throw new IllegalStateException("Expected issued semi-auto");
        return reader.rounds(rifle);
    }

    public void press(Minecraft mc) {
        if (!released(mc)) throw new IllegalStateException("Unexpected held attack");
        held = true;
        input.press(mc, trigger);
    }

    public void release(Minecraft mc) {
        if (!held) return;
        try {
            input.release(mc);
        } finally {
            held = false;
            if (!released(mc)) input.cleanup(mc);
        }
    }

    public boolean released(Minecraft mc) {
        return !held && !trigger.isDown() && !mc.options.keyAttack.isDown();
    }
}
