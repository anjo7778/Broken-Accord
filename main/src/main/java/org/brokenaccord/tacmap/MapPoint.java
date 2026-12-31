package org.brokenaccord.tacmap;

/** Position inside the map area. Clipped means the true position is beyond the edge it was moved to. */
public record MapPoint(double x, double y, boolean clipped) {
    /** Pixel column, always inside the map area. */
    public int column() { return (int) Math.floor(x); }

    /** Pixel row, always inside the map area. */
    public int row() { return (int) Math.floor(y); }
}
