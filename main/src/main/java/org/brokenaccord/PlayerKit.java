package org.brokenaccord;

import java.util.List;
import org.brokenaccord.BattleMenu.Role;

/** Allowed weapon and ammunition pairs. No arbitrary pack identifiers or item stacks cross the menu boundary. */
public enum PlayerKit {
    M4A1("M4A1"), AK47("AK-47"), BOW("Bow");

    private final String label;
    PlayerKit(String label) { this.label = label; }
    public String label() { return label; }
    String description() { return this == BOW ? "Bow and arrows" : label + " / bow fallback"; }

    public static List<PlayerKit> choices(Role role, boolean rifles) {
        if (role != Role.NATO && role != Role.EDC) return List.of();
        if (!rifles) return List.of(BOW);
        return role == Role.NATO ? List.of(M4A1, BOW) : List.of(AK47, BOW);
    }

    /** Null means no combat role. A broken preference never unlocks another faction's rifle. */
    public static PlayerKit resolve(Role role, PlayerKit requested, boolean rifles) {
        if (role != Role.NATO && role != Role.EDC) return null;
        if (!rifles || requested == BOW) return BOW;
        return role == Role.NATO ? M4A1 : AK47;
    }

    public record Selection(PlayerKit nato, PlayerKit edc) {
        public Selection {
            nato = resolve(Role.NATO, nato, true);
            edc = resolve(Role.EDC, edc, true);
        }

        public PlayerKit get(Role role) {
            return role == Role.NATO ? nato : role == Role.EDC ? edc : null;
        }

        public Selection available(boolean rifles) {
            return rifles ? this : new Selection(BOW, BOW);
        }
    }
}
