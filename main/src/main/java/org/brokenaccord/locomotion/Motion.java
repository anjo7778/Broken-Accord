package org.brokenaccord.locomotion;

import java.util.Objects;

/**
 * What the body did since the previous update. {@code forward} and {@code right} are horizontal
 * displacement in blocks relative to the rendered body yaw, not speed. A non-finite displacement is
 * treated as a teleport so bad input cannot poison the animation state.
 */
public record Motion(double forward, double right, boolean crouching, boolean sprinting, boolean airborne,
                     boolean reducedMotion, UpperBody upperBody, boolean teleported, boolean dead) {
    public static final Motion IDLE = new Motion(0, 0, false, false, false, false, UpperBody.SWING, false, false);

    public Motion {
        Objects.requireNonNull(upperBody, "upperBody");
        if (!Double.isFinite(forward) || !Double.isFinite(right)) {
            forward = 0;
            right = 0;
            teleported = true;
        }
    }

    /** Displacement in the body frame, with every flag clear. */
    public static Motion moved(double forward, double right) { return IDLE.withMove(forward, right); }

    /** Converts a world displacement using Minecraft body yaw in degrees (0 faces +Z, 90 faces -X). */
    public static Motion fromWorld(double dx, double dz, double bodyYawDegrees) {
        double yaw = Math.toRadians(bodyYawDegrees);
        double sin = Math.sin(yaw), cos = Math.cos(yaw);
        return moved(dz * cos - dx * sin, -dx * cos - dz * sin);
    }

    public Motion withMove(double forward, double right) {
        return new Motion(forward, right, crouching, sprinting, airborne, reducedMotion, upperBody, teleported, dead);
    }

    public Motion withCrouching(boolean value) {
        return new Motion(forward, right, value, sprinting, airborne, reducedMotion, upperBody, teleported, dead);
    }

    public Motion withSprinting(boolean value) {
        return new Motion(forward, right, crouching, value, airborne, reducedMotion, upperBody, teleported, dead);
    }

    public Motion withAirborne(boolean value) {
        return new Motion(forward, right, crouching, sprinting, value, reducedMotion, upperBody, teleported, dead);
    }

    public Motion withReducedMotion(boolean value) {
        return new Motion(forward, right, crouching, sprinting, airborne, value, upperBody, teleported, dead);
    }

    public Motion withUpperBody(UpperBody value) {
        return new Motion(forward, right, crouching, sprinting, airborne, reducedMotion, value, teleported, dead);
    }

    public Motion withTeleported(boolean value) {
        return new Motion(forward, right, crouching, sprinting, airborne, reducedMotion, upperBody, value, dead);
    }

    public Motion withDead(boolean value) {
        return new Motion(forward, right, crouching, sprinting, airborne, reducedMotion, upperBody, teleported, value);
    }
}
