package org.brokenaccord.equipment;

/** Body area only one item may occupy, even when the items use different slots. */
public enum Zone {
    EARS("ears"),
    EYES("eyes"),
    BACK("back");

    public final String label;

    Zone(String label) { this.label = label; }
}
