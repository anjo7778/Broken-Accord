package dev.brokenaccord.performance;

import static dev.brokenaccord.performance.BattleSoundBudget.*;

/** Standalone fixture for the hosted presentation trial. No game classes needed. */
public final class BattleSoundChecks {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Audio budget invariant failed");
    }

    private static void sourceCallbacks() {
        var probe = new StartProbe();
        var first = new String("gun");
        var equalButUnrelated = new String("gun");
        probe.admit(first);
        probe.started(equalButUnrelated);
        check(probe.confirmed() == 0);
        probe.started(first);
        probe.started(first);
        check(probe.tracked() == 1 && probe.confirmed() == 1 && probe.overwritten() == 0);
        var burst = new Object[513];
        for (int i = 0; i < burst.length; i++) probe.admit(burst[i] = new Object());
        check(probe.overwritten() > 0);
        for (Object cue : burst) probe.started(cue);
        check(probe.confirmed() + probe.overwritten() == probe.tracked());
        var nextMatch = new StartProbe();
        nextMatch.started(first);
        check(nextMatch.confirmed() == 0);
    }

    public static void main(String[] args) {
        sourceCallbacks();
        long t = -500_000_000L;
        var b = new BattleSoundBudget(t);
        check(b.allow(GUN, 32, 0, 0, t));
        for (int i = 0; i < 512; i++) check(!b.allow(GUN, 36, 0, 0, t));
        check(b.allow(GUN, -36, 0, 0, t));
        check(b.allow(GUN, 0, 0, 36, t));
        check(!b.allow(GUN, 0, 0, -36, t));
        check(b.allow(GUN, 12, 0, 0, t));
        check(b.allow(GUN, 30, 0, 0, t));
        check(b.allow(BODY, 36, 0, 0, t));
        check(b.allow(FOOT, 36, 0, 0, t));
        check(b.allow(IMPACT, 36, 0, 0, t));
        check(!b.allow(GUN, 32, 0, 0, t + 160_000_000L));
        check(b.allow(GUN, 32, 0, 0, t + 170_000_000L));
        check(b.allow(GUN, 32, 0, 0, t + 4_000_000_000L));
        check(!b.allow(GUN, 32, 0, 0, t + 4_000_000_001L));
        check(b.played[2] == 5 && b.requested[2] == 520);
        var fresh = new BattleSoundBudget(t);
        for (int i = 0; i < 512; i++) fresh.observeUnfiltered(GUN, 32, 0, 0);
        check(fresh.requested[2] == 512 && fresh.played[2] == 512);
        check(fresh.allow(GUN, 32, 0, 0, t));
        check(fresh.played[2] == 513);
        System.out.println("BA_SOUND_BUDGET PASS");
    }
}
