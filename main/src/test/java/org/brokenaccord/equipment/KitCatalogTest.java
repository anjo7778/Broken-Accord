package org.brokenaccord.equipment;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.brokenaccord.equipment.KitValidator.Code;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KitCatalogTest {
    private final KitCatalog catalog = KitCatalog.standard();
    private final Kit nato = catalog.rifleman(Faction.NATO);
    private final Kit edc = catalog.rifleman(Faction.EDC);

    private List<Code> codes(Kit kit) {
        return KitValidator.check(catalog, kit).stream().map(KitValidator.Issue::code).toList();
    }

    @Test void presetsAreValid() {
        assertEquals(4, catalog.presets().size());
        for (Kit kit : catalog.presets()) assertEquals(List.of(), KitValidator.check(catalog, kit), kit.id());
        assertEquals(Faction.NATO, nato.faction());
        assertEquals(Faction.EDC, edc.faction());
    }

    @Test void riflemenCarryEqualMagazines() {
        assertEquals(6, catalog.storage(nato).get(Storage.RIFLE_MAGAZINES));
        assertEquals(6, catalog.storage(edc).get(Storage.RIFLE_MAGAZINES));
    }

    @Test void everyItemHasAFinishForEachSide() {
        for (GearItem item : catalog.items()) {
            for (Faction faction : item.factions()) {
                assertFalse(catalog.finishes(item, faction).isEmpty(), item.id() + " " + faction);
            }
        }
    }

    @Test void fullCutHelmetRejectsHeadsetAndHighCutCover() {
        Kit draft = nato.with(Slot.HEADWEAR, "nato_helmet_full", Finish.COYOTE);
        assertEquals(List.of(Code.ZONE_CONFLICT, Code.MOUNT_EXCEEDED), codes(draft));
        Kit fixed = draft.without(Slot.HEADSET).with(Slot.HELMET_COVER, "nato_cover_full", Finish.WOODLAND);
        assertEquals(List.of(), codes(fixed));
    }

    @Test void backAndEyesHoldOneItem() {
        assertEquals(List.of(Code.ZONE_CONFLICT), codes(nato.with(Slot.RADIO, "radio_back", Finish.CHARCOAL)));
        assertEquals(List.of(Code.ZONE_CONFLICT), codes(nato.with(Slot.FACE, "respirator_full", Finish.CHARCOAL)));
    }

    @Test void webbingAndPlatePocketsAreLimited() {
        assertEquals(List.of(), codes(nato.with(Slot.MEDICAL, "medical_large", Finish.COYOTE)));
        assertEquals(List.of(Code.MOUNT_EXCEEDED), codes(edc.with(Slot.MEDICAL, "medical_large", Finish.RUST)));
        Kit light = catalog.preset("edc_rifleman_light").orElseThrow();
        assertEquals(List.of(Code.MOUNT_EXCEEDED), codes(light.with(Slot.PLATES, "plates_standard", Finish.CHARCOAL)));
    }

    @Test void badChoicesAreReportedWithoutThrowing() {
        assertEquals(List.of(Code.UNKNOWN_ITEM), codes(nato.with(Slot.BELT, "removed_belt", Finish.COYOTE)));
        assertEquals(List.of(Code.WRONG_SLOT), codes(nato.with(Slot.BELT, "gloves_full", Finish.COYOTE)));
        assertEquals(List.of(Code.WRONG_FACTION), codes(nato.with(Slot.BELT, "edc_belt", Finish.COYOTE)));
        assertEquals(List.of(Code.FINISH_UNAVAILABLE), codes(nato.with(Slot.BELT, "nato_belt", Finish.ASH)));
        assertEquals(List.of(Code.MISSING_REQUIRED), codes(nato.without(Slot.UNIFORM)));
    }

    @Test void optionsExplainWhyASwapIsBlocked() {
        List<KitCatalog.Option> options = catalog.options(nato, Slot.HEADWEAR);
        assertEquals(3, options.size());
        assertTrue(options.get(0).usable());
        assertEquals("nato_helmet_full", options.get(1).item().id());
        assertFalse(options.get(1).usable());
    }

    @Test void loadIsComparedWithCapacity() {
        assertEquals(List.of(), KitValidator.checkLoad(catalog, nato, Map.of(Storage.RIFLE_MAGAZINES, 6)));
        List<KitValidator.Issue> issues =
                KitValidator.checkLoad(catalog, nato, Map.of(Storage.RIFLE_MAGAZINES, 7));
        assertEquals(1, issues.size());
        assertEquals(Code.OVER_CAPACITY, issues.getFirst().code());
        assertThrows(IllegalArgumentException.class,
                () -> KitValidator.checkLoad(catalog, nato, Map.of(Storage.GENERAL, -1)));
    }

    @Test void editsLeaveTheOriginalUnchanged() {
        nato.without(Slot.PACK);
        assertTrue(nato.choices().containsKey(Slot.PACK));
        assertThrows(UnsupportedOperationException.class, () -> nato.choices().clear());
    }

    @Test void variationsAreRepeatableAndCosmetic() {
        for (Kit base : catalog.presets()) {
            Set<Kit> looks = new HashSet<>();
            for (long seed = 0; seed < 200; seed++) {
                Kit look = KitVariations.vary(catalog, base, seed);
                assertEquals(look, KitVariations.vary(catalog, base, seed));
                assertEquals(List.of(), KitValidator.check(catalog, look));
                assertEquals(catalog.storage(base), catalog.storage(look));
                for (Slot slot : Slot.values()) {
                    if (!slot.varies()) assertEquals(base.choices().get(slot), look.choices().get(slot));
                }
                looks.add(look);
            }
            assertTrue(looks.size() > 1, base.id());
        }
        assertThrows(IllegalArgumentException.class,
                () -> KitVariations.vary(catalog, nato.without(Slot.BOOTS), 1));
    }
}
