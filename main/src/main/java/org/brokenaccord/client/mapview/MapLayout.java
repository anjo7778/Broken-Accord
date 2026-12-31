package org.brokenaccord.client.mapview;

import java.util.Optional;
import org.brokenaccord.tacmap.MapArea;

/**
 * Splits one panel rectangle into a title row, a map frame and a status row. Equality
 * depends on the panel alone, so callers can compare layouts to notice a resize.
 */
public record MapLayout(MapArea panel) {
    public static final int MIN_WIDTH = 80;
    public static final int MIN_HEIGHT = 80;

    private static final int SIDE = 3;
    private static final int TEXT_ROW = 14;
    /** Room for the largest objective marker when its center is on the map edge. */
    private static final int MARKER_ROOM = 12;

    private static final int SCREEN_MARGIN = 6;
    private static final int CORNER_WIDTH = 132;
    /** Hotbar, experience, health, armor and air rows at the bottom of the vanilla HUD. */
    private static final int VANILLA_HUD = 62;

    public MapLayout {
        if (panel.width() < MIN_WIDTH || panel.height() < MIN_HEIGHT)
            throw new IllegalArgumentException("Map panel needs at least 80 by 80 GUI pixels.");
    }

    /** Empty when the space is too small for a readable map. */
    public static Optional<MapLayout> fit(int left, int top, int right, int bottom) {
        if ((long) right - left < MIN_WIDTH || (long) bottom - top < MIN_HEIGHT) return Optional.empty();
        return Optional.of(new MapLayout(new MapArea(left, top, right, bottom)));
    }

    /**
     * Top right corner. Stays in the right half of the screen because the V0.1 battle
     * panel uses the left half, and ends above the vanilla HUD rows on 320x240.
     */
    public static Optional<MapLayout> topRight(int guiWidth, int guiHeight) {
        int width = Math.min(CORNER_WIDTH, guiWidth / 2 - 8);
        int square = width - 2 * SIDE + 2 * TEXT_ROW;
        int height = Math.min(square, guiHeight - VANILLA_HUD - SCREEN_MARGIN);
        int right = guiWidth - SCREEN_MARGIN;
        return fit(right - width, SCREEN_MARGIN, right, SCREEN_MARGIN + height);
    }

    /** Visible map background and scissor rectangle. */
    public MapArea frame() {
        return new MapArea(panel.left() + SIDE, panel.top() + TEXT_ROW, panel.right() - SIDE, panel.bottom() - TEXT_ROW);
    }

    /** Projection area. Build the TacticalMap with exactly this rectangle. */
    public MapArea map() { return frame().inset(MARKER_ROOM); }

    int textLeft() { return panel.left() + SIDE + 1; }
    int textWidth() { return panel.width() - 2 * (SIDE + 1); }
    int titleY() { return panel.top() + 3; }
    int statusY() { return panel.bottom() - 11; }
}
