package org.brokenaccord.client.ui;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.client.PlayerLoadouts;
import org.brokenaccord.equipment.Faction;

/**
 * The one weapon editor, opened from Home for both sides, or from deployment and the death screen for one side.
 * Choices stay here until Save. {@link PlayerLoadouts} stores them and the server issues them with the next kit.
 * The editor never deploys, respawns or touches an inventory.
 */
public final class BattleLoadoutScreen extends BattleScreen {
    private final boolean bothSides;
    /** Weapons picked during this visit. A side without an entry follows its saved weapon. */
    private final Map<Faction, PlayerKit> armed = new EnumMap<>(Faction.class);
    private Faction side;
    private List<PlayerKit> weapons = List.of();

    private BattleButton nato;
    private BattleButton edc;
    private BattleList options;
    private BattleSlot weapon;
    private BattleTextBox details;
    private BattleTurntable soldier;
    private BattleButton standard;
    private BattleButton store;
    private boolean wide;
    private int stageLeft;
    private int stageRight;
    /** The list should start on the current weapon, because the page or the other side was opened. */
    private boolean fresh;
    private boolean inspecting;
    /** Full text of a failed save. It leads the description until the next choice is made. */
    private Component report = Component.empty();
    /** Short form of the report for the message line. Drawn here, because an ordinary message would also be spoken. */
    private Component brief = Component.empty();
    /** What the next tick narrates, or empty. */
    private Component unspoken = Component.empty();

    /** Edits one side only, so a deployment page keeps the side the player chose there. */
    public BattleLoadoutScreen(Screen parent, Faction side) { this(parent, side, false); }

    BattleLoadoutScreen(Screen parent, Faction side, boolean bothSides) {
        super(bothSides ? BattleTheme.text("loadout.title", "Loadout")
                : BattleTheme.text("loadout.title_side", "Loadout: %s", side.label), parent);
        this.side = side;
        this.bothSides = bothSides;
    }

    /**
     * Editor for a fallen player's current side. Save, Cancel and Escape return to the given screen object itself.
     * Roles without a kit have nothing to edit and get the given screen back.
     */
    public static Screen forRespawn(Screen parent, Role role) {
        return role == Role.NATO || role == Role.EDC ? new BattleLoadoutScreen(parent, BattleLoadout.faction(role)) : parent;
    }

    @Override protected Backdrop backdrop() { return Backdrop.STUDIO; }

    /** The battle keeps running behind the death screen, so it must not stop for this page either. */
    @Override public boolean isPauseScreen() { return parent == null || parent.isPauseScreen(); }

