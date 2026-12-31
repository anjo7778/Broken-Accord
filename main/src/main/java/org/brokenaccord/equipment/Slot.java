package org.brokenaccord.equipment;

/** One item per slot. Declaration order is the display and validation order. */
public enum Slot {
    HEADWEAR("Headwear"),
    HELMET_COVER("Helmet cover"),
    HEADSET("Headset"),
    EYEWEAR("Eyewear"),
    FACE("Face"),
    UNIFORM("Uniform"),
    GLOVES("Gloves"),
    BOOTS("Boots"),
    CARRIER("Carrier"),
    PLATES("Plates"),
    MAGAZINES("Magazine pouches"),
    MEDICAL("Medical pouch"),
    RADIO("Radio"),
    BELT("Belt"),
    PACK("Pack");

    public final String label;

    Slot(String label) { this.label = label; }

    public boolean required() { return this == UNIFORM || this == BOOTS; }

    /** Worn inside other gear, so it has no mesh of its own. */
    public boolean concealed() { return this == PLATES; }

    /** Safe to vary between soldiers without weakening faction recognition. */
    public boolean varies() { return this == EYEWEAR || this == GLOVES || this == BOOTS; }
}
