package org.brokenaccord.client.mapview;

import java.util.Objects;
import java.util.Optional;
import org.brokenaccord.tacmap.LocalPlayer;
import org.brokenaccord.tacmap.Regroup;
import org.brokenaccord.tacmap.SectorCues;

/**
 * Everything that may change between frames. It has no field for other actors or
 * deployment areas.
 *
 * @param currentSector one-based, or 0 without an active battle
 * @param player the player at this client only
 * @param regroup guidance toward the current sector, computed from the same player
 * @param cue current SectorCues frame, already adjusted for reduced motion
 * @param regrouping SectorCues.regrouping
 * @param inside the server's verdict from BattleMenu.Objective, never a client estimate
 */
public record MapState(int currentSector, Optional<LocalPlayer> player, Optional<Regroup> regroup,
                       Optional<SectorCues.Frame> cue, boolean regrouping, boolean inside) {
    public MapState {
        Objects.requireNonNull(player);
        Objects.requireNonNull(regroup);
        Objects.requireNonNull(cue);
    }

    /** Route preview without an active battle. */
    public static MapState preview() {
        return new MapState(0, Optional.empty(), Optional.empty(), Optional.empty(), false, false);
    }
}
