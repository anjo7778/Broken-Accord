package org.brokenaccord.infantry;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One deterministic movement decision per built-in soldier. Main owns the order pass,
 * contact validation, navigation and firing. No world, entity or provider references.
 */
public final class InfantryTactics {
    private InfantryTactics() {}

    static final int MEMORY_TICKS = 40;
    static final int REGROUP_TICKS = 40;
    static final int REGROUP_REARM_TICKS = 120;
    static final int REPATH_TICKS = 20;
    static final int FINAL_PUSH_SECONDS = 15;
    private static final long NEVER = -1;

    public enum Role { ATTACKER, DEFENDER }
    public enum Pressure { QUIET, CAPTURING, CONTESTED }
    public enum Intent { ADVANCE, SECURE, REGROUP, RETURN, COUNTERATTACK, HOLD }

    /** Use the live actor UUID, not a reusable slot. Change match on every restart. */
    public record Scope(UUID match, int sector, UUID soldier, Role role) {
        public Scope {
            Objects.requireNonNull(match);
            Objects.requireNonNull(soldier);
            Objects.requireNonNull(role);
            if (sector < 0) throw new IllegalArgumentException("Negative sector");
        }
    }

    public record Point(double x, double y, double z) {
        public Point {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
                throw new IllegalArgumentException("Non-finite position");
        }
    }

    /** Both destinations must be inside the active sector. Pressure is public capture state. */
    public record Objective(Point slot, Point center, boolean onPoint, Pressure pressure,
                            int secondsLeft, int attackerTickets) {
        public Objective {
            Objects.requireNonNull(slot);
            Objects.requireNonNull(center);
            Objects.requireNonNull(pressure);
            if (secondsLeft < 1 || attackerTickets < 1)
                throw new IllegalArgumentException("Expected an active round");
        }
    }

    /** Exclude self from both counts. Main supplies a reachable rally point near the squad. */
    public record Squad(int otherMembers, int nearby, Optional<Point> rally) {
        public Squad {
            if (nearby < 0 || nearby > otherMembers) throw new IllegalArgumentException("Invalid squad counts");
            Objects.requireNonNull(rally);
        }

        boolean isolated() { return otherMembers > 0 && nearby == 0; }
    }

    /** Main resolves a validated in-sector TacticalPlan position, never an arbitrary graph node. */
    public record Assignment(Scope scope, long revision, Point position) {
        public Assignment {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(position);
        }
    }

    /** A copy of Main's single selected, currently visible opponent at this order tick. */
    public record Contact(UUID opponent, Point position) {
        public Contact {
            Objects.requireNonNull(opponent);
            Objects.requireNonNull(position);
        }
    }

    public record Snapshot(Scope scope, long tick, Objective objective, Squad squad,
                           Optional<Contact> visible, boolean blocked, long planRevision,
                           Optional<Assignment> assignment) {
        public Snapshot {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(objective);
            Objects.requireNonNull(squad);
            Objects.requireNonNull(visible);
            Objects.requireNonNull(assignment);
            if (tick < 0) throw new IllegalArgumentException("Negative battle tick");
            if (visible.isPresent() && visible.get().opponent.equals(scope.soldier))
                throw new IllegalArgumentException("Self contact");
        }
    }

    public record Sighting(Contact contact, long tick) {
        public Sighting {
            Objects.requireNonNull(contact);
            if (tick < 0) throw new IllegalArgumentException("Negative sighting tick");
        }
    }

    /** Keep only the returned state for the next pass. Timer values of -1 mean never started. */
    public record Memory(Scope scope, long tick, Optional<Sighting> lastSeen,
                         long regroupStart, long lastRepath) {
        public Memory {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(lastSeen);
            if (tick < 0 || regroupStart < NEVER || regroupStart > tick || lastRepath < NEVER
                    || lastRepath > tick || lastSeen.isPresent() && lastSeen.get().tick > tick)
                throw new IllegalArgumentException("Inconsistent memory ticks");
        }

        /** Clear a confirmed removal or faction change without resetting movement timers. */
        public Memory forget(UUID opponent) {
            if (lastSeen.isEmpty() || !lastSeen.get().contact.opponent.equals(opponent)) return this;
            return new Memory(scope, tick, Optional.empty(), regroupStart, lastRepath);
        }
    }

    /** Watch is a look direction hint only. It never authorizes a target, shot or pursuit. */
    public record Decision(Intent intent, Point destination, Optional<Point> watch,
                           boolean requestRepath, Memory memory) {}

    /** One living built-in squad member. The snapshot and previous memory remain private to this actor. */
    public record Member(Snapshot snapshot, Optional<Memory> previous) {
        public Member {
            Objects.requireNonNull(snapshot);
            Objects.requireNonNull(previous);
        }
    }

