package org.brokenaccord.battlefield;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.brokenaccord.battlefield.BattlefieldPlan.*;

/**
 * Finite, read-only request for one side of one sector. Missing observations
 * mean unknown. Only Main can recheck a live world and authorize deployment.
 */
public final class SpawnPreview {
    public enum Status { CLEAR, BLOCKED, UNKNOWN }

    /** Observations at a feet position. Omit unavailable or incomplete samples. */
    public record Sample(boolean sturdyFloor, boolean feetClear, boolean headClear,
                         boolean collisionFree, boolean unoccupied, boolean hazardFree) {
        boolean clear() {
            return sturdyFloor && feetClear && headClear && collisionFree && unoccupied && hazardFree;
        }
    }

    public record Column(Point nominal, Status status, Optional<Point> feet) {}

    public record Result(List<Column> columns) {
        public Result {
            columns = List.copyOf(columns);
        }

        /** At most one suggestion per horizontal column, in row-major slot order. */
        public List<Point> clearPositions() {
            return columns.stream().flatMap(c -> c.feet().stream()).toList();
        }

        public Status capacity(int bots, boolean includePlayer) {
            if (bots < 1 || bots > org.brokenaccord.DeploymentLayout.MAX_BOTS_PER_SIDE)
                throw new IllegalArgumentException("Choose 1 to " + org.brokenaccord.DeploymentLayout.MAX_BOTS_PER_SIDE + " bots per side.");
            int needed = bots + (includePlayer ? 1 : 0);
            int clear = 0, unknown = 0;
            for (Column column : columns) {
                if (column.status == Status.CLEAR) clear++;
                if (column.status == Status.UNKNOWN) unknown++;
            }
            if (clear >= needed) return Status.CLEAR;
            return clear + unknown >= needed ? Status.UNKNOWN : Status.BLOCKED;
        }
    }

    private final List<List<Point>> columns;

    public SpawnPreview(BattlefieldPlan plan, String currentDimension, Bounds world, int sector, Team side) {
        columns = plan.grid(sector, side, currentDimension, world).stream()
                .map(p -> candidates(p, plan.bounds())).toList();
    }

    private static List<Point> candidates(Point p, Bounds bounds) {
        var choices = new ArrayList<Point>();
        for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3, 4, -4}) {
            var feet = new Point(p.x(), p.y() + dy, p.z());
            if (bounds.containsStandingColumn(feet)) choices.add(feet);
        }
        return List.copyOf(choices);
    }

    /** Nearest heights first. Never search sideways beyond a deployment grid. */
    public List<List<Point>> columns() {
        return columns;
    }

    public Result inspect(Map<Point, Sample> observations) {
        var result = new ArrayList<Column>();
        for (List<Point> column : columns) {
            Status status = Status.BLOCKED;
            Optional<Point> feet = Optional.empty();
            for (Point point : column) {
                Sample sample = observations.get(point);
                if (sample == null) {
                    status = Status.UNKNOWN;
                } else if (sample.clear()) {
                    status = Status.CLEAR;
                    feet = Optional.of(point);
                    break;
                }
            }
            result.add(new Column(column.getFirst(), status, feet));
        }
        return new Result(result);
    }
}
