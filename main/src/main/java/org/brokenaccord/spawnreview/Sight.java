package org.brokenaccord.spawnreview;

import org.brokenaccord.battlefield.BattlefieldPlan.Point;

/**
 * Static line of sight between two standing positions, in whole thousandths of a
 * block. Integer comparison keeps rays through exact block corners deterministic.
 */
final class Sight {
    private Sight() {}

    /** Horizontal limit in blocks. This bounds the check and is not a weapon range. */
    static final int RANGE = 64;
    private static final int BLOCK = 1_000;
    /** Heights above the feet: standing eyes, and the middle of the body where bots aim. */
    static final int EYES = 1_620;
    static final int BODY = 975;

    /** True if standing eyes at one position see the head or body at the other. */
    static boolean sees(Layout layout, Point observer, Point target) {
        return distanceSquared(observer, target) <= (long) RANGE * RANGE
                && (clear(layout, observer, target, EYES) || clear(layout, observer, target, BODY));
    }

    static long distanceSquared(Point a, Point b) {
        long x = (long) a.x() - b.x(), z = (long) a.z() - b.z();
        return x * x + z * z;
    }

    /**
     * Walks every cell the ray enters. A ray touching only the corner of one solid
     * passes. A ray squeezed between solids that meet at that corner does not.
     */
    static boolean clear(Layout layout, Point from, Point to, int targetHeight) {
        int[] cell = {from.x(), from.y() + EYES / BLOCK, from.z()};
        long[] delta = {
                (long) BLOCK * (to.x() - from.x()),
                (long) BLOCK * (to.y() - from.y()) + targetHeight - EYES,
                (long) BLOCK * (to.z() - from.z())};
        int eyeInCell = EYES % BLOCK;
        // Distance along each axis to its next cell boundary.
        long[] next = {BLOCK / 2, delta[1] > 0 ? BLOCK - eyeInCell : eyeInCell, BLOCK / 2};
        long[] size = {Math.abs(delta[0]), Math.abs(delta[1]), Math.abs(delta[2])};

        while (true) {
            // Compare next / size fractions by cross multiplication.
            int first = -1;
            for (int axis = 0; axis < 3; axis++)
                if (size[axis] != 0 && (first < 0 || next[axis] * size[first] < next[first] * size[axis]))
                    first = axis;
            if (first < 0 || next[first] >= size[first]) return true;

            long reached = next[first], length = size[first];
            int[] entered = cell.clone();
            boolean gap = false;
            for (int axis = 0; axis < 3; axis++) {
                if (size[axis] == 0 || next[axis] * length != reached * size[axis]) continue;
                int direction = Long.signum(delta[axis]);
                int[] beside = cell.clone();
                beside[axis] += direction;
                gap |= !layout.solid(beside[0], beside[1], beside[2]);
                entered[axis] += direction;
                next[axis] += BLOCK;
            }
            if (!gap || layout.solid(entered[0], entered[1], entered[2])) return false;
            cell = entered;
        }
    }
}
