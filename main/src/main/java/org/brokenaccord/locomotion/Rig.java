package org.brokenaccord.locomotion;

/**
 * Proportions of a humanoid, in model units. Leg segments stack straight down from the hip:
 * thigh to the knee, shin to the ankle, then ankle height to the sole.
 *
 * @param ankleToBall forward distance from the ankle to the ball of the foot, where the heel pivots
 * @param shoulderHeight shoulder pivot above the pelvis pivot
 * @param neckHeight neck pivot above the pelvis pivot
 * @param blocksPerUnit rendered size of one model unit, including any renderer scale
 */
public record Rig(double thigh, double shin, double ankleHeight, double ankleToBall,
                  double hipHalfWidth, double shoulderHalfWidth, double shoulderHeight, double neckHeight,
                  double blocksPerUnit) {
    /** Vanilla player proportions with the 12 unit leg split 6 / 4.5 / 1.5 and the 0.9375 player scale. */
    public static final Rig PLAYER = new Rig(6, 4.5, 1.5, 2, 1.9, 5, 10, 12, 0.9375 / 16);

    public Rig {
        if (!(positive(thigh) && positive(shin) && positive(ankleHeight) && positive(ankleToBall)
                && positive(hipHalfWidth) && positive(shoulderHalfWidth) && positive(shoulderHeight)
                && positive(neckHeight) && positive(blocksPerUnit))) {
            throw new IllegalArgumentException("Rig sizes must be positive and finite");
        }
    }

    private static boolean positive(double value) { return value > 0 && value < Double.POSITIVE_INFINITY; }

    /** Hip pivot above the sole with a straight leg. */
    public double hipHeight() { return thigh + shin + ankleHeight; }
}
