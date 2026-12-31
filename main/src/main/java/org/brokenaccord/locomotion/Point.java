package org.brokenaccord.locomotion;

/** Position or offset in model units (sixteenths of a block before render scale), Y down, front negative Z. */
public record Point(double x, double y, double z) {
    Point plus(Point other) { return new Point(x + other.x, y + other.y, z + other.z); }
}
