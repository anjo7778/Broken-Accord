package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.gui.ModListScreen;
import org.brokenaccord.equipment.Faction;

/**
 * Front page. Play Breakthrough starts a match directly. Loadout edits the player's own gear for both sides.
 * Worlds and rules are only chosen under Custom Games.
 * Resume is absent because battles do not persist across world sessions.
 */
public final class BattleTitleScreen extends BattleScreen {
    private static final int MARGIN = 16;
    private int column;
    /** Height of the dark cinema bars. Nothing readable is placed on them. */
    private int bar;
    /** Height of a quiet row. */
    private int row;
    private BattleButton loadout;
    private boolean editing;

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
        int tall = height >= 300 ? 34 : 26;
        int space = height >= 300 ? 10 : 6;
        // The smallest windows need slightly lower rows to hold all seven above the dark bar.
        row = height >= 260 ? 20 : 18;
        int gap = height >= 340 ? 22 : row == 20 ? 20 : 19;
        int room = height - bar - 8 - tall - space - 7 * gap;
        int y = Math.max(markTop() + Math.round(BattleDisplay.MARK_TALL * mark()) + 4, Math.min(height / 3, room));
        // Added first and placed on top, so Tab, the arrow keys and the eye all reach it before anything else.
        button(MARGIN, y, column + 24, BattleTheme.text("title.quick", "Play Breakthrough"),
                () -> say(BattleUi.startQuickPlay(this))).action(tall);
        y += tall + space;
        loadout = nav(y, BattleTheme.text("loadout.title", "Loadout"), () -> {
            editing = true;
            go(new BattleLoadoutScreen(this, Faction.NATO, true));
        });
        nav(y + gap, BattleTheme.text("title.custom_games", "Custom Games"), () -> go(new BattlePlayScreen(this)));
        nav(y + gap * 2, BattleTheme.text("title.worlds", "Minecraft Worlds"), () -> go(new SelectWorldScreen(this)));
        nav(y + gap * 3, BattleTheme.text("title.settings", "Settings"), () -> go(new BattleOptionsScreen(this)));
        nav(y + gap * 4, BattleTheme.text("title.mods", "Mods"), () -> go(new ModListScreen(this)));
        nav(y + gap * 5, BattleTheme.text("title.standard", "Standard title screen"), BattleUi::showStandardTitle);
        nav(y + gap * 6, BattleTheme.text("title.quit", "Quit"), () -> Minecraft.getInstance().stop());
    }

    private BattleButton nav(int y, Component label, Runnable action) {
        BattleButton button = button(MARGIN, y, column, label, action).quiet();
        button.setHeight(row);
        return button;
    }

    /** Coming back from the loadout lands on its row. */
    @Override protected void setInitialFocus() {
        if (editing) setFocused(loadout);
        else super.setInitialFocus();
        editing = false;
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
