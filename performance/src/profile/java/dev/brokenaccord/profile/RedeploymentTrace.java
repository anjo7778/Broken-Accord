package dev.brokenaccord.profile;

import java.util.*;
import java.util.function.IntSupplier;

/** Server-thread evidence for one observation window. Never stores an entity or world. */
final class RedeploymentTrace {
    private static final int DELAY = 20;
    private static final Set<String> KEYS = Set.of("matchId", "battleTick", "sector", "lastAdvanceTick",
            "redeployDueTick", "rosterRestoredTick", "liveSoldiers");
    private final boolean shortSpectator;
    private final List<Map<String, Object>> casualties = new ArrayList<>();
    private CasualtyGap casualty;
    private int casualtyPolls;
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

    RedeploymentTrace(boolean shortSpectator) { this.shortSpectator = shortSpectator; }

    // Automatic fixtures only. A transfer scored on tick 200 must finish before
    // the first timed tick. Never wait for ordinary casualties or failed spawns.
    static final class Warmup {
        private final long match;
        private int expected = 199;
        private long previousSector, previousAdvance, transferSector;
        private boolean ready;

        Warmup(Map<String, Long> setup) {
            match = setup.getOrDefault("matchId", 0L);
            require(match > 0 && setup.getOrDefault("battleTick", -1L) == 0
                    && setup.getOrDefault("sector", 0L) == 1 && setup.getOrDefault("botsPerSide", 0L) == 8,
                    "initial match");
        }

        Map<String, Long> observe(Map<String, Long> now, int world) {
            require(!ready && now.keySet().containsAll(KEYS) && now.get("matchId") == match
                    && now.getOrDefault("botsPerSide", 0L) == 8 && now.get("battleTick") == expected,
                    "discontinuous match");
            long tick = expected++, sector = now.get("sector"), advance = now.get("lastAdvanceTick");
            long due = now.get("redeployDueTick"), restored = now.get("rosterRestoredTick");
            long live = now.get("liveSoldiers");
            require(sector >= 1 && sector <= 12 && (sector == 1 ? advance == 0 && due == 0
                    : advance > 0 && advance <= tick && advance % 20 == 0 && due == advance + DELAY),
                    "invalid sector clock");
            if (tick == 199) {
                previousSector = sector;
                previousAdvance = advance;
                return null;
            }
            require(world == live && live >= 0 && live <= 16, "world count");
            if (tick == 200 && advance == 200) {
                require(sector == previousSector + 1, "unwitnessed advance");
                transferSector = sector;
            }
            if (transferSector != 0) {
                require(sector == transferSector && advance == 200 && due == 200 + DELAY
                        && now.getOrDefault("spawnRetries", -1L) == 0, "changed transfer");
                if (tick < due) {
                    require(live == 0 && restored == 0, "interrupted transfer");
                    return null;
                }
                require(tick == due && live >= 2, "missing restoration");
            } else {
                require(tick == 200 && sector == previousSector && advance == previousAdvance && due <= tick,
                        "unexpected sector");
            }
            require(restored == due && live > 0, "inactive roster");
            ready = true;
            return Map.of("matchId", match, "previousSector", previousSector, "sector", sector,
                    "advance", advance, "due", due, "restored", restored, "start", tick,
                    "waitTicks", tick - 200, "live", live, "world", (long)world);
        }

