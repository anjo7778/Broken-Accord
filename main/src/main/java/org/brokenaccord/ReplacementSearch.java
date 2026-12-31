package org.brokenaccord;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** One server-thread selection for the original owner's replacement body. No entities retained after placement. */
final class ReplacementSearch {
    private static final double RANGE_SQUARED = 30 * 30;
    record Sight(Vec3 position, int visible, int unknown, int occluded, double nearestSquared) {
        int risk() { return visible + unknown; }
    }

    record Decision(List<Sight> choices, Sight selected, int rays, boolean capped, boolean exhausted) {
        Decision { choices = List.copyOf(choices); }
        Sight first() { return choices.isEmpty() ? null : choices.getFirst(); }
        int inspected() { return choices.size(); }
        String reason() {
            if (selected == null) return "BLOCKED";
            if (selected.risk() != 0) return "EXPOSED_FALLBACK";
            return inspected() == 1 ? "CLEAR_FIRST" : "CLEAR_ALTERNATIVE";
        }
    }

    private final ServerLevel level;
    private final List<Soldier> enemies;
    private final double eyeHeight;
    private final ReplacementRanking ranking;
    private final List<Sight> choices = new ArrayList<>();
    private int rays;

    ReplacementSearch(ServerLevel level, List<Soldier> enemies, double eyeHeight) {
        this.level = level;
        this.enemies = enemies;
        this.eyeHeight = eyeHeight;
        ranking = new ReplacementRanking(enemies.size());
    }

    // Return true to stop at the first clear position, or after the last fully scored candidate.
    boolean consider(Vec3 feet) {
        if (!ranking.canScore()) return true;
        Vec3 eyes = feet.add(0, eyeHeight, 0);
        int visible = 0, unknown = 0, occluded = 0;
        double nearest = Double.POSITIVE_INFINITY;
        for (var enemy : enemies) {
            double range = enemy.position().distanceToSqr(feet);
            if (range > RANGE_SQUARED) continue;
            Vec3 from = enemy.getEyePosition();
            if (!loaded(from, eyes)) {
                unknown++;
            } else {
                rays++;
                var hit = level.clip(new ClipContext(from, eyes, ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE, enemy));
                if (hit.getType() != HitResult.Type.MISS) {
                    occluded++;
                    continue;
                }
                visible++;
            }
            nearest = Math.min(nearest, range);
        }
        ranking.score(visible, unknown, nearest);
        choices.add(new Sight(feet, visible, unknown, occluded, nearest));
        return ranking.clear();
    }

    private boolean loaded(Vec3 from, Vec3 to) {
        // Conservative bounding rectangle including the +/- one-cell collision boundary.
        int x0 = ((int) Math.floor(Math.min(from.x, to.x)) - 1) >> 4;
        int x1 = ((int) Math.floor(Math.max(from.x, to.x)) + 1) >> 4;
        int z0 = ((int) Math.floor(Math.min(from.z, to.z)) - 1) >> 4;
        int z1 = ((int) Math.floor(Math.max(from.z, to.z)) + 1) >> 4;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (!level.hasChunkAt(new BlockPos(x << 4, level.getMinBuildHeight(), z << 4))) return false;
            }
        }
        return true;
    }

    private Sight selected() { return ranking.best() < 0 ? null : choices.get(ranking.best()); }
    Decision decision() {
        return new Decision(choices, selected(), rays, ranking.capped(), ranking.exhausted());
    }
    Vec3 position() { return selected() == null ? null : selected().position(); }
}
