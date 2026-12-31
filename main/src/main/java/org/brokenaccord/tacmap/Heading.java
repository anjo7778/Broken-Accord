package org.brokenaccord.tacmap;

import org.brokenaccord.battlefield.BattlefieldPlan.Facing;

/** Clockwise degrees from north. North is -Z and points up on the map, east is +X. */
public final class Heading {
    private Heading() {}

    /** Eight-point direction for text, so guidance never depends on an arrow alone. */
    public enum Compass {
        N, NE, E, SE, S, SW, W, NW;

        public static Compass of(double heading) {
            return values()[(int) (Math.round(normalize(heading) / 45) % 8)];
        }
    }

    /** Wraps into 0 inclusive to 360 exclusive. */
    public static double normalize(double degrees) {
        double wrapped = degrees % 360;
        if (wrapped < 0) wrapped += 360;
        // A tiny negative angle rounds up to 360. Adding zero also removes negative zero.
        return wrapped >= 360 ? 0 : wrapped + 0.0;
    }

    /** Minecraft yaw 0 faces south and 90 faces west. */
    public static double fromYaw(float yaw) {
        return normalize(yaw + 180.0);
    }

    public static double of(Facing facing) {
        return switch (facing) {
            case NORTH -> 0;
            case EAST -> 90;
            case SOUTH -> 180;
            case WEST -> 270;
        };
    }

    /** Direction of a world offset. */
    public static double toward(double dx, double dz) {
        return normalize(Math.toDegrees(Math.atan2(dx, -dz)));
    }

    /** Turn needed from a heading to a bearing. Negative is left, positive is right, 180 is behind. */
    public static double turn(double heading, double bearing) {
        double difference = normalize(bearing - heading);
        return difference > 180 ? difference - 360 : difference;
    }
}
