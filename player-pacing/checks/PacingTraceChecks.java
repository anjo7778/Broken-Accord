package org.brokenaccord;

import static org.brokenaccord.PacingTrace.Mark.*;

/** Hosted trace arithmetic regressions. These never stand in for the two live client jobs. */
public final class PacingTraceChecks {
    private static final long MS = 1_000_000;
    private static final long OFFSET = -23_000 * MS;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Pacing trace regression");
    }

    private static PacingTrace life(boolean credited) {
        var trace = new PacingTrace();
        trace.mark(DEPLOY, OFFSET);
        trace.mark(INITIAL_INPUT, OFFSET + 50 * MS);
        trace.mark(INITIAL_CONTROL, OFFSET + 100 * MS);
        trace.mark(THREAT, OFFSET + 800 * MS);
        trace.mark(DAMAGE, OFFSET + 900 * MS);
        if (credited) trace.creditedDeath();
        trace.mark(DEATH, OFFSET + 1100 * MS);
        return trace;
    }

    private static PacingTrace returned() {
        var trace = life(true);
        trace.mark(SCREEN, OFFSET + 1120 * MS);
        trace.mark(CLICK, OFFSET + 2120 * MS);
        trace.mark(RESPAWN, OFFSET + 2175 * MS);
        trace.mark(PLACEMENT, OFFSET + 2190 * MS);
        trace.placementClear(true);
        trace.mark(INPUT, OFFSET + 2250 * MS);
        trace.mark(CONTROL, OFFSET + 2340 * MS);
        return trace;
    }

    private static void contact(PacingTrace trace) {
        trace.mark(RETURN_FIRE, OFFSET + 2500 * MS);
        trace.mark(REENGAGED, OFFSET + 2500 * MS);
    }

    private static void incomplete(PacingTrace trace, String expected) {
        check(trace.status().equals(expected) && trace.intervals().contains("safeReturnMs=NA"));
    }

    private static void guidanceChecks() {
        var fast = returned();
        fast.mark(FRESH_VIEW, OFFSET + 2260 * MS);
        fast.mark(GUIDANCE, OFFSET + 2400 * MS);
        contact(fast);
        check(fast.guidanceReady() && fast.intervals().contains("viewBeforeControl=true")
                && fast.intervals().contains("controlViewMs=NA")
                && fast.intervals().contains("fireBeforeGuidance=false")
                && fast.intervals().contains("placementViewMs=70.000")
                && fast.intervals().contains("controlGuidanceMs=60.000"));
        var delayed = returned();
        contact(delayed);
        check(!delayed.guidanceReady() && delayed.intervals().contains("controlGuidanceMs=NA"));
        delayed.mark(FRESH_VIEW, OFFSET + 2610 * MS);
        check(!delayed.guidanceReady());
        delayed.mark(GUIDANCE, OFFSET + 2690 * MS);
        check(delayed.guidanceReady() && delayed.intervals().contains("viewBeforeControl=false")
                && delayed.intervals().contains("controlViewMs=270.000")
                && delayed.intervals().contains("fireBeforeGuidance=true")
                && delayed.intervals().contains("controlGuidanceMs=350.000")
                && delayed.intervals().contains("deathCombatMs=1400.000"));
        var stale = returned();
        stale.mark(FRESH_VIEW, OFFSET + 2170 * MS);
        stale.mark(GUIDANCE, OFFSET + 2460 * MS);
        check(!stale.guidanceReady());
        var reversed = returned();
        reversed.mark(FRESH_VIEW, OFFSET + 2450 * MS);
        reversed.mark(GUIDANCE, OFFSET + 2400 * MS);
        check(!reversed.guidanceReady());
        var expired = returned();
        contact(expired);
        expired.mark(FRESH_VIEW, OFFSET + 2440 * MS);
        long limit = OFFSET + 2340 * MS + PacingTrace.GUIDANCE_LIMIT_NS;
        check(!expired.guidanceExpired(limit - 1) && expired.guidanceExpired(limit));
        expired.mark(GUIDANCE, limit);
        check(!expired.guidanceReady() && expired.status().equals("OBSERVED"));
        var lost = returned();
        contact(lost);
        lost.mark(FRESH_VIEW, OFFSET + 2450 * MS);
        lost.mark(SECOND_DEATH, OFFSET + 2510 * MS);
        lost.mark(GUIDANCE, OFFSET + 2520 * MS);
        check(!lost.guidanceReady());
    }

    private static PacingTrace reply(boolean covered) {
        var trace = returned();
        trace.mark(FRESH_VIEW, OFFSET + 2350 * MS);
        trace.mark(GUIDANCE, OFFSET + 2400 * MS);
        if (covered) {
            trace.mark(STRAFE, OFFSET + 2420 * MS);
            trace.mark(EXIT_COVER, OFFSET + 2490 * MS);
        }
        contact(trace);
        trace.mark(TRIGGER, OFFSET + 2520 * MS);
        return trace;
    }

    private static void replyChecks() {
        for (boolean cover : new boolean[]{false, true}) {
            var t = reply(cover);
            check(!t.replyReady(cover) && t.replyIntervals().contains("deathReplyMs=NA"));
            t.mark(PLAYER_SHOT, OFFSET + 2560 * MS);
            check(!t.replyReady(cover));
            t.mark(ROUND_SPENT, OFFSET + 2580 * MS);
            check(t.replyReady(cover) && !t.replyReady(!cover));
            check(t.replyIntervals().contains("fireReplyMs=60.000")
                    && t.replyIntervals().contains("deathReplyMs=1460.000")
                    && t.intervals().contains("deathCombatMs=1400.000"));
            t.mark(SECOND_DEATH, OFFSET + 2550 * MS);
            check(!t.replyReady(cover));
        }
        var early = reply(true);
        early.mark(RETURN_DAMAGE, OFFSET + 2410 * MS);
        early.mark(PLAYER_SHOT, OFFSET + 2560 * MS);
        early.mark(ROUND_SPENT, OFFSET + 2580 * MS);
        check(!early.replyReady(true) && early.status().equals("OBSERVED"));
        var reversed = reply(false);
        reversed.mark(PLAYER_SHOT, OFFSET + 2510 * MS);
        reversed.mark(ROUND_SPENT, OFFSET + 2580 * MS);
        check(!reversed.replyReady(false));
    }

    public static void main(String[] args) {
        check("true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT")));
        var trace = returned();
        incomplete(trace, "NO_REENGAGEMENT");
        contact(trace);
        check(!trace.mark(DAMAGE, OFFSET + 901 * MS));
        check(!trace.mark(THREAT, OFFSET + 1000 * MS));
        String values = trace.intervals();
        for (String item : new String[]{"status=OBSERVED", "deployThreatMs=800.000", "deployDamageMs=900.000",
                "deathClickMs=1020.000", "deathRespawnMs=1075.000", "deathPlacementMs=1090.000",
                "deathControlMs=1240.000", "controlCombatMs=160.000", "safeReturnMs=1400.000"})
            check(values.contains(item));
        var empty = new PacingTrace();
        incomplete(empty, "NO_DEPLOY");
        empty.mark(DEPLOY, OFFSET);
        incomplete(empty, "NO_DEATH");
        incomplete(life(false), "UNATTRIBUTED_DEATH");
        incomplete(life(true), "INCOMPLETE_RESPAWN");
        var blocked = returned();
        blocked.placementClear(false);
        contact(blocked);
        incomplete(blocked, "UNSAFE");
        var early = returned();
        early.mark(RETURN_FIRE, OFFSET + 2299 * MS);
        contact(early);
        incomplete(early, "UNSAFE");
        var hurt = returned();
        hurt.earlyDamage();
        contact(hurt);
        incomplete(hurt, "UNSAFE");
        var dead = returned();
        dead.mark(SECOND_DEATH, OFFSET + 2400 * MS);
        contact(dead);
        incomplete(dead, "DIED_AGAIN");
        var wrong = life(true);
        wrong.mark(SCREEN, OFFSET + 1300 * MS);
        wrong.mark(CLICK, OFFSET + 1350 * MS);
        wrong.mark(RESPAWN, OFFSET + 1349 * MS);
        wrong.mark(PLACEMENT, OFFSET + 1450 * MS);
        incomplete(wrong, "INCOMPLETE_RESPAWN");
        check(wrong.intervals().contains("clickRespawnMs=NA"));
        guidanceChecks();
        replyChecks();
        System.out.println("BA_PACING_TRACE_CHECKS PASS");
    }
}
