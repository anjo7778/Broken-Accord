package org.brokenaccord.firelane;

import java.util.UUID;

/**
 * Current hitbox of one living teammate, player or soldier.
 *
 * @param velocity actual displacement per tick, not a desired walking speed
 */
public record FriendlyBody(UUID id, Point3 min, Point3 max, Point3 velocity) {
    private static final double MAX_SIZE = 16;
    private static final double MAX_SPEED = 10;

    boolean valid() {
        if (id == null || min == null || max == null || velocity == null) return false;
        if (!min.within(ShotSegment.WORLD_LIMIT) || !max.within(ShotSegment.WORLD_LIMIT)
                || !velocity.within(MAX_SPEED)) return false;
        Point3 size = max.minus(min);
        return size.x() > 0 && size.y() > 0 && size.z() > 0 && size.within(MAX_SIZE);
    }
}
