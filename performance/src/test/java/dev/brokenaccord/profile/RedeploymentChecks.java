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
            trace.begin(tick(98), () -> 16);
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
            trace.closeWindow();
            trace.report(out, polls);
            if (scenario.equals("ok") != "verified".equals(out.get("rosterTrace")))
                throw new AssertionError(scenario + " " + out);
            if (scenario.equals("ok") && (!List.of(107L).equals(out.get("emptyPollTicks"))
                    || !Integer.valueOf(1).equals(out.get("redeploymentPolls"))
                    || !Integer.valueOf(0).equals(out.get("unexpectedEmptyPolls"))))
                throw new AssertionError("Empty poll accounting " + out);
        }
        for (int end : List.of(100, 101, 119, 120)) {
            boundary(end, "ok");
            if (end < 120) {
                for (String fault : List.of("late", "world", "foreign", "unfinished", "early"))
                    boundary(end, fault);
            }
        }
        retainFault();
        System.out.println("PASS redeployment timing, identity, continuity and world recovery");
        System.out.println("PASS frozen timing boundary and first roster fault");
    }

    private static void boundary(int end, String scenario) {
        var trace = new RedeploymentTrace();
        trace.begin(tick(98), () -> 16);
        for (int t = 99; t <= end; t++) {
            var step = tick(t);
            trace.observe(step, t == 100 ? 0 : -1, () -> step.get("liveSoldiers").intValue());
        }
        trace.closeWindow();
        int last = end;
        while (trace.needsRecovery() && !scenario.equals("unfinished")) {
            if (++last > 120) throw new AssertionError("Follow-up exceeded deadline");
            var step = tick(last);
            if (scenario.equals("late") && last == 120) step.put("rosterRestoredTick", 0L);
            if (scenario.equals("foreign")) step.put("matchId", 99L);
            int world = last == 120 ? 16 : 0;
            if (scenario.equals("world") && last == 120) world = 5;
            if (scenario.equals("early")) world = last == 120 ? 0 : 1;
            int observed = world;
            trace.observe(step, -1, () -> observed);
        }
        var out = new HashMap<String, Object>();
        trace.report(out, 1);
        if (scenario.equals("ok") != "verified".equals(out.get("rosterTrace"))
                || !Long.valueOf(end).equals(out.get("endBattleTick"))
                || !Long.valueOf(last).equals(out.get("rosterObservedThroughTick"))
                || !Long.valueOf(last-end).equals(out.get("postWindowTicks"))
                || (end < 120) != out.containsKey("rosterBoundary")
                || !List.of(100L).equals(out.get("emptyPollTicks"))
                || !Integer.valueOf(scenario.equals("ok") ? 1 : 0).equals(out.get("redeploymentPolls")))
            throw new AssertionError("Boundary " + scenario + " " + out);
    }

    private static void retainFault() {
        var trace = new RedeploymentTrace();
        trace.begin(tick(97), () -> 16);
        var loss = tick(98);
        loss.put("liveSoldiers", 0L);
        loss.put("unprocessedDeaths", 1L);
        loss.put("pendingReplacements", 15L);
        loss.put("lastReplacementTick", 174L);
        loss.put("spawnRetries", 0L);
        loss.put("soldierDeaths", 42L);
        loss.put("nextReplacementTick", 135L);
        trace.observe(loss, -1, () -> 0);
        trace.observe(tick(99), 0, () -> 0);
        trace.observe(tick(100), 0, () -> 0);
        trace.closeWindow();
        var out = new HashMap<String, Object>();
        trace.report(out, 2);
        if (!"unexpected_roster".equals(out.get("rosterTrace"))
                || !List.of(99L, 100L).equals(out.get("emptyPollTicks"))
                || !Integer.valueOf(2).equals(out.get("unexpectedEmptyPolls"))
                || !(out.get("firstRosterFault") instanceof Map<?, ?> fault)
                || !Long.valueOf(98).equals(fault.get("battleTick"))
                || !Long.valueOf(1).equals(fault.get("unprocessedDeaths"))
                || !Long.valueOf(15).equals(fault.get("pendingReplacements"))
                || !Long.valueOf(135).equals(fault.get("nextReplacementTick"))
                || !Long.valueOf(174).equals(fault.get("lastReplacementTick"))
                || !Long.valueOf(0).equals(fault.get("spawnRetries"))
                || !Long.valueOf(42).equals(fault.get("soldierDeaths"))
                || !Long.valueOf(0).equals(fault.get("world"))
                || !Long.valueOf(0).equals(fault.get("pollScheduled")))
            throw new AssertionError("Fault context " + out);
    }
}
