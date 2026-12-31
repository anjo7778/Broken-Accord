package org.brokenaccord.equipment;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.brokenaccord.equipment.Finish.*;

/** Original gear and presets. Immutable and safe to read from any thread. */
public final class KitCatalog {
    /** One picker row. Issues describe the whole kit after the swap. */
    public record Option(GearItem item, Finish finish, List<KitValidator.Issue> issues) {
        public Option { issues = List.copyOf(issues); }
        public boolean usable() { return issues.isEmpty(); }
    }

    private static final Set<Faction> NATO_ONLY = Set.of(Faction.NATO);
    private static final Set<Faction> EDC_ONLY = Set.of(Faction.EDC);
    private static final Set<Faction> BOTH = Set.of(Faction.NATO, Faction.EDC);
    private static final Set<Finish> FIELD = Set.of(WOODLAND, STONE, ASH, RUST);
    private static final Set<Finish> PLAIN = Set.of(CHARCOAL, COYOTE);
    private static final Set<Finish> ANY = Set.of(Finish.values());
    private static final KitCatalog STANDARD = new KitCatalog(gear(), presetKits());

    private final Map<String, GearItem> items;
    private final Map<String, Kit> presets;

    KitCatalog(List<GearItem> gear, List<Kit> kits) {
        Map<String, GearItem> byId = new LinkedHashMap<>();
        for (GearItem item : gear) {
            if (byId.put(item.id(), item) != null) throw new IllegalArgumentException("Duplicate gear: " + item.id());
        }
        Map<String, Kit> kitsById = new LinkedHashMap<>();
        for (Kit kit : kits) {
            if (kitsById.put(kit.id(), kit) != null) throw new IllegalArgumentException("Duplicate kit: " + kit.id());
        }
        items = Collections.unmodifiableMap(byId);
        presets = Collections.unmodifiableMap(kitsById);
    }

    public static KitCatalog standard() { return STANDARD; }

    public Collection<GearItem> items() { return items.values(); }
    public Optional<GearItem> item(String id) { return Optional.ofNullable(items.get(id)); }

    public List<GearItem> items(Faction faction, Slot slot) {
        return items.values().stream()
                .filter(item -> item.slot() == slot && item.factions().contains(faction)).toList();
    }

    public Collection<Kit> presets() { return presets.values(); }
    public Optional<Kit> preset(String id) { return Optional.ofNullable(presets.get(id)); }

    /** Default V1 loadout for a side. */
    public Kit rifleman(Faction faction) {
        return presets.get(faction == Faction.NATO ? "nato_rifleman" : "edc_rifleman");
    }

    /** Finishes in enum order. */
    public List<Finish> finishes(GearItem item, Faction faction) {
        List<Finish> result = new ArrayList<>();
        for (Finish finish : Finish.values()) {
            if (item.finishes().contains(finish) && finish.allows(faction)) result.add(finish);
        }
        return List.copyOf(result);
    }

    /** Every item the side can put in this slot, keeping the current finish where possible. */
    public List<Option> options(Kit kit, Slot slot) {
        Kit.Choice current = kit.choices().get(slot);
        List<Option> result = new ArrayList<>();
        for (GearItem item : items(kit.faction(), slot)) {
            List<Finish> available = finishes(item, kit.faction());
            if (available.isEmpty()) continue;
            Finish finish = current != null && available.contains(current.finish())
                    ? current.finish() : available.getFirst();
            result.add(new Option(item, finish, KitValidator.check(this, kit.with(slot, item.id(), finish))));
        }
        return List.copyOf(result);
    }

    /** Total declared capacity. Unknown and misplaced items contribute nothing. */
    public Map<Storage, Integer> storage(Kit kit) {
        Map<Storage, Integer> total = new EnumMap<>(Storage.class);
        for (GearItem item : worn(kit)) {
            item.storage().forEach((kind, count) -> total.merge(kind, count, Integer::sum));
        }
        return Collections.unmodifiableMap(total);
    }

