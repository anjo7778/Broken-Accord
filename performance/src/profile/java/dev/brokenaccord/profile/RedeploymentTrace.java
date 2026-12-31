package dev.brokenaccord.profile;

import java.util.*;
import java.util.function.IntSupplier;

/** Server-thread evidence for one observation window. Never stores an entity or world. */
final class RedeploymentTrace {
    private static final int DELAY = 20;
    private static final Set<String> KEYS = Set.of("matchId", "battleTick", "sector", "lastAdvanceTick",
            "redeployDueTick", "rosterRestoredTick", "liveSoldiers");
    private final List<Map<String, Long>> transfers = new ArrayList<>();
    private final List<Long> emptyPollTicks = new ArrayList<>();
    private long match, start, tick, firstSector, sector, advance, due;
    private int emptyTicks, pendingPolls, confirmedPolls;
    private boolean waiting;
    private String problem;

    void begin(Map<String, Long> initial) {
        if (!initial.keySet().containsAll(KEYS)) {
            problem = "missing_counters";
            return;
        }
        match = initial.get("matchId");
        start = tick = initial.get("battleTick");
        firstSector = sector = initial.get("sector");
        advance = initial.get("lastAdvanceTick");
        due = initial.get("redeployDueTick");
        if (match <= 0 || start < 0 || sector < 1 || sector > 12 || initial.get("liveSoldiers") <= 0
                || (advance != 0 && (due > start || initial.get("rosterRestoredTick") != due)))
            problem = "unobserved_start";
    }

    boolean tracking() { return problem == null; }

    // worldPoll is the independent one-second count, or -1 when no poll was scheduled.
    // During a transfer observe every tick, including the exact restoration deadline.
    void observe(Map<String, Long> now, int worldPoll, IntSupplier worldCount) {
        if (problem != null) return;
        if (!now.keySet().containsAll(KEYS) || now.get("matchId") != match
                || now.get("battleTick") != tick + 1) {
            problem = "discontinuous_match";
            return;
        }
        tick++;
        if (worldPoll == 0) emptyPollTicks.add(tick);
        long current = now.get("sector"), restored = now.get("rosterRestoredTick");
        long live = now.get("liveSoldiers");
        if (current != sector) {
            if (waiting || current != sector + 1 || current > 12 || now.get("lastAdvanceTick") != tick
                    || now.get("redeployDueTick") != tick + DELAY) {
                problem = "invalid_advance";
                return;
            }
            sector = current;
            advance = tick;
            due = advance + DELAY;
            waiting = true;
            emptyTicks = pendingPolls = 0;
        }
        if (advance != now.get("lastAdvanceTick") || due != now.get("redeployDueTick")) {
            problem = "changed_deadline";
            return;
        }
        if (!waiting) {
            if (live <= 0 || worldPoll == 0 || restored != due) problem = "unexpected_roster";
            return;
        }
        int world = worldPoll >= 0 ? worldPoll : worldCount.getAsInt();
        if (tick < due) {
            if (restored != 0 || live != 0 || world != 0) {
                problem = "interrupted_gap";
                return;
            }
            emptyTicks++;
            if (worldPoll == 0) pendingPolls++;
            return;
        }
        if (tick != due || restored != due || live < 2 || world != live || emptyTicks != DELAY) {
            problem = "unproven_restoration";
            return;
        }
        transfers.add(Map.of("matchId", match, "from", sector - 1, "to", sector,
                "advance", advance, "due", due, "restored", restored, "emptyTicks", (long)emptyTicks,
                "polls", (long)pendingPolls, "live", live, "world", (long)world));
        confirmedPolls += pendingPolls;
        waiting = false;
    }

    void report(Map<String, Object> out, int rawEmptyPolls) {
        String status = problem != null ? problem : waiting ? "unfinished_gap" : "verified";
        out.put("rosterTrace", status);
        out.put("redeploymentPolls", confirmedPolls);
        out.put("unexpectedEmptyPolls", rawEmptyPolls - confirmedPolls);
        out.put("emptyPollTicks", emptyPollTicks);
        out.put("redeployments", transfers);
        out.put("rosterMatchId", match);
        out.put("startBattleTick", start);
        out.put("endBattleTick", tick);
        out.put("startSector", firstSector);
        out.put("endSector", sector);
    }
}
