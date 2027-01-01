package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.equipment.Kit;

/** Side choice and the single explicit confirmation that can start or join a battle. */
public final class BattleDeployScreen extends BattleScreen {
    private final BattleDraft draft;
    private BattleButton nato;
    private BattleButton edc;
    private BattleButton spectate;
    private BattleButton deploy;
    private BattleSlot weapon;
    private BattleTextBox details;
    private BattleTurntable soldier;
    private int column;
    private int mapTop;
    private int stageLeft;
    private int stageRight;
    private int boxTop;
    private BattleButton loadout;

    /** Page opened from here, so focus can return to the right control. */
    private enum Opened { NOTHING, WEAPON, LOADOUT }
    private Opened opened = Opened.NOTHING;

    public BattleDeployScreen(Screen parent) { this(parent, new BattleDraft()); }

    BattleDeployScreen(Screen parent, BattleDraft draft) {
        super(BattleTheme.text("deploy.title", "Deployment"), parent);
        this.draft = draft;
    }

    @Override protected Backdrop backdrop() { return Backdrop.SCENE; }
    @Override protected int step() { return 1; }

    /** Quick Play names its battlefield in the heading, which is also what the narrator reads first. */
    @Override public Component getTitle() {
        String map = BattleUi.quickPlay() ? BattleUi.quickMapName() : null;
        return map == null || map.isBlank() ? super.getTitle() : BattleTheme.text("deploy.quick_title", "Deployment: %s", map);
    }

    /** Back and Escape leave a Quick Play match, unless the player came here from the battle menu. */
    @Override public void onClose() {
        if (BattleUi.quickPlay() && !(parent instanceof BattlePauseScreen)) BattleUi.leaveQuickPlay();
        else super.onClose();
    }

