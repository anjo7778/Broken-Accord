package org.brokenaccord.spawnreview;

import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.village.VillageBlueprint;

/**
 * A plan and its solid cells, each treated as a full opaque cube. Every other cell
 * inside the plan bounds is taken as air, so never pass a partial terrain sample.
 */
public record Layout(BattlefieldPlan plan, Set<Point> solids) {
    public static final int MAX_SOLIDS = 65_536;

    public Layout {
        Objects.requireNonNull(plan);
        plan.requireValid();
        if (solids.size() > MAX_SOLIDS) throw new IllegalArgumentException("Layout has too many solid cells.");
        solids = Set.copyOf(solids);
    }

    /** Reads the blueprint's own placements. All of its materials are full cubes. */
    public static Layout of(VillageBlueprint village) {
        var solids = new HashSet<Point>();
        for (VillageBlueprint.Placement placement : village.placements()) solids.add(placement.position());
        return new Layout(village.plan(), solids);
    }

    boolean solid(int x, int y, int z) {
        return solids.contains(new Point(x, y, z));
    }

    boolean standable(Point feet) {
        return plan.bounds().containsStandingColumn(feet)
                && solid(feet.x(), feet.y() - 1, feet.z())
                && !solid(feet.x(), feet.y(), feet.z())
                && !solid(feet.x(), feet.y() + 1, feet.z());
    }

    /**
     * Neighboring feet cell at the same level or one block up or down. The lower cell
     * needs room for the hop, which makes every step reversible.
     */
    Optional<Point> step(Point from, int dx, int dz) {
        for (int dy : new int[]{0, 1, -1}) {
            var next = new Point(from.x() + dx, from.y() + dy, from.z() + dz);
            if (!standable(next)) continue;
            Point lower = dy < 0 ? next : from;
            if (dy != 0 && solid(lower.x(), lower.y() + 2, lower.z())) continue;
            return Optional.of(next);
        }
        return Optional.empty();
    }
}
