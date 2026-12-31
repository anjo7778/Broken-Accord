package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;

/** Interface preferences plus the way into Minecraft's own settings and key bindings. */
public final class BattleOptionsScreen extends BattleScreen {
    private BattleButton title;
    private BattleButton motion;
    private BattleButton hud;

    public BattleOptionsScreen(Screen parent) { super(BattleTheme.text("options.title", "Settings"), parent); }

    @Override protected boolean readsBattle() { return false; }

    @Override protected void layout() {
        int x = left + 8;
        int room = Math.min(260, right - left - 16);
        button(x, contentTop, room, BattleTheme.text("options.minecraft", "Minecraft settings and controls"), () -> {
            Minecraft mc = Minecraft.getInstance();
            go(new OptionsScreen(this, mc.options));
        });
        title = button(x, contentTop + 26, room, Component.empty(), () -> {
            BattleOptions.replaceTitle = !BattleOptions.replaceTitle;
            changed();
        });
        motion = button(x, contentTop + 49, room, Component.empty(), () -> {
            BattleOptions.reducedMotion = !BattleOptions.reducedMotion;
            changed();
        });
        hud = button(x, contentTop + 72, room, Component.empty(), () -> {
            BattleOptions.hud = !BattleOptions.hud;
            changed();
        });
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose);
    }

    private void changed() {
        update();
        say(BattleOptions.save() ? Component.empty()
                : BattleTheme.text("options.unsaved", "This choice could not be saved and lasts until you close the game."));
    }

    @Override protected void update() {
        title.setMessage(toggle(BattleTheme.text("options.replace_title", "Broken Accord title screen"), BattleOptions.replaceTitle));
        motion.setMessage(toggle(BattleTheme.text("options.reduced_motion", "Reduced motion"), BattleOptions.reducedMotion));
        hud.setMessage(toggle(BattleTheme.text("options.hud", "Battle HUD"), BattleOptions.hud));
    }

    private static Component toggle(Component label, boolean on) {
        return on ? BattleTheme.text("options.on", "%s: On", label) : BattleTheme.text("options.off", "%s: Off", label);
    }
}
