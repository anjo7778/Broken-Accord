package org.brokenaccord.client.ui;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.client.PlayerLoadouts;
import org.brokenaccord.equipment.Faction;
import org.brokenaccord.equipment.Finish;
import org.brokenaccord.equipment.Kit;
import org.brokenaccord.equipment.Slot;

/**
 * The one loadout editor, opened from Home for both sides, or from deployment and the death screen for one side.
 * Edits stay here until Save. Weapons are stored by {@link PlayerLoadouts} and issued by the server with the next kit.
 * Gear is stored by {@link BattleLoadout} and only changes the preview. The editor never deploys, respawns or touches
 * an inventory.
 */
public final class BattleLoadoutScreen extends BattleScreen {
    private final boolean bothSides;
    private final Map<Faction, Kit> drafts = new EnumMap<>(Faction.class);
    /** Weapons picked during this visit. A side without an entry follows its saved weapon. */
    private final Map<Faction, PlayerKit> armed = new EnumMap<>(Faction.class);
    private Faction side;
    /** Null while the weapon is being edited, which is the first row of the list. */
    private Slot slot;
    private List<BattleLoadout.Pick> picks = List.of();
    /** The kit and slot the picks were worked out for. */
    private Kit pickedKit;
    private Slot pickedSlot;
    private List<PlayerKit> weapons = List.of();

    private BattleButton nato;
    private BattleButton edc;
    private BattleList slots;
    private BattleList options;
    private BattleFinishes finishes;
    private BattleSlot weapon;
    private BattleTextBox details;
    private BattleTurntable soldier;
    private int stageLeft;
    private int stageRight;
    private int weaponTop;
    /** The options should start on the current choice, because another row or side was chosen. */
    private boolean fresh;
    private boolean inspecting;
    private boolean told;

    /** Edits one side only, so a deployment page keeps the side the player chose there. */
    public BattleLoadoutScreen(Screen parent, Faction side) { this(parent, side, false); }

