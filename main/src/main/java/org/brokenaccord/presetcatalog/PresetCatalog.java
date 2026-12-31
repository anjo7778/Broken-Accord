package org.brokenaccord.presetcatalog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.PresetStore;

/**
 * Read-only picker for a trusted store. Run on Main's I/O worker.
 * Each page examines at most PAGE_SIZE snapshots, including broken ones.
 * PresetStore.ids() still enumerates and sorts all filenames on each call.
 */
public final class PresetCatalog {
    public static final int PAGE_SIZE = 64;
    private final PresetStore store;

    public PresetCatalog(PresetStore store) {
        this.store = Objects.requireNonNull(store);
    }

    /** Keep the original name for the draft. Only displayName is disambiguated. */
    public record Summary(UUID id, String name, String displayName, String dimension, int sectorCount) {}

    /** nextAfter is the last examined UUID if more files remain, even on an empty page. */
    public record Listing(List<Summary> presets, int unreadable, Optional<UUID> nextAfter) {
        public Listing {
            presets = List.copyOf(presets);
            Objects.requireNonNull(nextAfter);
        }
    }

    public Listing list() throws IOException {
        return page(Optional.empty());
    }

    public Listing listAfter(UUID cursor) throws IOException {
        return page(Optional.of(cursor));
    }

    private Listing page(Optional<UUID> cursor) throws IOException {
        List<UUID> ids;
        try {
            ids = store.ids();
        } catch (UncheckedIOException failedIteration) {
            throw failedIteration.getCause();
        }
        int start = cursor.map(id -> {
            int index = Collections.binarySearch(ids, id);
            return index >= 0 ? index + 1 : -index - 1;
        }).orElse(0);
        int end = start + Math.min(PAGE_SIZE, ids.size() - start);
        var presets = new ArrayList<Summary>();
        int unreadable = 0;
        for (UUID id : ids.subList(start, end)) {
            try {
                BattlefieldPlan plan = load(id);
                presets.add(new Summary(id, plan.name(), plan.name().strip(), plan.dimension(), plan.sectors().size()));
            } catch (IOException | IllegalArgumentException invalidEntry) {
                unreadable++;
            }
        }
        // Page membership follows store UUID order. Within a page, group names for the picker.
        presets.sort(Comparator.comparing(Summary::displayName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Summary::id));
        distinguishNames(presets);
        Optional<UUID> next = end < ids.size() ? Optional.of(ids.get(end - 1)) : Optional.empty();
        return new Listing(presets, unreadable, next);
    }

    private static void distinguishNames(List<Summary> presets) {
        var reserved = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        var duplicates = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Summary preset : presets) {
            if (!reserved.add(preset.displayName())) duplicates.add(preset.displayName());
        }
        // Keep the distinguishing part visible even when the editor clips a long name.
        String previous = "";
        int number = 0;
        for (int i = 0; i < presets.size(); i++) {
            Summary preset = presets.get(i);
            String name = preset.displayName();
            if (!duplicates.contains(name)) continue;
            if (!name.equalsIgnoreCase(previous)) number = 0;
            previous = name;
            String label;
            do {
                label = "[" + (++number) + "] " + name;
            } while (!reserved.add(label));
            presets.set(i, new Summary(preset.id(), preset.name(), label, preset.dimension(), preset.sectorCount()));
        }
    }

    /** Read and validate again by UUID. A listing grants no authority to load or apply. */
    public BattlefieldPlan load(UUID id) throws IOException {
        return store.load(Objects.requireNonNull(id));
    }
}
