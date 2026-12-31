package org.brokenaccord.squadcontroller;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.brokenaccord.cover.CoverSelector;
import org.brokenaccord.coversampling.CoverSampler;
import org.brokenaccord.infantry.InfantryTactics;
import org.brokenaccord.infantry.InfantryTactics.Assignment;
import org.brokenaccord.infantry.InfantryTactics.Contact;
import org.brokenaccord.infantry.InfantryTactics.Intent;
import org.brokenaccord.infantry.InfantryTactics.Point;
import org.brokenaccord.infantry.InfantryTactics.Pressure;
import org.brokenaccord.infantry.InfantryTactics.Role;
import org.brokenaccord.infantry.InfantryTactics.Scope;
import org.brokenaccord.infantry.InfantryTactics.Snapshot;
import org.brokenaccord.pathrecovery.PathRecovery;

/**
 * One instance per built-in squad and match, confined to the server thread.
 * Call after target validation and before issuing any movement. Callbacks are read-only
 * and never retained. The returned points are movement and optional look hints only.
 */
public final class SquadController {
    public static final int MAX_MEMBERS = 16;
    private static final int SAMPLE_INTERVAL = 10;

    public record Front(int sector, CoverSampler.Area area, Pressure pressure, int secondsLeft, int tickets) {
        public Front {
            Objects.requireNonNull(area);
            Objects.requireNonNull(pressure);
            if (sector < 0 || secondsLeft < 1 || tickets < 1) throw new IllegalArgumentException("Inactive front");
        }
    }

    /**
     * Supply live UUIDs, validated slots, personal sight and path answers. Ordered is the
     * destination actually issued last pass, empty when no movement was ordered. Friends
     * contains only outside-squad allies and their reservations. Advance revision on retask.
     */
    public record Member(UUID id, long revision, Point position, Optional<Point> ordered,
                         Point slot, boolean onPoint, int nearby, Optional<Point> rally,
                         Optional<Assignment> assignment, Optional<Contact> visible,
                         List<Point> friends, CoverSampler.Paths paths) {
        public Member {
            Objects.requireNonNull(id);
            Objects.requireNonNull(position);
            Objects.requireNonNull(ordered);
            Objects.requireNonNull(slot);
            Objects.requireNonNull(rally);
            Objects.requireNonNull(assignment);
            Objects.requireNonNull(visible);
            Objects.requireNonNull(paths);
            if (friends.size() > CoverSelector.MAX_FRIENDS) throw new IllegalArgumentException("Too many friends");
            friends = List.copyOf(friends);
        }
    }

    /** Missing, old or out-of-area ground gives no detour. Sample only when called. */
    public record Ground(long observed, PathRecovery.Terrain terrain) {
        public Ground {
            Objects.requireNonNull(terrain);
        }
    }

    @FunctionalInterface
    public interface Recovery {
        Optional<Ground> sample(UUID soldier, Point position);
    }

    public record Order(Intent intent, Point destination, Optional<Point> watch,
                        boolean requestRepath, boolean takingCover) {}

    private record Survey(long tick, long turn, Point from, List<CoverSelector.Candidate> candidates) {
        // A path checked from a different position cannot establish new access.
        List<CoverSelector.Candidate> at(Point position) {
            return from.equals(position) ? candidates : List.of();
        }
    }

    private record Prepared(Member actor, Snapshot now, PathRecovery.Memory moved, Optional<State> old) {
        InfantryTactics.Member tacticalMember() {
            return new InfantryTactics.Member(now, old.map(State::tactics));
        }

        long since() { return old.map(State::since).orElse(now.tick()); }
    }

    private record State(InfantryTactics.Memory tactics, PathRecovery.Memory movement,
                         CoverSelector.Memory cover, Survey survey, long since,
                         Point slot, Optional<Assignment> assignment) {
        State forget(UUID actor) {
            return new State(tactics.forget(actor), movement, cover, survey, since, slot, assignment);
        }
    }

    private final UUID match;
    private final Role role;
    private Map<UUID, State> states = new HashMap<>();
    private long lastTick = -1;
    private Front lastFront;

    public SquadController(UUID match, Role role) {
        this.match = Objects.requireNonNull(match);
        this.role = Objects.requireNonNull(role);
    }

    /** Broadcast confirmed removals and team changes to every squad between passes. */
    public void remove(UUID actor) {
        states.remove(actor);
        states.replaceAll((id, state) -> state.forget(actor));
    }

    public void clear() {
        states.clear();
        lastTick = -1;
        lastFront = null;
    }

