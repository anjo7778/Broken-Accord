package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;

/** Wrapped text that scrolls by wheel or keys in whole rows, so small windows never lose or cut a warning. */
final class BattleTextBox extends AbstractWidget {
    private static final int LINE_HEIGHT = 10;
    /** Pixels a row needs, including descenders and fallback glyphs. */
    private static final int GLYPHS = 9;
    private static final int PADDING = 5;
    private List<FormattedCharSequence> lines = List.of();
    /** Index of the first row shown. */
    private int first;
    /** Wheel movement below one row, kept until it adds up. */
    private double wheel;

    BattleTextBox(int x, int y, int width, int height) {
        super(x, y, width, height, Component.empty());
    }

    void text(Component value) {
        if (value.equals(getMessage())) return;
        setMessage(value);
        lines = Minecraft.getInstance().font.split(value, getWidth() - 14);
        wheel = 0;
        settle();
    }

    /** Complete rows that fit. Drawing, paging and the bottom limit all use this count. */
    private int rows() {
        int height = getHeight();
        if (height < GLYPHS) return 0;
        return Math.max(1, (height - PADDING) / LINE_HEIGHT);
    }

    private int limit() {
        int rows = rows();
        return rows == 0 ? 0 : Math.max(0, lines.size() - rows);
    }

    /** Pages also change the height, so the position is checked before every use. */
    private void settle() { first = Mth.clamp(first, 0, limit()); }

    private boolean move(int amount) {
        settle();
        int next = Mth.clamp(first + amount, 0, limit());
        if (next == first) return false;
        first = next;
        return true;
    }

    private boolean step(int amount) {
        wheel = 0;
        return move(amount);
    }

    /** One notch is two rows. Smaller steps add up, but never past an end or into the other direction. */
    @Override public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0 || !isMouseOver(mouseX, mouseY)) return false;
        settle();
        boolean down = scrollY < 0;
        if (first == (down ? limit() : 0)) {
            wheel = 0;
            return false;
        }
        if (wheel != 0 && wheel > 0 != down) wheel = 0;
        // A box with a single row moves one at a time, so no row is skipped.
        wheel -= scrollY * Math.min(2, rows());
        // The margin keeps ten steps of 0.1 equal to one notch.
        int whole = (int) (wheel + (down ? 1.0E-6 : -1.0E-6));
        if (whole != 0) {
            wheel -= whole;
            if (Math.abs(wheel) < 1.0E-5) wheel = 0;
            move(whole);
            if (first == (down ? limit() : 0)) wheel = 0;
        }
        return true;
    }

    /** At either end the key falls through to ordinary focus navigation. */
    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        return switch (key) {
            case InputConstants.KEY_UP -> step(-1);
            case InputConstants.KEY_DOWN -> step(1);
            case InputConstants.KEY_PAGEUP -> step(-rows());
            case InputConstants.KEY_PAGEDOWN -> step(rows());
            default -> false;
        };
    }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int height = getHeight();
        if (height <= 0) return;
        settle();
        var font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int right = x + getWidth();
        int bottom = y + height;
        // Only as much backing as the text needs, so short pages leave the scene clear.
        int used = Math.min(height, lines.size() * LINE_HEIGHT + 9);
        if (!lines.isEmpty()) g.fill(x, y, right, y + used, BattleTheme.BACKING);
        if (isFocused()) g.renderOutline(x, y, getWidth(), used, BattleTheme.AMBER);
        int rows = rows();
        if (rows == 0) return;
        // Very short boxes give up padding, then the border inset, before they give up their one row.
        int textTop = y + Math.min(PADDING, (height - GLYPHS) / 2);
        int inset = height < GLYPHS + 2 ? 0 : 1;
        g.enableScissor(x + 1, y + inset, right - 1, bottom - inset);
        int shown = Math.min(rows, lines.size() - first);
        for (int i = 0; i < shown; i++)
            g.drawString(font, lines.get(first + i), x + 5, textTop + i * LINE_HEIGHT, BattleTheme.TEXT, false);
        g.disableScissor();
        int limit = limit();
        if (limit > 0) {
            int track = height - 4;
            int thumb = Math.max(Math.min(8, track), track * rows / lines.size());
            int top = y + 2 + (track - thumb) * first / limit;
            g.fill(right - 4, top, right - 2, top + thumb, BattleTheme.MUTED);
        }
    }

    @Override public void playDownSound(SoundManager sounds) { }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
    }
}
