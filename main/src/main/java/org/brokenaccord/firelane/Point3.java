package org.brokenaccord.firelane;

/** Immutable position or per-tick displacement, in blocks. Carries raw values; the guard validates them. */
public record Point3(double x, double y, double z) {
    public static final Point3 ZERO = new Point3(0, 0, 0);

    /** False for NaN and infinities as well as values beyond the limit. */
    boolean within(double limit) {
        return Math.abs(x) <= limit && Math.abs(y) <= limit && Math.abs(z) <= limit;
    }

    Point3 minus(Point3 other) {
        return new Point3(x - other.x, y - other.y, z - other.z);
    }

    Point3 times(double factor) {
        return new Point3(x * factor, y * factor, z * factor);
    }

    double dot(Point3 other) {
        return x * other.x + y * other.y + z * other.z;
    }

    double length() {
        return Math.sqrt(dot(this));
    }
}
