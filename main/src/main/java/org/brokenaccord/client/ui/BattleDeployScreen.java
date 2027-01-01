package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Reinforcements;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.equipment.Faction;

/** Side choice and the single explicit confirmation that can start or join a battle. Quick Play is always NATO. */
public final class BattleDeployScreen extends BattleScreen {
    private final BattleDraft draft;
    /** Opened in Quick Play. Stays set while the match closes, so the side buttons, which do not exist then, never appear. */
    private boolean locked;
    /** The three side buttons are null while locked. */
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

    /**
     * The side plate is only drawn, so the narrator hears the side and its task together with the heading.
     * Ticket counts stay in the description, because a heading that keeps changing would be read again each time.
     */
    @Override public Component getNarrationMessage() {
        if (!locked) return super.getNarrationMessage();
        MutableComponent text = Component.empty().append(getTitle()).append(". ").append(quickSide());
        View view = view();
        return view.ready() ? text.append(" ").append(stance(Role.NATO, view.reinforcements())) : text;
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
        locked |= BattleUi.quickPlay();
        if (locked) {
            // The NATO plate takes the room of the three buttons, so the map keeps its place and size.
            draft.side = Action.NATO;
            nato = edc = spectate = null;
        } else {
            nato = button(x, contentTop, column, BattleTheme.role(Role.NATO), () -> choose(Action.NATO)).mark(Role.NATO);
            edc = button(x, contentTop + 23, column, BattleTheme.role(Role.EDC), () -> choose(Action.EDC)).mark(Role.EDC);
            spectate = button(x, contentTop + 46, column, BattleTheme.text("deploy.spectate", "Spectate"),
                    () -> choose(Action.SPECTATE)).mark(Role.SPECTATE);
        }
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
        BattleFigure.draw(g, BattleLoadout.outfit(BattleLoadout.faction(draft.role())), BattlePreview.weapon(draft.role()),
                stageLeft, contentTop - 4, stageRight, contentBottom, yaw);
    }

    private void inspect() {
        opened = Opened.WEAPON;
        go(new BattleWeaponScreen(this, draft.role()));
    }

    /** This page and its draft stay as they are underneath, so the side and every choice survive the visit. */
    private void edit() {
        opened = Opened.LOADOUT;
        go(new BattleLoadoutScreen(this, BattleLoadout.faction(draft.role())));
    }

    /** Coming back from another page lands on the control it was opened from. Quick Play otherwise starts on Deploy. */
    @Override protected void setInitialFocus() {
        AbstractWidget from = opened == Opened.WEAPON ? weapon : opened == Opened.LOADOUT ? loadout : null;
        opened = Opened.NOTHING;
        if (from != null && from.visible) setFocused(from);
        else if (locked) setFocused(deploy);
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
        // The server's reason here asks the player to leave their side, which Quick Play does not offer.
        if (reason != null && locked && view.role() == Role.NATO && view.message().isEmpty()
                && !BattleFeed.pending() && !BattleFeed.busy())
            return BattleTheme.text("deploy.already", "You are already deployed in this battle.");
        if (reason != null || view.stage() == Stage.ACTIVE || settings.problem().isEmpty()) return reason;
        return Component.literal(settings.problem());
    }

    /**
     * Attack tickets the player would join or start with. After a round the server still reports its final count,
     * and edited rules have not reached it yet, so both cases use the settings that Deploy submits.
     */
    private int attackTickets(View view) {
        boolean reported = view.stage() == Stage.ACTIVE || view.stage() == Stage.SETUP && !draft.edited;
        return reported ? view.reinforcements().tickets() : draft.shown(view).tickets();
    }

    @Override protected void update() {
        View view = view();
        Settings settings = draft.shown(view);
        boolean active = view.stage() == Stage.ACTIVE;
        boolean watching = draft.side == Action.SPECTATE;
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
        if (!locked) {
            nato.selected(draft.side == Action.NATO);
            edc.selected(draft.side == Action.EDC);
            spectate.selected(watching);
            spectate.setMessage(watchLabel);
        }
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
        if (!watching) text.append(locked
                ? BattleTheme.text("deploy.quick_risk", "Deployment moves you. Damage, gear and drops stay in this match's own world.")
                : BattleTheme.text("deploy.risk", "Deployment moves you. Damage, gear and drops affect this save.")).append("\n\n");
        PlayerKit mine = view.playerKits().get(draft.role());
        boolean armed = BattleLoadout.rifle(mine);
        if (armed) text.append(BattleTheme.text("deploy.your_weapon", "Your weapon: %s.", BattleLoadout.name(mine))).append("\n\n");
        else if (!watching) {
            // The server may already have given this as the reason at the top. Whether Deploy is allowed is its decision.
            Component none = BattleLoadout.noRifle();
            if (reason == null || !reason.getString().equals(none.getString())) text.append(none).append("\n\n");
        }
        Reinforcements forces = view.reinforcements();
        if (!watching) text.append(draft.role() == forces.attacker()
                ? BattleTheme.text("deploy.attack", "Attack: capture every sector before tickets or time run out.")
                : BattleTheme.text("deploy.defend_against", "Defend: hold a sector until %s runs out of tickets or time.",
                        label(forces.attacker()))).append("\n");
        if (active) text.append(BattleTheme.text("deploy.running", "This joins the battle already in progress."))
                .append("\n").append(counters(forces));
        else text.append(BattleTheme.text("deploy.rules", "Starts with %s bots per side, %s %s tickets and %s per sector.",
                        settings.botsPerSide(), attackTickets(view), label(forces.attacker()),
                        BattleTheme.clock(settings.secondsPerSector())))
                .append("\n").append(tickets(forces.defender(), unlimited()));
        if (!active) text.append("\n").append(BattleTheme.text("deploy.spawn",
                "Spawns near the first sector are checked when you confirm. If they are blocked, nothing starts."));
        // This warning is about the player's own world, which Quick Play never uses.
        if (!locked) text.append("\n\n").append(BattleTheme.text("deploy.world",
                "The battle uses the existing terrain in %s. No structures are built and the world is not restored afterwards.",
                view.dimension()));
        if (!watching) {
            text.append("\n").append(BattleTheme.text("deploy.cosmetic",
                    "The soldier's helmet, vest and pouches are appearance only."));
            if (armed && BattlePreview.missing(draft.role())) text.append("\n").append(noModel());
        }
        details.text(text);
    }

