package org.brokenaccord.soak;

import java.util.*;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord.RoundSummary;

/** Server-thread ledger for one packaged client, including the save/reopen transition. */
final class SoakSession {
    record Round(long matchId, String role, int natoDeployed, int edcDeployed, int playerDeaths,
                 String winner, boolean freshStart, int remainingSoldiers, int remainingArrows,
                 boolean reopenedAfter, List<SoakWindows.Sample> samples) {}

    private final Settings settings;
    private final List<Round> rounds = new ArrayList<>();
    private final Set<Role> roles = EnumSet.noneOf(Role.class);
    private long activeId, activeMs, previousEnd;
    private int combatDeaths, soldierFallbacks, targetingFailures;
    private Role deployed;

    SoakSession(Settings settings) {
        require(settings.problem().isEmpty(), "Invalid workload");
        this.settings = settings;
    }

    // Called with the accepted deployment reply before the first battle tick.
    void start(View view, Map<String, Long> snapshot, int observedSoldiers, int priorArrows) {
        require(activeId == 0 && view.stage() == Stage.ACTIVE && settings.equals(view.settings()),
                "Overlapping round or changed workload");
        Objective front = view.objective();
        require(front != null && front.sector() == 1 && front.progress() == 0
                && front.tickets() == settings.tickets() && front.seconds() == settings.secondsPerSector(),
                "Stale first objective");
        require(view.role() != Role.NONE && view.spectatorCamera() == (view.role() == Role.SPECTATE),
                "Unassigned player or HUD-only observer");
        long id = snapshot.getOrDefault("matchId", 0L);
        require(id > 0 && (rounds.isEmpty() || rounds.getLast().matchId() + 1 == id), "Unexpected match ID");
        require(observedSoldiers == 0 && priorArrows == 0 && snapshot.getOrDefault("battleTick", -1L) == 0
                && snapshot.getOrDefault("liveSoldiers", -1L) == 0 && snapshot.getOrDefault("sector", -1L) == 1
                && snapshot.getOrDefault("botsPerSide", -1L) == settings.botsPerSide(), "Dirty or late opening");
        deployed = view.role();
        activeId = id;
    }

    void finish(RoundSummary result, List<SoakWindows.Sample> windows) {
        require(activeId > 0 && result.matchId() == activeId && !windows.isEmpty(), "No measured active match");
        require(result.winner() == Role.NATO || result.winner() == Role.EDC, "No natural result");
        require(result.natoDeployed() == settings.botsPerSide() && result.edcDeployed() == settings.botsPerSide(),
                "Incomplete deployment");
        require(result.remainingSoldiers() == 0 && result.remainingArrows() == 0, "Dirty teardown");
        require(result.watcherSeconds() == 0 && (result.natoPlayerSeconds() > 0) == (deployed == Role.NATO)
                && (result.edcPlayerSeconds() > 0) == (deployed == Role.EDC)
                && (result.spectatorSeconds() > 0) == (deployed == Role.SPECTATE), "Changed or unobserved role");
        require(result.playerCombatDeaths() >= 0 && result.playerCombatDeaths() <= result.playerDeaths()
                && (deployed != Role.SPECTATE || result.playerDeaths() == 0), "Inconsistent death count");
        long end = previousEnd;
        for (int i = 0; i < windows.size(); i++) {
            var sample = windows.get(i);
            long gap = sample.fromMs() - end;
            require(gap >= 0 && gap <= (i == 0 && !rounds.isEmpty() ? 60_000 : 0)
                    && sample.toMs() > sample.fromMs(), "Discontinuous sample");
            end = sample.toMs();
        }
        activeMs += end - windows.getFirst().fromMs();
        previousEnd = end;
        combatDeaths += result.playerCombatDeaths();
        soldierFallbacks += result.soldierFallbacks();
        targetingFailures += result.targetingFailures();
        roles.add(deployed);
        String role = deployed == Role.SPECTATE ? "spectator" : deployed.name().toLowerCase(Locale.ROOT);
        rounds.add(new Round(activeId, role, result.natoDeployed(), result.edcDeployed(), result.playerDeaths(),
                result.winner().name().toLowerCase(Locale.ROOT), true, result.remainingSoldiers(),
                result.remainingArrows(), false, List.copyOf(windows)));
        activeId = 0;
    }

    // Caller must independently verify save identity, shutdown, new server and a clean world.
    void reopenedAfter(long completedId) {
        require(activeId == 0 && !rounds.isEmpty(), "Reopen during play");
        var r = rounds.getLast();
        require(completedId == r.matchId() && !r.reopenedAfter(), "Repeated or stale reopen");
        rounds.set(rounds.size() - 1, new Round(r.matchId(), r.role(), r.natoDeployed(), r.edcDeployed(),
                r.playerDeaths(), r.winner(), r.freshStart(), r.remainingSoldiers(), r.remainingArrows(),
                true, r.samples()));
    }

    List<Round> rounds() { return List.copyOf(rounds); }
    long activeMs() { return activeMs; }
    int soldierFallbacks() { return soldierFallbacks; }
    int targetingFailures() { return targetingFailures; }
    boolean coverageMet() {
        return activeId == 0 && activeMs >= 1_800_000 && rounds.size() >= 4 && combatDeaths > 0
                && soldierFallbacks == 0 && targetingFailures == 0
                && roles.containsAll(List.of(Role.NATO, Role.EDC, Role.SPECTATE))
                && rounds.stream().anyMatch(Round::reopenedAfter);
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
