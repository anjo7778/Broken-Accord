package org.brokenaccord.client.ui;

import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Objective;
import org.brokenaccord.BattleMenu.Reinforcements;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;

/** Battle actions. Minecraft's pause menu, including Save and Quit, stays one button away. */
public final class BattlePauseScreen extends BattleScreen {
    private BattleButton redeploy;
    private BattleButton supply;
    /** Null in Quick Play, where the server never lets the player leave their side. */
    private BattleButton leave;
    private BattleButton end;
    private BattleTextBox details;

    public BattlePauseScreen(Screen parent) { super(BattleTheme.text("pause.title", "Battle menu"), parent); }

    @Override protected void layout() {
        int x = left + 8;
        int column = column(right - left < 400 ? 50 : 36);
        int y = contentTop;
        button(x, y, column, BattleTheme.text("pause.resume", "Resume"), () -> go(null));
        redeploy = button(x, y += 21, column, BattleTheme.text("pause.redeploy", "Redeploy"), this::redeploy);
        supply = button(x, y += 21, column, BattleTheme.text("pause.supply", "Collect kit"),
                () -> send(Action.SUPPLY, view().settings(), () -> { }));
        // Without this button the ones below move up, so neither the column nor the focus order has a gap.
        leave = BattleUi.quickPlay() ? null : button(x, y += 21, column, BattleTheme.text("pause.leave", "Leave side"),
                () -> send(Action.LEAVE, view().settings(), () -> { }));
        end = button(x, y += 21, column, BattleTheme.text("pause.end", "End battle..."),
                () -> go(new BattleEndScreen(this)));
        button(x, y += 21, column, BattleTheme.text("title.settings", "Settings"),
                () -> go(new BattleOptionsScreen(this)));
        button(x, y += 21, column, minecraft(), () -> go(new PauseScreen(true)));
        details = addRenderableWidget(new BattleTextBox(x + column + 8, contentTop,
                right - 8 - (x + column + 8), Math.max(contentBottom - contentTop, 146)));
    }

    private static Component minecraft() { return BattleTheme.text("pause.minecraft", "Minecraft menu / Save"); }

    private boolean fighting() {
        Role role = view().role();
        return role == Role.NATO || role == Role.EDC;
    }

    private void redeploy() {
        // Quick Play has fixed rules, so it goes to deployment even when no battle is running.
        if (!fighting()) go(BattleUi.quickPlay() ? new BattleDeployScreen(this) : BattleUi.join(this));
        else send(Action.REDEPLOY, view().settings(), () -> {
            BattleHud.notice(notice());
            go(null);
        });
    }

    @Override protected void update() {
        View view = view();
        boolean fighting = fighting();
        boolean quick = BattleUi.quickPlay();
        // Quick Play is always NATO, so its wording never suggests a choice of side.
        redeploy.setMessage(fighting ? BattleTheme.text("pause.redeploy", "Redeploy")
                : quick ? BattleTheme.text("pause.deployment", "Go to deployment")
                : view.stage() == Stage.ACTIVE ? BattleTheme.text("pause.choose", "Choose side")
                : BattleTheme.text("pause.setup", "Set up a battle"));
        redeploy.reason(fighting ? blocked(Action.REDEPLOY) : null);
        supply.reason(blocked(Action.SUPPLY));
        if (leave != null) {
            leave.setMessage(view.role() == Role.SPECTATE ? BattleTheme.text("pause.stop_watching", "Stop watching")
                    : BattleTheme.text("pause.leave", "Leave side"));
            leave.reason(blocked(Action.LEAVE));
        }
        end.reason(blocked(Action.END));

        MutableComponent text = Component.empty();
        if (view.stage() != Stage.ACTIVE) {
            details.text(text.append(view.message().isEmpty()
                    ? BattleTheme.text("pause.none", "No battle is running.") : Component.literal(view.message())));
            return;
        }
        text.append(BattleTheme.role(view.role()));
        if (quick && !fighting) text.append("\n").append(BattleDeployScreen.quickSide());
        // The player's own task. Anyone without a side reads who attacks.
        Reinforcements forces = view.reinforcements();
        text.append("\n").append(BattleDeployScreen.stance(
                fighting ? view.role() : quick ? Role.NATO : forces.attacker(), forces));
        text.append("\n\n");
        Objective objective = view.objective();
        if (objective == null) {
            text.append(view.message().isEmpty()
                    ? BattleTheme.text("pause.no_objective", "The objective is not available here.")
                    : Component.literal(view.message()));
        } else {
            text.append(BattleTheme.text("pause.objective", "%s, sector %s of %s",
                    BattleTheme.sector(objective.sector(), objective.count()), objective.sector(), objective.count()));
            text.append("\n").append(objective.state());
            text.append("\n").append(BattleTheme.text("pause.progress", "Capture: %s percent",
                    (int) (BattleHud.fraction(objective) * 100)));
            text.append("\n").append(BattleDeployScreen.counters(forces));
            // The sector clock stands at zero during overtime, which has its own line above.
            if (!forces.overtime())
                text.append("\n").append(BattleTheme.text("pause.time", "Time left: %s", BattleTheme.clock(objective.seconds())));
            text.append("\n").append(BattleHud.direction(objective));
        }
        text.append("\n\n").append(leave == null
                ? BattleTheme.text("pause.quick_help",
                        "Ending the battle stops it for both sides. To leave the world, use %s.", minecraft())
                : BattleTheme.text("pause.leave_help",
                        "Leaving lets the battle continue without you. Ending it stops the battle for both sides."));
        details.text(text);
    }
}
