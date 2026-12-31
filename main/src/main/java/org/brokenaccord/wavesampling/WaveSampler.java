package org.brokenaccord.wavesampling;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.brokenaccord.editorpreview.EditorPreviewService.Terrain;
import org.brokenaccord.griddeployment.GridDeployment;
import org.brokenaccord.griddeployment.GridDeployment.Batch;
import org.brokenaccord.griddeployment.GridDeployment.Front;
import org.brokenaccord.griddeployment.GridDeployment.Slot;

/** Synchronous, single-round observation stream. Main owns all placement and lifecycle decisions. */
public final class WaveSampler {
    public static final int MAX_SAMPLES = 2 * org.brokenaccord.DeploymentLayout.MAX_COLUMNS
            * org.brokenaccord.DeploymentLayout.MAX_ROWS * 9;

    /** Actual round and level instances, compared by identity. */
    public record Active(Object round, Object level, Front front) {}

    @FunctionalInterface
    public interface Authority {
        /** Rebuild from live state. Return null unless active and every listed actor is still due. */
        Active authorize(List<Slot> remaining);
    }

    interface Source {
        boolean isServerThread();
        Object currentLevel();
        String dimension();
        Bounds bounds();
        boolean loaded(int chunkX, int chunkZ);
        Optional<Sample> observe(Point feet);
    }

    private final Source source;
    private final Object round;
    private final Object level;
    private final Authority authority;
    private final int budget;
    private final GridDeployment grid = new GridDeployment(-1);
    private long generation;
    private Front latest;
    private boolean sampling;
    private boolean cancelled;
    private Batch batch;
    private List<Slot> remaining;
    private List<Point> targets;

    WaveSampler(Source source, Object round, Authority authority, int budget) {
        if (budget < 1 || budget > MAX_SAMPLES) throw new IllegalArgumentException("Invalid wave budget.");
        this.source = Objects.requireNonNull(source);
        this.round = Objects.requireNonNull(round);
        this.authority = Objects.requireNonNull(authority);
        this.budget = budget;
        requireServerThread();
        level = Objects.requireNonNull(source.currentLevel());
    }

    /** Supersedes previous work. Supply the complete due roster for initial deployment. */
    public Optional<Batch> wave(Front expected, List<Slot> due) {
        requireServerThread();
        cancel();
        if (sampling || expected == null || expected.roster() == null
                || due == null || due.isEmpty() || due.size() > 2 * org.brokenaccord.DeploymentLayout.MAX_BOTS_PER_SIDE + 1) return Optional.empty();

        var teams = EnumSet.noneOf(Team.class);
        var distinct = new HashSet<Slot>();
        for (Slot slot : due) {
            if (slot == null || slot.team() == null || !distinct.add(slot)) return Optional.empty();
            var roster = expected.roster();
            int bots = slot.team() == Team.NATO ? roster.natoBots() : roster.edcBots();
            if (slot.number() == -1 ? !roster.reserves(slot.team()) : slot.number() < 0 || slot.number() >= bots)
                return Optional.empty();
            teams.add(slot.team());
        }
        remaining = List.copyOf(due);
        cancelled = false;
        sampling = true;
        try {
            if (!authorized(expected)) return Optional.empty();
            // Count every candidate, including unknowns, before any chunk access.
            var points = new ArrayList<Point>();
            try {
                for (Team team : teams) {
                    var preview = new SpawnPreview(expected.plan(), expected.dimension(), expected.world(),
                            expected.sector(), team);
                    for (var column : preview.columns()) {
                        if (points.size() + column.size() > budget) return Optional.empty();
                        points.addAll(column);
                    }
                }
            } catch (IllegalArgumentException invalidPlan) {
                return Optional.empty();
            }
            // Keep only geometry across claims, including the other team's outstanding player hold.
            targets = List.copyOf(points);
            Terrain terrain = observe(expected);
            if (terrain == null) return Optional.empty();
            batch = grid.wave(expected, remaining, terrain).orElse(null);
            return Optional.ofNullable(batch);
        } finally {
            sampling = false;
            if (batch == null) cancel();
        }
    }

    /** Fresh pass per actor. Consume the returned feet position immediately on this server turn. */
    public Optional<Point> claim(Batch request, Slot slot) {
        requireServerThread();
        if (sampling) {
            cancel();
            return Optional.empty();
        }
        if (request == null || request != batch) return Optional.empty();
        sampling = true;
        boolean keep = false;
        try {
            Front expected = latest;
            if (slot == null || !remaining.contains(slot) || !authorized(expected)) return Optional.empty();
            Terrain terrain = observe(expected);
            if (terrain == null) return Optional.empty();
            var feet = grid.claim(request, expected, slot, terrain);
            if (feet.isPresent()) {
                remaining = remaining.stream().filter(other -> !other.equals(slot)).toList();
                keep = !remaining.isEmpty();
            }
            return feet;
        } finally {
            sampling = false;
            if (!keep) cancel();
        }
    }

    /** Also invalidates an in-progress pass, including cancellation inside a callback. */
    public void cancel() {
        requireServerThread();
        cancelled = true;
        grid.cancel();
        batch = null;
        targets = null;
        remaining = null;
    }

    private boolean authorized(Front expected) {
        if (cancelled || source.currentLevel() != level) return false;
        Active live = authority.authorize(remaining);
        if (cancelled || live == null || live.round() != round || live.level() != level) return false;
        Front front = live.front();
        if (front == null || front.revision() < 0 || front.plan() == null || front.roster() == null
                || front.sector() < 0 || front.sector() >= front.plan().sectors().size()) return false;
        // Remember a newer trusted revision even when it interrupts an earlier pass.
        if (latest == null || front.revision() > latest.revision()) latest = front;
        return latest.equals(front) && front.equals(expected) && level == source.currentLevel()
                && source.dimension().equals(front.dimension()) && source.bounds().equals(front.world())
                && !cancelled;
    }

    private Terrain observe(Front expected) {
        var samples = new HashMap<Point, Sample>();
        for (Point feet : targets) {
            if (cancelled) return null;
            if (loadedNeighborhood(feet) && !cancelled)
                source.observe(feet).ifPresent(sample -> samples.put(feet, sample));
        }
        // A dependency may have disappeared while reading a later column.
        for (Point feet : samples.keySet())
            if (cancelled || !loadedNeighborhood(feet)) return null;
        if (!authorized(expected)) return null;
        generation = Math.incrementExact(generation);
        return new Terrain(generation, samples);
    }

    private boolean loadedNeighborhood(Point feet) {
        // Protruding shapes can cross chunk edges. Arithmetic shifts also floor negative coordinates.
        for (int x = (feet.x() - 1) >> 4; x <= (feet.x() + 1) >> 4; x++)
            for (int z = (feet.z() - 1) >> 4; z <= (feet.z() + 1) >> 4; z++)
                if (!source.loaded(x, z)) return false;
        return true;
    }

    private void requireServerThread() {
        if (!source.isServerThread()) throw new IllegalStateException("Wave sampling requires the server thread.");
    }
}
