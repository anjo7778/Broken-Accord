package org.brokenaccord.firelane;

import java.util.UUID;

/**
 * Result of one lane check. Only CLEAR permits a shot.
 *
 * @param friendly teammate that caused the result, or null
 */
public record LaneDecision(Action action, Reason reason, UUID friendly) {
    public enum Action {
        /** Current, complete sample with no teammate in the lane. */
        CLEAR,
        /** Current, complete sample with a teammate in the lane. Hold until the next order. */
        WAIT,
        /** The sample cannot support a decision. Hold and take a new one. */
        RECHECK
    }

    public enum Reason {
        LANE_CLEAR, FRIENDLY_IN_LANE, FRIENDLY_CROSSING,
        INVALID_SAMPLE, STALE_SAMPLE, INVALID_SHOT, INCOMPLETE_ROSTER, INVALID_FRIENDLY
    }

    public boolean mayFire() { return action == Action.CLEAR; }
}
