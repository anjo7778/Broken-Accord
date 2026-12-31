package org.brokenaccord.griddeployment;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.editorpreview.EditorPreviewService.Roster;
import org.brokenaccord.editorpreview.EditorPreviewService.Terrain;

/**
 * One allocator per server-side match and observation stream. Server thread only.
 * Main owns the live level, due slots and actual placement. Never reuse preview samples.
 */
public final class GridDeployment {
    /** Rebuild from trusted state. Advance revision on external invalidation, even on a switch back. */
    public record Front(long revision, BattlefieldPlan plan, String dimension, Bounds world,
                        int sector, Roster roster) {}

    /** Bots retain their zero-based roster numbers, independent of grid indices. */
    public record Slot(Team team, int number) {
        public static Slot player(Team team) { return new Slot(team, -1); }

        private boolean valid(Roster roster) {
            if (team == null) return false;
            if (number == -1) return roster.reserves(team);
            return number >= 0 && number < bots(roster, team);
        }
    }

    /** Opaque request identity. No position is available until a successful claim. */
    public static final class Batch {
        private final List<Slot> slots;

        private Batch(List<Slot> slots) { this.slots = List.copyOf(slots); }

        public List<Slot> slots() { return slots; }
    }

    private record Pending(Front front, Batch batch, Map<Team, SpawnPreview> grids,
                           Map<Slot, Point> reserved, Set<Slot> remaining) {}

    private long lastGeneration;
    private Front latest;
    private Pending pending;

    /** Seed with the last observation already used on this stream, or -1 for a new stream. */
    public GridDeployment(long lastGeneration) {
        if (lastGeneration < -1) throw new IllegalArgumentException("Invalid observation generation.");
        this.lastGeneration = lastGeneration;
    }

    /** Cancel on interrupted sampling, failed placement, round end or a change of live state. */
    public void cancel() {
        pending = null;
    }

    /** Reserve the entire active front, including the joining player, or return empty. */
    public Optional<Batch> initial(Front live, Terrain terrain) {
        var slots = new ArrayList<Slot>();
        if (live != null && live.roster() != null) {
            Roster roster = live.roster();
            roster.player().ifPresent(team -> slots.add(Slot.player(team)));
            for (Team team : Team.values())
                for (int i = 0; i < bots(roster, team); i++) slots.add(new Slot(team, i));
        }
        return wave(live, slots, terrain);
    }

    /**
     * Replaces any outstanding batch. Supply only due bots and, if deploying, the player.
     * Hold one clear column for the roster's player on a requested side even in a bot-only wave.
     */
    public Optional<Batch> wave(Front live, List<Slot> due, Terrain terrain) {
        cancel();
        if (!fresh(terrain) || !current(live) || due == null || due.isEmpty())
            return Optional.empty();

        Roster roster = live.roster();
        if (due.size() > roster.natoBots() + roster.edcBots() + (roster.player().isPresent() ? 1 : 0))
            return Optional.empty();
        var remaining = new HashSet<Slot>();
        for (Slot slot : due) {
            if (slot == null || !slot.valid(roster) || !remaining.add(slot)) return Optional.empty();
        }

        var grids = new EnumMap<Team, SpawnPreview>(Team.class);
        var reserved = new HashMap<Slot, Point>();
        for (Team team : Team.values()) {
            if (due.stream().noneMatch(slot -> slot.team() == team)) continue;
            // SpawnPreview validates the complete plan and world, then picks at most one
            // actual height per column. Opposite grids lie on opposite sides of the objective.
            SpawnPreview grid;
            try {
                grid = new SpawnPreview(live.plan(), live.dimension(), live.world(), live.sector(), team);
            } catch (IllegalArgumentException invalidPlan) {
                return Optional.empty();
            }
            grids.put(team, grid);
            var clear = grid.inspect(terrain.samples()).clearPositions().iterator();
            if (roster.reserves(team)) {
                if (!clear.hasNext()) return Optional.empty();
                reserved.put(Slot.player(team), clear.next());
            }
            for (Slot slot : due) {
                if (slot.team() != team || slot.number() == -1) continue;
                if (!clear.hasNext()) return Optional.empty();
                reserved.put(slot, clear.next());
            }
        }

        var batch = new Batch(due);
        pending = new Pending(live, batch, grids, reserved, remaining);
        return Optional.of(batch);
    }

    /**
     * Immediately before each placement, supply a new pass over the requested grids.
     * A lost reservation aborts all outstanding claims. Never silently move a slot.
     * Use the returned feet point once, centered at x + 0.5, z + 0.5, in this server turn.
     */
    public Optional<Point> claim(Batch batch, Front live, Slot slot, Terrain terrain) {
        boolean observed = fresh(terrain);
        Pending active = pending;
        if (active == null || active.batch() != batch) return Optional.empty();
        cancel();
        if (!observed || !current(live) || !active.front().equals(live) || !active.remaining().remove(slot))
            return Optional.empty();

        var clear = new HashSet<Point>();
        for (SpawnPreview grid : active.grids().values())
            clear.addAll(grid.inspect(terrain.samples()).clearPositions());
        if (!clear.containsAll(active.reserved().values())) return Optional.empty();

        // Already placed actors may occupy their own cells in the next pass.
        Point feet = active.reserved().remove(slot);
        if (!active.remaining().isEmpty()) pending = active;
        return Optional.of(feet);
    }

    private boolean fresh(Terrain terrain) {
        if (terrain == null || terrain.generation() <= lastGeneration) return false;
        lastGeneration = terrain.generation();
        return true;
    }

    private boolean current(Front live) {
        if (live == null || live.revision() < 0 || live.plan() == null || live.dimension() == null
                || live.world() == null || live.roster() == null || live.sector() < 0
                || live.sector() >= live.plan().sectors().size()) return false;
        if (latest != null && live.revision() <= latest.revision()) return latest.equals(live);
        latest = live;
        return true;
    }

    private static int bots(Roster roster, Team team) {
        return team == Team.NATO ? roster.natoBots() : roster.edcBots();
    }
}
