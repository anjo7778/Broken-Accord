package org.brokenaccord.client.ui;

import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import org.brokenaccord.BattleMenu.Role;

/** A blocked button stays focusable, so keyboard and narrator users can learn why. */
final class BattleButton extends AbstractButton {
    private final Runnable action;
    private final Consumer<Component> blocked;
    private Component reason;
    private boolean selected;
    private boolean primary;
    private Role mark = Role.NONE;

    /** Looks for Home and Play. Other pages keep the standard one. */
    private enum Look { STANDARD, QUIET, ACTION, POSTER }
    private Look look = Look.STANDARD;
    /** Left margin of the text on a poster, which itself reaches both window edges. */
    private int inset;
    private float warmth;
    private long drawn;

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

    /** Text on a thin rail until pointed at or focused, for navigation over the scene. */
    BattleButton quiet() {
        look = Look.QUIET;
        return this;
    }

    /** Amber plate with display lettering. One per page. */
    BattleButton action(int height) {
        look = Look.ACTION;
        setHeight(height);
        return this;
    }

    /** Large tile whose picture the page draws behind it. */
    BattleButton poster(int height, int margin) {
        look = Look.POSTER;
        inset = margin;
        setHeight(height);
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
        switch (look) {
            case QUIET -> renderQuiet(g);
            case ACTION -> renderAction(g);
            case POSTER -> renderPoster(g);
            case STANDARD -> renderStandard(g);
        }
    }

    /** Eases from zero to one while pointed at or focused. Reduced motion switches at once, as does the first frame. */
    private float warm() {
        long now = Util.getMillis();
        float step = BattleOptions.reducedMotion ? 1 : (now - drawn) / 140F;
        drawn = now;
        warmth = Mth.clamp(warmth + (isHoveredOrFocused() ? step : -step), 0, 1);
        return warmth * (2 - warmth);
    }

    private void renderQuiet(GuiGraphics g) {
        var font = Minecraft.getInstance().font;
        int x = getX(), y = getY(), right = x + getWidth(), bottom = y + getHeight();
        float warm = warm();
        g.fill(x, y, x + 1, bottom, 0x60F3EDE0);
        if (warm > 0) {
            BattleDisplay.fade(g, x, y, right, bottom, (int) (0xF0 * warm) << 24 | 0x2C3338, 0x002C3338);
            g.fill(x, y, x + 1 + Math.round(2 * warm), bottom, BattleTheme.AMBER);
        }
        if (isFocused()) g.renderOutline(x, y, getWidth(), getHeight(), BattleTheme.AMBER);
        int color = reason != null ? 0xFFA5A098 : isHoveredOrFocused() ? BattleTheme.TEXT : 0xFFDAD4C8;
        int start = x + 9 + Math.round(3 * warm);
        if (font.width(getMessage()) <= right - 5 - start)
            g.drawString(font, getMessage(), start, y + (getHeight() - 8) / 2, color, true);
        else renderScrollingString(g, font, getMessage(), x + 9, y, right - 5, bottom, color);
    }

    private void renderAction(GuiGraphics g) {
        var font = Minecraft.getInstance().font;
        int x = getX(), y = getY(), right = x + getWidth(), bottom = y + getHeight();
        float warm = warm();
        g.fill(x, y, right, bottom, reason != null ? 0xF0343A40 : isHoveredOrFocused() ? 0xFFFFCB69 : BattleTheme.AMBER);
        focusOnAmber(g, x, y, getWidth(), getHeight());
        int ink = reason != null ? 0xFFA5A098 : BattleTheme.SOLID;
        float arrows = getHeight() * 0.36F;
        float arrowsLeft = right - 10 - arrows + 2 * warm;
        BattleDisplay.chevrons(g, arrowsLeft, y + (getHeight() - arrows) / 2, arrows, ink);

        int start = x + 9;
        int end = (int) arrowsLeft - 6;
        float size = BattleDisplay.fit(font, getMessage(), getHeight() * 0.47F, end - start);
        // A long translation keeps its normal size and scrolls instead of becoming tiny.
        if (size < BattleDisplay.LINE) renderScrollingString(g, font, getMessage(), start, y, end, bottom, ink);
        else BattleDisplay.draw(g, font, getMessage(), start, y + (getHeight() - size) / 2, size, ink, false);
    }

