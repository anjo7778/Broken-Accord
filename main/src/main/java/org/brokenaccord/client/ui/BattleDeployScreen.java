package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;

/** Side choice and the single explicit confirmation that can start or join a battle. */
public final class BattleDeployScreen extends BattleScreen {
    private final BattleDraft draft;
    private BattleButton nato;
    private BattleButton edc;
    private BattleButton spectate;
    private BattleButton deploy;
    private BattleTextBox details;
    private int column;

    public BattleDeployScreen(Screen parent) { this(parent, new BattleDraft()); }

    BattleDeployScreen(Screen parent, BattleDraft draft) {
        super(BattleTheme.text("deploy.title", "Deployment"), parent);
        this.draft = draft;
    }

    @Override protected void layout() {
        int x = left + 8;
        column = (right - left - 24) * 2 / 5;
        nato = button(x, contentTop, column, BattleTheme.role(Role.NATO), () -> choose(Action.NATO)).mark(Role.NATO);
        edc = button(x, contentTop + 23, column, BattleTheme.role(Role.EDC), () -> choose(Action.EDC)).mark(Role.EDC);
        spectate = button(x, contentTop + 46, column, BattleTheme.text("deploy.spectate", "Spectate"),
                () -> choose(Action.SPECTATE)).mark(Role.SPECTATE);
        details = addRenderableWidget(new BattleTextBox(x + column + 8, contentTop,
                right - 8 - (x + column + 8), contentBottom - contentTop));
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose);
        footer(1, 3, BattleTheme.text("refresh", "Refresh"), () -> {
            BattleFeed.request();
            update();
        });
        deploy = footer(2, 3, BattleTheme.text("deploy.confirm", "Deploy"), this::confirm);
    }

    private void choose(Action side) {
        draft.side = side;
        say(Component.empty());
        update();
    }

    private void confirm() {
        // A rejection keeps this screen open with the refreshed preview. Retrying always takes another press.
        send(draft.side, draft.shown(view()), () -> {
            BattleHud.notice(notice());
            go(null);
        });
    }

    private Component reason(View view, Settings settings) {
        Component reason = blocked(draft.side);
        if (reason != null || view.stage() == Stage.ACTIVE || settings.problem().isEmpty()) return reason;
        return Component.literal(settings.problem());
    }

    @Override protected void update() {
        View view = view();
        Settings settings = draft.shown(view);
        boolean active = view.stage() == Stage.ACTIVE;
        boolean watching = draft.side == Action.SPECTATE;
        nato.selected(draft.side == Action.NATO);
        edc.selected(draft.side == Action.EDC);
        spectate.selected(watching);
        Component watchLabel = !view.ready() || view.spectatorCamera()
                ? BattleTheme.text("deploy.spectate", "Spectate")
                : BattleTheme.text("deploy.watch_hud", "Watch with HUD");
        spectate.setMessage(watchLabel);
        Component reason = reason(view, settings);
        deploy.reason(reason);
        deploy.setMessage(watching ? watchLabel : active
                ? BattleTheme.text("deploy.join", "Join battle") : BattleTheme.text("deploy.confirm", "Deploy"));

        MutableComponent text = Component.empty();
        if (reason != null) text.append(reason).append("\n\n");
        if (!view.ready()) {
            details.text(text);
            return;
        }
        if (watching) {
            text.append(view.spectatorCamera()
                    ? BattleTheme.text("deploy.camera", "Watch the bots fight with your Spectator camera.")
                    : BattleTheme.text("deploy.watch_risk", "You are not in Spectator mode, so your character stays in the world and can still be hurt. Broken Accord does not change your game mode."));
        } else {
            boolean attacking = draft.side == Action.NATO;
            text.append(attacking
                    ? BattleTheme.text("deploy.attack", "Attack: capture every sector before tickets or time run out.")
                    : BattleTheme.text("deploy.defend", "Defend: hold a sector until NATO runs out of tickets or time."));
            text.append("\n").append(BattleTheme.text("deploy.weapon", "Weapon: %s", attacking ? view.natoWeapon() : view.edcWeapon()));
            text.append("\n").append(BattleTheme.text("deploy.fallback", "The kit falls back to a bow if a gun cannot be created."));
            if (view.freeSlots() < 2) text.append("\n").append(BattleTheme.text("deploy.slots",
                    "You have %s free inventory slots. Your kit waits until two are free.", view.freeSlots()));
        }
        text.append("\n\n").append(active
                ? BattleTheme.text("deploy.running", "This joins the battle already in progress.")
                : BattleTheme.text("deploy.settings", "Starts with %s bots per side, %s NATO tickets and %s per sector.",
                        settings.botsPerSide(), settings.tickets(), BattleTheme.clock(settings.secondsPerSector())));
        text.append("\n\n").append(BattleDetails.route(view));
        if (!active) text.append(BattleTheme.text("deploy.spawn", "Spawns near the first sector are checked when you confirm. If they are blocked, nothing starts.")).append("\n");
        text.append("\n").append(BattleTheme.text("deploy.world",
                "Changes to this world (%s): combat damage is real, deploying teleports you, and issued equipment and dropped items stay in the save. Terrain is not built or restored.",
                view.dimension()));
        details.text(text);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        BattleDetails.map(g, font, view().route(), left + 8, contentTop + 72, left + 8 + column, contentBottom);
    }
}
