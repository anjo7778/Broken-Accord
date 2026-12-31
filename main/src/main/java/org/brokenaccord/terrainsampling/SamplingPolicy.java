package org.brokenaccord.terrainsampling;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Optional;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.brokenaccord.editorpreview.EditorPreviewService.Context;
import org.brokenaccord.editorpreview.EditorPreviewService.Terrain;

/** Session-local traversal and observation numbering. No game classes required. */
final class SamplingPolicy {
    // Two teams, 29 by 9 slots and at most nine candidate heights per slot.
    static final int MAX_SAMPLES = BattlefieldPlan.MAX_SECTORS * 2 * org.brokenaccord.DeploymentLayout.MAX_COLUMNS
            * org.brokenaccord.DeploymentLayout.MAX_ROWS * 9;

    interface Source {
        boolean isServerThread();
        String dimension();
        Bounds bounds();
        boolean loaded(int chunkX, int chunkZ);
        Optional<Sample> observe(Point feet);
    }

    record Cell(boolean air, boolean dry, boolean safe) {}

    static Sample classify(Cell floor, Cell feet, Cell head, boolean sturdy, boolean collisionFree,
                           boolean unoccupied) {
        return new Sample(sturdy && floor.dry(), feet.air() && feet.dry(), head.air() && head.dry(),
                collisionFree, unoccupied, floor.safe() && feet.safe() && head.safe());
    }

    private final Source source;
    private final int budget;
    private long generation;

    SamplingPolicy(Source source, int budget) {
        if (budget < 1 || budget > MAX_SAMPLES)
            throw new IllegalArgumentException("Invalid deployment sample budget.");
        this.source = source;
        this.budget = budget;
    }

    Bounds bounds() {
        if (!source.isServerThread()) throw new IllegalStateException("Preview requires the server thread.");
        return source.bounds();
    }

    private void requireCurrent(Context live) {
        Bounds actual = bounds();
        if (!actual.equals(live.world()) || !source.dimension().equals(live.dimension()))
            throw new IllegalStateException("World limits or dimension changed. Refresh the editor.");
    }

    Terrain sample(Context live, BattlefieldPlan plan) {
        requireCurrent(live);
        if (!live.canEdit() || live.roundActive())
            throw new IllegalStateException("Editing requires permission and an idle round.");
        plan.requireFits(live.dimension(), live.world());

        // Count unavailable positions too. Reject oversized passes before querying chunks.
        var targets = new LinkedHashSet<Point>();
        for (int sector = 0; sector < plan.sectors().size(); sector++) {
            for (Team team : Team.values()) {
                var grid = new SpawnPreview(plan, live.dimension(), live.world(), sector, team);
                for (var column : grid.columns()) {
                    targets.addAll(column);
                    if (targets.size() > budget)
                        throw new IllegalArgumentException("Deployment exceeds the preview sample budget.");
                }
            }
        }

        var samples = new HashMap<Point, Sample>();
        for (Point feet : targets) {
            if (loadedNeighborhood(feet))
                source.observe(feet).ifPresent(sample -> samples.put(feet, sample));
        }
        requireCurrent(live);
        generation = Math.incrementExact(generation);
        return new Terrain(generation, samples);
    }

    // A protruding collision shape may originate one cell away, even across a chunk edge.
    // Only the requested feet point is a candidate. Arithmetic shifts floor negative coordinates.
    private boolean loadedNeighborhood(Point feet) {
        int maxX = (feet.x() + 1) >> 4, maxZ = (feet.z() + 1) >> 4;
        for (int x = (feet.x() - 1) >> 4; x <= maxX; x++) {
            for (int z = (feet.z() - 1) >> 4; z <= maxZ; z++) {
                if (!source.loaded(x, z)) return false;
            }
        }
        return true;
    }
}
