package org.brokenaccord.soak;

import java.util.*;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord.RoundSummary;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class SoakSessionTest {
    private final Settings settings = new Settings(8, 250, 600);
    private final SoakSession session = new SoakSession(settings);

    private View active(Role role, boolean camera, int tickets) {
        return new View(UUID.randomUUID(), "minecraft:overworld", Stage.ACTIVE, settings, List.of(), role,
                "", "", false, camera, 10, new Objective(1, 2, 0, tickets, 600, "", "", 0, false),
                null, Map.of(), "");
    }

    private Map<String, Long> opening(long id) {
        return Map.of("matchId", id, "botsPerSide", 8L, "battleTick", 0L, "liveSoldiers", 0L, "sector", 1L);
    }

    private RoundSummary finished(long id, Role role, Role winner, int deaths, int combatDeaths) {
        return new RoundSummary(id, winner, 8, 8, deaths, combatDeaths, 0, 0, 0, 10, 0, 0,
                role == Role.NATO ? 450 : 0, role == Role.EDC ? 450 : 0, role == Role.SPECTATE ? 450 : 0, 0);
    }

    private List<SoakWindows.Sample> windows(long start) {
        var rows = new ArrayList<SoakWindows.Sample>();
        for (int i = 0; i < 90; i++, start += 5000)
            rows.add(new SoakWindows.Sample(start, start + 5000, 100, 150, 1000, 2, 33.4));
        return rows;
    }

    @Test void naturalResultsExcludeTransitionsAndRequireCleanReopen() {
        long id = 0;
        for (Role role : List.of(Role.NATO, Role.EDC, Role.SPECTATE, Role.NATO)) {
            session.start(active(role, role == Role.SPECTATE, 250), opening(++id), 0, 0);
            int deaths = id == 1 ? 1 : 0;
            session.finish(finished(id, role, Role.EDC, deaths, deaths), windows((id - 1) * 455_000));
        }
        assertFalse(session.coverageMet());
        assertEquals(1_800_000, session.activeMs());
        var before = session.rounds();
        assertEquals("spectator", before.get(2).role());
        assertEquals("edc", before.getFirst().winner());
        assertThrows(IllegalStateException.class, () -> session.reopenedAfter(3));
        session.reopenedAfter(4);
        assertTrue(session.coverageMet());
        assertFalse(before.getLast().reopenedAfter());
        assertThrows(IllegalStateException.class, () -> session.reopenedAfter(4));
    }

    @Test void rejectsHudOnlyStaleFrontAndResidualEntities() {
        assertThrows(IllegalStateException.class, () -> session.start(active(Role.SPECTATE, false, 250), opening(1), 0, 0));
        assertThrows(IllegalStateException.class, () -> session.start(active(Role.NATO, false, 249), opening(1), 0, 0));
        View fresh = active(Role.NATO, false, 250);
        assertThrows(IllegalStateException.class, () -> session.start(fresh, opening(1), 1, 0));
        assertThrows(IllegalStateException.class, () -> session.start(fresh, opening(1), 0, 1));
    }

    @Test void rejectsManualStopRoleDriftAndUnmeasuredGaps() {
        session.start(active(Role.NATO, false, 250), opening(5), 0, 0);
        assertThrows(IllegalStateException.class, () -> session.finish(finished(5, Role.NATO, Role.NONE, 0, 0), windows(0)));
        assertThrows(IllegalStateException.class, () -> session.finish(finished(5, Role.EDC, Role.EDC, 0, 0), windows(0)));
        var valid = finished(5, Role.NATO, Role.EDC, 0, 0);
        assertThrows(IllegalStateException.class, () -> session.finish(valid, windows(1)));
        session.finish(valid, windows(0));
        assertThrows(IllegalStateException.class, () -> session.start(active(Role.NATO, false, 250), opening(7), 0, 0));
    }

    @Test void environmentalDeathCannotSubstituteForCombatEvidence() {
        long id = 0;
        for (Role role : List.of(Role.NATO, Role.EDC, Role.SPECTATE, Role.NATO)) {
            session.start(active(role, role == Role.SPECTATE, 250), opening(++id), 0, 0);
            session.finish(finished(id, role, Role.EDC, id == 1 ? 1 : 0, 0), windows((id - 1) * 450_000));
            if (id == 2) session.reopenedAfter(2);
        }
        assertFalse(session.coverageMet());
    }
}
