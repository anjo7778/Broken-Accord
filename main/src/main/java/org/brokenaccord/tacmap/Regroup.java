package org.brokenaccord.tacmap;

import java.util.Optional;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;

/**
 * Straight-line guidance from the local player to an objective. This is not a path and
 * knows nothing about terrain. Distances are horizontal blocks from the objective's
 * center and from the edge of its capture circle. Height is positive when the objective
 * is above. The server alone decides whether a player counts as inside.
 */
public record Regroup(double bearing, double turn, double distance, double distanceToZone, double height) {

    /** Empty when the player position is not finite. */
    public static Optional<Regroup> toward(Sector objective, LocalPlayer player) {
        if (!player.finite()) return Optional.empty();
        double dx = objective.center().x() + 0.5 - player.x();
        double dz = objective.center().z() + 0.5 - player.z();
        double distance = Math.hypot(dx, dz);
        double heading = Heading.fromYaw(player.yaw());
        // Direction is meaningless on the center itself. Point ahead instead of jumping north.
        double bearing = distance < 1e-6 ? heading : Heading.toward(dx, dz);
        return Optional.of(new Regroup(bearing, Heading.turn(heading, bearing), distance,
                Math.max(0, distance - objective.radius()), objective.center().y() - player.y()));
    }

    public Heading.Compass compass() { return Heading.Compass.of(bearing); }
}
