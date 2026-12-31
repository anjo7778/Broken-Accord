package org.brokenaccord.locomotion;

/**
 * Rotation of one part about its own pivot, in radians, relative to its parent. Applied as
 * Rz(roll) * Ry(yaw) * Rx(pitch), the order used by a vanilla ModelPart (xRot, yRot, zRot).
 *
 * <p>With Y down and the front facing negative Z, positive pitch swings a hanging limb backward,
 * bends a knee, points toes down and leans a torso forward. A bent elbow has negative pitch.
 */
public record Joint(double pitch, double yaw, double roll) {
    public static final Joint ZERO = new Joint(0, 0, 0);

    /** The same rotation seen on the other side of the body. */
    public Joint mirrored() { return new Joint(pitch, -yaw, -roll); }

    static Joint pitch(double pitch) { return new Joint(pitch, 0, 0); }

    static Joint mix(Joint from, Joint to, double weight) {
        return new Joint(Curves.mix(from.pitch, to.pitch, weight),
                Curves.mix(from.yaw, to.yaw, weight),
                Curves.mix(from.roll, to.roll, weight));
    }
}
