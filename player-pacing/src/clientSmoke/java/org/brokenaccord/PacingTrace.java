package org.brokenaccord;

import java.util.EnumMap;
import java.util.Locale;

/** One match. Only the first life and its immediate replacement are eligible. Times are JVM nanos. */
final class PacingTrace {
    enum Mark {
        DEPLOY, INITIAL_INPUT, INITIAL_CONTROL, THREAT, DAMAGE, DEATH,
        SCREEN, CLICK, RESPAWN, PLACEMENT, INPUT, CONTROL, RETURN_FIRE, RETURN_DAMAGE, REENGAGED,
        SECOND_DEATH, FRESH_VIEW, GUIDANCE, STRAFE, EXIT_COVER, TRIGGER, PLAYER_SHOT, ROUND_SPENT
    }

    private final EnumMap<Mark, Long> times = new EnumMap<>(Mark.class);
    static final long GUIDANCE_LIMIT_NS = 5_000_000_000L;
    private boolean clear, earlyDamage, credited;

    synchronized boolean mark(Mark key, long time) {
        return times.putIfAbsent(key, time) == null;
    }

    synchronized boolean seen(Mark key) { return times.containsKey(key); }
    synchronized void placementClear(boolean value) { clear = value; }
    synchronized void earlyDamage() { earlyDamage = true; }
    synchronized void creditedDeath() { credited = true; }

    synchronized boolean guidanceExpired(long now) {
        Long control = times.get(Mark.CONTROL);
        return control != null && now - control >= GUIDANCE_LIMIT_NS;
    }

    // Keep the UI evidence independent of the original incoming-fire and movement result.
    synchronized boolean guidanceReady() {
        return ordered(Mark.RESPAWN, Mark.PLACEMENT, Mark.FRESH_VIEW, Mark.GUIDANCE)
                && ordered(Mark.PLACEMENT, Mark.CONTROL, Mark.GUIDANCE)
                && !guidanceExpired(times.get(Mark.GUIDANCE))
                && !ordered(Mark.SECOND_DEATH, Mark.GUIDANCE);
    }

    private String fireBeforeGuidance() {
        if (!guidanceReady()) return "NA";
        return Boolean.toString(ordered(Mark.RETURN_FIRE, Mark.GUIDANCE));
    }

    // Preserve the historic incoming-fire clock even if a later player reply fails.
    synchronized boolean replyReady(boolean covered) {
        return guidanceReady() && status().equals("OBSERVED")
                && ordered(Mark.GUIDANCE, Mark.TRIGGER, Mark.PLAYER_SHOT, Mark.ROUND_SPENT)
                && ordered(Mark.REENGAGED, Mark.TRIGGER)
                && !ordered(Mark.SECOND_DEATH, Mark.ROUND_SPENT)
                && (covered ? ordered(Mark.GUIDANCE, Mark.STRAFE, Mark.EXIT_COVER, Mark.TRIGGER)
                        && !ordered(Mark.RETURN_FIRE, Mark.STRAFE) && !ordered(Mark.RETURN_DAMAGE, Mark.STRAFE)
                        : !seen(Mark.STRAFE) && !seen(Mark.EXIT_COVER));
    }

    synchronized String replyIntervals() {
        return "guidanceStrafeMs=" + millis(Mark.GUIDANCE, Mark.STRAFE)
                + " strafeExitMs=" + millis(Mark.STRAFE, Mark.EXIT_COVER)
                + " exitFireMs=" + millis(Mark.EXIT_COVER, Mark.RETURN_FIRE)
                + " fireTriggerMs=" + millis(Mark.RETURN_FIRE, Mark.TRIGGER)
                + " triggerShotMs=" + millis(Mark.TRIGGER, Mark.PLAYER_SHOT)
                + " fireReplyMs=" + millis(Mark.RETURN_FIRE, Mark.PLAYER_SHOT)
                + " deathReplyMs=" + millis(Mark.DEATH, Mark.PLAYER_SHOT);
    }

    private boolean ordered(Mark... sequence) {
        Long last = null;
        for (Mark mark : sequence) {
            Long now = times.get(mark);
            if (now == null || last != null && now - last < 0) return false;
            last = now;
        }
        return true;
    }

    private String millis(Mark from, Mark to) {
        if (!ordered(from, to)) return "NA";
        return String.format(Locale.ROOT, "%.3f", (times.get(to) - times.get(from)) / 1_000_000.0);
    }

