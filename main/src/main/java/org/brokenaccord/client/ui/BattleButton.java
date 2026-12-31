package org.brokenaccord.client.ui;

import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Role;

/** A blocked button stays focusable, so keyboard and narrator users can learn why. */
final class BattleButton extends AbstractButton {
    private final Runnable action;
    private final Consumer<Component> blocked;
    private Component reason;
    private boolean selected;
    private boolean primary;
    private boolean quiet;
    private Role mark = Role.NONE;

    BattleButton(int x, int y, int width, Component label, Runnable action, Consumer<Component> blocked) {
        super(x, y, width, 20, label);
        this.action = action;
        this.blocked = blocked;
    }

    BattleButton mark(Role role) {
        mark = role;
        return this;
    }

    /** The page's main action. Loses its emphasis while blocked. */
    BattleButton primary() {
        primary = true;
        return this;
    }

    /** Plain text until pointed at or focused, for navigation lists over the scene. */
    BattleButton quiet() {
        quiet = true;
        return this;
    }

    void selected(boolean value) { selected = value; }

    /** Null allows the action. */
    void reason(Component value) {
        if (Objects.equals(reason, value)) return;
        reason = value;
        setTooltip(value == null ? null : Tooltip.create(value));
    }

    @Override public void onPress() {
        if (reason == null) action.run();
        else blocked.accept(reason);
    }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int right = x + getWidth();
        int bottom = y + getHeight();
        boolean strong = primary && reason == null;
        boolean lively = isHoveredOrFocused();
        if (strong) g.fill(x, y, right, bottom, lively ? 0xFFFFCB69 : BattleTheme.AMBER);
        else if (lively || selected) g.fill(x, y, right, bottom, lively ? 0xF0343A40 : 0xD8262A2E);
        else if (!quiet) {
            g.fill(x, y, right, bottom, 0xA0171B1E);
            g.fill(x, bottom - 1, right, bottom, 0x60F3EDE0);
        }
        if (selected || quiet && lively) g.fill(x, y, x + 3, bottom, BattleTheme.AMBER);
        // An amber outline would vanish on the amber button, so focus is white there.
        if (isFocused()) {
            g.renderOutline(x, y, getWidth(), getHeight(), strong ? 0xFFFFFFFF : BattleTheme.AMBER);
            if (strong) g.renderOutline(x + 1, y + 1, getWidth() - 2, getHeight() - 2, BattleTheme.SOLID);
        }

        int start = x + 8;
        if (mark != Role.NONE) {
            BattleTheme.mark(g, mark, start, y + 5);
            start += 15;
        }
        int color = strong ? BattleTheme.SOLID : reason == null ? BattleTheme.TEXT : 0xFFA5A098;
        int textY = y + (getHeight() - 8) / 2;
        if (font.width(getMessage()) <= right - 5 - start) g.drawString(font, getMessage(), start, textY, color, quiet);
        else renderScrollingString(g, font, getMessage(), start, y, right - 5, bottom, color);
    }

    @Override protected MutableComponent createNarrationMessage() {
        return wrapDefaultNarrationMessage(selected
                ? BattleTheme.text("selected", "%s, selected", getMessage()) : getMessage());
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
