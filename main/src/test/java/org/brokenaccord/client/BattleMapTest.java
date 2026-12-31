package org.brokenaccord.client;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.tacmap.Heading.Compass;
import org.brokenaccord.tacmap.LocalPlayer;
import org.brokenaccord.tacmap.MapArea;
import org.brokenaccord.tacmap.SectorCues;
import org.brokenaccord.tacmap.TacticalMap.State;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class BattleMapTest {
    private static final String WORLD = "minecraft:overworld";
    private static final MapArea AREA = new MapArea(10, 15, 107, 112);
    private static final List<Point> ROUTE = List.of(new Point(-32, 65, 0, "east", 6),
            new Point(0, 65, 0, "east", 6));
    private static final LocalPlayer START = new LocalPlayer(-31.5, 65, 0.5, -90);
    private final BattleMap map = new BattleMap();

    private static View view(Stage stage, Role role, String dimension, List<Point> route, Objective objective) {
        return new View(UUID.randomUUID(), dimension, stage, Settings.DEFAULT, route, role,
                "Bow", "Bow", false, false, 2, objective, null, Map.of(), "");
    }

    private static Objective point(int number, int count, boolean inside) {
        return new Objective(number, count, 0, 30, 120, "", "E", 32, inside);
    }

    private void active(int number, boolean inside, long now) {
        map.observe(view(Stage.ACTIVE, Role.NATO, WORLD, ROUTE, point(number, 2, inside)), now);
    }

    private BattleMap.Frame frame(long now) {
        return map.frame(WORLD, AREA, START, now, false).orElseThrow();
    }

    @Test void fitsDemoAndKeepsCenterDistanceSeparateFromEdge() {
        active(2, false, 0);
        var frame = frame(0);
        var marks = frame.projection().objectives(frame.state().currentSector());
        assertEquals(1.0, frame.projection().pixelsPerBlock());
        assertEquals(List.of("Checkpoint", "Village"), marks.stream().map(m -> m.name()).toList());
        assertEquals(State.TAKEN, marks.getFirst().state());
        assertEquals(State.CURRENT, marks.getLast().state());
        assertEquals(frame.projection().project(0.5, 0.5), marks.getLast().center());
        var guide = frame.state().regroup().orElseThrow();
        assertEquals(Compass.E, guide.compass());
        assertEquals(32, guide.distance());
        assertEquals(26, guide.distanceToZone());
        assertFalse(frame.state().regrouping());
        assertTrue(frame.state().cue().isEmpty());
    }

    @Test void everyCardinalUsesItsOwnAxisAndRadius() {
        var route = List.of(new Point(0, 64, 0, "north", 3), new Point(0, 64, -32, "east", 4),
                new Point(32, 65, -32, "south", 7), new Point(32, 65, 0, "west", 10));
        map.observe(view(Stage.ACTIVE, Role.EDC, WORLD, route, point(3, 4, false)), 0);
        var marks = frame(0).projection().objectives(3);
        assertEquals(List.of(0d, 90d, 180d, 270d), marks.stream().map(m -> m.advance()).toList());
        assertEquals(List.of(3d, 4d, 7d, 10d), marks.stream().map(m -> m.radius()).toList());
        assertEquals(State.UPCOMING, marks.getLast().state());
    }

    @Test void changingRevisionDoesNotRestartTheFrontCueOrFreezeThePlayer() {
        active(1, true, 0);
        var projection = frame(0).projection();
        active(2, false, 100);
        active(2, false, 300);
        var moved = new LocalPlayer(-15.5, 65, 0.5, 90);
        var at = map.frame(WORLD, AREA, moved, 400, true).orElseThrow();
        assertSame(projection, at.projection());
        assertEquals(moved, at.state().player().orElseThrow());
        assertEquals(10, at.state().regroup().orElseThrow().distanceToZone());
        var cue = at.state().cue().orElseThrow();
        assertEquals(100, cue.cue().startedMillis());
        assertEquals(1, cue.scale());
        assertTrue(at.state().regrouping());
        assertTrue(frame(100 + SectorCues.DURATION_MILLIS).state().cue().isEmpty());
        assertTrue(frame(6000).state().regrouping());
    }

    @Test void arrivalComesOnlyFromTheServerEvenDirectlyAboveTheZone() {
        active(1, true, 0);
        active(2, false, 100);
        var above = new LocalPlayer(0.5, 70, 0.5, 180);
        var state = map.frame(WORLD, AREA, above, 200, false).orElseThrow().state();
        assertEquals(0, state.regroup().orElseThrow().distanceToZone());
        assertEquals(-5, state.regroup().orElseThrow().height());
        assertFalse(state.inside());
        assertTrue(state.regrouping());
        active(2, true, 300);
        assertTrue(frame(300).state().inside());
        active(2, false, 400);
        assertFalse(frame(400).state().regrouping());
    }

    @Test void invalidPoseAndCharacterChangeDoNotShowAStaleMarker() {
        active(1, true, 0);
        active(2, false, 100);
        var invalid = new LocalPlayer(Double.NaN, 64, 12, 0);
        var state = map.frame(WORLD, AREA, invalid, 150, false).orElseThrow().state();
        assertTrue(state.player().isEmpty());
        assertTrue(state.regroup().isEmpty());
        map.observe(BattleMenu.unavailable("Respawning").view(), 200);
        assertTrue(map.frame(WORLD, AREA, START, 210, false).isEmpty());
        active(2, false, 300);
        assertEquals(100, frame(300).state().cue().orElseThrow().cue().startedMillis());
    }

    @Test void invalidSectorsAndUnknownDirectionsHidePreviousGeometry() {
        for (var bad : List.of(point(0, 2, false), point(3, 2, false), point(1, 1, false))) {
            active(1, false, 0);
            map.observe(view(Stage.ACTIVE, Role.NATO, WORLD, ROUTE, bad), 10);
            assertTrue(map.frame(WORLD, AREA, START, 20, false).isEmpty());
        }
        for (var bad : List.of(new Point(0, 64, 0, "up", 5), new Point(0, 64, 0, "west", 11),
                new Point(Integer.MIN_VALUE, 64, 0, "east", 4))) {
            active(1, false, 0);
            map.observe(view(Stage.ACTIVE, Role.NATO, WORLD, List.of(bad), point(1, 1, false)), 10);
            assertTrue(map.frame(WORLD, AREA, START, 20, false).isEmpty());
        }
    }

    @Test void stopResultLeaveAndWorldExitStartTheNextRoundSilently() {
        for (var stage : List.of(Stage.SETUP, Stage.RESULT, Stage.ACTIVE)) {
            active(1, true, 0);
            map.observe(view(stage, Role.NONE, WORLD, ROUTE, null), 10);
            assertTrue(map.frame(WORLD, AREA, START, 20, false).isEmpty());
            active(2, false, 30);
            assertTrue(frame(30).state().cue().isEmpty());
        }
        map.clear();
        assertTrue(map.frame(WORLD, AREA, START, 40, false).isEmpty());
    }

    @Test void spectatorsReceiveTheFrontChangeWithoutAnOrderToRegroup() {
        map.observe(view(Stage.ACTIVE, Role.SPECTATE, WORLD, ROUTE, point(1, 2, false)), 0);
        map.observe(view(Stage.ACTIVE, Role.SPECTATE, WORLD, ROUTE, point(2, 2, false)), 100);
        assertTrue(frame(100).state().cue().isPresent());
        assertFalse(frame(100).state().regrouping());
        map.observe(view(Stage.ACTIVE, Role.EDC, WORLD, ROUTE, point(2, 2, false)), 200);
        assertTrue(frame(200).state().cue().isEmpty());
    }

    @Test void resizeReprojectsAndWorldOrRouteChangeResetsTheCue() {
        active(1, true, 0);
        var old = frame(0).projection();
        var small = map.frame(WORLD, AREA.inset(10), START, 1, false).orElseThrow();
        assertNotSame(old, small.projection());
        assertEquals(AREA.inset(10), small.projection().area());
        assertTrue(map.frame("minecraft:the_end", AREA, START, 1, false).isEmpty());
        var changed = List.of(ROUTE.getLast(), ROUTE.getFirst());
        map.observe(view(Stage.ACTIVE, Role.NATO, WORLD, changed, point(2, 2, false)), 2);
        assertTrue(frame(2).state().cue().isEmpty());
        assertEquals(0, frame(2).state().regroup().orElseThrow().distance());
        active(1, true, 3);
        map.observe(view(Stage.ACTIVE, Role.NATO, "minecraft:the_end", ROUTE, point(2, 2, false)), 4);
        var other = map.frame("minecraft:the_end", AREA, START, 5, false).orElseThrow();
        assertTrue(other.state().cue().isEmpty());
    }
}
