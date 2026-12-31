package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Mode choice. Breakthrough is a wide picture across the whole window and loads a match by itself.
 * Worlds and rules are only chosen under Custom Game, in the quiet row below it.
 */
final class BattleModeScreen extends BattleScreen {
    /** Room under the picture for four lines of text. */
    private static final int ROW = 50;
    private BattleTextBox details;
    private int posterBottom;

    BattleModeScreen(Screen parent) { super(BattleTheme.text("play.mode_title", "Play"), parent); }

    @Override protected boolean readsBattle() { return false; }

    /** Opening the page again drops an earlier error. A resize keeps it. */
    @Override public void added() {
        BattleUi.cancelWaiting();
        say(Component.empty());
    }

    @Override protected void layout() {
        int x = left + 8;
        int room = right - left - 16;
        int row = contentBottom - ROW;
        int side = Math.clamp(room * 36 / 100, 60, 200);
        posterBottom = Math.max(contentTop + 20, row - 6);
        // An error stays on this page, above Back.
        button(0, contentTop, width, BattleTheme.mode(), () -> say(BattleUi.startQuickPlay(this)))
                .poster(posterBottom - contentTop, x);
        button(x, row, side, BattleTheme.text("play.custom", "Custom Game"), () -> go(new BattlePlayScreen(this))).quiet();
        details = addRenderableWidget(new BattleTextBox(x + side + 8, row, Math.min(420, room - side - 8), ROW));
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose).quiet();
    }

    @Override protected void update() {
        details.text(Component.empty().append(BattleTheme.modeSummary()).append(" ").append(BattleTheme.text("play.mode_short",
                "Loads its own world, not your saves. You choose when to deploy.")));
    }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fillGradient(0, 0, width, height, 0xFF141B1F, BattleDisplay.INK);
        BattleScene.poster(g, 0, contentTop, width, posterBottom);
        BattleDisplay.fade(g, 0, contentTop, width * 0.56F, posterBottom, 0xD00B0F12, 0x000B0F12);
        g.fillGradient(0, (contentTop + posterBottom) / 2, width, posterBottom, 0x000B0F12, 0xA00B0F12);

        int x = left + 8;
        float size = BattleDisplay.fit(font, getTitle(), height >= 300 ? 20 : 14, (right - left) * 0.6F);
        BattleDisplay.draw(g, font, getTitle(), x, (contentTop - size) / 2, size, BattleTheme.TEXT, false);
        if (right - left >= 400)
            g.drawString(font, "BROKEN ACCORD", right - 8 - font.width("BROKEN ACCORD"), contentTop / 2 - 4, BattleTheme.MUTED, false);

        var lines = font.split(notice(), right - left - 16);
        for (int i = 0; i < Math.min(2, lines.size()); i++)
            g.drawString(font, lines.get(i), x, height - 49 + i * 10, BattleTheme.AMBER, false);
    }
}
