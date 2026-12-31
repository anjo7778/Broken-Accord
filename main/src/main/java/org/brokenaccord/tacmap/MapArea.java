package org.brokenaccord.tacmap;

/** Screen rectangle in GUI pixels. Right and bottom are exclusive, as in GuiGraphics.fill. */
public record MapArea(int left, int top, int right, int bottom) {
    public MapArea {
        if (right <= left || bottom <= top) throw new IllegalArgumentException("Map area must not be empty.");
    }

    public int width() { return right - left; }
    public int height() { return bottom - top; }

    /** Leaves room for marker icons. Small areas shrink to at least one pixel and never throw. */
    public MapArea inset(int padding) {
        int room = (Math.min(width(), height()) - 1) / 2;
        int by = Math.max(0, Math.min(padding, room));
        return new MapArea(left + by, top + by, right - by, bottom - by);
    }
}
