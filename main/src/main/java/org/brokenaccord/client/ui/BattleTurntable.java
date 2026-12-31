package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** Rotates a model by drag or keyboard. R, Home or a right click returns to the starting view. */
final class BattleTurntable extends AbstractWidget {
    /** Draws the model behind the focus marks. */
    @FunctionalInterface
    interface Model {
        void draw(GuiGraphics g, float yaw, float pitch);
    }

    private static final float STEP = Mth.PI / 12;
    private static final float TILT_LIMIT = 1.1F;

    private final Model model;
    private final float restYaw;
    private final float restPitch;
    private final boolean tilts;
    private float yaw;
    private float pitch;
    private float shownYaw;
    private float shownPitch;
    private long last;

    BattleTurntable(int x, int y, int width, int height, Component label, float restYaw, float restPitch, boolean tilts, Model model) {
        super(x, y, width, height, label);
        this.model = model;
        this.restYaw = restYaw;
        this.restPitch = restPitch;
        this.tilts = tilts;
        reset();
        shownYaw = yaw;
        shownPitch = pitch;
    }

    void reset() {
        // Unwind whole turns, so the view takes the short way back.
        shownYaw = restYaw + Mth.positiveModulo(shownYaw - restYaw + Mth.PI, Mth.TWO_PI) - Mth.PI;
        yaw = restYaw;
        pitch = restPitch;
    }

    /** Keeps the player's view when a resize builds the page again. */
    BattleTurntable copy(BattleTurntable earlier) {
        if (earlier == null) return this;
        yaw = shownYaw = earlier.yaw;
        pitch = shownPitch = earlier.pitch;
        return this;
    }

    private void turn(float across, float up) {
        yaw += across;
        if (tilts) pitch = Mth.clamp(pitch + up, -TILT_LIMIT, TILT_LIMIT);
    }

    @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == InputConstants.MOUSE_BUTTON_RIGHT && active && visible && isMouseOver(mouseX, mouseY)) {
            reset();
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override protected void onDrag(double mouseX, double mouseY, double dragX, double dragY) {
        turn((float) dragX * 0.014F, (float) dragY * 0.012F);
        // The model follows the pointer directly. Only key presses are smoothed.
        shownYaw = yaw;
        shownPitch = pitch;
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        switch (key) {
            case InputConstants.KEY_LEFT -> turn(-STEP, 0);
            case InputConstants.KEY_RIGHT -> turn(STEP, 0);
            case InputConstants.KEY_UP, InputConstants.KEY_DOWN -> {
                // Without tilt these keys keep moving focus.
                if (!tilts) return false;
                turn(0, key == InputConstants.KEY_UP ? -STEP / 2 : STEP / 2);
            }
            case InputConstants.KEY_R, InputConstants.KEY_HOME -> reset();
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        long now = Util.getMillis();
        float follow = BattleOptions.reducedMotion || last == 0 ? 1 : 1 - (float) Math.exp(-Math.min(100, now - last) / 70.0);
        last = now;
        shownYaw += (yaw - shownYaw) * follow;
        shownPitch += (pitch - shownPitch) * follow;
        model.draw(g, shownYaw, shownPitch);

        if (!isHoveredOrFocused()) return;
        int color = isFocused() ? BattleTheme.AMBER : 0x90F3EDE0;
        int left = getX(), top = getY(), right = left + getWidth(), bottom = top + getHeight();
        for (int side = 0; side < 2; side++) for (int end = 0; end < 2; end++) {
            int x = side == 0 ? left : right - 9;
            int y = end == 0 ? top : bottom - 1;
            g.fill(x, y, x + 9, y + 1, color);
            int edge = side == 0 ? left : right - 1;
            int from = end == 0 ? top : bottom - 9;
            g.fill(edge, from, edge + 1, from + 9, color);
        }
        Component hint = BattleTheme.text("turn.hint", "Drag or Left/Right. R resets");
        int width = Minecraft.getInstance().font.width(hint);
        if (width > getWidth() - 8) return;
        int x = left + (getWidth() - width) / 2;
        g.fill(x - 4, bottom - 13, x + width + 4, bottom - 1, 0xB0101315);
        g.drawString(Minecraft.getInstance().font, hint, x, bottom - 11, BattleTheme.TEXT, false);
    }

    @Override public void playDownSound(SoundManager sounds) { }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
        output.add(NarratedElementType.USAGE, tilts
                ? BattleTheme.text("turn.usage_tilt", "Left and Right rotate, Up and Down tilt, R resets.")
                : BattleTheme.text("turn.usage", "Left and Right rotate, R resets."));
    }
}