    @Override protected void layout() {
        int x = left + 8;
        boolean wide = right - left >= 400;
        int inner = right - left - 16;
        column = column(wide ? 29 : 35);
        stageLeft = x + column + 6;
        stageRight = stageLeft + Math.min(420, inner * (wide ? 34 : 24) / 100);
        int boxLeft = stageRight + 6;
        int boxWidth = Math.min(340, right - 8 - boxLeft);
        int slotHeight = contentBottom - contentTop >= 200 ? 92 : 58;
        // Narrow windows are short of map height, so the gap above it matches the one between the buttons.
        mapTop = contentTop + (wide ? 72 : 92);
        nato = button(x, contentTop, column, BattleTheme.role(Role.NATO), () -> choose(Action.NATO)).mark(Role.NATO);
        edc = button(x, contentTop + 23, column, BattleTheme.role(Role.EDC), () -> choose(Action.EDC)).mark(Role.EDC);
        spectate = button(x, contentTop + 46, column, BattleTheme.text("deploy.spectate", "Spectate"),
                () -> choose(Action.SPECTATE)).mark(Role.SPECTATE);
        // Narrow windows move the slot into the left column and leave the right one to the warnings.
        weapon = addRenderableWidget(new BattleSlot(wide ? boxLeft : x, wide ? contentTop : contentTop + 69,
                wide ? boxWidth : column, wide ? slotHeight : 20,
                BattleTheme.text("slot.primary", "Primary weapon"), this::inspect));
        boxTop = wide ? contentTop + slotHeight + 5 : contentTop;
        loadout = button(boxLeft, boxTop, boxWidth, BattleTheme.text("loadout.edit", "Edit Loadout"), this::edit);
        details = addRenderableWidget(new BattleTextBox(boxLeft, boxTop + 23, boxWidth, contentBottom - boxTop - 23));
        soldier = addRenderableWidget(new BattleTurntable(stageLeft, contentTop - 4, stageRight - stageLeft,
                contentBottom - contentTop + 4, BattleTheme.text("deploy.figure", "Soldier preview, appearance only"),
                BattleFigure.REST_YAW, 0, false, this::figure).copy(soldier));
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose);
        footer(1, 3, BattleTheme.text("refresh", "Refresh"), () -> {
            BattleFeed.request();
            BattlePreview.refresh();
            update();
        });
        deploy = footer(2, 3, BattleTheme.text("deploy.confirm", "Deploy"), this::confirm).primary();
    }

    private void figure(GuiGraphics g, float yaw, float pitch) {
        BattleFigure.draw(g, kit(), BattlePreview.weapon(draft.role()), stageLeft, contentTop - 4, stageRight, contentBottom, yaw);
    }

    /** The saved gear of the chosen side, for the preview only. Read each time, so a change in the editor shows at once. */
    private Kit kit() { return BattleLoadout.saved(BattleLoadout.faction(draft.role())); }

    private void inspect() {
        opened = Opened.WEAPON;
        go(new BattleWeaponScreen(this, draft.role()));
    }

    /** This page and its draft stay as they are underneath, so the side and every choice survive the visit. */
    private void edit() {
        opened = Opened.LOADOUT;
        go(new BattleLoadoutScreen(this, BattleLoadout.faction(draft.role())));
    }

    /** Coming back from another page lands on the control it was opened from. */
    @Override protected void setInitialFocus() {
        AbstractWidget from = opened == Opened.WEAPON ? weapon : opened == Opened.LOADOUT ? loadout : null;
        opened = Opened.NOTHING;
        if (from != null && from.visible) setFocused(from);
        else super.setInitialFocus();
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
        weapon.show(BattlePreview.label(draft.role(), view), BattlePreview.weapon(draft.role()));
        soldier.visible = !watching;
        // Watching has no kit to edit, so its text moves up into the free row.
        loadout.visible = !watching;
        // A player who is watching the battle must leave it first. Main's store refuses their changes as well.
        loadout.reason(view.spectatorCamera() || view.role() == Role.SPECTATE
                ? BattleTheme.text("loadout.watching", "You cannot change your loadout while you are watching.") : null);
        details.setY(watching ? boxTop : boxTop + 23);
        details.setHeight(contentBottom - details.getY());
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
            text.append("\n\n");
        } else if (view.freeSlots() < 2) {
            text.append(BattleTheme.text("deploy.slots",
                    "You have %s free inventory slots. Your kit waits until two are free.", view.freeSlots())).append("\n\n");
        }
        // The lasting effects come first, so small windows show them without scrolling.
        boolean quick = BattleUi.quickPlay();
        if (!watching) text.append(quick
                ? BattleTheme.text("deploy.quick_risk", "Deployment moves you. Damage, gear and drops stay in this match's own world.")
                : BattleTheme.text("deploy.risk", "Deployment moves you. Damage, gear and drops affect this save.")).append("\n\n");
        PlayerKit mine = view.playerKits().get(draft.role());
        if (mine != null) text.append(BattleTheme.text("deploy.your_weapon", "Your weapon: %s.", BattleLoadout.name(mine))).append("\n\n");
        if (!watching) text.append(draft.side == Action.NATO
                ? BattleTheme.text("deploy.attack", "Attack: capture every sector before tickets or time run out.")
                : BattleTheme.text("deploy.defend", "Defend: hold a sector until NATO runs out of tickets or time.")).append("\n");
        text.append(active
                ? BattleTheme.text("deploy.running", "This joins the battle already in progress.")
                : BattleTheme.text("deploy.settings", "Starts with %s bots per side, %s NATO tickets and %s per sector.",
                        settings.botsPerSide(), settings.tickets(), BattleTheme.clock(settings.secondsPerSector())));
        if (!active) text.append("\n").append(BattleTheme.text("deploy.spawn",
                "Spawns near the first sector are checked when you confirm. If they are blocked, nothing starts."));
        // This warning is about the player's own world, which Quick Play never uses.
        if (!quick) text.append("\n\n").append(BattleTheme.text("deploy.world",
                "The battle uses the existing terrain in %s. No structures are built and the world is not restored afterwards.",
                view.dimension()));
        if (!watching) {
            if (mine != PlayerKit.BOW)
                text.append("\n").append(BattleTheme.text("deploy.fallback", "You get a bow if the rifle is unavailable."));
            text.append("\n\n").append(BattleTheme.text("deploy.gear", "Gear preview: %s.", BattleLoadout.summary(kit())));
            text.append("\n").append(BattleTheme.text("deploy.cosmetic",
                    "The soldier's helmet, vest and pouches are appearance only."));
            if (BattlePreview.missing(draft.role())) text.append("\n").append(noModel());
        }
        details.text(text);
    }

    static Component noModel() {
        return BattleTheme.text("weapon.no_model", "The weapon's 3D model is not available here, so only its name is shown.");
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        // Watching has no soldier, so the map takes that space as well.
        boolean watching = draft.side == Action.SPECTATE;
        BattleDetails.map(g, font, view(), left + 8, mapTop, watching ? stageRight : left + 8 + column, contentBottom);
    }
}
