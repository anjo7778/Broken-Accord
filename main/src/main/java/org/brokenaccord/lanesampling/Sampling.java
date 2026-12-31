package org.brokenaccord.lanesampling;

import java.util.UUID;
import org.brokenaccord.firelane.FireLaneGuard;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.firelane.LaneSample;

/**
 * One sample for the guard and, if sampling was refused, why. A refused sample always gives RECHECK.
 *
 * @param ally roster member that caused the refusal, or null
 */
public record Sampling(LaneSample sample, Issue issue, UUID ally) {
    public enum Issue {
        NONE,
        /** Missing field, null member, or more members than the guard accepts. */
        INVALID_ROSTER,
        DUPLICATE_MEMBER,
        SHOOTER_NOT_LISTED,
        /** The shooter is dead, spectating, removed, or in another world. */
        SHOOTER_INACTIVE,
        /** Nothing is known about a listed member. */
        MISSING_ALLY,
        /** The snapshot belongs to someone else or lacks a kind, world or presence. */
        INVALID_SNAPSHOT,
        WRONG_SIDE,
        TICK_MISMATCH,
        /** A removed player object was supplied. Look the player up again by UUID. */
        REPLACED_PLAYER,
        /** Teleport, or motion that is missing or not finite. */
        MOTION_UNKNOWN
    }

    /** @param nowTick game time read immediately before firing */
    public LaneDecision check(long nowTick) { return FireLaneGuard.check(sample, nowTick); }

    static Sampling refused(Issue issue, UUID ally) {
        // Without a shooter the guard can only answer RECHECK with INVALID_SAMPLE.
        return new Sampling(new LaneSample(null, 0, null, 0, null), issue, ally);
    }
}
