package org.brokenaccord.firelane;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Everything the guard may look at for one shot. It contains no enemies.
 *
 * @param tick           game time at which the shot and every hitbox were read
 * @param expectedBodies living teammates counted by the caller, including the shooter
 * @param bodies         those teammates, including the shooter, whose own hitbox is ignored
 */
public record LaneSample(UUID shooter, long tick, ShotSegment shot, int expectedBodies, List<FriendlyBody> bodies) {
    public LaneSample {
        // Not List.copyOf: a missing entry must reach the guard as RECHECK instead of throwing here.
        if (bodies != null && bodies.size() > FireLaneGuard.MAX_BODIES) bodies = null;
        else if (bodies != null) bodies = Collections.unmodifiableList(new ArrayList<>(bodies));
    }
}
