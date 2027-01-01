package org.brokenaccord.client.ui;

import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.client.PlayerLoadouts;
import org.brokenaccord.equipment.Faction;
import org.brokenaccord.equipment.Kit;
import org.brokenaccord.equipment.KitCatalog;

/**
 * Sides, wording and the fixed preview outfit for the loadout pages. Nothing is stored here. The weapon choices and
 * their file belong to {@link PlayerLoadouts}.
 */
final class BattleLoadout {
    private BattleLoadout() {}

    static Faction faction(Role role) { return role == Role.EDC ? Faction.EDC : Faction.NATO; }
    static Role role(Faction side) { return side == Faction.EDC ? Role.EDC : Role.NATO; }

    /** The standard outfit of a side. Every preview soldier wears it, whatever weapon is chosen. */
    static Kit outfit(Faction side) { return KitCatalog.standard().rifleman(side); }

    /** Players only carry rifles. The remaining kit value is how the game reports that a side has none. */
    static boolean rifle(PlayerKit kit) { return kit != null && kit != PlayerKit.BOW; }

    /** Rifles the player can pick for a side. Empty when there are none. */
    static List<PlayerKit> choices(Faction side) {
        return PlayerLoadouts.choices(role(side)).stream().filter(BattleLoadout::rifle).toList();
    }

    /** Model names are the same in every language. */
    static Component name(PlayerKit kit) {
        return rifle(kit) ? Component.literal(kit.label()) : BattleTheme.text("weapon.no_rifle", "No rifle available");
    }

    /** The same English sentence the server gives when it refuses a deployment for this reason. */
    static Component noRifle() { return BattleTheme.text("weapon.no_rifle_help", "No rifle available. Check your gun pack."); }

    static Component join(List<Component> parts) {
        MutableComponent text = Component.empty();
        for (int i = 0; i < parts.size(); i++) text.append(i == 0 ? "" : ", ").append(parts.get(i));
        return text;
    }
}