    /** Empty gear weight, excluding weapon, ammunition and supplies. */
    public int grams(Kit kit) { return worn(kit).stream().mapToInt(GearItem::grams).sum(); }

    private List<GearItem> worn(Kit kit) {
        List<GearItem> result = new ArrayList<>();
        kit.choices().forEach((slot, choice) -> {
            GearItem item = items.get(choice.item());
            if (item != null && item.slot() == slot) result.add(item);
        });
        return result;
    }

    private static List<GearItem> gear() {
        return List.of(
                GearItem.of("nato_helmet_high", "High-cut helmet", Slot.HEADWEAR, NATO_ONLY, ANY, 1350,
                        "Smooth low dome, exposed ears, short side rails")
                        .providing(Mount.HIGH_CUT_SHELL, 1),
                GearItem.of("nato_helmet_full", "Full-cut helmet", Slot.HEADWEAR, NATO_ONLY, ANY, 1550,
                        "Wide dome with ear skirts and a shallow brim")
                        .providing(Mount.FULL_CUT_SHELL, 1).covering(Zone.EARS),
                GearItem.of("nato_patrol_cap", "Patrol cap", Slot.HEADWEAR, NATO_ONLY, FIELD, 110,
                        "Flat crown with a long peak"),
                GearItem.of("edc_helmet_ridge", "Ridged helmet", Slot.HEADWEAR, EDC_ONLY, ANY, 1600,
                        "Raised centre ridge and flared neck guard")
                        .providing(Mount.RIDGED_SHELL, 1).covering(Zone.EARS),
                GearItem.of("edc_field_cap", "Tall field cap", Slot.HEADWEAR, EDC_ONLY, FIELD, 130,
                        "Tall raised front with a short peak"),

                GearItem.of("nato_cover_high", "High-cut cover", Slot.HELMET_COVER, NATO_ONLY, FIELD, 90,
                        "Soft shell that leaves the rails visible").using(Mount.HIGH_CUT_SHELL, 1),
                GearItem.of("nato_cover_full", "Full-cut cover", Slot.HELMET_COVER, NATO_ONLY, FIELD, 110,
                        "Soft shell over the whole dome").using(Mount.FULL_CUT_SHELL, 1),
                GearItem.of("edc_cover_ridge", "Ridged cover", Slot.HELMET_COVER, EDC_ONLY, FIELD, 120,
                        "Fabric stretched over the centre ridge").using(Mount.RIDGED_SHELL, 1),

                GearItem.of("headset_cups", "Ear-cup headset", Slot.HEADSET, BOTH, PLAIN, 420,
                        "Large cups that widen the head below the helmet").covering(Zone.EARS),

                GearItem.of("eyewear_glasses", "Ballistic glasses", Slot.EYEWEAR, BOTH, PLAIN, 40,
                        "Thin wraparound lens").covering(Zone.EYES),
                GearItem.of("eyewear_goggles", "Sealed goggles", Slot.EYEWEAR, BOTH, PLAIN, 160,
                        "Deep single frame with a wide strap").covering(Zone.EYES),

                GearItem.of("neck_gaiter", "Neck gaiter", Slot.FACE, BOTH, ANY, 60,
                        "Loose tube over the jaw"),
                GearItem.of("edc_balaclava", "Balaclava", Slot.FACE, EDC_ONLY, ANY, 80,
                        "Covered head with one horizontal eye opening"),
                GearItem.of("respirator_full", "Full-face respirator", Slot.FACE, BOTH, PLAIN, 700,
                        "Wide visor with one offset filter").covering(Zone.EYES),

                GearItem.of("nato_uniform_combat", "Combat uniform", Slot.UNIFORM, NATO_ONLY, FIELD, 1500,
                        "Close fit with protruding knee pads"),
                GearItem.of("nato_uniform_field", "Field uniform", Slot.UNIFORM, NATO_ONLY, FIELD, 1400,
                        "Straight fit with square thigh pockets"),
                GearItem.of("edc_uniform_smock", "Hooded smock", Slot.UNIFORM, EDC_ONLY, FIELD, 1700,
                        "Skirt below the belt and a folded hood"),
                GearItem.of("edc_uniform_field", "High-collar uniform", Slot.UNIFORM, EDC_ONLY, FIELD, 1450,
                        "Raised collar with plain legs"),

                GearItem.of("gloves_full", "Full gloves", Slot.GLOVES, BOTH, PLAIN, 120,
                        "Covered hands with a wide cuff"),
                GearItem.of("gloves_fingerless", "Fingerless gloves", Slot.GLOVES, BOTH, PLAIN, 90,
                        "Covered palms with bare fingers"),
                GearItem.of("boots_mid", "Mid boots", Slot.BOOTS, BOTH, PLAIN, 1300,
                        "Ankle height with a blunt toe"),
                GearItem.of("boots_tall", "Tall boots", Slot.BOOTS, BOTH, PLAIN, 1550,
                        "Shaft reaching toward the knee"),

                GearItem.of("nato_carrier", "Plate carrier", Slot.CARRIER, NATO_ONLY, ANY, 1800,
                        "Compact high panel with a wide side band")
                        .providing(Mount.PLATE_POCKET, 1).providing(Mount.WEBBING, 8),
                GearItem.of("edc_carrier", "Long carrier", Slot.CARRIER, EDC_ONLY, ANY, 2100,
                        "Wide low panel reaching the belt")
                        .providing(Mount.PLATE_POCKET, 1).providing(Mount.WEBBING, 8),
                GearItem.of("edc_chest_rig", "Chest rig", Slot.CARRIER, EDC_ONLY, ANY, 900,
                        "Low band with a thin harness and open chest").providing(Mount.WEBBING, 6),
                GearItem.of("plates_standard", "Rifle plates", Slot.PLATES, BOTH, Set.of(CHARCOAL), 5200,
                        "Concealed inside the carrier").using(Mount.PLATE_POCKET, 1),

                GearItem.of("nato_mags_stacked", "Stacked magazine pouches", Slot.MAGAZINES, NATO_ONLY, ANY, 450,
                        "Two layers of open tops projecting from the chest")
                        .using(Mount.WEBBING, 3).holding(Storage.RIFLE_MAGAZINES, 6),
                GearItem.of("nato_mags_flat", "Flat magazine pouches", Slot.MAGAZINES, NATO_ONLY, ANY, 280,
                        "Single layer of three open tops")
                        .using(Mount.WEBBING, 3).holding(Storage.RIFLE_MAGAZINES, 3),
                GearItem.of("edc_mags_flap", "Flap magazine pouches", Slot.MAGAZINES, EDC_ONLY, ANY, 480,
                        "Four low pouches under one broad flap line")
                        .using(Mount.WEBBING, 4).holding(Storage.RIFLE_MAGAZINES, 4),

                GearItem.of("medical_small", "Small medical pouch", Slot.MEDICAL, BOTH, ANY, 200,
                        "Small rear pouch with a square tab")
                        .using(Mount.WEBBING, 2).holding(Storage.MEDICAL_ITEMS, 4),
                GearItem.of("medical_large", "Large medical pouch", Slot.MEDICAL, BOTH, ANY, 480,
                        "Full-width rear pouch with a square tab")
                        .using(Mount.WEBBING, 4).holding(Storage.MEDICAL_ITEMS, 10),
                GearItem.of("radio_chest", "Chest radio", Slot.RADIO, BOTH, PLAIN, 750,
                        "Upper chest block with a short antenna")
                        .using(Mount.WEBBING, 1).holding(Storage.RADIOS, 1),
                GearItem.of("radio_back", "Back radio", Slot.RADIO, BOTH, PLAIN, 4200,
                        "Tall back unit with a long antenna")
                        .holding(Storage.RADIOS, 1).covering(Zone.BACK),

                GearItem.of("nato_belt", "Padded belt", Slot.BELT, NATO_ONLY, ANY, 500,
                        "Thick clean band").holding(Storage.GENERAL, 2),
                GearItem.of("edc_belt", "Pouch belt", Slot.BELT, EDC_ONLY, ANY, 600,
                        "Thin band with two front hip pouches").holding(Storage.RIFLE_MAGAZINES, 2),
                GearItem.of("nato_pack_slim", "Slim pack", Slot.PACK, NATO_ONLY, ANY, 1100,
                        "Tall narrow pack with one outer pocket")
                        .holding(Storage.GENERAL, 8).covering(Zone.BACK),
                GearItem.of("edc_pack_roll", "Roll-top pack", Slot.PACK, EDC_ONLY, ANY, 1200,
                        "Low pack with a wide horizontal roll")
                        .holding(Storage.GENERAL, 10).covering(Zone.BACK));
    }

