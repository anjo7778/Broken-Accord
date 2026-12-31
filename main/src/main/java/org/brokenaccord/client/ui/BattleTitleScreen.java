package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.gui.ModListScreen;

/** Front page. Resume is absent because battles do not persist across world sessions. */
public final class BattleTitleScreen extends BattleScreen {
    private static final int MARGIN = 16;
    private int column;
    /** Height of the dark cinema bars. Nothing readable is placed on them. */
    private int bar;

    public BattleTitleScreen() { super(Component.literal("Broken Accord"), null); }

    @Override protected boolean readsBattle() { return false; }
    @Override public boolean shouldCloseOnEsc() { return false; }

    /** Opening Home again drops an earlier error. A resize keeps it. */
    @Override public void added() {
        BattleUi.cancelWaiting();
        say(Component.empty());
    }

    /** Wordmark size per letter unit. */
    private float mark() { return height >= 500 ? 2.3F : height >= 300 ? 1.7F : 1; }
    private int markTop() { return bar + (height >= 300 ? 8 : 5); }

    @Override protected void layout() {
        bar = Math.min(14, height / 30);
        int panel = Math.min(width, Math.max(176, Math.min(width * 2 / 5, 230)));
        column = panel - 2 * MARGIN;
        // Narrow windows keep the same route through Play Broken Accord, which then carries the emphasis.
        boolean call = width - panel - 2 * MARGIN >= 180 && height >= 240;
        int tall = height >= 300 ? 34 : 26;
        int callTop = height - bar - 8 - tall;
        int gap = height >= 340 ? 22 : 20;
        int room = (call ? callTop - 6 : height - bar - 4) - 6 * gap;
        int y = Math.max(markTop() + Math.round(BattleDisplay.MARK_TALL * mark()) + 4, Math.min(height / 3, room));
        BattleButton play = nav(y, BattleTheme.text("title.play", "Play Broken Accord"), () -> go(new BattleModeScreen(this)));
        if (!call) play.action(20);
        nav(y + gap, BattleTheme.text("title.worlds", "Minecraft Worlds"), () -> go(new SelectWorldScreen(this)));
        nav(y + gap * 2, BattleTheme.text("title.settings", "Settings"), () -> go(new BattleOptionsScreen(this)));
        nav(y + gap * 3, BattleTheme.text("title.mods", "Mods"), () -> go(new ModListScreen(this)));
        nav(y + gap * 4, BattleTheme.text("title.standard", "Standard title screen"), BattleUi::showStandardTitle);
        nav(y + gap * 5, BattleTheme.text("title.quit", "Quit"), () -> Minecraft.getInstance().stop());
        if (call) button(MARGIN, callTop, column + 24, BattleTheme.text("title.quick", "Play Breakthrough"),
                () -> say(BattleUi.startQuickPlay(this))).action(tall);
    }

    private BattleButton nav(int y, Component label, Runnable action) {
        return button(MARGIN, y, column, label, action).quiet();
    }

    @Override protected void update() { }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        BattleScene.home(g, width, height);
        // Dark behind the navigation, clear over the soldier. The edges close in like a lens.
        int hold = column * 6 / 10;
        int clear = Math.min(width, column + MARGIN + width / 5);
        g.fill(0, 0, hold, height, 0xD00B0F12);
        BattleDisplay.fade(g, hold, 0, clear, height, 0xD00B0F12, 0x000B0F12);
        BattleDisplay.fade(g, width - width / 6F, 0, width, height, 0x000B0F12, 0x700B0F12);
        g.fillGradient(0, 0, width, height / 4, 0x900B0F12, 0x000B0F12);
        g.fillGradient(0, height * 2 / 3, width, height, 0x000B0F12, 0xB80B0F12);
        g.fill(0, 0, width, bar, BattleDisplay.INK);
        g.fill(0, height - bar, width, height, BattleDisplay.INK);

        BattleDisplay.wordmark(g, MARGIN, markTop(), mark());

        // Why a match could not start, beside the navigation so it covers no button.
        if (notice().getString().isEmpty()) return;
        int from = column + 3 * MARGIN;
        int bottom = height - bar - 8;
        var lines = font.split(notice(), Math.min(300, width - MARGIN - from) - 12);
        int top = bottom - 9 - lines.size() * 10;
        g.fill(from, top, Math.min(from + 300, width - MARGIN), bottom, BattleTheme.SOLID);
        g.fill(from, top, from + 2, bottom, BattleTheme.AMBER);
        for (int i = 0; i < lines.size(); i++)
            g.drawString(font, lines.get(i), from + 7, top + 5 + i * 10, BattleTheme.AMBER, false);
    }
}
