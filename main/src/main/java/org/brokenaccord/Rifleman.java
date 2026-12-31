package org.brokenaccord;

import java.util.UUID;

/** Single-player deployment state follows the player's UUID across respawns. */
final class Rifleman {
    private UUID active;
    private UUID supplied;

    void enlist(UUID player) { active = player; }
    void leave(UUID player) {
        if (player.equals(active)) active = null;
    }
    boolean pending(UUID player) { return player.equals(active) && !player.equals(supplied); }
    void issued(UUID player) { supplied = player; }
    void respawn(UUID player, boolean keepInventory) {
        if (!keepInventory && player.equals(supplied)) supplied = null;
    }

    record Slots(int weapon, int ammunition) {}

    /** Use only empty main inventory slots, preferring an empty selected hotbar slot. */
    static Slots slots(int selected, boolean[] empty) {
        int first = selected >= 0 && selected < empty.length && empty[selected] ? selected : -1;
        for (int i = 0; i < empty.length; i++) {
            if (!empty[i] || i == first) continue;
            if (first < 0) first = i;
            else return new Slots(first, i);
        }
        return null;
    }

    static String bearing(double dx, double dz) {
        int direction = Math.floorMod((int)Math.round(Math.atan2(dx, -dz) * 4 / Math.PI), 8);
        return switch (direction) {
            case 0 -> "N";
            case 1 -> "NE";
            case 2 -> "E";
            case 3 -> "SE";
            case 4 -> "S";
            case 5 -> "SW";
            case 6 -> "W";
            default -> "NW";
        };
    }
}
