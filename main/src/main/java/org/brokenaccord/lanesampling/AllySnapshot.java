package org.brokenaccord.lanesampling;

import java.util.UUID;
import org.brokenaccord.firelane.Point3;

/**
 * Raw facts about one roster member at one tick. No Minecraft types, so tests can build any state.
 *
 * @param side          side name, compared with the roster
 * @param world         dimension the member is in
 * @param tick          game time at which every value here was read
 * @param eye           eye position, used only when this member is the shooter
 * @param previous      position before the member's latest entity tick; meaningful for bots only
 * @param knownMovement last movement reported by the client; meaningful for players only
 */
public record AllySnapshot(UUID id, Kind kind, String side, String world, long tick, Presence presence,
                           Point3 position, Point3 eye, Point3 min, Point3 max,
                           Point3 previous, Point3 knownMovement) {
    public enum Kind { PLAYER, BOT }

    public enum Presence {
        ACTIVE,
        /** Includes a player waiting on the death screen. */
        DEAD,
        SPECTATOR,
        /** Confirmed absent from the server. An unexplained absence is a null snapshot instead. */
        OFFLINE,
        /** The entity object was removed while healthy, so a player may already have a replacement. */
        REMOVED
    }

    /** A player on the roster whom the server confirms is not connected. */
    public static AllySnapshot offline(UUID id, String side, String world, long tick) {
        return new AllySnapshot(id, Kind.PLAYER, side, world, tick, Presence.OFFLINE,
                null, null, null, null, null, null);
    }
}
