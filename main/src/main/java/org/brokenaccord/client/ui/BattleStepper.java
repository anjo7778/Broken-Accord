package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** Number row. Click the ends, use Left and Right, or type the value. Shift takes larger steps. */
final class BattleStepper extends AbstractWidget {
    private static final int CONTROL = 58;
    private final Component label;
    private final int min;
    private final int max;
    private final int step;
    private final int leap;
    private final IntConsumer changed;
    private int value;
    private boolean locked;
    private boolean typing;

    BattleStepper(int x, int y, int width, Component label, int min, int max, int step, int leap, IntConsumer changed) {
        super(x, y, width, 20, label);
        this.label = label;
        this.min = min;
        this.max = max;
        this.step = step;
        this.leap = leap;
        this.changed = changed;
    }

    void show(int current, boolean fixed) {
        value = current;
        locked = fixed;
        setMessage(BattleTheme.text("stepper.value", "%s: %s", label, value));
    }

    private void change(int next) {
        if (locked || next == value) return;
        show(next, false);
        changed.accept(next);
    }

    private void nudge(int direction) {
        typing = false;
        change(Mth.clamp(value + direction * (Screen.hasShiftDown() ? leap : step), min, max));
    }

    @Override public void onClick(double mouseX, double mouseY) {
        int control = getX() + getWidth() - CONTROL;
        if (mouseX >= getX() + getWidth() - 16) nudge(1);
        else if (mouseX >= control && mouseX < control + 16) nudge(-1);
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        switch (key) {
            case InputConstants.KEY_LEFT -> nudge(-1);
            case InputConstants.KEY_RIGHT -> nudge(1);
            case InputConstants.KEY_BACKSPACE -> {
                typing = true;
                change(value / 10);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Typed values may pass through an invalid number. The setup screen blocks those with a reason. */
    @Override public boolean charTyped(char character, int modifiers) {
        if (character < '0' || character > '9') return false;
        int next = (typing ? value * 10 : 0) + character - '0';
        if (next > 9999) return true;
        typing = true;
        change(next);
        return true;
    }

    @Override public void setFocused(boolean focused) {
        super.setFocused(focused);
        if (!focused) typing = false;
    }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int right = x + getWidth();
        int bottom = y + getHeight();
        int control = right - CONTROL;
        int color = locked ? BattleTheme.MUTED : BattleTheme.TEXT;
        g.fill(x, y, right, bottom, isHoveredOrFocused() ? 0xF0343A40 : 0xA0171B1E);
        if (isFocused()) g.renderOutline(x, y, getWidth(), getHeight(), BattleTheme.AMBER);
        else g.fill(x, bottom - 1, right, bottom, 0x60F3EDE0);
        if (font.width(label) <= control - x - 8) g.drawString(font, label, x + 6, y + 6, color, false);
        else renderScrollingString(g, font, label, x + 6, y, control - 2, bottom, color);
        if (!locked) {
            g.drawCenteredString(font, "-", control + 8, y + 6, BattleTheme.AMBER);
            g.drawCenteredString(font, "+", right - 8, y + 6, BattleTheme.AMBER);
        }
        boolean valid = value >= min && value <= max;
        g.drawCenteredString(font, Integer.toString(value), control + CONTROL / 2, y + 6, valid ? color : BattleTheme.RED);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
        output.add(NarratedElementType.USAGE, locked
                ? BattleTheme.text("stepper.locked", "Settings are fixed while a battle is running.")
                : BattleTheme.text("stepper.usage", "Left and Right change the value. You can also type a number from %s to %s.", min, max));
    }
}
