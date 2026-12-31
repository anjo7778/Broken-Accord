package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Result;
import org.brokenaccord.BattleMenu.Role;

/** Only figures reported by the server. Replay still passes through deployment. */
public final class BattleResultScreen extends BattleScreen {
    private final BattleDraft draft = new BattleDraft();
    private BattleTextBox details;

    public BattleResultScreen(Screen parent, Role played) {
        super(BattleTheme.text("result.title", "Round over"), parent);
        if (played == Role.EDC) draft.side = Action.EDC;
        else if (played == Role.SPECTATE) draft.side = Action.SPECTATE;
    }

    @Override protected void layout() {
        details = addRenderableWidget(new BattleTextBox(left + 8, contentTop + 20, right - left - 16,
                contentBottom - contentTop - 20));
        footer(0, 3, BattleTheme.text("result.replay", "Replay"), () -> go(new BattleDeployScreen(this, draft)));
        footer(1, 3, BattleTheme.text("result.setup", "Change setup"), () -> go(new BattleSetupScreen(this, draft)));
        footer(2, 3, BattleTheme.text("result.world", "Return to world"), () -> go(null));
    }

    @Override protected void update() {
        Result result = view().result();
        if (result == null) {
            details.text(BattleFeed.busy() ? BattleTheme.text("checking", "Checking the current battle.")
                    : BattleTheme.text("result.none", "No result is available."));
            return;
        }
        MutableComponent text = Component.empty();
        text.append(result.reason()).append("\n\n")
                .append(BattleTheme.text("result.sectors", "Sectors taken by NATO: %s of %s", result.sectorsTaken(), result.sectors()))
                .append("\n").append(BattleTheme.text("result.time", "Battle time: %s", BattleTheme.clock(result.elapsedSeconds())))
                .append("\n").append(BattleTheme.text("result.deaths", "Bot deaths: %s", result.botDeaths()))
                .append("\n").append(BattleTheme.text("result.replacements", "Bot replacements: %s", result.replacements()));
        details.text(text);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        Result result = view().result();
        if (result == null) return;
        BattleTheme.mark(g, result.winner(), left + 8, contentTop + 3);
        g.drawString(font, result.winner() == Role.NATO ? BattleTheme.text("result.nato", "NATO wins")
                : BattleTheme.text("result.edc", "EDC wins"), left + 24, contentTop + 4, BattleTheme.color(result.winner()), false);
    }
}