    @Override public void tick() {
        super.tick();
        if (unspoken.getString().isEmpty()) return;
        Component text = unspoken;
        unspoken = Component.empty();
        // Clicking Save also moves focus. Announced later, that would cut the report off.
        triggerImmediateNarration(true);
        Minecraft.getInstance().getNarrator().sayNow(text);
    }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(g, mouseX, mouseY, partialTick);
        // A later ordinary message takes the same two rows.
        if (!notice().getString().isEmpty()) return;
        var lines = font.split(brief, right - left - 16);
        for (int i = 0; i < Math.min(2, lines.size()); i++)
            g.drawString(font, lines.get(i), left + 8, height - 49 + i * 10, BattleTheme.AMBER, false);
    }

    private List<Faction> sides() { return bothSides ? List.of(Faction.values()) : List.of(side); }

    @Override protected void layout() {
        int x = left + 8;
        wide = right - left >= 400;
        boolean tall = contentBottom - contentTop >= 200;
        int inner = right - left - 16;
        int column = column(wide ? 32 : 35);
        int row = tall ? 20 : 16;
        stageLeft = x + column + 6;
        stageRight = stageLeft + Math.min(420, inner * (wide ? 34 : 24) / 100);
        int boxLeft = stageRight + 6;
        int boxWidth = Math.min(340, right - 8 - boxLeft);

        int top = contentTop;
        if (bothSides) {
            int half = (column - 4) / 2;
            nato = button(x, top, half, Component.literal(Faction.NATO.label), () -> look(Faction.NATO));
            edc = button(x + half + 4, top, column - half - 4, Component.literal(Faction.EDC.label), () -> look(Faction.EDC));
            // Half of a narrow column holds the name alone.
            if (wide) {
                nato.mark(Role.NATO);
                edc.mark(Role.EDC);
            }
            top += 23;
        }
        // Holds the three rifles of a side. A longer list scrolls.
        int listed = BattleList.height(3, row);
        options = addRenderableWidget(new BattleList(x, top, column, listed, row, true, index -> describe(), this::pick));
        // As on deployment, narrow windows keep the slot in the left column and leave the right one to the text.
        weapon = addRenderableWidget(new BattleSlot(wide ? boxLeft : x, wide ? contentTop : top + listed + 3,
                wide ? boxWidth : column, !wide ? 20 : tall ? 92 : 58,
                BattleTheme.text("slot.primary", "Primary weapon"), this::inspect));
        details = addRenderableWidget(new BattleTextBox(boxLeft, contentTop, boxWidth, contentBottom - contentTop));
        soldier = addRenderableWidget(new BattleTurntable(stageLeft, contentTop - 4, stageRight - stageLeft,
                contentBottom - contentTop + 4, BattleTheme.text("deploy.figure", "Soldier preview, appearance only"),
                BattleFigure.REST_YAW, 0, false, this::figure).copy(soldier));

        footer(0, 3, BattleTheme.text("loadout.cancel", "Cancel"), this::onClose);
        standard = footer(1, 3, BattleTheme.text("loadout.reset", "Reset kit"), this::reset);
        store = footer(2, 3, BattleTheme.text("loadout.save", "Save"), this::save).primary();
        fresh = true;
    }

    /** Coming back from the weapon page lands on the slot it was opened from. */
    @Override protected void setInitialFocus() {
        if (inspecting && weapon.visible) setFocused(weapon);
        else super.setInitialFocus();
        inspecting = false;
    }

    private void figure(GuiGraphics g, float yaw, float pitch) {
        BattleFigure.draw(g, BattleLoadout.outfit(side), held(), stageLeft, contentTop - 4, stageRight, contentBottom, yaw);
    }

    private void inspect() {
        inspecting = true;
        go(new BattleWeaponScreen(this, BattleLoadout.role(side)));
    }

    // ---- Weapon ----

    /** Home offers the usual choices. In a world the server's view decides, so nothing is offered before it arrives. */
    private boolean known() { return Minecraft.getInstance().level == null || view().ready(); }

    private PlayerKit chosen() {
        PlayerKit pick = armed.get(side);
        return pick != null ? pick : PlayerLoadouts.saved(BattleLoadout.role(side));
    }

    /** True when the server's view describes the chosen rifle. An unsaved change has no item to show yet. */
    private boolean previewed() {
        PlayerKit kit = chosen();
        return BattleLoadout.rifle(kit) && view().ready() && view().playerKits().get(BattleLoadout.role(side)) == kit;
    }

    private ItemStack held() { return previewed() ? BattlePreview.weapon(BattleLoadout.role(side)) : ItemStack.EMPTY; }

    // ---- Editing ----

    private void look(Faction chosen) {
        if (side == chosen) return;
        side = chosen;
        fresh = true;
        tell(Component.empty());
        update();
    }

    private void pick(int index) {
        // Without rifles the only row is the one that says so.
        if (index >= weapons.size()) {
            tell(BattleLoadout.noRifle());
            return;
        }
        armed.put(side, weapons.get(index));
        tell(Component.empty());
        update();
    }

    private void reset() {
        if (!known()) {
            check();
            return;
        }
        PlayerKit first = PlayerLoadouts.defaults(BattleLoadout.role(side));
        if (!BattleLoadout.rifle(first)) {
            tell(BattleLoadout.noRifle());
            update();
            return;
        }
        armed.put(side, first);
        fresh = true;
        tell(BattleTheme.text("loadout.reset_done", "Default %s kit restored. Save to keep it.", side.label));
        update();
    }

    private void check() {
        BattleFeed.request();
        say(BattleTheme.text("checking", "Checking the current battle."));
    }

    /** Drops picks the game no longer offers, for example after its weapon pack changed. True when there were any. */
    private boolean withdraw() {
        if (!known()) return false;
        List<Component> gone = new ArrayList<>();
        boolean none = false;
        for (Faction each : sides()) {
            PlayerKit pick = armed.get(each);
            if (pick == null) continue;
            List<PlayerKit> offered = BattleLoadout.choices(each);
            if (offered.contains(pick)) continue;
            armed.remove(each);
            gone.add(BattleLoadout.name(pick));
            none |= offered.isEmpty();
        }
        if (gone.isEmpty()) return false;
        fresh = true;
        // With no rifle left there is no saved one to go back to either.
        tell(none ? BattleLoadout.noRifle()
                : BattleTheme.text("loadout.weapon_gone", "No longer available: %s. Your saved weapon is selected again.",
                        BattleLoadout.join(gone)));
        return true;
    }

    /**
     * Stores only what changed. Each side is written separately, so after a failure the page stays open and names what
     * was and was not saved. Whatever failed is still selected here and can be tried again.
     */
    private void save() {
        if (BattleFeed.pending()) {
            say(BattleTheme.text("waiting", "Waiting for the battle to confirm."));
            return;
        }
        if (!armed.isEmpty() && !known()) {
            check();
            return;
        }
        if (withdraw()) {
            // The player has to see the replacement before the page may close.
            update();
            return;
        }
        List<Component> kept = new ArrayList<>();
        List<Component> failed = new ArrayList<>();
        for (Faction each : sides()) {
            Role role = BattleLoadout.role(each);
            PlayerKit pick = armed.get(each);
            if (pick == null || pick == PlayerLoadouts.saved(role)) continue;
            (PlayerLoadouts.save(role, pick) ? kept : failed).add(BattleTheme.text("loadout.part_weapon", "%s weapon", each.label));
        }
        if (!failed.isEmpty()) {
            explain(kept, failed);
            // A weapon that did get saved belongs in the preview.
            BattleFeed.request();
            update();
            return;
        }
        leave(kept.isEmpty() ? Component.empty()
                : BattleTheme.text("loadout.saved_weapon", "Weapon saved for your next deployment."));
    }

    /**
     * The message line has two rows, so it starts with the names. The text box gets the names again with the cause and
     * the advice, where it can be scrolled and read by keyboard.
     */
    private void explain(List<Component> kept, List<Component> failed) {
        MutableComponent names = Component.empty();
        if (!kept.isEmpty()) names.append(BattleTheme.text("loadout.names_saved", "Saved: %s.", BattleLoadout.join(kept))).append(" ");
        names.append(BattleTheme.text("loadout.names_failed", "Not saved: %s.", BattleLoadout.join(failed)));
        report = names.copy().append("\n").append(BattleTheme.text("loadout.weapon_refused",
                "The weapon choice could not be stored. The game log may say why.")).append("\n")
                .append(BattleTheme.text("loadout.retry",
                        "Unsaved choices are still selected here. Save tries them again. Cancel drops only those."));
        brief = names.append(" ").append(BattleTheme.text("loadout.see_details", "See the description for details."));
        unspoken = report;
        say(Component.empty());
        // Clearing the box first brings it back to its first row.
        details.text(Component.empty());
    }

    /** An ordinary message. The choice that caused it makes an earlier report outdated. */
    private void tell(Component message) {
        report = Component.empty();
        brief = Component.empty();
        unspoken = Component.empty();
        say(message);
    }

    @Override public void onClose() { leave(Component.empty()); }

    /** Returns to the same page object. A death screen whose player is alive again would only get in the way. */
    private void leave(Component message) {
        var player = Minecraft.getInstance().player;
        boolean revived = parent instanceof DeathScreen && player != null && !player.isDeadOrDying();
        Screen next = revived ? null : parent;
        go(next);
        if (message.getString().isEmpty()) return;
        // After the change of page, because Home clears old messages when it opens.
        if (next instanceof BattleScreen page) page.say(message);
        else {
            BattleHud.notice(message);
            say(message);
        }
    }

    // ---- Display ----

    @Override protected void update() {
        withdraw();
        if (bothSides) {
            nato.selected(side == Faction.NATO);
            edc.selected(side == Faction.EDC);
        }
        // In a world the choices arrive with the first view. They start on the current weapon as well.
        fresh |= weapons.isEmpty();
        weapons = known() ? BattleLoadout.choices(side) : List.of();
        List<BattleList.Row> rows = new ArrayList<>();
        int current = 0;
        for (PlayerKit each : weapons) {
            boolean on = each == chosen();
            if (on) current = rows.size();
            rows.add(new BattleList.Row(BattleLoadout.name(each), Component.empty(), 0, on, false));
        }
        boolean none = known() && weapons.isEmpty();
        if (none) rows.add(new BattleList.Row(BattleLoadout.name(null), Component.empty(), 0, false, true));
        options.show(BattleTheme.text("loadout.weapon", "Weapon"), rows, fresh ? current : options.cursor());
        fresh = false;
        // On Home the other side may still have rifles to save. Cancel always works.
        standard.reason(none ? BattleLoadout.noRifle() : null);
        store.reason(none && sides().stream().allMatch(each -> BattleLoadout.choices(each).isEmpty())
                ? BattleLoadout.noRifle() : null);

        // The weapon page shows the server's view, so it only opens when that matches the choice made here.
        weapon.show(previewed() ? BattlePreview.label(BattleLoadout.role(side), view()) : "", held());
        details.setY(wide && weapon.visible ? contentTop + weapon.getHeight() + 3 : contentTop);
        details.setHeight(contentBottom - details.getY());
        describe();
    }

    /** Explains the highlighted weapon before it is chosen. */
    private void describe() {
        MutableComponent text = Component.empty();
        if (!report.getString().isEmpty()) text.append(report).append("\n\n");
        if (weapons.isEmpty()) {
            details.text(known() ? text.append(BattleLoadout.noRifle()).append("\n\n").append(BattleTheme.text(
                    "loadout.no_rifle_kept", "Nothing can be chosen until a rifle is available. Your stored choice is not changed."))
                    : text.append(view().message()));
            return;
        }
        text.append(BattleTheme.text("loadout.rifle_rounds", "%s with matching ammunition.",
                BattleLoadout.name(weapons.get(options.cursor()))));
        text.append("\n\n").append(BattleTheme.text("loadout.weapon_when",
                "A saved weapon comes with your next kit, when you deploy or respawn. What you carry now stays as it is."));
        Role role = BattleLoadout.role(side);
        if (Minecraft.getInstance().level == null)
            text.append("\n").append(BattleTheme.text("loadout.weapon_later", "The weapon model appears once a match is loaded."));
        else if (!previewed())
            // A saved weapon that is missing here only waits for the next view.
            text.append("\n").append(chosen() == PlayerLoadouts.saved(role)
                    ? BattleTheme.text("checking", "Checking the current battle.")
                    : BattleTheme.text("loadout.weapon_unsaved", "The soldier's hands stay empty until you save the new weapon."));
        else if (BattlePreview.missing(role)) text.append("\n").append(BattleDeployScreen.noModel());
        details.text(text);
    }
}
