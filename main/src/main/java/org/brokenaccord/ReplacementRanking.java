package org.brokenaccord;

/** Stable, one-pass ordering for valid replacement positions in the sector's existing search order. */
final class ReplacementRanking {
    private static final int MAX_CANDIDATES = 81;
    private static final int MAX_RAYS = 2048;
    private final int limit;
    private int inspected, best = -1, risk, unknown;
    private double distance;
    private boolean capped;

    ReplacementRanking(int enemies) {
        if (enemies < 0 || enemies > DeploymentLayout.MAX_BOTS_PER_SIDE)
            throw new IllegalArgumentException("Invalid opposing roster");
        limit = Math.min(MAX_CANDIDATES, MAX_RAYS / Math.max(1, enemies));
    }

    // Called only after a candidate passes the physical checks. At exactly the limit,
    // another valid cell is evidence that the budget curtailed the search.
    boolean canScore() {
        if (clear()) return false;
        if (inspected == limit) capped = true;
        return !capped;
    }

    void score(int visible, int uncertain, double nearestSquared) {
        if (clear() || inspected >= limit) throw new IllegalStateException("Replacement search finished");
        int threats = visible + uncertain;
        if (visible < 0 || uncertain < 0 || threats < 0 || threats > DeploymentLayout.MAX_BOTS_PER_SIDE
                || (threats == 0 ? nearestSquared != Double.POSITIVE_INFINITY
                                 : !Double.isFinite(nearestSquared) || nearestSquared < 0))
            throw new IllegalArgumentException("Incomplete threat sample");
        if (best < 0 || threats < risk || threats == risk && (uncertain < unknown
                || uncertain == unknown && nearestSquared > distance)) {
            best = inspected;
            risk = threats;
            unknown = uncertain;
            distance = nearestSquared;
        }
        inspected++;
    }

    int best() { return best; }
    boolean clear() { return best >= 0 && risk == 0; }
    boolean capped() { return capped; }
    // Called only after the terrain iterator returned or a stop condition was reached.
    boolean exhausted() { return !clear() && !capped; }
}
