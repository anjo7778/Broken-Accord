package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Reinforcements;
import org.brokenaccord.BattleMenu.Result;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.equipment.Faction;

/** Only figures reported by the server. Replay and Next match both pass through deployment. */
public final class BattleResultScreen extends BattleScreen {
    private final BattleDraft draft = new BattleDraft();
    private BattleTextBox details;

    public BattleResultScreen(Screen parent, Role played) {
        super(BattleTheme.text("result.title", "Round over"), parent);
        if (played == Role.EDC) draft.side = Action.EDC;
        else if (played == Role.SPECTATE) draft.side = Action.SPECTATE;
    }

    @Override protected Backdrop backdrop() { return Backdrop.SQUAD; }

    /** Height of the winner line, larger when the window allows. */
    private int banner() { return contentBottom - contentTop < 200 ? 20 : 32; }

    /** The summary keeps to the left on wide windows, so the scene stays visible beside it. */
    private int room() { return right - left < 400 ? right - left - 16 : (right - left - 16) / 2; }

    @Override protected void layout() {
        details = addRenderableWidget(new BattleTextBox(left + 8, contentTop + banner(), room(),
                contentBottom - contentTop - banner()));
        boolean quick = BattleUi.quickPlay();
        if (quick) footer(0, 3, BattleTheme.text("result.next", "Next match"), () -> say(BattleUi.nextQuickMatch(this))).primary();
        else {
            footer(0, 3, BattleTheme.text("result.replay", "Replay"), () -> go(new BattleDeployScreen(this, draft))).primary();
            footer(1, 3, BattleTheme.text("result.setup", "Change setup"), () -> go(new BattleSetupScreen(this, draft)));
        }
        footer(quick ? 1 : 2, 3, BattleTheme.text("result.world", "Return to world"), () -> go(null));
    }

    @Override protected void update() {
        Result result = view().result();
        if (result == null) {
            details.text(BattleFeed.busy() ? BattleTheme.text("checking", "Checking the current battle.")
                    : BattleTheme.text("result.none", "No result is available."));
            return;
        }
        Reinforcements forces = view().reinforcements();
        MutableComponent text = Component.empty();
        text.append(result.reason()).append("\n\n")
                .append(BattleTheme.text("result.sectors_by", "Sectors taken by %s: %s of %s",
                        BattleDeployScreen.label(forces.attacker()), result.sectorsTaken(), result.sectors()))
                .append("\n").append(BattleDeployScreen.counters(forces))
                .append("\n").append(BattleTheme.text("result.time", "Battle time: %s", BattleTheme.clock(result.elapsedSeconds())))
                .append("\n").append(BattleTheme.text("result.deaths", "Bot deaths: %s", result.botDeaths()))
                .append("\n").append(BattleTheme.text("result.replacements", "Bot replacements: %s", result.replacements()));
        if (BattleUi.quickPlay()) text.append("\n\n").append(BattleTheme.text("result.quick_next",
                "Next match: you fight for %s again, with your saved weapon.", Faction.NATO.label));
        details.text(text);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        Result result = view().result();
        if (result == null) return;
        int banner = banner();
        int scale = banner > 20 ? 2 : 1;
        g.fill(left + 8, contentTop, left + 8 + room(), contentTop + banner - 2, BattleTheme.BACKING);
        g.fill(left + 8, contentTop, left + 10, contentTop + banner - 2, BattleTheme.color(result.winner()));
        BattleTheme.mark(g, result.winner(), left + 14, contentTop + (banner - 11) / 2);
        BattleTheme.large(g, font, result.winner() == Role.NATO ? BattleTheme.text("result.nato", "NATO wins")
                        : BattleTheme.text("result.edc", "EDC wins"), left + 30, contentTop + (banner - 2 - 8 * scale) / 2,
                scale, room() - 28, BattleTheme.color(result.winner()));
    }
}
