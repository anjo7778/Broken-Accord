package dev.brokenaccord.profile;

import java.util.*;

public final class RedeploymentChecks {
    private static Map<String, Long> tick(long t) {
        return new HashMap<>(Map.of("matchId", 13L, "battleTick", t, "sector", t < 100 ? 1L : 2L,
                "lastAdvanceTick", t < 100 ? 0L : 100L, "redeployDueTick", t < 100 ? 0L : 120L,
                "rosterRestoredTick", t < 120 ? 0L : 120L,
                "liveSoldiers", t >= 100 && t < 120 ? 0L : 16L));
    }

    private static Map<String, Long> warmTick(int t, int advance) {
        var now = tick(t);
        now.put("botsPerSide", 8L);
        now.put("spawnRetries", 0L);
        boolean moved = advance > 0 && t >= advance;
        now.put("sector", moved ? 2L : 1L);
        now.put("lastAdvanceTick", moved ? (long)advance : 0L);
        now.put("redeployDueTick", moved ? advance + 20L : 0L);
        now.put("rosterRestoredTick", moved && t >= advance + 20 ? advance + 20L : 0L);
        now.put("liveSoldiers", moved && t < advance + 20 ? 0L : 16L);
        return now;
    }

    private static void warmup(int advance, String scenario) {
        var gate = new RedeploymentTrace.Warmup(warmTick(0, advance));
        int start = advance == 200 ? 220 : 200;
        try {
            for (int t = 199; t <= start; t++) {
                var now = warmTick(t, advance);
                if (t == 200 && scenario.equals("empty")) now.put("liveSoldiers", 0L);
                if (t == 200 && scenario.equals("skipped")) now.put("sector", 3L);
                if (t == 200 && scenario.equals("missing")) now.remove("rosterRestoredTick");
                if (t == 201 && scenario.equals("foreign")) now.put("matchId", 17L);
                if (t == 205 && scenario.equals("early")) now.put("liveSoldiers", 16L);
                if (t == 210 && scenario.equals("deadline")) now.put("redeployDueTick", 225L);
                if (t == 215 && scenario.equals("clock")) now.put("battleTick", 214L);
                if (t == 220 && scenario.equals("retry")) now.put("spawnRetries", 1L);
                if (t == 220 && scenario.equals("stalled")) now.put("liveSoldiers", 0L);
                if (t == 220 && scenario.equals("late")) now.put("rosterRestoredTick", 221L);
                int world = now.get("liveSoldiers").intValue();
                if (t == 202 && scenario.equals("occupied")) world = 1;
                if (t == 220 && scenario.equals("mismatch")) world = 15;
                var proof = gate.observe(now, world);
                if (t != start && proof != null) throw new AssertionError("Premature profile");
                if (t == start && (proof == null || proof.get("start") != start
                        || proof.get("waitTicks") != start - 200 || proof.get("world") != 16))
                    throw new AssertionError("Incorrect warmup " + proof);
            }
        } catch (IllegalStateException rejected) {
            if (scenario.equals("ok")) throw rejected;
            return;
        }
        if (!scenario.equals("ok")) throw new AssertionError("Accepted warmup " + scenario);
    }

    public static void run() {
        for (int advance : new int[] {0, 160, 180, 200}) warmup(advance, "ok");
        warmup(0, "empty");
        for (String fault : List.of("skipped", "missing", "foreign", "early", "deadline", "clock", "retry",
                "stalled", "late", "occupied", "mismatch")) warmup(200, fault);
        System.out.println("PASS spectator warmup and bounded transfer restoration");
        for (String scenario : List.of("ok", "missing", "skip", "repeat", "late", "interrupted", "foreign",
                "outside", "unfinished", "world_empty", "wrong_count")) {
            var trace = new RedeploymentTrace(false);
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
        for (String scenario : List.of("ok", "full", "retry", "missing", "slot", "deadline",
                "clock", "early", "late", "foreign", "advance", "incomplete", "world", "deaths"))
            casualty(scenario);
        System.out.println("PASS casualty-only slot and world recovery");
        System.out.println("PASS redeployment timing, identity, continuity and world recovery");
        System.out.println("PASS frozen timing boundary and first roster fault");
    }

    private static void boundary(int end, String scenario) {
        var trace = new RedeploymentTrace(false);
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

    private static void casualty(String scenario) {
        var trace = new RedeploymentTrace(!scenario.equals("full"));
        trace.begin(tick(82), () -> 16);
        // Two deaths await processing until 85. One previously pending bot returns at 90.
        for (int t = 83; t <= 90; t++) {
            if (t == 90 && scenario.equals("incomplete")) break;
            var now = tick(t);
            now.put("botsPerSide", 8L);
            now.put("liveSoldiers", t < 90 ? 0L : 1L);
            now.put("unprocessedDeaths", t < 85 ? 2L : 0L);
            now.put("pendingReplacements", t < 85 ? 14L : t < 90 ? 16L : 15L);
            now.put("soldierDeaths", t < 85 ? 38L : 40L);
            now.put("spawnRetries", 0L);
            now.put("nextReplacementTick", t < 90 ? 90L : 105L);
            now.put("lastReplacementTick", t < 85 ? 200L : 225L);
            if (t == 86) {
                switch (scenario) {
                    case "retry" -> now.put("spawnRetries", 1L);
                    case "slot" -> now.put("pendingReplacements", 15L);
                    case "missing" -> now.remove("lastReplacementTick");
                    case "clock" -> now.put("battleTick", 87L);
                    case "deadline" -> now.put("nextReplacementTick", 95L);
                    case "foreign" -> now.put("matchId", 17L);
                    case "deaths" -> now.put("soldierDeaths", 41L);
                    case "advance" -> now.put("sector", 2L);
                    case "early" -> now.put("liveSoldiers", 1L);
                }
            }
            if (scenario.equals("late") && t == 90) now.put("liveSoldiers", 0L);
            int world = scenario.equals("world") && t == 84 ? 2 : now.get("liveSoldiers").intValue();
            trace.observe(now, t == 87 ? 0 : -1, () -> world);
        }
        trace.closeWindow();
        var result = new HashMap<String, Object>();
        trace.report(result, 1);
        boolean ok = scenario.equals("ok");
        if (ok != "verified".equals(result.get("rosterTrace"))
                || !Integer.valueOf(ok ? 1 : 0).equals(result.get("casualtyPolls"))
                || !Integer.valueOf(ok ? 0 : 1).equals(result.get("unexpectedEmptyPolls"))
                || !List.of(87L).equals(result.get("emptyPollTicks")))
            throw new AssertionError("Casualty " + scenario + " " + result);
    }

    private static void retainFault() {
        var trace = new RedeploymentTrace(false);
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
