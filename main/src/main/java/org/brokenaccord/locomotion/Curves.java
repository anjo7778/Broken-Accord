package org.brokenaccord.locomotion;

/** Small scalar helpers shared by the gait code. */
final class Curves {
    private Curves() {}

    static double clamp(double value, double low, double high) {
        return Math.max(low, Math.min(high, value));
    }

    static double mix(double from, double to, double weight) { return from + (to - from) * weight; }

    /** Zero below {@code low}, one above {@code high}, with level ends. */
    static double smooth(double low, double high, double value) {
        double t = clamp((value - low) / (high - low), 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** Exact exponential decay, so two half steps equal one full step. */
    static double approach(double value, double target, double seconds, double timeConstant) {
        return target + (value - target) * Math.exp(-seconds / timeConstant);
    }

    /** Constant-rate ramp that reaches the target exactly. */
    static double ramp(double value, double target, double seconds, double duration) {
        double step = seconds / duration;
        return value < target ? Math.min(target, value + step) : Math.max(target, value - step);
    }
}
