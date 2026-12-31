package org.brokenaccord.client.ui;

import net.minecraft.client.gui.screens.Screen;
import org.brokenaccord.BattleMenu.Action;

/** Explicit confirmation for the one action that stops the battle for everyone. */
final class BattleEndScreen extends BattleScreen {
    private BattleButton end;
    private BattleTextBox details;

    BattleEndScreen(Screen parent) { super(BattleTheme.text("end.title", "End this battle?"), parent); }

    @Override protected void layout() {
        details = addRenderableWidget(new BattleTextBox(left + 8, contentTop, right - left - 16,
                Math.min(70, contentBottom - contentTop)));
        // Keep fighting comes first in focus order.
        footer(0, 2, BattleTheme.text("end.cancel", "Keep fighting"), this::onClose);
        end = footer(1, 2, BattleTheme.text("end.confirm", "End battle"),
                () -> send(Action.END, view().settings(), () -> {
                    BattleHud.notice(BattleTheme.text("end.done", "Battle ended. Your sector plan was kept."));
                    go(null);
                }));
    }

    @Override protected void update() {
        details.text(BattleTheme.text("end.details", "The round stops with no winner and cannot be resumed. Your sector plan, equipment and world stay as they are."));
        end.reason(blocked(Action.END));
    }
}
