package org.brokenaccord.equipment;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** Immutable outfit. A draft may be invalid, so run {@link KitValidator} before using one. */
public record Kit(String id, String label, Faction faction, Map<Slot, Choice> choices) {
    /** Unknown item ids are allowed here so stale saved data can be reported instead of crashing. */
    public record Choice(String item, Finish finish) {
        public Choice {
            Objects.requireNonNull(item, "item");
            Objects.requireNonNull(finish, "finish");
        }
    }

    public Kit {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(faction, "faction");
        EnumMap<Slot, Choice> copy = new EnumMap<>(Slot.class);
        choices.forEach((slot, choice) -> copy.put(slot, Objects.requireNonNull(choice, "choice")));
        choices = Collections.unmodifiableMap(copy);
    }

    public Kit with(Slot slot, String item, Finish finish) {
        EnumMap<Slot, Choice> copy = copy();
        copy.put(slot, new Choice(item, finish));
        return new Kit(id, label, faction, copy);
    }

    public Kit without(Slot slot) {
        EnumMap<Slot, Choice> copy = copy();
        copy.remove(slot);
        return new Kit(id, label, faction, copy);
    }

    private EnumMap<Slot, Choice> copy() {
        EnumMap<Slot, Choice> copy = new EnumMap<>(Slot.class);
        copy.putAll(choices);
        return copy;
    }
}
