package org.brokenaccord;

import java.util.List;
import org.brokenaccord.BattleMenu.Role;

/** Allowed weapon and ammunition pairs. No arbitrary pack identifiers or item stacks cross the menu boundary. */
public enum PlayerKit {
    M4A1("M4A1", "m4a1", "556x45"),
    MK18("MK18 MOD 1", "mk18", "556x45"),
    HK416D("HK-416A5", "hk416d", "556x45"),
    AK47("AK-47", "ak47", "762x39"),
    AK74M("AK-74M", "ak74m", "545x39"),
    AK12("AK-12", "ak12", "545x39"),
    BOW("Bow", "", "");

    private static final List<PlayerKit> NATO_KITS = List.of(M4A1, MK18, HK416D);
    private static final List<PlayerKit> EDC_KITS = List.of(AK47, AK74M, AK12);
    private final String label;
    final String gunPath, ammoPath;

    PlayerKit(String label, String gunPath, String ammoPath) {
        this.label = label;
        this.gunPath = gunPath;
        this.ammoPath = ammoPath;
    }
    public String label() { return label; }
    String description() { return this == BOW ? "No rifle available" : label; }

    public static List<PlayerKit> choices(Role role, boolean rifles) {
        if (role != Role.NATO && role != Role.EDC) return List.of();
        if (!rifles) return List.of();
        return role == Role.NATO ? NATO_KITS : EDC_KITS;
    }

    /** Null means no combat role. A broken preference never unlocks another faction's rifle. */
    public static PlayerKit resolve(Role role, PlayerKit requested, boolean rifles) {
        if (!rifles && (role == Role.NATO || role == Role.EDC)) return BOW;
        var allowed = choices(role, rifles);
        if (allowed.isEmpty()) return null;
        return requested != null && allowed.contains(requested) ? requested : allowed.getFirst();
    }

    public record Selection(PlayerKit nato, PlayerKit edc) {
        public Selection {
            if (nato != BOW) nato = resolve(Role.NATO, nato, true);
            if (edc != BOW) edc = resolve(Role.EDC, edc, true);
        }

        public PlayerKit get(Role role) {
            return role == Role.NATO ? nato : role == Role.EDC ? edc : null;
        }

        public Selection available(boolean rifles) {
            return rifles ? this : new Selection(BOW, BOW);
        }
    }
}
