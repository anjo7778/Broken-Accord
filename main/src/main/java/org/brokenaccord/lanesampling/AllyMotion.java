package org.brokenaccord.lanesampling;

import org.brokenaccord.firelane.Point3;

/**
 * Displacement per tick, read differently for each kind of ally.
 *
 * <p>The server moves bots during their entity tick, so position minus previous position is their real step.
 * Players move when their packets arrive, which also resets the previous position. Their step would read as
 * zero, so the movement reported by the client is used instead.
 */
final class AllyMotion {
    /** Blocks per tick. Above a terminal fall (about 3.9) and below the guard's own limit of 10. */
    static final double MAX_STEP = 5;

    private AllyMotion() {}

    /** @return the motion, or null if it is missing, not finite, or too large to be ordinary travel */
    static Point3 perTick(AllySnapshot ally) {
        Point3 motion = ally.kind() == AllySnapshot.Kind.PLAYER ? ally.knownMovement()
                : step(ally.previous(), ally.position());
        if (motion == null) return null;
        double speed = Math.sqrt(motion.x() * motion.x() + motion.y() * motion.y() + motion.z() * motion.z());
        return speed <= MAX_STEP ? motion : null; // NaN fails the comparison
    }

    private static Point3 step(Point3 from, Point3 to) {
        if (from == null || to == null) return null;
        return new Point3(to.x() - from.x(), to.y() - from.y(), to.z() - from.z());
    }
}