    /** Submit the complete living squad, including an empty list after a wipe. */
    public Map<UUID, Order> orders(long tick, Front front, List<Member> living,
                                   CoverSampler.Terrain terrain, Recovery recovery) {
        Objects.requireNonNull(front);
        Objects.requireNonNull(terrain);
        Objects.requireNonNull(recovery);
        if (tick <= lastTick || lastFront != null && front.sector < lastFront.sector)
            throw new IllegalArgumentException("Stale squad pass");
        if (living.size() > MAX_MEMBERS) throw new IllegalArgumentException("Oversized squad");
        List<Member> roster = List.copyOf(living);
        boolean sameFront = lastFront != null && front.sector == lastFront.sector && front.area.equals(lastFront.area);
        var center = front.area.center();
        var goal = new Point(center.x() + 0.5, center.y(), center.z() + 0.5);
        var ids = new HashSet<UUID>();
        var squad = new ArrayList<Prepared>();
        for (Member m : roster) {
            ids.add(m.id);
            var scope = new Scope(match, front.sector, m.id, role);
            var assignment = m.assignment.filter(a -> a.scope().equals(scope) && a.revision() == m.revision);
            var old = Optional.ofNullable(states.get(m.id)).filter(s -> sameFront
                    && s.movement.revision() == m.revision && s.slot.equals(m.slot) && s.assignment.equals(assignment));
            var observed = PathRecovery.observe(new PathRecovery.Observation(scope, m.revision, tick,
                    m.position, m.ordered), old.filter(s -> !m.onPoint && m.ordered.isPresent()).map(State::movement));
            var objective = new InfantryTactics.Objective(m.slot, goal, m.onPoint, front.pressure,
                    front.secondsLeft, front.tickets);
            var allies = new InfantryTactics.Squad(roster.size() - 1, m.nearby, m.rally);
            var now = new Snapshot(scope, tick, objective, allies, m.visible, observed.blocked(), m.revision, assignment);
            squad.add(new Prepared(m, now, observed, old));
        }
        for (Member m : roster) {
            if (m.visible.map(Contact::opponent).filter(ids::contains).isPresent())
                throw new IllegalArgumentException("Squadmate supplied as hostile");
        }

        Map<UUID, InfantryTactics.Decision> decisions = squad.isEmpty() ? Map.of()
                : InfantryTactics.decideSquad(squad.stream().map(Prepared::tacticalMember).toList());
        var cover = new ArrayList<CoverSelector.Member>();
        var surveys = new ArrayList<Survey>();
        for (Prepared p : squad) {
            Member m = p.actor;
            var decision = decisions.get(m.id);
            var moved = p.moved;
            if (decision.requestRepath()) {
                var ground = recovery.sample(m.id, m.position).filter(g -> g.observed == tick
                        && front.area.active().contains(g.terrain.bounds())).map(Ground::terrain)
                        .orElseGet(() -> new PathRecovery.Terrain(front.area.active(), Set.of()));
                moved = PathRecovery.reroute(moved, decision, ground);
            }
            var survey = survey(p, decision, moved, front.area, terrain);
            surveys.add(survey);
            cover.add(new CoverSelector.Member(p.now, decision, moved,
                    survey == null ? List.of() : survey.at(m.position), m.friends, p.old.map(State::cover)));
        }

        Map<UUID, CoverSelector.Memory> selected = cover.isEmpty() ? Map.of() : CoverSelector.selectSquad(cover);
        UUID advance = reserveAdvance(cover, selected);
        var next = new HashMap<UUID, State>();
        var result = new HashMap<UUID, Order>();
        for (int i = 0; i < cover.size(); i++) {
            var member = cover.get(i);
            Snapshot now = member.snapshot();
            UUID id = now.scope().soldier();
            var decision = member.order();
            var memory = selected.get(id);
            if (role == Role.ATTACKER && (front.tickets == 1 || id.equals(advance)) && pauses(memory)) {
                memory = new CoverSelector.Memory(memory.scope(), memory.revision(), tick, Optional.empty(),
                        memory.window(), memory.lastPick(), memory.left());
            }
            var destination = CoverSelector.steer(memory, decision, member.movement());
            result.put(id, new Order(decision.intent(), destination, decision.watch(),
                    decision.requestRepath(), memory.claim().isPresent()));
            next.put(id, new State(decision.memory(), member.movement(), memory, surveys.get(i),
                    squad.get(i).since(), now.objective().slot(), now.assignment()));
        }
        // Commit only after both whole-squad decisions succeed. Absent actors expire here.
        states = next;
        lastTick = tick;
        lastFront = front;
        return Map.copyOf(result);
    }

    private static Survey survey(Prepared p, InfantryTactics.Decision decision, PathRecovery.Memory moved,
                                 CoverSampler.Area area, CoverSampler.Terrain terrain) {
        Survey last = p.old.map(State::survey).orElse(null);
        long tick = p.now.tick();
        if (decision.memory().lastSeen().isEmpty() || moved.blocked() || moved.detour().isPresent()
                || decision.intent() == Intent.REGROUP || last != null && tick - last.tick < SAMPLE_INTERVAL)
            return last;
        long turn = last == null ? 0 : last.turn + 1;
        var claim = p.old.flatMap(s -> s.cover.claim()).map(c -> c.spot().cell());
        var request = new CoverSampler.Request(p.actor.position, tick, turn, claim);
        // Even a young observation may predate this deployment, assignment or sector.
        long since = p.since();
        var sample = CoverSampler.sample(request, area,
                cell -> terrain.read(cell).filter(r -> r.observed() >= since),
                (from, to) -> p.actor.paths.check(from, to).filter(w -> w.observed() >= since),
                CoverSampler.Limits.STANDARD);
        return new Survey(tick, turn, p.actor.position, sample.candidates());
    }

    /** A cover pause must not take the last mobile attacker while others regroup or recover. */
    private static UUID reserveAdvance(List<CoverSelector.Member> squad, Map<UUID, CoverSelector.Memory> selected) {
        UUID lead = null;
        for (var member : squad) {
            if (member.order().intent() == Intent.SECURE) return null;
            if (member.order().intent() != Intent.ADVANCE || member.movement().blocked()
                    || member.movement().detour().isPresent()) continue;
            UUID id = member.snapshot().scope().soldier();
            if (!pauses(selected.get(id))) return null;
            if (lead == null || id.compareTo(lead) < 0) lead = id;
        }
        return lead;
    }

    private static boolean pauses(CoverSelector.Memory memory) {
        return memory.claim().filter(c -> !c.spot().onPoint()).isPresent();
    }
}
