package org.brokenaccord.villageadapter;

import java.util.HashMap;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.placement.VillagePlacement;
import org.brokenaccord.placement.VillagePlacement.Cell;
import org.brokenaccord.placement.VillagePlacement.Context;
import org.brokenaccord.placement.VillagePlacement.Snapshot;
import org.brokenaccord.placement.VillagePlacement.Terrain;
import org.brokenaccord.village.VillageBlueprint;
import org.brokenaccord.village.VillageBlueprint.Material;
import org.brokenaccord.village.VillageBlueprint.Placement;

/** Explicit server-thread operation. No hooks, persistence, world creation or automatic retries. */
public final class VillageAdapter {
    public enum State { SCANNING, PLACING, COMPLETE, ABORTED }

    /**
     * Main's attestation from its private creation flow, never from save metadata or a client.
     * Use a fresh session for this opening and confirmation. While monitored, any external
     * change anywhere in the survey (including entities, chunks, permissions or the plan)
     * must invalidate revision permanently, even if later undone. Deny if coverage is lost.
     */
    public record Proof<L>(L level, VillageBlueprint village, UUID session, long revision,
                           boolean newlyCreated, boolean disposable, boolean optedIn, boolean monitored) {}

    /** One claim, including failed starts. Main must never issue a second permit for this demo. */
    public static final class Permit<L> {
        private final Proof<L> confirmed;
        private final Supplier<Proof<L>> current;
        private boolean claimed;

        public Permit(Proof<L> confirmed, Supplier<Proof<L>> current) {
            this.confirmed = Objects.requireNonNull(confirmed);
            this.current = Objects.requireNonNull(current);
        }

        private synchronized void claim(L level, VillageBlueprint village) {
            if (claimed) throw new IllegalStateException("Demo permit already consumed.");
            claimed = true;
            if (level == null || level != confirmed.level() || village == null || village != confirmed.village()
                    || confirmed.session() == null || confirmed.revision() < 0 || !confirmed.newlyCreated()
                    || !confirmed.disposable() || !confirmed.optedIn() || !confirmed.monitored())
                throw new IllegalStateException("Missing fresh, monitored demo approval.");
        }

        private void check() {
            Proof<L> live = current.get();
            if (live == null || live.level() != confirmed.level() || live.village() != confirmed.village()
                    || !confirmed.equals(live))
                throw new IllegalStateException("Demo approval or arena changed.");
        }
    }

    // Package seam for exercising the entire cursor and write lifecycle without a game bootstrap.
    interface Arena {
        void requirePrivateFlatServer();
        long tick();
        Bounds limits();
        void requireLoaded(Bounds area);
        void resolvePalette();
        Cell sample(Point point);
        boolean put(Placement placement);
        boolean matches(Placement placement);
    }

    private final Arena arena;
    private final Permit<?> permit;
    private final Context initial;
    private final VillagePlacement cursor;
    private final int ground;
    private long lastTick = -1;
    private boolean stepping;
    private Placement pending;
    private State state = State.SCANNING;

    public static VillageAdapter begin(ServerLevel level, VillageBlueprint village,
                                       Permit<ServerLevel> permit, int batchSize) {
        return new VillageAdapter(level, village, permit, batchSize, new ServerArena(level));
    }

    <L> VillageAdapter(L level, VillageBlueprint village, Permit<L> permit, int batchSize, Arena arena) {
        this.arena = arena;
        this.permit = Objects.requireNonNull(permit);
        permit.claim(level, village);
        arena.requirePrivateFlatServer();
        permit.check();
        village.plan().requireFits("minecraft:overworld", arena.limits());
        ground = village.clearance().min().y() - 1;
        initial = context();
        cursor = new VillagePlacement(village, initial, batchSize);
        arena.resolvePalette();
    }

    public State state() {
        return state;
    }

    /** Only this exact transition may be provisionally attributed to this adapter by Main's monitor. */
    public Placement pendingWrite() {
        return pending;
    }

    private Context context() {
        arena.requirePrivateFlatServer();
        permit.check();
        var proof = permit.confirmed;
        Bounds limits = arena.limits();
        arena.requireLoaded(proof.village().plan().bounds());
        return new Context(proof.session(), proof.revision(), "minecraft:overworld", limits,
                proof.newlyCreated() && proof.disposable(), proof.optedIn(), true);
    }

    /** Call at most once per server tick. On any failure discard this disposable demo. */
    public State step() {
        if (state == State.ABORTED || state == State.COMPLETE)
            throw new IllegalStateException("Closed village placement.");
        if (stepping) {
            abort();
            throw new IllegalStateException("Recursive village placement.");
        }
        stepping = true;
        boolean accepted = false;
        try {
            Context before = context();
            long tick = arena.tick();
            if (tick <= lastTick || !initial.equals(before))
                throw new IllegalStateException("Stale village tick or changed limits.");
            var cells = new HashMap<Point, Cell>();
            for (Point point : cursor.positions()) cells.put(point, arena.sample(point));
            var sample = new Snapshot(before, tick, cursor.step(), cells);
            var batch = cursor.advance(sample, context(), arena.tick());
            for (Placement placement : batch) apply(placement, tick);
            requireCurrent(tick);
            lastTick = tick;
            state = switch (cursor.phase()) {
                case SCAN -> State.SCANNING;
                case PLACE -> State.PLACING;
                case EXHAUSTED -> State.COMPLETE;
                case ABORTED -> State.ABORTED;
            };
            accepted = true;
            return state;
        } finally {
            stepping = false;
            if (!accepted) abort();
        }
    }

    private void requireCurrent(long tick) {
        if (!initial.equals(context()) || arena.tick() != tick || state == State.ABORTED)
            throw new IllegalStateException("Village placement interrupted.");
    }

    private void apply(Placement placement, long tick) {
        Point point = placement.position();
        Cell cell = arena.sample(point);
        Terrain expected = point.y() == ground ? Terrain.GRASS_BLOCK : Terrain.AIR;
        if (cell.terrain() != expected || cell.occupied() || cell.blockEntity())
            throw new IllegalStateException("Changed destination at " + point);
        requireCurrent(tick);
        // Only an intact grass tile can already match the blueprint. Never clear or replace other builds.
        if (placement.material() != Material.GRASS) {
            pending = placement;
            try {
                if (!arena.put(placement)) throw new IllegalStateException("Village write failed at " + point);
            } finally {
                pending = null;
            }
            requireCurrent(tick);
        }
        if (!arena.matches(placement)) throw new IllegalStateException("Village readback failed at " + point);
        requireCurrent(tick);
    }

    public void abort() {
        if (state != State.COMPLETE) {
            state = State.ABORTED;
            cursor.abort();
        }
    }
}
