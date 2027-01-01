package org.brokenaccord.client.ui;

import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.equipment.Faction;
import org.brokenaccord.equipment.Kit;
import org.brokenaccord.equipment.KitCatalog;

/**
 * Sides, wording and the fixed preview outfit for the loadout pages. Nothing is stored here. The weapon choices and
 * their file belong to {@link org.brokenaccord.client.PlayerLoadouts}.
 */
final class BattleLoadout {
    private BattleLoadout() {}

    static Faction faction(Role role) { return role == Role.EDC ? Faction.EDC : Faction.NATO; }
    static Role role(Faction side) { return side == Faction.EDC ? Role.EDC : Role.NATO; }

    /** The standard outfit of a side. Every preview soldier wears it, whatever weapon is chosen. */
    static Kit outfit(Faction side) { return KitCatalog.standard().rifleman(side); }

    /** Model names are the same in every language. Only the bow is an ordinary word. */
    static Component name(PlayerKit weapon) {
        return weapon == PlayerKit.BOW ? BattleTheme.text("loadout.weapon.bow", weapon.label()) : Component.literal(weapon.label());
    }

    static Component join(List<Component> parts) {
        MutableComponent text = Component.empty();
        for (int i = 0; i < parts.size(); i++) text.append(i == 0 ? "" : ", ").append(parts.get(i));
        return text;
    }
}
