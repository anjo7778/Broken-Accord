package org.brokenaccord.battlefield;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.junit.jupiter.api.Test;

import static org.brokenaccord.battlefield.SpawnPreview.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class SpawnPreviewTest {
    private static final String DIMENSION = "minecraft:overworld";
    private static final Point START = new Point(0, 64, 0);
    private static final Sample CLEAR_SITE = new Sample(true, true, true, true, true, true);
    private final BattlefieldPlan demo = BattlefieldPlan.checkpointToVillage(DIMENSION, START, Facing.EAST);

    private SpawnPreview request(BattlefieldPlan plan, Team side) {
        return new SpawnPreview(plan, DIMENSION, plan.bounds(), 0, side);
    }

    @Test void matchesMainSlotGeometryAndRotatesAllFourDirections() {
        var grid = request(demo, Team.NATO).columns();
        assertEquals(demo.grid(0, Team.NATO), grid.stream().map(c -> c.getFirst()).toList());
        assertEquals(35, grid.size());
        assertEquals(new Point(-13, 64, -4), grid.getFirst().getFirst());
        assertEquals(new Point(-13, 64, 0), grid.get(2).getFirst());
        assertEquals(new Point(-25, 64, 4), grid.getLast().getFirst());
        assertEquals(new Point(13, 64, 0), request(demo, Team.EDC).columns().get(2).getFirst());
        var expected = Map.of(Facing.NORTH, new Point(0, 64, 13), Facing.SOUTH, new Point(0, 64, -13),
                Facing.WEST, new Point(13, 64, 0), Facing.EAST, new Point(-13, 64, 0));
        expected.forEach((facing, feet) -> {
            var plan = BattlefieldPlan.checkpointToVillage(DIMENSION, START, facing);
            assertEquals(feet, request(plan, Team.NATO).columns().get(2).getFirst());
        });
        assertThrows(IllegalArgumentException.class,
                () -> new SpawnPreview(demo, "other:world", demo.bounds(), 0, Team.NATO));
    }

    @Test void fullCampReservesAnExtraColumnForTheOwnerInEveryDirection() {
        var grid = new Deployment(7, 0, 0, 29, 9);
        for (Facing direction : Facing.values()) {
            var base = BattlefieldPlan.checkpointToVillage(DIMENSION, START, direction);
            var plan = base.replace(0, new Sector("Front", START, direction, 6, grid, grid));
            for (Team team : Team.values()) {
                var camp = request(plan, team);
                var clear = new HashMap<Point, Sample>();
                for (var column : camp.columns().subList(0, 256)) clear.put(column.getFirst(), CLEAR_SITE);
                var incomplete = camp.inspect(clear);
                assertEquals(CLEAR, incomplete.capacity(256, false));
                assertEquals(UNKNOWN, incomplete.capacity(256, true));
                clear.put(camp.columns().get(256).getFirst(), CLEAR_SITE);
                assertEquals(CLEAR, camp.inspect(clear).capacity(256, true));
                assertThrows(IllegalArgumentException.class, () -> incomplete.capacity(257, false));
                assertEquals(BLOCKED, request(base, team).inspect(clear).capacity(256, false));
            }
        }
    }

    @Test void boundsClipVerticalSearchAndProtectFloorAndHead() {
        var grid = new Deployment(1, 3, 7, 1, 1);
        var single = demo.replace(0, new Sector("Hill", START, Facing.NORTH, 6, grid, Deployment.DEFAULT));
        var choices = request(single, Team.NATO).columns().getFirst();
        assertEquals(new Point(3, 71, 7), choices.getFirst());
        assertEquals(5, choices.size());
        assertTrue(choices.stream().allMatch(single.bounds()::containsStandingColumn));
        assertFalse(single.bounds().containsStandingColumn(new Point(3, 72, 7)));
        assertTrue(choices.stream().allMatch(p -> p.y() <= 71 && p.y() >= 67));
        var unsafe = new Deployment(1, 3, -8, 1, 1);
        var low = demo.replace(0, new Sector("Low", START, Facing.NORTH, 6, unsafe, Deployment.DEFAULT));
        assertThrows(IllegalArgumentException.class, () -> request(low, Team.NATO));
    }

    @Test void unknownTerrainCannotSupplyAConfirmedSlotAndHazardsFailClosed() {
        var one = new Deployment(7, 0, 0, 1, 1);
        var preview = request(demo.replace(0, new Sector("A", START, Facing.EAST, 6, one, one)), Team.NATO);
        var unknown = preview.inspect(Map.of());
        assertEquals(UNKNOWN, unknown.capacity(1, false));
        assertTrue(unknown.clearPositions().isEmpty());
        for (Sample blocked : List.of(new Sample(false, true, true, true, true, true),
                new Sample(true, false, true, true, true, true), new Sample(true, true, false, true, true, true),
                new Sample(true, true, true, false, true, true), new Sample(true, true, true, true, false, true),
                new Sample(true, true, true, true, true, false))) {
            var samples = new HashMap<Point, Sample>();
            preview.columns().getFirst().forEach(p -> samples.put(p, blocked));
            samples.put(START, CLEAR_SITE);
            assertEquals(BLOCKED, preview.inspect(samples).capacity(1, false));
        }
    }

    @Test void assignsOneHeightPerColumnAndBudgetsForThePlayer() {
        var preview = request(demo, Team.EDC);
        var samples = new HashMap<Point, Sample>();
        for (var column : preview.columns().subList(0, 32)) {
            samples.put(column.get(1), CLEAR_SITE);
            samples.put(column.get(2), CLEAR_SITE);
        }
        var result = preview.inspect(samples);
        assertEquals(32, result.clearPositions().size());
        assertEquals(preview.columns().getFirst().get(1), result.clearPositions().getFirst());
        assertEquals(CLEAR, result.capacity(32, false));
        assertEquals(UNKNOWN, result.capacity(32, true));
        samples.put(preview.columns().get(32).getFirst(), CLEAR_SITE);
        assertEquals(CLEAR, preview.inspect(samples).capacity(32, true));
        assertEquals(UNKNOWN, result.capacity(32, true));
        assertThrows(IllegalArgumentException.class, () -> result.capacity(257, false));
    }
}
