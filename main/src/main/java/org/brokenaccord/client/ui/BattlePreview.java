package org.brokenaccord.client.ui;

import java.lang.ref.WeakReference;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.item.ItemStack;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.View;
import org.brokenaccord.PlayerKit;

/**
 * Keeps the detached weapon from {@link BattleUi#previewWeapon} for each side. Client thread only.
 * An item is built once per side and reported loadout, so drawing a frame never creates one.
 */
final class BattlePreview {
    private BattlePreview() {}

    /** Everything in the view that decides which weapons are shown. */
    private record Loadout(boolean rifles, PlayerKit.Selection kits, String nato, String edc) {}

    /** An empty stack records that the side has no item matching its name, so it is not built again. */
    private static final Map<Role, ItemStack> BUILT = new EnumMap<>(Role.class);
    private static WeakReference<ClientLevel> world = new WeakReference<>(null);
    private static Loadout loadout;
    private static boolean matching;
    private static int version;

    /** Runs every client tick, with or without a page open, so items never outlive their world. */
    static void tick() { sync(); }

    /** Drops the items and their measurements. The next use builds them again. */
    static void refresh() {
        BUILT.clear();
        BattleWeaponModel.forget();
        changed();
    }

    /** Tells the open page to apply its view again. */
    static void changed() { version++; }

    static int version() { return version; }

    /** The server's name for the side's rifle, or that it has none. Empty for spectators and unavailable battles. */
    static String label(Role side, View view) {
        String label = side == Role.NATO ? view.natoWeapon() : side == Role.EDC ? view.edcWeapon() : "";
        if (label == null || label.isBlank()) return "";
        PlayerKit kit = view.playerKits().get(side);
        return BattleLoadout.rifle(kit) ? primary(label) : BattleLoadout.name(kit).getString();
    }

    /** Empty when there is no item that matches the shown name. Callers then show the name alone. */
    static ItemStack weapon(Role side) {
        if (side != Role.NATO && side != Role.EDC) return ItemStack.EMPTY;
        if (!sync()) return ItemStack.EMPTY;
        ItemStack stack = BUILT.get(side);
        if (stack == null) {
            stack = build(side, BattleFeed.view());
            BUILT.put(side, stack);
        }
        return stack;
    }

    /** True when no model can be drawn for the side, either without an item or after its renderer failed. */
    static boolean missing(Role side) {
        ItemStack stack = weapon(side);
        return stack.isEmpty() || BattleWeaponModel.unavailable(stack);
    }

    private static ItemStack build(Role side, View view) {
        if (!BattleLoadout.rifle(view.playerKits().get(side))) return ItemStack.EMPTY;
        ItemStack stack = BattleUi.previewWeapon(side);
        // Every menu picture comes from here, so a stand-in for a failed rifle is never shown anywhere.
        return BattleWeaponModel.bow(stack) ? ItemStack.EMPTY : stack;
    }

    /** The weapon itself, without any remark after a slash. */
    static String primary(String label) {
        int slash = label.indexOf('/');
        String first = slash < 0 ? label : label.substring(0, slash).trim();
        return first.isEmpty() ? label : first;
    }

    /**
     * Drops items from another world or loadout. False while the view does not describe the player's private world.
     * These are the cases where Main's hook returns nothing, and that temporary answer must not be kept.
     */
    private static boolean sync() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (world.get() != level) {
            world = new WeakReference<>(level);
            loadout = null;
            refresh();
        }
        View view = BattleFeed.view();
        var server = mc.getSingleplayerServer();
        boolean now = view.ready() && server != null && !server.isPublished()
                && level != null && mc.player != null && mc.player.level() == level
                && level.dimension().location().toString().equals(view.dimension());
        if (now) {
            Loadout reported = new Loadout(view.rifleKits(), view.playerKits(), view.natoWeapon(), view.edcWeapon());
            if (!reported.equals(loadout)) {
                loadout = reported;
                refresh();
            }
        }
        if (now != matching) {
            matching = now;
            changed();
        }
        return now;
    }
}
