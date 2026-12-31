package org.brokenaccord.equipment;

/** Declared carrying capacity. It describes room for supplies and never grants them. */
public enum Storage {
    RIFLE_MAGAZINES("Rifle magazines"),
    MEDICAL_ITEMS("Medical items"),
    RADIOS("Radios"),
    GENERAL("General items");

    public final String label;

    Storage(String label) { this.label = label; }
}
