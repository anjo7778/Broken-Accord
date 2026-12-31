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
    private final Map<String, Long> fault = new LinkedHashMap<>();
    private long match, start, tick, firstSector, sector, advance, due;
    private long measuredEnd = -1, measuredSector;
    private Map<String, Long> boundary;
    private int emptyTicks, pendingPolls, confirmedPolls, gapWorld;
    private long gapLive, gapRestored;
    private boolean waiting;
    private String problem;

    void begin(Map<String, Long> initial, IntSupplier worldCount) {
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
                || (advance != 0 && (due > start || initial.get("rosterRestoredTick") != due))) {
            problem = "unobserved_start";
            recordFault(initial, -1, worldCount.getAsInt());
        }
    }

    // Only a witnessed transfer already in progress can require extra observations.
    void closeWindow() {
        if (measuredEnd >= 0) throw new IllegalStateException("Window already closed");
        measuredEnd = tick;
        measuredSector = sector;
        if (needsRecovery()) {
            // The last observed tick passed both zero-count checks in observe().
            boundary = Map.of("advance", advance, "due", due, "tick", tick,
                    "live", gapLive, "world", (long)gapWorld, "restored", gapRestored);
        }
    }

    Map<String, Long> boundary() { return boundary; }

    boolean needsRecovery() {
        return measuredEnd >= 0 && problem == null && waiting && tick < due;
    }

    // worldPoll is the independent one-second count, or -1 when no poll was scheduled.
    void observe(Map<String, Long> now, int worldPoll, IntSupplier worldCount) {
        if (measuredEnd >= 0 && (!needsRecovery() || worldPoll != -1))
            throw new IllegalStateException("Outside pending recovery");
        tick++;
        // Keep raw poll times even after a fault. They never earn credit after failure.
        if (worldPoll == 0) emptyPollTicks.add(now.getOrDefault("battleTick", tick));
        if (problem != null) return;
        int world = worldPoll;
        if (world < 0 && (waiting || now.getOrDefault("sector", -1L) != sector))
            world = worldCount.getAsInt();
        problem = check(now, worldPoll, world);
        if (problem != null) recordFault(now, worldPoll, world < 0 ? worldCount.getAsInt() : world);
    }

    private void recordFault(Map<String, Long> now, int worldPoll, int world) {
        fault.put("expectedTick", tick);
        fault.put("world", (long)world);
        fault.put("pollScheduled", worldPoll >= 0 ? 1L : 0L);
        for (String key : KEYS) fault.put(key, now.getOrDefault(key, -1L));
        for (String key : List.of("unprocessedDeaths", "pendingReplacements", "nextReplacementTick",
                "lastReplacementTick", "spawnRetries", "soldierDeaths"))
            if (now.containsKey(key)) fault.put(key, now.get(key));
    }

    private String check(Map<String, Long> now, int worldPoll, int world) {
        if (!now.keySet().containsAll(KEYS) || now.get("matchId") != match
                || now.get("battleTick") != tick) return "discontinuous_match";
        long current = now.get("sector"), restored = now.get("rosterRestoredTick");
        long live = now.get("liveSoldiers");
        if (current != sector) {
            if (waiting || current != sector + 1 || current > 12 || now.get("lastAdvanceTick") != tick
                    || now.get("redeployDueTick") != tick + DELAY) return "invalid_advance";
            sector = current;
            advance = tick;
            due = advance + DELAY;
            waiting = true;
            emptyTicks = pendingPolls = 0;
        }
        if (advance != now.get("lastAdvanceTick") || due != now.get("redeployDueTick"))
            return "changed_deadline";
        if (!waiting)
            return live <= 0 || worldPoll == 0 || restored != due ? "unexpected_roster" : null;
        if (tick < due) {
            if (restored != 0 || live != 0 || world != 0) return "interrupted_gap";
            gapWorld = world;
            gapLive = live;
            gapRestored = restored;
            emptyTicks++;
            if (worldPoll == 0) pendingPolls++;
            return null;
        }
        if (tick != due || restored != due || live < 2 || world != live || emptyTicks != DELAY)
            return "unproven_restoration";
        transfers.add(Map.of("matchId", match, "from", sector - 1, "to", sector,
                "advance", advance, "due", due, "restored", restored, "emptyTicks", (long)emptyTicks,
                "polls", (long)pendingPolls, "live", live, "world", (long)world));
        confirmedPolls += pendingPolls;
        waiting = false;
        return null;
    }

    void report(Map<String, Object> out, int rawEmptyPolls) {
        if (measuredEnd < 0) throw new IllegalStateException("Open measurement window");
        String status = problem != null ? problem : waiting ? "unfinished_gap" : "verified";
        out.put("rosterTrace", status);
        if (!fault.isEmpty()) out.put("firstRosterFault", fault);
        if (boundary != null) out.put("rosterBoundary", boundary);
        out.put("rosterObservedThroughTick", tick);
        out.put("postWindowTicks", tick - measuredEnd);
        out.put("redeploymentPolls", confirmedPolls);
        out.put("unexpectedEmptyPolls", rawEmptyPolls - confirmedPolls);
        out.put("emptyPollTicks", emptyPollTicks);
        out.put("redeployments", transfers);
        out.put("rosterMatchId", match);
        out.put("startBattleTick", start);
        out.put("endBattleTick", measuredEnd);
        out.put("startSector", firstSector);
        out.put("endSector", measuredSector);
    }
}