    BattleLoadoutScreen(Screen parent, Faction side, boolean bothSides) {
        super(bothSides ? BattleTheme.text("loadout.title", "Loadout")
                : BattleTheme.text("loadout.title_side", "Loadout: %s", side.label), parent);
        this.side = side;
        this.bothSides = bothSides;
        for (Faction each : Faction.values()) drafts.put(each, BattleLoadout.saved(each));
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

    @Override public void added() {
        super.added();
        if (told) return;
        told = true;
        for (Faction each : sides())
            if (BattleLoadout.repaired(each))
                say(BattleTheme.text("loadout.repaired", "Some saved gear is no longer available. Default gear takes its place."));
    }

    private List<Faction> sides() { return bothSides ? List.of(Faction.values()) : List.of(side); }

    @Override protected void layout() {
        int x = left + 8;
        boolean wide = right - left >= 400;
        int inner = right - left - 16;
        int column = column(wide ? 32 : 35);
        int row = contentBottom - contentTop >= 200 ? 15 : 13;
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
        slots = addRenderableWidget(new BattleList(x, top, column, contentBottom - top, row, false,
                this::open, index -> setFocused(options)));

        // Four rows hold the largest slot today. A longer one scrolls.
        int tall = BattleList.height(4, row);
        options = addRenderableWidget(new BattleList(boxLeft, contentTop, boxWidth, tall, row, true,
                index -> describe(), this::wear));
        int y = contentTop + tall + 3;
        finishes = addRenderableWidget(new BattleFinishes(boxLeft, y, boxWidth, this::paint));
        weaponTop = y + BattleFinishes.TALL + 3;
        weapon = addRenderableWidget(new BattleSlot(boxLeft, weaponTop, boxWidth, contentBottom - contentTop >= 200 ? 66 : 20,
                BattleTheme.text("slot.primary", "Primary weapon"), this::inspect));
        details = addRenderableWidget(new BattleTextBox(boxLeft, weaponTop, boxWidth, contentBottom - weaponTop));
        soldier = addRenderableWidget(new BattleTurntable(stageLeft, contentTop - 4, stageRight - stageLeft,
                contentBottom - contentTop + 4, BattleTheme.text("deploy.figure", "Soldier preview, appearance only"),
                BattleFigure.REST_YAW, 0, false, this::figure).copy(soldier));

        footer(0, 3, BattleTheme.text("loadout.cancel", "Cancel"), this::onClose);
        footer(1, 3, BattleTheme.text("loadout.reset", "Reset kit"), this::reset);
        footer(2, 3, BattleTheme.text("loadout.save", "Save"), this::save).primary();
        fresh = true;
    }

    /** Coming back from the weapon page lands on the slot it was opened from. */
    @Override protected void setInitialFocus() {
        if (inspecting && weapon.visible) setFocused(weapon);
        else super.setInitialFocus();
        inspecting = false;
    }

    private void figure(GuiGraphics g, float yaw, float pitch) {
        BattleFigure.draw(g, drafts.get(side), held(), stageLeft, contentTop - 4, stageRight, contentBottom, yaw);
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

    /** True when the server's view describes the chosen weapon. An unsaved change has no item to show yet. */
    private boolean previewed() {
        return view().ready() && view().playerKits().get(BattleLoadout.role(side)) == chosen();
    }

    private ItemStack held() { return previewed() ? BattlePreview.weapon(BattleLoadout.role(side)) : ItemStack.EMPTY; }

    // ---- Editing ----

    private void look(Faction chosen) {
        if (side == chosen) return;
        side = chosen;
        fresh = true;
        say(Component.empty());
        update();
    }

    private void open(int index) {
        slot = index == 0 ? null : Slot.values()[index - 1];
        fresh = true;
        say(Component.empty());
        update();
    }

    private void wear(int index) {
        if (slot == null) {
            armed.put(side, weapons.get(index));
            say(Component.empty());
            update();
            return;
        }
        BattleLoadout.Pick pick = picks.get(index);
        if (pick.kit() == null) {
            say(pick.problem());
            return;
        }
        drafts.put(side, pick.kit());
        say(pick.dropped().isEmpty() ? Component.empty()
                : BattleTheme.text("loadout.dropped", "Also removed: %s.", BattleLoadout.list(pick.dropped())));
        update();
    }

    private void paint(Finish finish) {
        Kit kit = drafts.get(side);
        drafts.put(side, kit.with(slot, kit.choices().get(slot).item(), finish));
        say(Component.empty());
        update();
    }

    private void reset() {
        if (!known()) {
            BattleFeed.request();
            say(BattleTheme.text("checking", "Checking the current battle."));
            return;
        }
        drafts.put(side, BattleLoadout.standard(side));
        armed.put(side, PlayerLoadouts.defaults(BattleLoadout.role(side)));
        fresh = true;
        say(BattleTheme.text("loadout.reset_done", "Default %s kit restored. Save to keep it.", side.label));
        update();
    }

    /**
     * Stores only what changed. Each weapon and the gear are written separately, so after a failure the page stays open
     * and names what was and was not saved. Whatever failed is still selected here and can be tried again.
     */
    private void save() {
        if (BattleFeed.pending()) {
            say(BattleTheme.text("waiting", "Waiting for the battle to confirm."));
            return;
        }
        if (!armed.isEmpty() && !known()) {
            BattleFeed.request();
            say(BattleTheme.text("checking", "Checking the current battle."));
            return;
        }
        List<Component> kept = new ArrayList<>();
        List<Component> failed = new ArrayList<>();
        boolean arms = false;
        for (Faction each : sides()) {
            Role role = BattleLoadout.role(each);
            PlayerKit pick = armed.get(each);
            if (pick == null || pick == PlayerLoadouts.saved(role)) continue;
            arms = true;
            (PlayerLoadouts.save(role, pick) ? kept : failed).add(BattleTheme.text("loadout.part_weapon", "%s weapon", each.label));
        }
        Map<Faction, Kit> changed = new EnumMap<>(Faction.class);
        for (Faction each : sides()) {
            Kit kit = drafts.get(each);
            if (BattleLoadout.repaired(each) || !kit.choices().equals(BattleLoadout.saved(each).choices())) changed.put(each, kit);
        }
        if (!changed.isEmpty())
            (BattleLoadout.save(changed) ? kept : failed).add(BattleTheme.text("loadout.part_gear", "gear preview"));

        if (!failed.isEmpty()) {
            Component lost = BattleLoadout.join(failed);
            say(kept.isEmpty()
                    ? BattleTheme.text("loadout.failed", "Not saved: %s. The old choice stays. Try again or Cancel.", lost)
                    : BattleTheme.text("loadout.partly", "Saved: %s. Not saved: %s. Try again or Cancel.", BattleLoadout.join(kept), lost));
            // A weapon that did get saved belongs in the preview.
            BattleFeed.request();
            update();
            return;
        }
        leave(kept.isEmpty() ? Component.empty()
                : !arms ? BattleTheme.text("loadout.saved_gear", "Gear preview saved. It is not worn in a match yet.")
                : changed.isEmpty() ? BattleTheme.text("loadout.saved_weapon", "Weapon saved for your next deployment.")
                : BattleTheme.text("loadout.saved_both", "Weapon saved for your next deployment. Gear is saved for the preview only."));
    }

    @Override public void onClose() { leave(Component.empty()); }

    /** Returns to the same page object. A death screen whose player is alive again would only get in the way. */
    private void leave(Component message) {
        var player = Minecraft.getInstance().player;
        boolean revived = parent instanceof net.minecraft.client.gui.screens.DeathScreen && player != null && !player.isDeadOrDying();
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
        Kit kit = drafts.get(side);
        if (bothSides) {
            nato.selected(side == Faction.NATO);
            edc.selected(side == Faction.EDC);
        }
        List<BattleList.Row> rows = new ArrayList<>();
        rows.add(new BattleList.Row(BattleTheme.text("loadout.weapon", "Weapon"),
                known() ? BattleLoadout.name(chosen()) : Component.empty(), 0, slot == null, false));
        for (Slot each : Slot.values()) {
            Kit.Choice choice = kit.choices().get(each);
            rows.add(new BattleList.Row(BattleLoadout.name(each), BattleLoadout.worn(kit, each),
                    choice == null ? 0 : 0xFF000000 | choice.finish().primary, each == slot, false));
        }
        slots.show(BattleTheme.text("loadout.slots", "Equipment"), rows, slot == null ? 0 : slot.ordinal() + 1);

        if (slot == null) showWeapons();
        else showGear(kit);
        fresh = false;

        Role role = BattleLoadout.role(side);
        // The weapon page shows the server's view, so it only opens when that matches the choice made here.
        weapon.show(previewed() ? BattlePreview.label(role, view()) : "", held());
        // Weapons have no finish, so the text gets that room.
        int y = slot == null ? finishes.getY() : weaponTop;
        weapon.setY(y);
        details.setY(weapon.visible ? y + weapon.getHeight() + 3 : y);
        details.setHeight(contentBottom - details.getY());
        describe();
    }

    private void showWeapons() {
        // In a world the choices arrive with the first view. They start on the current weapon as well.
        fresh |= weapons.isEmpty();
        weapons = known() ? PlayerLoadouts.choices(BattleLoadout.role(side)) : List.of();
        List<BattleList.Row> rows = new ArrayList<>();
        int current = 0;
        for (PlayerKit each : weapons) {
            boolean on = each == chosen();
            if (on) current = rows.size();
            rows.add(new BattleList.Row(BattleLoadout.name(each), Component.empty(), 0, on, false));
        }
        options.show(BattleTheme.text("loadout.weapon", "Weapon"), rows, fresh ? current : options.cursor());
        finishes.show(List.of(), null);
    }

    private void showGear(Kit kit) {
        Kit.Choice worn = kit.choices().get(slot);
        // Views arrive several times a second in battle, and checking every combination again would be wasted work.
        if (kit != pickedKit || slot != pickedSlot) picks = BattleLoadout.picks(kit, slot);
        pickedKit = kit;
        pickedSlot = slot;
        List<BattleList.Row> rows = new ArrayList<>();
        int current = 0;
        for (BattleLoadout.Pick pick : picks) {
            boolean on = pick.item() == null ? worn == null : worn != null && worn.item().equals(pick.item().id());
            if (on) current = rows.size();
            rows.add(new BattleList.Row(pick.item() == null ? BattleLoadout.nothing() : BattleLoadout.name(pick.item()),
                    Component.empty(), 0, on, pick.kit() == null));
        }
        options.show(BattleLoadout.name(slot), rows, fresh ? current : options.cursor());
        finishes.show(BattleLoadout.finishes(kit, slot), worn == null ? null : worn.finish());
    }

    /** Explains the highlighted option before it is chosen. */
    private void describe() {
        MutableComponent text = Component.empty();
        if (slot == null) describeWeapon(text);
        else describeGear(text);
        details.text(text);
    }

    private void describeWeapon(MutableComponent text) {
        if (weapons.isEmpty()) {
            text.append(view().message());
            return;
        }
        PlayerKit kit = weapons.get(options.cursor());
        text.append(kit == PlayerKit.BOW ? BattleTheme.text("loadout.about_bow", "A bow with arrows.")
                : BattleTheme.text("loadout.about_rifle", "%s with ammunition. You get a bow if it is unavailable when you deploy.",
                        BattleLoadout.name(kit)));
        if (weapons.size() == 1) text.append("\n").append(BattleTheme.text("loadout.no_rifle",
                "No rifle is available here, so only the bow can be chosen."));
        text.append("\n\n").append(BattleTheme.text("loadout.weapon_when",
                "A saved weapon comes with your next kit, when you deploy or respawn. What you carry now stays as it is."));
        if (Minecraft.getInstance().level == null)
            text.append("\n").append(BattleTheme.text("loadout.weapon_later", "The weapon model appears once a match is loaded."));
        else if (!previewed())
            text.append("\n").append(BattleTheme.text("loadout.weapon_unsaved", "The soldier's hands stay empty until you save the new weapon."));
        else if (BattlePreview.missing(BattleLoadout.role(side))) text.append("\n").append(BattleDeployScreen.noModel());
    }

    private void describeGear(MutableComponent text) {
        BattleLoadout.Pick pick = picks.get(options.cursor());
        text.append(pick.item() == null ? BattleTheme.text("loadout.empty", "Leaves this slot empty.") : BattleLoadout.about(pick.item()));
        if (pick.kit() == null) text.append("\n").append(pick.problem());
        else if (!pick.dropped().isEmpty())
            text.append("\n").append(BattleTheme.text("loadout.drops", "Takes off: %s.", BattleLoadout.list(pick.dropped())));
        text.append("\n\n").append(BattleTheme.text("loadout.gear_only",
                "Gear changes this preview only. It is not worn in a match yet and adds no protection."));
    }
}
