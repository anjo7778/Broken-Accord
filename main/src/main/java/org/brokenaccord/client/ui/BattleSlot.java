package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/** Labeled equipment slot that opens its item. Tall slots show the real item above its name. */
final class BattleSlot extends AbstractButton {
    private final Component label;
    private final Runnable open;
    private String item = "";
    private ItemStack weapon = ItemStack.EMPTY;

    BattleSlot(int x, int y, int width, int height, Component label, Runnable open) {
        super(x, y, width, height, label);
        this.label = label;
        this.open = open;
    }

    /** The name comes from the server's view. Without one there is nothing to open. */
    void show(String name, ItemStack weapon) {
        item = name;
        this.weapon = weapon;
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
        boolean lively = isHoveredOrFocused();
        if (getHeight() < 32) {
            g.fill(x, y, right, bottom, lively ? 0xF0343A40 : 0xA0171B1E);
            line(g, font, lively, x + 8, y + 6, right - 5, BattleTheme.TEXT,
                    getMessage().getString(), item, BattlePreview.primary(item));
        } else {
            // Light backing, because most weapons are nearly black.
            g.fillGradient(x, y, right, bottom, lively ? 0xF0A2ABAB : 0xE08C9696, lively ? 0xF0535D61 : 0xE0414A4E);
            int caption = 24;
            BattleWeaponModel.draw(g, weapon, x + 4, y + 2, right - 4, bottom - caption,
                    BattleWeaponModel.REST_YAW, BattleWeaponModel.REST_PITCH);
            g.fill(x, bottom - caption, right, bottom, 0xD8171B1E);
            line(g, font, lively, x + 6, bottom - caption + 3, right - 5, BattleTheme.MUTED, label.getString());
            line(g, font, lively, x + 6, bottom - caption + 13, right - 5, BattleTheme.TEXT, item, BattlePreview.primary(item));
        }
        if (isFocused()) g.renderOutline(x, y, getWidth(), getHeight(), BattleTheme.AMBER);
        else g.fill(x, bottom - 1, right, bottom, 0x60F3EDE0);
    }

    /**
     * At rest this shows the first form that fits and never moves. Pointing at or focusing the slot scrolls the full
     * text, which the first form holds. Narration always reads the full text.
     */
    private static void line(GuiGraphics g, Font font, boolean lively, int left, int y, int right, int color, String... forms) {
        if (lively && font.width(forms[0]) > right - left) {
            renderScrollingString(g, font, Component.literal(forms[0]), left, y - 2, right, y + 10, color);
            return;
        }
        String shown = null;
        for (String form : forms) if (shown == null && font.width(form) <= right - left) shown = form;
        if (shown == null) shown = BattleTheme.shorten(font, forms[forms.length - 1], right - left);
        g.drawString(font, shown, left, y, color, false);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
