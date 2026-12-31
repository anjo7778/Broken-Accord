package org.brokenaccord;

/** Two-block spacing. Larger formations widen first so no camp needs more than nine rows. */
public final class DeploymentLayout {
    public static final int MAX_BOTS_PER_SIDE = 256;
    public static final int MAX_ROWS = 9;
    public static final int MAX_COLUMNS = 29;

    private DeploymentLayout() {}

    public static int columns(int bots) {
        if (bots <= 32) return 5;
        // One additional place for the owner at the center of the front rank.
        int width = Math.ceilDiv(bots + 1, MAX_ROWS);
        return Math.max(9, width | 1);
    }

    static int cell(int slot, int columns) {
        return slot < columns / 2 ? slot : slot + 1;
    }
}
