package org.brokenaccord.squadruntime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.brokenaccord.coversampling.CoverSampler;
import org.brokenaccord.infantry.InfantryTactics.Contact;
import org.brokenaccord.infantry.InfantryTactics.Point;
import org.brokenaccord.infantry.InfantryTactics.Pressure;
import org.brokenaccord.infantry.InfantryTactics.Role;
import org.brokenaccord.squadcontroller.SquadController;
import org.brokenaccord.squadcontroller.SquadController.Front;
import org.brokenaccord.squadcontroller.SquadController.Member;
import org.brokenaccord.squadcontroller.SquadController.Order;

import static org.brokenaccord.squadruntime.WalkingTerrain.feet;

/** One built-in squad per side for the hosted trial. Nothing here retains a Minecraft entity. */
final class SquadSession {
    record Actor(UUID id, boolean nato, int slot, Point position, Point goal,
                 boolean onPoint, Optional<Contact> visible, boolean grounded) {}
    private record Task(boolean nato, int slot, Point goal) {}
    private record Move(Point destination, double distance, boolean accepted) {}

    private final UUID match = UUID.randomUUID();
    private final SquadController attackers = new SquadController(match, Role.ATTACKER);
    private final SquadController defenders = new SquadController(match, Role.DEFENDER);
    private Map<UUID, Task> roster = Map.of();
    private final Map<UUID, Move> issued = new HashMap<>();
    private Front front;
    private long tick = -1;
    private long natoMoved, edcMoved;

    long natoMoved() { return natoMoved; }
    long edcMoved() { return edcMoved; }
    int retained() { return roster.size() + issued.size(); }

    void reset() {
        attackers.clear();
        defenders.clear();
        roster = Map.of();
        issued.clear();
        front = null;
    }

    Map<UUID, Order> plan(long now, Front next, List<Actor> actors, WalkingTerrain terrain) {
        if (now <= tick || front != null && next.sector() < front.sector())
            throw new IllegalArgumentException("Stale order pass");
        var live = new HashMap<UUID, Task>();
        for (Actor a : actors) {
            if (live.put(a.id, new Task(a.nato, a.slot, a.goal)) != null)
                throw new IllegalArgumentException("Duplicate soldier");
        }
        if (front != null && (front.sector() != next.sector() || !front.area().equals(next.area()))) reset();
        roster.forEach((id, task) -> {
            Task current = live.get(id);
            if (current == null || task.nato != current.nato) {
                attackers.remove(id);
                defenders.remove(id);
            }
            if (!task.equals(current)) issued.remove(id);
        });
        var nato = new ArrayList<Member>();
        var edc = new ArrayList<Member>();
        for (Actor a : actors) {
            Move last = issued.get(a.id);
            int nearby = 0;
            Actor nearest = null;
            for (Actor ally : actors) {
                if (a.nato != ally.nato || a.id.equals(ally.id)) continue;
                double d = distance(a.position, ally.position);
                if (d <= 6) nearby++;
                if (nearest == null || d < distance(a.position, nearest.position)) nearest = ally;
            }
            CoverSampler.Paths paths = (from, to) -> a.grounded && feet(a.position).equals(from)
                    ? terrain.walk(from, to) : Optional.empty();
            Optional<Point> rally = a.nato && !a.onPoint && nearby == 0 && nearest != null
                    && next.pressure() == Pressure.QUIET && next.secondsLeft() > 15 && next.tickets() > 1
                    ? rally(a, nearest, paths) : Optional.empty();
            (a.nato ? nato : edc).add(new Member(a.id, a.slot, a.position,
                    Optional.ofNullable(last).map(Move::destination), a.goal, a.onPoint, nearby,
                    rally, Optional.empty(), a.visible, List.of(), paths));
        }
        SquadController.Recovery recovery = (id, p) -> terrain.recovery(p);
        var result = new HashMap<>(attackers.orders(now, next, nato, terrain, recovery));
        result.putAll(defenders.orders(now, next, edc, terrain, recovery));
        if (!result.keySet().equals(live.keySet())) throw new IllegalStateException("Incomplete orders");

        for (Actor a : actors) {
            Move last = issued.get(a.id);
            if (last != null && last.accepted && now - tick == 5
                    && last.distance - distanceToFront(a.position, next) >= 0.25) {
                if (a.nato) natoMoved++;
                else edcMoved++;
            }
        }
        issued.clear();
        roster = live;
        front = next;
        tick = now;
        return result;
    }

    /** At most one extra walk per isolated attacker. Leave a cell between the pair. */
    private static Optional<Point> rally(Actor actor, Actor ally, CoverSampler.Paths paths) {
        var start = feet(actor.position);
        var other = feet(ally.position);
        int dx = start.x() - other.x(), dz = start.z() - other.z();
        if (Math.abs(dx) + Math.abs(dz) > 12) return Optional.empty();
        int x = other.x(), z = other.z();
        if (Math.abs(dx) >= Math.abs(dz)) x += 2 * Integer.signum(dx);
        else z += 2 * Integer.signum(dz);
        var spot = new Point(x + 0.5, other.y(), z + 0.5);
        return paths.check(start, feet(spot)).filter(CoverSampler.Walk::reachable).map(w -> spot);
    }

    /** A rejected move still gives recovery an attempted destination. Stops never count as progress. */
    void consumed(Actor a, Order order, boolean accepted) {
        Point p = a.position, d = order.destination();
        double dy = p.y() - d.y();
        double horizontal = distance(p, d);
        if (horizontal * horizontal + dy * dy > (order.takingCover() ? 0.25 : 3.0))
            issued.put(a.id, new Move(d, distanceToFront(p, front), accepted));
    }

    private static double distance(Point a, Point b) {
        return Math.hypot(a.x() - b.x(), a.z() - b.z());
    }

    private static double distanceToFront(Point p, Front front) {
        var center = front.area().center();
        return Math.hypot(p.x() - center.x() - 0.5, p.z() - center.z() - 0.5);
    }
}