        private static void require(boolean valid, String reason) {
            if (!valid) throw new IllegalStateException("Spectator warmup " + reason);
        }
    }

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
        if (world < 0 && (waiting || casualty != null || now.getOrDefault("liveSoldiers", -1L) <= 0
                || now.getOrDefault("sector", -1L) != sector))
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
            if (waiting || casualty != null || current != sector + 1 || current > 12 || now.get("lastAdvanceTick") != tick
                    || now.get("redeployDueTick") != tick + DELAY) return "invalid_advance";
            sector = current;
            advance = tick;
            due = advance + DELAY;
            waiting = true;
            emptyTicks = pendingPolls = 0;
        }
        if (advance != now.get("lastAdvanceTick") || due != now.get("redeployDueTick"))
            return "changed_deadline";
        if (!waiting) {
            if (restored != due) return "unexpected_roster";
            if (casualty == null && live > 0) return worldPoll == 0 ? "unexpected_roster" : null;
            if (!shortSpectator || now.getOrDefault("botsPerSide", -1L) != 8L)
                return "unexpected_roster";
            if (casualty == null) casualty = new CasualtyGap(tick, now.getOrDefault("nextReplacementTick", 0L));
            if (!casualty.observe(tick, live, world, worldPoll, now)) return "invalid_casualty_gap";
            if (tick == casualty.deadline) {
                casualties.add(casualty.evidence(match, sector));
                casualtyPolls += casualty.polls;
                casualty = null;
            }
            return null;
        }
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

    // Only follow an existing casualty deadline. No estimated recovery, grace or retry.
    private static final class CasualtyGap {
        final long start, deadline;
        final List<Map<String, Long>> steps = new ArrayList<>();
        int polls;

        CasualtyGap(long start, long deadline) {
            this.start = start;
            this.deadline = deadline;
        }

        boolean observe(long tick, long live, int world, int poll, Map<String, Long> now) {
            long pending = now.getOrDefault("pendingReplacements", -1L);
            long dead = now.getOrDefault("unprocessedDeaths", -1L);
            long deaths = now.getOrDefault("soldierDeaths", -1L);
            long next = now.getOrDefault("nextReplacementTick", -1L);
            long last = now.getOrDefault("lastReplacementTick", -1L);
            long retries = now.getOrDefault("spawnRetries", -1L);
            if (poll == 0) polls++;
            var step = Map.of("tick", tick, "world", (long)world, "live", live, "pending", pending,
                    "unprocessed", dead, "deaths", deaths, "next", next, "last", last, "retries", retries);
            var previous = steps.isEmpty() ? null : steps.getLast();
            steps.add(step);
            if (deadline <= start || deadline > start + 140 || tick > deadline || live != world
                    || world < 0 || (live > 0) != (tick == deadline) || retries != 0
                    || dead < 0 || pending < 0 || deaths < pending || pending + dead + live != 16
                    || (tick % 5 == 0 && dead != 0)) return false;
            if (pending == 0) {
                if (next != 0 || last != 0) return false;
            } else if (next <= tick || next > last || last > tick + 140 || next % 5 != 0 || last % 5 != 0
                    || (pending == 1 && next != last))
                return false;
            if (tick < deadline && next != deadline) return false;
            if (previous == null) return true;
            long oldDead = previous.get("unprocessed"), oldLast = previous.get("last");
            long processed = oldDead - dead;
            if (processed < 0 || (tick % 5 != 0 && processed != 0)
                    || deaths - previous.get("deaths") != processed) return false;
            // Only the casualties already awaiting processing can add new deadlines.
            long remainingLast = oldLast == tick ? 0 : oldLast;
            if (processed == 0) {
                if (last != remainingLast) return false;
            } else if (last != Math.max(remainingLast, tick + 80)
                    && last != Math.max(remainingLast, tick + 140)) return false;
            if (tick == deadline) {
                long eligible = previous.get("pending");
                if (live > eligible || (live == eligible) != (oldLast == tick)) return false;
                if (live == eligible && processed > 0 && next != tick + 80 && next != tick + 140)
                    return false;
            }
            return true;
        }

        Map<String, Object> evidence(long match, long sector) {
            return Map.of("matchId", match, "sector", sector, "start", start, "due", deadline,
                    "emptyTicks", steps.stream().filter(s -> s.get("live") == 0).count(),
                    "polls", polls, "steps", steps);
        }
    }

    void report(Map<String, Object> out, int rawEmptyPolls) {
        if (measuredEnd < 0) throw new IllegalStateException("Open measurement window");
        String status = problem != null ? problem : waiting || casualty != null ? "unfinished_gap" : "verified";
        if (casualty != null) out.put("incompleteCasualtyGap", casualty.evidence(match, sector));
        out.put("casualtyGaps", casualties);
        out.put("casualtyPolls", casualtyPolls);
        out.put("rosterTrace", status);
        if (!fault.isEmpty()) out.put("firstRosterFault", fault);
        if (boundary != null) out.put("rosterBoundary", boundary);
        out.put("rosterObservedThroughTick", tick);
        out.put("postWindowTicks", tick - measuredEnd);
        out.put("redeploymentPolls", confirmedPolls);
        out.put("unexpectedEmptyPolls", rawEmptyPolls - confirmedPolls - casualtyPolls);
        out.put("emptyPollTicks", emptyPollTicks);
        out.put("redeployments", transfers);
        out.put("rosterMatchId", match);
        out.put("startBattleTick", start);
        out.put("endBattleTick", measuredEnd);
        out.put("startSector", firstSector);
        out.put("endSector", measuredSector);
    }
}
