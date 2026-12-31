package dev.brokenaccord.profile;

import java.util.*;

public final class RedeploymentChecks {
    private static Map<String, Long> tick(long t) {
        return new HashMap<>(Map.of("matchId", 13L, "battleTick", t, "sector", t < 100 ? 1L : 2L,
                "lastAdvanceTick", t < 100 ? 0L : 100L, "redeployDueTick", t < 100 ? 0L : 120L,
                "rosterRestoredTick", t < 120 ? 0L : 120L,
                "liveSoldiers", t >= 100 && t < 120 ? 0L : 16L));
    }

    public static void run() {
        for (String scenario : List.of("ok", "missing", "skip", "repeat", "late", "interrupted", "foreign",
                "outside", "unfinished", "world_empty", "wrong_count")) {
            var trace = new RedeploymentTrace();
            trace.begin(tick(98));
            int polls = 0;
            for (int t = 99; t <= 122; t++) {
                if (t == 120 && scenario.equals("unfinished")) break;
                var step = tick(t);
                int world = step.get("liveSoldiers").intValue();
                if (scenario.equals("missing") && t == 100) step.remove("lastAdvanceTick");
                if (scenario.equals("skip") && t == 100) step.put("sector", 3L);
                if (scenario.equals("repeat") && t == 110) step.put("lastAdvanceTick", 110L);
                if (scenario.equals("foreign") && t == 111) step.put("matchId", 99L);
                if (scenario.equals("interrupted") && t == 106) world = 1;
                if (scenario.equals("late") && t == 120) step.put("rosterRestoredTick", 0L);
                if (scenario.equals("world_empty") && t == 120) world = 0;
                if (scenario.equals("wrong_count") && t == 120) world = 12;
                if (scenario.equals("outside") && t == 121) world = 0;
                int poll = t == 107 || t == 121 ? world : -1;
                if (poll == 0) polls++;
                int observed = world;
                trace.observe(step, poll, () -> observed);
            }
            var out = new HashMap<String, Object>();
            trace.report(out, polls);
            if (scenario.equals("ok") != "verified".equals(out.get("rosterTrace")))
                throw new AssertionError(scenario + " " + out);
            if (scenario.equals("ok") && (!List.of(107L).equals(out.get("emptyPollTicks"))
                    || !Integer.valueOf(1).equals(out.get("redeploymentPolls"))
                    || !Integer.valueOf(0).equals(out.get("unexpectedEmptyPolls"))))
                throw new AssertionError("Empty poll accounting " + out);
        }
        System.out.println("PASS redeployment timing, identity, continuity and world recovery");
    }
}
