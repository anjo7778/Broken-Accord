package org.brokenaccord.equipment;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Pure checks with a stable issue order. An empty list means the kit is usable. */
public final class KitValidator {
    public enum Code {
        UNKNOWN_ITEM, WRONG_SLOT, WRONG_FACTION, FINISH_UNAVAILABLE, MISSING_REQUIRED,
        ZONE_CONFLICT, MOUNT_EXCEEDED, OVER_CAPACITY
    }

    /** @param slot slot to highlight, or null for a supply problem that belongs to the whole kit */
    public record Issue(Code code, Slot slot, String message) {}

    private KitValidator() {}

    public static List<Issue> check(KitCatalog catalog, Kit kit) {
        List<Issue> issues = new ArrayList<>();
        Map<Slot, GearItem> worn = new EnumMap<>(Slot.class);
        for (Slot slot : Slot.values()) {
            Kit.Choice choice = kit.choices().get(slot);
            if (choice == null) {
                if (slot.required()) issues.add(new Issue(Code.MISSING_REQUIRED, slot, slot.label + " is required"));
                continue;
            }
            GearItem item = catalog.item(choice.item()).orElse(null);
            if (item == null) {
                issues.add(new Issue(Code.UNKNOWN_ITEM, slot, "Unknown item: " + choice.item()));
                continue;
            }
            if (item.slot() != slot) {
                issues.add(new Issue(Code.WRONG_SLOT, slot, item.label() + " belongs in " + item.slot().label));
                continue;
            }
            worn.put(slot, item);
            if (!item.factions().contains(kit.faction())) {
                issues.add(new Issue(Code.WRONG_FACTION, slot,
                        item.label() + " is not issued to " + kit.faction().label));
            }
            if (!item.finishes().contains(choice.finish()) || !choice.finish().allows(kit.faction())) {
                issues.add(new Issue(Code.FINISH_UNAVAILABLE, slot,
                        choice.finish().label + " is not available for " + item.label()));
            }
        }
        checkZones(worn, issues);
        checkMounts(worn, issues);
        return List.copyOf(issues);
    }

    /** Check proposed supplies against capacity. This does not inspect or change an inventory. */
    public static List<Issue> checkLoad(KitCatalog catalog, Kit kit, Map<Storage, Integer> load) {
        Map<Storage, Integer> capacity = catalog.storage(kit);
        List<Issue> issues = new ArrayList<>();
        for (Storage kind : Storage.values()) {
            int wanted = load.getOrDefault(kind, 0);
            if (wanted < 0) throw new IllegalArgumentException("Negative load: " + kind);
            int room = capacity.getOrDefault(kind, 0);
            if (wanted > room) {
                issues.add(new Issue(Code.OVER_CAPACITY, null,
                        kind.label + ": " + wanted + " requested, room for " + room));
            }
        }
        return List.copyOf(issues);
    }

    private static void checkZones(Map<Slot, GearItem> worn, List<Issue> issues) {
        for (Zone zone : Zone.values()) {
            GearItem first = null;
            for (GearItem item : worn.values()) {
                if (!item.zones().contains(zone)) continue;
                if (first == null) {
                    first = item;
                } else {
                    issues.add(new Issue(Code.ZONE_CONFLICT, item.slot(),
                            item.label() + " and " + first.label() + " both cover the " + zone.label));
                }
            }
        }
    }

    private static void checkMounts(Map<Slot, GearItem> worn, List<Issue> issues) {
        for (Mount mount : Mount.values()) {
            int available = 0;
            int needed = 0;
            Slot last = null;
            for (GearItem item : worn.values()) {
                available += item.provides().getOrDefault(mount, 0);
                int used = item.uses().getOrDefault(mount, 0);
                needed += used;
                if (used > 0) last = item.slot();
            }
            if (needed > available) {
                issues.add(new Issue(Code.MOUNT_EXCEEDED, last,
                        mount.label + ": " + needed + " needed, " + available + " available"));
            }
        }
    }
}
