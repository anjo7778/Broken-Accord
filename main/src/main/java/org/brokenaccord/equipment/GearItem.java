package org.brokenaccord.equipment;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Immutable description of one piece of gear. The mesh lives in {@link Blockout}, keyed by id.
 * Protection is deliberately absent because the main worker owns damage.
 *
 * @param silhouette what must stay readable at a distance when an artist replaces the blockout
 */
public record GearItem(String id, String label, Slot slot, Set<Faction> factions, Set<Finish> finishes,
                       int grams, String silhouette, Map<Mount, Integer> provides, Map<Mount, Integer> uses,
                       Map<Storage, Integer> storage, Set<Zone> zones) {
    public GearItem {
        if (!id.matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("Bad gear id: " + id);
        if (label.isBlank() || silhouette.isBlank()) throw new IllegalArgumentException("Missing text: " + id);
        if (slot == null) throw new IllegalArgumentException("Missing slot: " + id);
        if (grams <= 0) throw new IllegalArgumentException("Bad weight: " + id);
        factions = Set.copyOf(factions);
        finishes = Set.copyOf(finishes);
        provides = positive(id, provides);
        uses = positive(id, uses);
        storage = positive(id, storage);
        zones = Set.copyOf(zones);
        if (factions.isEmpty() || finishes.isEmpty()) throw new IllegalArgumentException("Unusable gear: " + id);
    }

    static GearItem of(String id, String label, Slot slot, Set<Faction> factions, Set<Finish> finishes,
                       int grams, String silhouette) {
        return new GearItem(id, label, slot, factions, finishes, grams, silhouette,
                Map.of(), Map.of(), Map.of(), Set.of());
    }

    GearItem providing(Mount mount, int count) {
        return new GearItem(id, label, slot, factions, finishes, grams, silhouette,
                plus(provides, mount, count), uses, storage, zones);
    }

    GearItem using(Mount mount, int count) {
        return new GearItem(id, label, slot, factions, finishes, grams, silhouette,
                provides, plus(uses, mount, count), storage, zones);
    }

    GearItem holding(Storage kind, int count) {
        return new GearItem(id, label, slot, factions, finishes, grams, silhouette,
                provides, uses, plus(storage, kind, count), zones);
    }

    GearItem covering(Zone... covered) {
        return new GearItem(id, label, slot, factions, finishes, grams, silhouette,
                provides, uses, storage, Set.of(covered));
    }

    private static <K> Map<K, Integer> plus(Map<K, Integer> source, K key, int count) {
        Map<K, Integer> copy = new HashMap<>(source);
        copy.put(key, count);
        return copy;
    }

    private static <K> Map<K, Integer> positive(String id, Map<K, Integer> source) {
        for (int count : source.values()) {
            if (count <= 0) throw new IllegalArgumentException("Counts must be positive: " + id);
        }
        return Map.copyOf(source);
    }
}
