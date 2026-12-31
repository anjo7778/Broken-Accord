package org.brokenaccord.tacmap;

/**
 * Feet position and Minecraft yaw of the player at this client. This is the only
 * actor the package accepts. Never fill it from another player, soldier or target.
 */
public record LocalPlayer(double x, double y, double z, float yaw) {
    boolean finite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Float.isFinite(yaw);
    }
}
