package org.brokenaccord.client.ui;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Mode choice. Breakthrough loads a match by itself. Worlds and rules are only chosen under Custom Game. */
final class BattleModeScreen extends BattleScreen {
    private BattleTextBox details;

    BattleModeScreen(Screen parent) { super(BattleTheme.text("play.mode_title", "Play"), parent); }

    @Override protected boolean readsBattle() { return false; }
    @Override protected Backdrop backdrop() { return Backdrop.SQUAD; }

    /** Opening the page again drops an earlier error. A resize keeps it. */
    @Override public void added() {
        BattleUi.cancelWaiting();
        say(Component.empty());
    }

    @Override protected void layout() {
        int x = left + 8;
        int column = column(right - left < 400 ? 60 : 46);
        // An error stays on this page, above Back.
        button(x, contentTop, column, BattleTheme.mode(), () -> say(BattleUi.startQuickPlay(this))).primary();
        button(x, contentTop + 23, column, BattleTheme.text("play.custom", "Custom Game"), () -> go(new BattlePlayScreen(this)));
        details = addRenderableWidget(new BattleTextBox(x, contentTop + 49, column, contentBottom - contentTop - 49));
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose);
    }

    @Override protected void update() {
        details.text(Component.empty().append(BattleTheme.modeSummary()).append("\n\n")
                .append(BattleTheme.text("play.mode_details", """
                        Breakthrough picks a battlefield, loads it and opens deployment. The fight starts only when you confirm. It uses its own world, not your other saves.

                        Custom Game lets you choose a world and set the rules.""")));
    }
}
