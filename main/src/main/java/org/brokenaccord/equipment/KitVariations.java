package org.brokenaccord.equipment;

import java.util.List;
import java.util.SplittableRandom;

/** Repeatable individual looks. The same catalog, kit and seed always give the same result. */
public final class KitVariations {
    private KitVariations() {}

    /**
     * Vary only eyewear, gloves and boots. Storage and all other slots stay the same, while empty
     * gear weight may differ slightly.
     *
     * @throws IllegalArgumentException if the base kit is invalid
     */
    public static Kit vary(KitCatalog catalog, Kit base, long seed) {
        if (!KitValidator.check(catalog, base).isEmpty()) {
            throw new IllegalArgumentException("Cannot vary an invalid kit: " + base.id());
        }
        SplittableRandom random = new SplittableRandom(seed);
        Kit result = base;
        for (Slot slot : Slot.values()) {
            if (!slot.varies()) continue;
            List<GearItem> items = catalog.items(base.faction(), slot);
            // An optional slot gets one extra outcome, which leaves it empty.
            int pick = random.nextInt(items.size() + (slot.required() ? 0 : 1));
            Kit trial;
            if (pick == items.size()) {
                trial = result.without(slot);
            } else {
                GearItem item = items.get(pick);
                List<Finish> finishes = catalog.finishes(item, base.faction());
                trial = result.with(slot, item.id(), finishes.get(random.nextInt(finishes.size())));
            }
            if (KitValidator.check(catalog, trial).isEmpty()
                    && catalog.storage(trial).equals(catalog.storage(base))) result = trial;
        }
        return result;
    }
}
