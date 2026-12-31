package org.brokenaccord.lanesampling;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.brokenaccord.firelane.FireLaneGuard;

/**
 * Main's authoritative list of one side, including the shooter. The sampler never adds to it.
 *
 * @param world   dimension in which the shot will be fired
 * @param tick    game time at which the list was made
 * @param members bots and players of this side, including any who are dead, spectating or elsewhere
 */
public record LaneRoster(UUID shooter, String side, String world, long tick, List<UUID> members) {
    public LaneRoster {
        // Bounded before copying. Null entries are kept so the sampler can refuse them without throwing here.
        if (members != null && members.size() > FireLaneGuard.MAX_BODIES) members = null;
        else if (members != null) members = Collections.unmodifiableList(new ArrayList<>(members));
    }

    boolean usable() {
        if (shooter == null || side == null || world == null || members == null) return false;
        for (UUID member : members) if (member == null) return false;
        return true;
    }
}
