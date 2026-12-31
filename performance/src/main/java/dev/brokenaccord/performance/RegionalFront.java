package dev.brokenaccord.performance;

import java.util.*;

/**
 * In-memory prototype. One ledger owns a squad at every detail level.
 * All mutations are batched on the creating thread. No world/chunk access.
 */
public final class RegionalFront {
    public enum Detail { LOCAL, SQUAD, REGION }
    public record Region(long x, long z) {}
    public record State(UUID squad, Region region, UUID objective, Detail detail, long version,
                        int surviving, int losses, long supplies, long coarseSteps,
                        Region destination, int travelSteps) {}

    private static final class Entry {
        final List<UUID> members;
        State state;
        Entry(State initial, List<UUID> ids) { state = initial; members = new ArrayList<>(ids); }
    }

    private final Thread owner = Thread.currentThread();
    private final Map<UUID,Entry> squads = new HashMap<>();
    private final Set<UUID> identities = new HashSet<>();
    private final ArrayDeque<Entry> rotation = new ArrayDeque<>();

    private void check() {
        if (owner != Thread.currentThread()) throw new IllegalStateException("Wrong ledger thread");
    }

    public static Detail detail(double blocks, boolean relevant, Detail previous) {
        if (!Double.isFinite(blocks) || blocks < 0) throw new IllegalArgumentException("Distance");
        if (relevant || blocks <= (previous == Detail.LOCAL ? 112 : 96)) return Detail.LOCAL;
        if (blocks <= (previous == Detail.REGION ? 448 : 512)) return Detail.SQUAD;
        return Detail.REGION;
    }

    /** Every-tick callers only. Never postpone live damage, movement or target validation. */
    public static boolean due(UUID squad, int tick, Detail detail, boolean urgent) {
        return dueOnPass(squad, tick, 1, detail, urgent);
    }

    /** Call once per regularly spaced pass. Assign phases to passes the caller can actually visit. */
    public static boolean dueOnPass(UUID squad, long tick, int step, Detail detail, boolean urgent) {
        if (urgent) return true;
        int period = switch (detail) { case LOCAL -> 5; case SQUAD -> 20; case REGION -> 200; };
        int phases = phases(step, period);
        return Math.floorMod(Math.floorDiv(tick, step), phases) == Math.floorMod(squad.hashCode(), phases);
    }

    /** Stagger optional observations by stable side and slot, independent of casualties and enemy counts. */
    public static boolean slotDue(int side, int slot, long tick, int step, int period) {
        if ((side != 0 && side != 1) || slot < 0) throw new IllegalArgumentException("Side or slot");
        int phases = phases(step, period);
        long offset = (long) slot + side * (phases / 2);
        return Math.floorMod(Math.floorDiv(tick, step), phases) == offset % phases;
    }

    private static int phases(int step, int period) {
        if (step <= 0 || period <= 0 || period % step != 0)
            throw new IllegalArgumentException("Refresh period must be a positive multiple of the pass interval");
        return period / step;
    }

    public State register(UUID id, Region region, UUID objective, List<UUID> members, long supplies) {
        check();
        Objects.requireNonNull(id);
        Objects.requireNonNull(region);
        Objects.requireNonNull(objective);
        if (squads.size() >= 4096 || squads.containsKey(id) || supplies < 0
                || members.isEmpty() || members.size() > 64) throw new IllegalArgumentException("Registration");
        var copy = List.copyOf(members);
        if (new HashSet<>(copy).size() != copy.size() || copy.stream().anyMatch(identities::contains))
            throw new IllegalArgumentException("Overlapping member IDs");
        var initial = new State(id, region, objective, Detail.REGION, 0, copy.size(), 0, supplies, 0, region, 0);
        var entry = new Entry(initial, copy);
        identities.addAll(copy);
        squads.put(id, entry);
        rotation.addLast(entry);
        return initial;
    }

    public State state(UUID id) {
        check();
        return Objects.requireNonNull(squads.get(id)).state;
    }

    public List<UUID> localMembers(UUID id) {
        var current = state(id);
        if (current.detail != Detail.LOCAL) return List.of();
        return List.copyOf(squads.get(id).members);
    }

    /** A stale snapshot or repeated loss aborts the whole transaction before mutation. */
    public Optional<State> change(State expected, Detail next, Region destination, UUID objective,
                                  Set<UUID> lost, long spent) {
        check();
        var entry = squads.get(expected.squad);
        if (entry == null || !entry.state.equals(expected) || spent < 0 || spent > expected.supplies
                || lost.size() > expected.surviving || !entry.members.containsAll(lost)) return Optional.empty();
        Objects.requireNonNull(next);
        Objects.requireNonNull(destination);
        Objects.requireNonNull(objective);
        boolean sameOrder = destination.equals(expected.region) && objective.equals(expected.objective);
        var updated = new State(expected.squad, destination, objective, next, expected.version + 1,
                expected.surviving - lost.size(), expected.losses + lost.size(),
                expected.supplies - spent, expected.coarseSteps,
                sameOrder ? expected.destination : destination, sameOrder ? expected.travelSteps : 0);
        if (!lost.isEmpty()) entry.members.removeAll(lost);
        entry.state = updated;
        return Optional.of(updated);
    }

    /** Travel pauses when the squad is promoted or lacks supplies. */
    public Optional<State> march(State expected, Region destination, int steps) {
        check();
        var entry = squads.get(expected.squad);
        if (entry == null || !entry.state.equals(expected) || expected.detail != Detail.REGION
                || expected.surviving == 0 || steps <= 0 || destination == null) return Optional.empty();
        entry.state = new State(expected.squad, expected.region, expected.objective, expected.detail,
                expected.version + 1, expected.surviving, expected.losses, expected.supplies,
                expected.coarseSteps, destination, steps);
        return Optional.of(entry.state);
    }

    /** One fair, capped abstract time slice. Supply cost is a scenario input, never a live inventory edit. */
    public int advance(int budget, int supplyCost) {
        check();
        if (budget < 0 || budget > 32 || supplyCost < 0) throw new IllegalArgumentException("Budget");
        int changed = 0;
        for (int i = 0; i < Math.min(budget, rotation.size()); i++) {
            Entry entry = rotation.removeFirst();
            rotation.addLast(entry);
            var s = entry.state;
            if (s.detail != Detail.REGION || s.surviving == 0) continue;
            boolean supplied = s.supplies >= supplyCost;
            int remaining = supplied && s.travelSteps > 0 ? s.travelSteps - 1 : s.travelSteps;
            Region location = remaining == 0 ? s.destination : s.region;
            entry.state = new State(s.squad, location, s.objective, s.detail, s.version + 1,
                    s.surviving, s.losses, supplied ? s.supplies - supplyCost : s.supplies, s.coarseSteps + 1,
                    s.destination, remaining);
            changed++;
        }
        return changed;
    }
}
