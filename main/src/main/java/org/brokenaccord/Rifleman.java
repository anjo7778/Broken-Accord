package org.brokenaccord;

import java.util.UUID;

/** Single-player deployment state follows the player's UUID across respawns. */
final class Rifleman {
    private UUID active;
    private UUID supplied;
    private UUID arriving;
    private long generation;

    private PlayerKit selection;

    void enlist(UUID player) { enlist(player, null); }
    void enlist(UUID player, PlayerKit requested) {
        if (!player.equals(active)) selection = requested;
        active = player;
    }
    PlayerKit selected(UUID player) { return player.equals(active) ? selection : null; }
    void leave(UUID player) {
        if (player.equals(active)) active = null;
        if (arriving(player)) arriving = null;
    }
    boolean arriving(UUID player) { return player.equals(arriving); }
    boolean pending(UUID player) { return player.equals(active) && !player.equals(supplied) && !arriving(player); }
    void issued(UUID player) { supplied = player; }
    long beginRespawn(UUID player, boolean keepInventory) {
        return beginRespawn(player, keepInventory, selection);
    }
    long beginRespawn(UUID player, boolean keepInventory, PlayerKit requested) {
        if (player.equals(active) && (!keepInventory || !player.equals(supplied))) selection = requested;
        arriving = player;
        if (!keepInventory && player.equals(supplied)) supplied = null;
        return ++generation;
    }
    boolean finishRespawn(UUID player, long expected) {
        if (expected != generation || !arriving(player)) return false;
        arriving = null;
        return true;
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
