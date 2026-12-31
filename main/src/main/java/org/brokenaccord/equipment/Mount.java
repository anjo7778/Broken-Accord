package org.brokenaccord.equipment;

/** Attachment capacity that one item provides and others consume. */
public enum Mount {
    HIGH_CUT_SHELL("High-cut helmet"),
    FULL_CUT_SHELL("Full-cut helmet"),
    RIDGED_SHELL("Ridged helmet"),
    PLATE_POCKET("Plate pocket"),
    WEBBING("Webbing columns");

    public final String label;

    Mount(String label) { this.label = label; }
}
