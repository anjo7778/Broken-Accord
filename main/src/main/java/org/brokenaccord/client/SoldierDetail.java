package org.brokenaccord.client;

/** The initial choice in the transition band is far. Supply only the last completed draw for this body. */
public enum SoldierDetail {
    CONTROL, NEAR, FAR;

    static SoldierDetail choose(SoldierDetail last, double distanceSq) {
        if (!Double.isFinite(distanceSq) || distanceSq < 0 || last == CONTROL)
            throw new IllegalArgumentException("Invalid HD detail observation");
        if (distanceSq <= 24.0 * 24.0) return NEAR;
        if (distanceSq >= 32.0 * 32.0) return FAR;
        return last == NEAR ? NEAR : FAR;
    }
}
