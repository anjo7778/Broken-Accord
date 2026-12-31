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
        System.out.println("BA_PACING_TRACE_CHECKS PASS");
    }
}
