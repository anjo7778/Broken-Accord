package org.brokenaccord.locomotion;

/** Immutable 3x3 rotation, used to compose joints without depending on a renderer's math library. */
final class Rotation {
    private final double[] m;

    private Rotation(double... m) { this.m = m; }

    static Rotation of(Joint joint) {
        double cx = Math.cos(joint.pitch()), sx = Math.sin(joint.pitch());
        double cy = Math.cos(joint.yaw()), sy = Math.sin(joint.yaw());
        double cz = Math.cos(joint.roll()), sz = Math.sin(joint.roll());
        return new Rotation(
                cz * cy, cz * sy * sx - sz * cx, cz * sy * cx + sz * sx,
                sz * cy, sz * sy * sx + cz * cx, sz * sy * cx - cz * sx,
                -sy, cy * sx, cy * cx);
    }

    Rotation times(Rotation other) {
        double[] out = new double[9];
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                for (int i = 0; i < 3; i++) out[row * 3 + col] += m[row * 3 + i] * other.m[i * 3 + col];
            }
        }
        return new Rotation(out);
    }

    Rotation inverse() {
        return new Rotation(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]);
    }

    Point apply(double x, double y, double z) {
        return new Point(
                m[0] * x + m[1] * y + m[2] * z,
                m[3] * x + m[4] * y + m[5] * z,
                m[6] * x + m[7] * y + m[8] * z);
    }

    /** Angles in joint order. Unique while yaw stays inside a quarter turn, as every pose here does. */
    Joint joint() {
        return new Joint(Math.atan2(m[7], m[8]), Math.asin(Curves.clamp(-m[6], -1, 1)), Math.atan2(m[3], m[0]));
    }
}