    /**
     * Use instead of individual calls for a complete squad in the same order pass.
     * Preserve one mobile attacker when everyone would rally and send at most one mobile
     * defender to the center. UUID order breaks ties independently of roster iteration.
     * No contact or position is copied between members.
     */
    public static Map<UUID, Decision> decideSquad(List<Member> members) {
        List<Member> squad = List.copyOf(members);
        if (squad.isEmpty() || squad.size() > 16) throw new IllegalArgumentException("Expected 1-16 members");
        Snapshot first = squad.getFirst().snapshot;
        Map<UUID, Decision> orders = new HashMap<>();
        Snapshot lead = null;
        boolean pushing = false;
        for (Member member : squad) {
            Snapshot now = member.snapshot;
            UUID id = now.scope.soldier;
            if (!samePass(first, now) || now.squad.otherMembers != squad.size() - 1 || orders.containsKey(id))
                throw new IllegalArgumentException("Incomplete, duplicate or mixed squad");
            Decision order = decide(now, member.previous);
            orders.put(id, order);
            if (order.intent == Intent.SECURE || order.intent == Intent.ADVANCE && !now.blocked)
                pushing = true;
            if (!now.blocked && (order.intent == Intent.REGROUP || order.intent == Intent.COUNTERATTACK)
                    && (lead == null || id.compareTo(lead.scope.soldier) < 0))
                lead = now;
        }

        if (lead != null && !pushing) {
            if (lead.scope.role == Role.ATTACKER) {
                redirect(orders, lead, Intent.ADVANCE);
            } else {
                for (Member member : squad) {
                    Snapshot now = member.snapshot;
                    if (!now.scope.soldier.equals(lead.scope.soldier)
                            && orders.get(now.scope.soldier).intent == Intent.COUNTERATTACK)
                        redirect(orders, now, Intent.RETURN);
                }
            }
        }
        return Map.copyOf(orders);
    }

    private static boolean samePass(Snapshot a, Snapshot b) {
        return a.tick == b.tick && a.scope.match.equals(b.scope.match) && a.scope.sector == b.scope.sector
                && a.scope.role == b.scope.role && a.objective.center.equals(b.objective.center)
                && a.objective.pressure == b.objective.pressure && a.objective.secondsLeft == b.objective.secondsLeft
                && a.objective.attackerTickets == b.objective.attackerTickets;
    }

    private static void redirect(Map<UUID, Decision> orders, Snapshot now, Intent intent) {
        UUID id = now.scope.soldier;
        Decision own = orders.get(id);
        // Keep the original rally deadline even when squad priority overrides movement.
        orders.put(id, new Decision(intent, destination(now, intent), own.watch, own.requestRepath, own.memory));
    }

    /** Pass Optional.empty() on deployment. Ticks increase strictly within a scope. */
    public static Decision decide(Snapshot now, Optional<Memory> previous) {
        Memory prior = previous.filter(m -> m.scope.equals(now.scope)).orElse(null);
        if (prior != null && now.tick <= prior.tick) throw new IllegalArgumentException("Stale order pass");

        Optional<Sighting> seen = now.visible.map(contact -> new Sighting(contact, now.tick));
        if (seen.isEmpty() && prior != null)
            seen = prior.lastSeen.filter(s -> now.tick - s.tick < MEMORY_TICKS);
        Optional<Point> watch = now.visible.isPresent() ? Optional.empty() : seen.map(s -> s.contact.position);

        long lastRepath = prior == null ? NEVER : prior.lastRepath;
        boolean repath = now.blocked && (lastRepath == NEVER || now.tick - lastRepath >= REPATH_TICKS);
        if (repath) lastRepath = now.tick;

        // A moving squadmate crossing the proximity boundary must not restart the window.
        long start = prior == null ? NEVER : prior.regroupStart;
        if (start != NEVER && now.squad.nearby > 0 && now.tick - start >= REGROUP_REARM_TICKS)
            start = NEVER;
        boolean rally = canRegroup(now) && seen.isPresent();
        if (rally && start == NEVER) start = now.tick;
        boolean regroup = rally && now.tick - start < REGROUP_TICKS;

        Intent intent = priority(now, regroup);
        Point destination = destination(now, intent);
        Memory next = new Memory(now.scope, now.tick, seen, start, lastRepath);
        return new Decision(intent, destination, watch, repath, next);
    }

    private static boolean canRegroup(Snapshot now) {
        Objective point = now.objective;
        return now.scope.role == Role.ATTACKER && !point.onPoint && point.pressure == Pressure.QUIET
                && point.secondsLeft > FINAL_PUSH_SECONDS && point.attackerTickets > 1
                && !now.blocked && now.squad.isolated() && now.squad.rally.isPresent();
    }

    private static Intent priority(Snapshot now, boolean regroup) {
        Objective point = now.objective;
        if (now.scope.role == Role.DEFENDER) {
            if (point.onPoint) return Intent.HOLD;
            return point.pressure == Pressure.QUIET ? Intent.RETURN : Intent.COUNTERATTACK;
        }
        if (point.onPoint) return Intent.SECURE;
        return regroup ? Intent.REGROUP : Intent.ADVANCE;
    }

    private static Point destination(Snapshot now, Intent intent) {
        if (now.blocked) return now.objective.slot;
        if (intent == Intent.REGROUP) return now.squad.rally.orElseThrow();
        if (intent == Intent.COUNTERATTACK) return now.objective.center;
        return now.assignment
                .filter(a -> a.revision == now.planRevision && a.scope.equals(now.scope))
                .map(Assignment::position)
                .orElse(now.objective.slot);
    }
}
