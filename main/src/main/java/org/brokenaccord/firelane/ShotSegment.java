package org.brokenaccord.firelane;

/**
 * One intended shot, from its launch point to the aim point the soldier already has.
 *
 * @param flightTicks    time to travel the segment, used to lead moving allies
 * @param margin         clearance around the lane at the launch point, in blocks
 * @param spreadPerBlock extra clearance for each block travelled
 * @param rise           furthest the real path climbs above the straight segment
 * @param drop           furthest the real path falls below the straight segment
 */
public record ShotSegment(Point3 start, Point3 end, double flightTicks, double margin,
                          double spreadPerBlock, double rise, double drop) {
    static final double MAX_LENGTH = 64;
    static final double MIN_LENGTH = 0.01;
    static final double MAX_FLIGHT_TICKS = 100;
    static final double WORLD_LIMIT = 3.2e7;
    private static final double MAX_MARGIN = 4;

    // Provisional TaCZ allowances. They have not been measured against the pinned gun pack.
    private static final double RIFLE_MARGIN = 0.1;
    private static final double RIFLE_SPREAD = 0.035;
    private static final double RIFLE_BLOCKS_PER_TICK = 20;
    private static final double RIFLE_DROP = 0.15;

    // Mirrors Soldier.arrow: shoot(x, y + horizontal * 0.12, z, 1.9f, 3).
    private static final double BOW_LIFT = 0.12;
    private static final double BOW_SPEED = 1.9;
    private static final double BOW_SPREAD = 0.0172275 * 3;
    private static final double BOW_MARGIN = 0.3;
    private static final double ARROW_DRAG = 0.99;
    private static final double ARROW_GRAVITY = 0.05;

    /** Straight rifle lane from the shooter's eye to the current aim point. */
    public static ShotSegment rifle(Point3 eye, Point3 aim) {
        if (!usable(eye, aim)) return unusable(eye, aim);
        double flight = 1 + aim.minus(eye).length() / RIFLE_BLOCKS_PER_TICK;
        return new ShotSegment(eye, aim, flight, RIFLE_MARGIN, RIFLE_SPREAD, 0, RIFLE_DROP);
    }

    /** Fallback bow lane. Rise, drop and flight time come from the nominal arrow without random spread. */
    public static ShotSegment bow(Point3 arrowStart, Point3 aim) {
        if (!usable(arrowStart, aim)) return unusable(arrowStart, aim);
        Point3 path = aim.minus(arrowStart);
        double horizontal = Math.hypot(path.x(), path.z());
        double launchY = path.y() + horizontal * BOW_LIFT;
        double norm = Math.hypot(horizontal, launchY);
        double vh = BOW_SPEED * horizontal / norm;
        double vy = BOW_SPEED * launchY / norm;
        double goal = path.dot(path);
        double h = 0, y = 0, rise = 0, drop = 0;
        int ticks = 0;
        while (ticks < MAX_FLIGHT_TICKS && h * horizontal + y * path.y() < goal) {
            h += vh;
            y += vy;
            vh *= ARROW_DRAG;
            vy = vy * ARROW_DRAG - ARROW_GRAVITY;
            ticks++;
            double chord = horizontal > MIN_LENGTH ? path.y() * Math.min(1, h / horizontal)
                    : Math.max(Math.min(0, path.y()), Math.min(Math.max(0, path.y()), y));
            rise = Math.max(rise, y - chord);
            drop = Math.max(drop, chord - y);
        }
        return new ShotSegment(arrowStart, aim, ticks, BOW_MARGIN, BOW_SPREAD,
                Math.min(rise, MAX_LENGTH), Math.min(drop, MAX_LENGTH));
    }

    boolean valid() {
        return usable(start, end) && in(flightTicks, MAX_FLIGHT_TICKS) && in(margin, MAX_MARGIN)
                && in(spreadPerBlock, 1) && in(rise, MAX_LENGTH) && in(drop, MAX_LENGTH);
    }

    private static boolean usable(Point3 start, Point3 end) {
        if (start == null || end == null || !start.within(WORLD_LIMIT) || !end.within(WORLD_LIMIT)) return false;
        double length = end.minus(start).length();
        return length >= MIN_LENGTH && length <= MAX_LENGTH;
    }

    // NaN fails both comparisons.
    private static boolean in(double value, double max) { return value >= 0 && value <= max; }

    // The guard reports this as INVALID_SHOT, so building a lane never throws in the game tick.
    private static ShotSegment unusable(Point3 start, Point3 end) {
        return new ShotSegment(start, end, Double.NaN, 0, 0, 0, 0);
    }
}