    static Component noModel() {
        return BattleTheme.text("weapon.no_model", "The weapon's 3D model is not available here, so only its name is shown.");
    }

    /** The fixed side of every Quick Play match, as a sentence. */
    static Component quickSide() { return BattleTheme.text("quick.side", "You fight for %s.", Faction.NATO.label); }

    // ---- Wording for the round's two roles, shared with the battle menu and the results ----

    static String label(Role faction) { return BattleLoadout.faction(faction).label; }

    /** What a faction does in this round. The server decides it per map, so it never follows from the faction. */
    static Component stance(Role faction, Reinforcements forces) {
        return faction == forces.attacker() ? BattleTheme.text("round.attacks", "%s attacks", label(faction))
                : BattleTheme.text("round.defends", "%s defends", label(faction));
    }

    static Component unlimited() { return BattleTheme.text("round.unlimited", "Unlimited"); }

    private static Component tickets(Role faction, Object amount) {
        return BattleTheme.text("round.tickets", "%s tickets: %s", label(faction), amount);
    }

    /** Both sides' reinforcements, attackers first. A sector bonus and overtime only appear while they apply. */
    static MutableComponent counters(Reinforcements forces) {
        MutableComponent text = Component.empty();
        for (Role faction : new Role[] {forces.attacker(), forces.defender()}) {
            if (faction == forces.defender()) text.append("\n");
            text.append(tickets(faction, forces.unlimited(faction) ? unlimited() : forces.tickets()));
        }
        if (forces.sectorBonus() > 0)
            text.append("\n").append(BattleTheme.text("round.bonus", "Sector bonus: +%s", forces.sectorBonus()));
        if (forces.overtime())
            text.append("\n").append(BattleTheme.text("round.overtime", "Overtime left: %s", BattleTheme.clock(forces.overtimeSeconds())));
        return text;
    }

    /**
     * Shows the fixed side where other matches offer the choice, with its task and tickets in a strip below the name.
     * It is not a control and takes no focus.
     */
    private void plate(GuiGraphics g) {
        int x = left + 8;
        int bottom = contentTop + 66;
        int room = column - 18;
        g.fill(x, contentTop, x + column, bottom, BattleTheme.BACKING);
        g.fill(x, contentTop, x + 3, bottom, BattleTheme.BLUE);
        BattleTheme.mark(g, Role.NATO, x + 9, contentTop + 6);
        BattleTheme.large(g, font, BattleTheme.text("quick.side_caption", "You fight for"), x + 24, contentTop + 7, 1,
                column - 29, BattleTheme.MUTED);
        Component name = Component.literal(Faction.NATO.label);
        BattleDisplay.draw(g, font, name, x + 9, contentTop + 20, BattleDisplay.fit(font, name, 22, room), BattleTheme.BLUE, true);

        View view = view();
        if (!view.ready()) return;
        Reinforcements forces = view.reinforcements();
        boolean endless = forces.unlimited(Role.NATO);
        int strip = contentTop + 48;
        g.fill(x + 3, strip, x + column, bottom, 0x24F3EDE0);
        Component task = Role.NATO == forces.attacker() ? BattleTheme.text("round.attack", "Attack")
                : BattleTheme.text("round.defend", "Defend");
        BattleTheme.large(g, font, task, x + 9, strip + 5, 1, room, BattleTheme.TEXT);

        // The description always has the full wording, so a long translation may shorten or drop the count here.
        int free = room - font.width(task) - 6;
        Component count = endless ? unlimited() : BattleTheme.text("hud.tickets", "Tickets %s", attackTickets(view));
        if (font.width(count) > free) count = endless ? BattleTheme.text("round.unlimited_short", "\u221E")
                : Component.literal(Integer.toString(attackTickets(view)));
        int wide = font.width(count);
        if (wide <= free) g.drawString(font, count, x + 9 + room - wide, strip + 5, BattleTheme.TEXT, false);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        if (locked) plate(g);
        // Watching has no soldier, so the map takes that space as well.
        boolean watching = draft.side == Action.SPECTATE;
        BattleDetails.map(g, font, view(), left + 8, mapTop, watching ? stageRight : left + 8 + column, contentBottom);
    }
}