    private static List<Kit> presetKits() {
        Kit nato = new Kit("nato_rifleman", "NATO rifleman", Faction.NATO, Map.of())
                .with(Slot.HEADWEAR, "nato_helmet_high", COYOTE)
                .with(Slot.HELMET_COVER, "nato_cover_high", WOODLAND)
                .with(Slot.HEADSET, "headset_cups", CHARCOAL)
                .with(Slot.EYEWEAR, "eyewear_glasses", CHARCOAL)
                .with(Slot.UNIFORM, "nato_uniform_combat", WOODLAND)
                .with(Slot.GLOVES, "gloves_full", COYOTE)
                .with(Slot.BOOTS, "boots_mid", COYOTE)
                .with(Slot.CARRIER, "nato_carrier", COYOTE)
                .with(Slot.PLATES, "plates_standard", CHARCOAL)
                .with(Slot.MAGAZINES, "nato_mags_stacked", COYOTE)
                .with(Slot.MEDICAL, "medical_small", COYOTE)
                .with(Slot.RADIO, "radio_chest", CHARCOAL)
                .with(Slot.BELT, "nato_belt", COYOTE)
                .with(Slot.PACK, "nato_pack_slim", WOODLAND);
        Kit edc = new Kit("edc_rifleman", "EDC rifleman", Faction.EDC, Map.of())
                .with(Slot.HEADWEAR, "edc_helmet_ridge", ASH)
                .with(Slot.FACE, "edc_balaclava", CHARCOAL)
                .with(Slot.UNIFORM, "edc_uniform_smock", ASH)
                .with(Slot.GLOVES, "gloves_fingerless", CHARCOAL)
                .with(Slot.BOOTS, "boots_tall", CHARCOAL)
                .with(Slot.CARRIER, "edc_carrier", CHARCOAL)
                .with(Slot.PLATES, "plates_standard", CHARCOAL)
                .with(Slot.MAGAZINES, "edc_mags_flap", RUST)
                .with(Slot.MEDICAL, "medical_small", RUST)
                .with(Slot.RADIO, "radio_chest", CHARCOAL)
                .with(Slot.BELT, "edc_belt", RUST)
                .with(Slot.PACK, "edc_pack_roll", RUST);
        Kit natoLight = new Kit("nato_rifleman_light", "NATO rifleman, light", Faction.NATO, nato.choices())
                .without(Slot.HELMET_COVER).without(Slot.PACK)
                .with(Slot.HEADWEAR, "nato_patrol_cap", STONE)
                .with(Slot.UNIFORM, "nato_uniform_field", STONE)
                .with(Slot.MAGAZINES, "nato_mags_flat", COYOTE);
        Kit edcLight = new Kit("edc_rifleman_light", "EDC rifleman, light", Faction.EDC, edc.choices())
                .without(Slot.PLATES).without(Slot.RADIO).without(Slot.PACK)
                .with(Slot.HEADWEAR, "edc_field_cap", RUST)
                .with(Slot.FACE, "neck_gaiter", CHARCOAL)
                .with(Slot.UNIFORM, "edc_uniform_field", RUST)
                .with(Slot.CARRIER, "edc_chest_rig", CHARCOAL);
        return List.of(nato, edc, natoLight, edcLight);
    }
}