    synchronized String status() {
        if (!seen(Mark.DEPLOY)) return "NO_DEPLOY";
        if (!seen(Mark.DEATH)) return "NO_DEATH";
        if (!credited) return "UNATTRIBUTED_DEATH";
        if (!ordered(Mark.DEPLOY, Mark.DEATH, Mark.SCREEN, Mark.CLICK, Mark.RESPAWN, Mark.PLACEMENT))
            return "INCOMPLETE_RESPAWN";
        if (seen(Mark.SECOND_DEATH) && !ordered(Mark.REENGAGED, Mark.SECOND_DEATH)) return "DIED_AGAIN";
        if (!ordered(Mark.PLACEMENT, Mark.INPUT, Mark.CONTROL)) return "NO_CONTROL";
        if (!clear || earlyDamage || ordered(Mark.RETURN_DAMAGE, Mark.CONTROL)
                || ordered(Mark.RETURN_FIRE, Mark.CONTROL)) return "UNSAFE";
        if (!ordered(Mark.CONTROL, Mark.RETURN_FIRE, Mark.REENGAGED))
            return "NO_REENGAGEMENT";
        if (!ordered(Mark.DEPLOY, Mark.THREAT, Mark.DEATH)) return "NO_FIRST_THREAT";
        if (!ordered(Mark.DEPLOY, Mark.DAMAGE, Mark.DEATH)) return "NO_FIRST_DAMAGE";
        if (!ordered(Mark.DEPLOY, Mark.INITIAL_INPUT, Mark.INITIAL_CONTROL, Mark.DEATH))
            return "NO_INITIAL_CONTROL";
        return "OBSERVED";
    }

    private String until(Mark key, long end) {
        Long start = times.get(key);
        return start == null || end - start < 0 ? "NA"
                : String.format(Locale.ROOT, "%.3f", (end - start) / 1_000_000.0);
    }

    synchronized String elapsed(long end) {
        return "deployEndMs=" + until(Mark.DEPLOY, end) + " deathEndMs=" + until(Mark.DEATH, end);
    }

    synchronized String intervals() {
        return "status=" + status() + " deployThreatMs=" + millis(Mark.DEPLOY, Mark.THREAT)
                + " deployDamageMs=" + millis(Mark.DEPLOY, Mark.DAMAGE)
                + " deployControlMs=" + millis(Mark.DEPLOY, Mark.INITIAL_CONTROL)
                + " deathScreenMs=" + millis(Mark.DEATH, Mark.SCREEN)
                + " deathClickMs=" + millis(Mark.DEATH, Mark.CLICK)
                + " clickRespawnMs=" + millis(Mark.CLICK, Mark.RESPAWN)
                + " deathRespawnMs=" + millis(Mark.DEATH, Mark.RESPAWN)
                + " deathPlacementMs=" + millis(Mark.DEATH, Mark.PLACEMENT)
                + " deathControlMs=" + millis(Mark.DEATH, Mark.CONTROL)
                + " placementControlMs=" + millis(Mark.PLACEMENT, Mark.CONTROL)
                + " placementFireMs=" + millis(Mark.PLACEMENT, Mark.RETURN_FIRE)
                + " placementDamageMs=" + millis(Mark.PLACEMENT, Mark.RETURN_DAMAGE)
                + " placementViewMs=" + millis(Mark.PLACEMENT, Mark.FRESH_VIEW)
                + " controlViewMs=" + millis(Mark.CONTROL, Mark.FRESH_VIEW)
                + " viewBeforeControl=" + (ordered(Mark.PLACEMENT, Mark.FRESH_VIEW) && seen(Mark.CONTROL)
                        ? Boolean.toString(ordered(Mark.FRESH_VIEW, Mark.CONTROL)) : "NA")
                + " viewGuidanceMs=" + millis(Mark.FRESH_VIEW, Mark.GUIDANCE)
                + " controlGuidanceMs=" + millis(Mark.CONTROL, Mark.GUIDANCE)
                + " fireBeforeGuidance=" + fireBeforeGuidance()
                + " controlCombatMs=" + millis(Mark.CONTROL, Mark.REENGAGED)
                + " deathCombatMs=" + millis(Mark.DEATH, Mark.REENGAGED)
                + " safeReturnMs=" + ("OBSERVED".equals(status()) ? millis(Mark.DEATH, Mark.REENGAGED) : "NA");
    }
}