    private void renderPoster(GuiGraphics g) {
        var font = Minecraft.getInstance().font;
        int x = getX(), y = getY(), right = x + getWidth(), bottom = y + getHeight();
        float warm = warm();
        int edge = (int) (0x60 + 0x9F * warm) << 24 | (warm > 0 ? 0xFFB32C : 0xF3EDE0);
        g.fill(x, y, right, y + 1, edge);
        g.fill(x, bottom - 1, right, bottom, edge);

        // The heading and the amber plate under it are one block at the lower left of the picture.
        int plate = 14;
        int left = x + inset;
        int plateTop = bottom - 12 - plate;
        float size = BattleDisplay.fit(font, getMessage(), Math.min(56, getHeight() * 0.3F), getWidth() * 0.46F - inset);
        int end = Math.round(BattleDisplay.draw(g, font, getMessage(), left, plateTop - 7 - size, size, BattleTheme.TEXT, true));
        int plateRight = Math.round(Mth.lerp(warm, left + 36, Math.max(left + 36, end)));
        g.fill(left, plateTop, plateRight, plateTop + plate, isHoveredOrFocused() ? 0xFFFFCB69 : BattleTheme.AMBER);
        BattleDisplay.chevrons(g, plateRight - 17, plateTop + 3, 8, BattleTheme.SOLID);

        if (isFocused()) {
            g.renderOutline(x + 2, y + 2, getWidth() - 4, getHeight() - 4, BattleTheme.AMBER);
            g.renderOutline(x + 3, y + 3, getWidth() - 6, getHeight() - 6, BattleTheme.SOLID);
        }
    }

    /** An amber outline would vanish on an amber button, so focus is white there. */
    private void focusOnAmber(GuiGraphics g, int x, int y, int width, int height) {
        if (!isFocused()) return;
        g.renderOutline(x, y, width, height, 0xFFFFFFFF);
        g.renderOutline(x + 1, y + 1, width - 2, height - 2, BattleTheme.SOLID);
    }

    private void renderStandard(GuiGraphics g) {
        var font = Minecraft.getInstance().font;
        int x = getX();
        int y = getY();
        int right = x + getWidth();
        int bottom = y + getHeight();
        boolean strong = primary && reason == null;
        boolean lively = isHoveredOrFocused();
        if (strong) g.fill(x, y, right, bottom, lively ? 0xFFFFCB69 : BattleTheme.AMBER);
        else if (lively || selected) g.fill(x, y, right, bottom, lively ? 0xF0343A40 : 0xD8262A2E);
        else {
            g.fill(x, y, right, bottom, 0xA0171B1E);
            g.fill(x, bottom - 1, right, bottom, 0x60F3EDE0);
        }
        if (selected) g.fill(x, y, x + 3, bottom, BattleTheme.AMBER);
        if (strong) focusOnAmber(g, x, y, getWidth(), getHeight());
        else if (isFocused()) g.renderOutline(x, y, getWidth(), getHeight(), BattleTheme.AMBER);

        int start = x + 8;
        if (mark != Role.NONE) {
            BattleTheme.mark(g, mark, start, y + 5);
            start += 15;
        }
        int color = strong ? BattleTheme.SOLID : reason == null ? BattleTheme.TEXT : 0xFFA5A098;
        int textY = y + (getHeight() - 8) / 2;
        if (font.width(getMessage()) <= right - 5 - start) g.drawString(font, getMessage(), start, textY, color, false);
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
