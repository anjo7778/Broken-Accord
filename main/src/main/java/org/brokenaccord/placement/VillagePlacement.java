package org.brokenaccord.placement;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.village.VillageBlueprint;
import org.brokenaccord.village.VillageBlueprint.Placement;

/**
 * Single-owner cursor for one confirmed disposable flat arena. No world access.
 * First inspect the entire floor and clearance, then inspect each group of
 * destinations again immediately before handing its placements to Main.
 */
public final class VillagePlacement {
    public static final int MAX_SCAN = 1_024;
    public static final int MAX_BATCH = 256;
    public static final int MAX_CELLS = 121 * 65 * 10;

    public enum Phase { SCAN, PLACE, EXHAUSTED, ABORTED }
    public enum Terrain { UNLOADED, GRASS_BLOCK, AIR, OTHER }

    /**
     * Main mints a fresh session per world opening and confirmation. Invalidate
     * the revision for any external arena, occupancy or authorization change,
     * even between scan steps. Only verified writes by this cursor are exempt.
     * areaLoaded covers the whole footprint, including partially covered chunks.
     */
    public record Context(UUID session, long revision, String dimension, Bounds limits,
                          boolean disposableFlat, boolean optedIn, boolean areaLoaded) {
        public Context {
            Objects.requireNonNull(session);
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(limits);
            if (revision < 0) throw new IllegalArgumentException("Negative arena revision.");
        }
    }

    /** Classify only the original safe flat grass surface and dry, empty air as usable. */
    public record Cell(Terrain terrain, boolean occupied, boolean blockEntity) {
        public Cell {
            Objects.requireNonNull(terrain);
        }
    }

    /** One complete observation of the requested positions, keyed by absolute block coordinates. */
    public record Snapshot(Context context, long tick, int step, Map<Point, Cell> cells) {
        public Snapshot {
            Objects.requireNonNull(context);
            if (cells.size() > MAX_SCAN) throw new IllegalArgumentException("Oversized placement sample.");
            cells = Map.copyOf(cells);
        }
    }

    private final Context initial;
    private final List<Placement> placements;
    private final int batchSize;
    private final Point floor;
    private final int width;
    private final int layer;
    private final int cellCount;
    private Phase phase = Phase.SCAN;
    private int offset;
    private int step;
    private long lastTick = -1;

    public VillagePlacement(VillageBlueprint blueprint, Context initial, int batchSize) {
        if (batchSize < 1 || batchSize > MAX_BATCH)
            throw new IllegalArgumentException("Invalid placement batch size.");
        if (!initial.disposableFlat() || !initial.optedIn() || !initial.areaLoaded())
            throw new IllegalArgumentException("Require a confirmed, loaded disposable flat arena.");
        blueprint.plan().requireFits(initial.dimension(), initial.limits());
        this.initial = initial;
        this.batchSize = batchSize;
        placements = blueprint.placements();
        Bounds clear = blueprint.clearance();
        floor = new Point(clear.min().x(), clear.min().y() - 1, clear.min().z());
        width = clear.max().x() - floor.x() + 1;
        layer = Math.multiplyExact(width, clear.max().z() - floor.z() + 1);
        cellCount = Math.multiplyExact(layer, clear.max().y() - floor.y() + 1);
        if (cellCount > MAX_CELLS || placements.size() > VillageBlueprint.MAX_PLACEMENTS)
            throw new IllegalArgumentException("Village exceeds the placement budget.");
        Bounds surveyed = new Bounds(floor, clear.max());
        if (!blueprint.plan().bounds().contains(surveyed))
            throw new IllegalArgumentException("Survey outside the battlefield.");
        for (Placement p : placements)
            if (!surveyed.contains(p.position()))
                throw new IllegalArgumentException("Placement outside the survey.");
    }

    public Phase phase() {
        return phase;
    }

    public int step() {
        return step;
    }

    /** Sample exactly these cells without loading chunks. Terminal cursors request nothing. */
    public List<Point> positions() {
        if (phase == Phase.PLACE)
            return nextBatch().stream().map(Placement::position).toList();
        if (phase != Phase.SCAN) return List.of();
        int end = Math.min(offset + MAX_SCAN, cellCount);
        var points = new ArrayList<Point>(end - offset);
        for (int i = offset; i < end; i++)
            points.add(new Point(floor.x() + i % width, floor.y() + i / layer,
                    floor.z() + (i % layer) / width));
        return List.copyOf(points);
    }

    private List<Placement> nextBatch() {
        return placements.subList(offset, Math.min(placements.size(), offset + batchSize));
    }

    /**
     * Supply independently refreshed server context and tick at consumption.
     * Returns no writes during SCAN, including the last scan step. Any failed
     * check retires this cursor. Apply a returned batch immediately, in order,
     * and abort on any failed live check, write or readback. EXHAUSTED only
     * means the final batch was issued.
     */
    public List<Placement> advance(Snapshot sample, Context current, long tick) {
        if (phase == Phase.ABORTED || phase == Phase.EXHAUSTED)
            throw new IllegalStateException("Placement cursor is closed.");
        try {
            if (!initial.equals(current) || !initial.equals(sample.context())
                    || sample.step() != step || sample.tick() != tick || tick < 0 || tick < lastTick)
                throw new IllegalStateException("Stale or unsafe village observation.");
            List<Point> requested = positions();
            if (sample.cells().size() != requested.size())
                throw new IllegalStateException("Incomplete or unexpected village sample.");
            for (Point point : requested) {
                Cell cell = sample.cells().get(point);
                if (cell == null || cell.terrain() == Terrain.UNLOADED)
                    throw new IllegalStateException("Unavailable cell at " + point);
                if (cell.occupied() || cell.blockEntity())
                    throw new IllegalStateException("Entity or block entity at " + point);
                Terrain required = point.y() == floor.y() ? Terrain.GRASS_BLOCK : Terrain.AIR;
                if (cell.terrain() != required)
                    throw new IllegalStateException("Expected " + required + " at " + point);
            }
            lastTick = tick;
            step++;
            if (phase == Phase.SCAN) {
                offset += requested.size();
                if (offset == cellCount) {
                    phase = Phase.PLACE;
                    offset = 0;
                }
                return List.of();
            }
            List<Placement> batch = List.copyOf(nextBatch());
            offset += batch.size();
            if (offset == placements.size()) phase = Phase.EXHAUSTED;
            return batch;
        } catch (RuntimeException failure) {
            abort();
            throw failure;
        }
    }

    /** Also call on cancellation, an interrupted sample or a partially applied batch. */
    public void abort() {
        phase = Phase.ABORTED;
    }
}
