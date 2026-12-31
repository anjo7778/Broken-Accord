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

/** Wrapped text that scrolls by wheel or arrow keys, so small windows never lose a warning. */
final class BattleTextBox extends AbstractWidget {
    private static final int LINE_HEIGHT = 10;
    private List<FormattedCharSequence> lines = List.of();
    private int scroll;

    BattleTextBox(int x, int y, int width, int height) {
        super(x, y, width, height, Component.empty());
    }

    void text(Component value) {
        if (value.equals(getMessage())) return;
        setMessage(value);
        lines = Minecraft.getInstance().font.split(value, getWidth() - 14);
        scroll = Mth.clamp(scroll, 0, limit());
    }

    private int limit() { return Math.max(0, lines.size() * LINE_HEIGHT + 8 - getHeight()); }

    private boolean move(int amount) {
        int next = Mth.clamp(scroll + amount, 0, limit());
        if (next == scroll) return false;
        scroll = next;
        return true;
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        return isMouseOver(mouseX, mouseY) && move((int) Math.round(-scrollY * LINE_HEIGHT * 2));
    }

    /** At either end the key falls through to ordinary focus navigation. */
    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        return switch (key) {
            case InputConstants.KEY_UP -> move(-LINE_HEIGHT);
            case InputConstants.KEY_DOWN -> move(LINE_HEIGHT);
            case InputConstants.KEY_PAGEUP -> move(-getHeight());
            case InputConstants.KEY_PAGEDOWN -> move(getHeight());
            default -> false;
        };
    }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int right = x + getWidth();
        int bottom = y + getHeight();
        // Only as much backing as the text needs, so short pages leave the scene clear.
        int used = Math.min(getHeight(), lines.size() * LINE_HEIGHT + 9);
        if (!lines.isEmpty()) g.fill(x, y, right, y + used, BattleTheme.BACKING);
        if (isFocused()) g.renderOutline(x, y, getWidth(), used, BattleTheme.AMBER);
        g.enableScissor(x + 1, y + 1, right - 1, bottom - 1);
        for (int i = 0; i < lines.size(); i++) {
            int lineY = y + 5 + i * LINE_HEIGHT - scroll;
            if (lineY > y - LINE_HEIGHT && lineY < bottom)
                g.drawString(font, lines.get(i), x + 5, lineY, BattleTheme.TEXT, false);
        }
        g.disableScissor();
        int limit = limit();
        if (limit > 0) {
            int track = getHeight() - 4;
            int thumb = Math.max(8, track * getHeight() / (getHeight() + limit));
            int top = y + 2 + (track - thumb) * scroll / limit;
            g.fill(right - 4, top, right - 2, top + thumb, BattleTheme.MUTED);
        }
    }

    @Override public void playDownSound(SoundManager sounds) { }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
    }
}
