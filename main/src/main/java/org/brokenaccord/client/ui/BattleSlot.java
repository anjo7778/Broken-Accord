package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;

/** Labeled equipment slot that opens its item. Tall slots add the illustration. */
final class BattleSlot extends AbstractButton {
    private final Component label;
    private final Runnable open;
    private String item = "";

    BattleSlot(int x, int y, int width, int height, Component label, Runnable open) {
        super(x, y, width, height, label);
        this.label = label;
        this.open = open;
    }

    /** The name comes from the server's view. Without one there is nothing to open. */
    void show(String name) {
        item = name == null ? "" : name;
        visible = !item.isBlank();
        setMessage(BattleTheme.text("slot.value", "%s: %s", label, item));
    }

    @Override public void onPress() { open.run(); }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int right = x + getWidth();
        int bottom = y + getHeight();
        g.fill(x, y, right, bottom, isHoveredOrFocused() ? 0xFF343A40 : 0xF0262A2E);
        if (getHeight() < 32) line(g, font, getMessage(), x + 8, y + 6, right - 5, BattleTheme.TEXT);
        else {
            int split = right - getWidth() * 45 / 100;
            BattleTheme.stage(g, split, y, right, bottom);
            BattleArt.weapon(g, item, split + 6, y + 4, right - 6, bottom - 4);
            line(g, font, label, x + 8, y + 5, split - 4, BattleTheme.MUTED);
            line(g, font, Component.literal(item), x + 8, y + 19, split - 4, BattleTheme.TEXT);
        }
        g.renderOutline(x, y, getWidth(), getHeight(), isFocused() ? BattleTheme.AMBER : BattleTheme.LINE);
    }

    /** Left-aligned when it fits. Minecraft's scrolling helper would center short text. */
    private static void line(GuiGraphics g, Font font, Component text, int left, int y, int right, int color) {
        if (font.width(text) <= right - left) g.drawString(font, text, left, y, color, false);
        else renderScrollingString(g, font, text, left, y - 2, right, y + 10, color);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
