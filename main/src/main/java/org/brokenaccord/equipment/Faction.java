package org.brokenaccord.equipment;

/** Equipment-side view of the armies. Constant names match the game's Side constants. */
public enum Faction {
    NATO("NATO", 0x3F6FB5, "two horizontal bars"),
    EDC("EDC", 0xB23A32, "single vertical bar");

    public final String label;
    /** Colour of MARK boxes. Finishes never change it. */
    public final int markRgb;
    /** Shape cue, so sides stay distinguishable without colour vision. */
    public final String markShape;

    Faction(String label, int markRgb, String markShape) {
        this.label = label;
        this.markRgb = markRgb;
        this.markShape = markShape;
    }
}
