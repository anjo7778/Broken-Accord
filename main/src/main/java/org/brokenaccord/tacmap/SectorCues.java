package org.brokenaccord.tacmap;

import java.util.Optional;

/**
 * Announces each front change once. Feed it only real objectives from ACTIVE views on
 * the render thread. Call reset on setup, result, world change and HUD clear. A view
 * that is briefly unavailable needs no call and keeps the current round.
 */
public final class SectorCues {
    /** Matches the existing HUD's new-objective highlight. */
    public static final long DURATION_MILLIS = 5_000;
    static final long SETTLE_MILLIS = 600;
    static final long FADE_MILLIS = 500;

    /** One-based sector numbers. */
    public record Cue(int from, int to, int count, long startedMillis) {}

    /**
     * Ring scale shrinks once to 1. Opacity stays at 1 until a short fade. With reduced
     * motion both remain at 1 and the cue simply disappears at the end. Nothing flashes.
     */
    public record Frame(Cue cue, double scale, double opacity) {}

    private int sector;
    private int count;
    private Cue cue;
    private boolean regrouping;

    /** Returns a cue only on the observation that changes the front. Use it for sound or narration. */
    public Optional<Cue> observe(int currentSector, int sectorCount, boolean inside, long nowMillis) {
        if (currentSector < 1 || currentSector > sectorCount) return Optional.empty();
        // The front never moves back. An earlier sector or another plan means a new round
        // whose setup view was missed between polls.
        if (currentSector < sector || sectorCount != count) reset();
        Optional<Cue> fired = Optional.empty();
        if (sector != 0 && currentSector != sector) {
            cue = new Cue(sector, currentSector, sectorCount, nowMillis);
            regrouping = true;
            fired = Optional.of(cue);
        }
        sector = currentSector;
        count = sectorCount;
        // Arrival ends the guidance for this sector, even if the player leaves again.
        if (inside) regrouping = false;
        return fired;
    }

    /** True after a front change until the player first reaches the new sector. */
    public boolean regrouping() { return regrouping; }

    /** Reduced motion is read per frame so changing the option applies immediately. */
    public Optional<Frame> frame(long nowMillis, boolean reducedMotion) {
        if (cue == null) return Optional.empty();
        long elapsed = Math.max(0, nowMillis - cue.startedMillis());
        if (elapsed >= DURATION_MILLIS) return Optional.empty();
        if (reducedMotion) return Optional.of(new Frame(cue, 1, 1));
        double remaining = 1 - Math.min(1, elapsed / (double) SETTLE_MILLIS);
        double opacity = Math.min(1, (DURATION_MILLIS - elapsed) / (double) FADE_MILLIS);
        return Optional.of(new Frame(cue, 1 + 1.5 * remaining * remaining * remaining, opacity));
    }

    /** Forgets the round, so a replay starts silently and can announce every sector again. */
    public void reset() {
        sector = 0;
        count = 0;
        cue = null;
        regrouping = false;
    }
}
