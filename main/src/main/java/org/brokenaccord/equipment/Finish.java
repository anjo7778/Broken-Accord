package org.brokenaccord.equipment;

import java.util.Set;

/** Original cosmetic palettes, as RGB. A finish has no gameplay effect. */
public enum Finish {
    WOODLAND("Faded woodland", 0x5C6647, 0x3F4A35, 0x7A705A, Set.of(Faction.NATO)),
    STONE("Dry stone", 0x9A8B6E, 0x7C6F57, 0x5E5645, Set.of(Faction.NATO)),
    ASH("Ash grey", 0x62655F, 0x474A47, 0x85837A, Set.of(Faction.EDC)),
    RUST("Rust earth", 0x6B5443, 0x4B3B31, 0x8B7358, Set.of(Faction.EDC)),
    CHARCOAL("Charcoal", 0x34373A, 0x24272A, 0x555A5E, Set.of(Faction.NATO, Faction.EDC)),
    COYOTE("Coyote", 0x8A704D, 0x6A5539, 0x4C4031, Set.of(Faction.NATO, Faction.EDC));

    public final String label;
    public final int primary;
    public final int secondary;
    public final int accent;
    private final Set<Faction> factions;

    Finish(String label, int primary, int secondary, int accent, Set<Faction> factions) {
        this.label = label;
        this.primary = primary;
        this.secondary = secondary;
        this.accent = accent;
        this.factions = factions;
    }

    public boolean allows(Faction faction) { return factions.contains(faction); }
}
