package org.brokenaccord.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.Objective;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.client.mapview.MapState;
import org.brokenaccord.tacmap.LocalPlayer;
import org.brokenaccord.tacmap.MapArea;
import org.brokenaccord.tacmap.Regroup;
import org.brokenaccord.tacmap.SectorCues;
import org.brokenaccord.tacmap.TacticalMap;

/** Render-thread adapter. Observe only accepted menu snapshots in order. Clear on world exit. */
public final class BattleMap {
    public record Frame(TacticalMap projection, MapState state) {}

    private final SectorCues cues = new SectorCues();
    private List<BattleMenu.Point> route = List.of();
    private BattlefieldPlan geometry;
    private TacticalMap projection;
    private Role role = Role.NONE;
    private Objective objective;

    public void clear() {
        cues.reset();
        route = List.of();
        geometry = null;
        projection = null;
        role = Role.NONE;
        objective = null;
    }

    /** Hide stale positions during a respawn, but let the same round resume its cue. */
    public void observe(View view, long nowMillis) {
        objective = null;
        if (view.stage() == Stage.UNAVAILABLE) return;
        Objective next = view.objective();
        if (view.stage() != Stage.ACTIVE || view.role() == Role.NONE || next == null
                || next.count() != view.route().size() || next.count() > BattlefieldPlan.MAX_SECTORS
                || next.sector() < 1 || next.sector() > next.count()
                || view.dimension() == null || view.dimension().isBlank()) {
            clear();
            return;
        }
        // A view revision can change on an ordinary advance. Compare actual route geometry.
        if (geometry == null || !view.dimension().equals(geometry.dimension()) || !view.route().equals(route)) {
            clear();
            geometry = publicRoute(view);
            if (geometry == null) return;
            route = view.route();
        }
        if (role != view.role()) cues.reset();
        role = view.role();
        objective = next;
        cues.observe(next.sector(), next.count(), next.inside(), nowMillis);
    }

    /** Pass the current local position and camera yaw together, never a tracked entity. */
    public Optional<Frame> frame(String dimension, MapArea area, LocalPlayer me,
                                 long nowMillis, boolean reducedMotion) {
        if (objective == null || !geometry.dimension().equals(dimension)) return Optional.empty();
        if (projection == null || !projection.area().equals(area))
            projection = new TacticalMap(geometry, area);
        int current = objective.sector();
        var guide = Regroup.toward(geometry.sectors().get(current - 1), me);
        // An invalid pose suppresses both the position marker and its direction line.
        var state = new MapState(current, guide.map(ignored -> me), guide, cues.frame(nowMillis, reducedMotion),
                role != Role.SPECTATE && cues.regrouping(), objective.inside());
        return Optional.of(new Frame(projection, state));
    }

    // The current command routes have no authored bounds. Apply the demo's public margin
    // around all anchors. Never read deployment grids or expose this display plan for spawning.
    private static BattlefieldPlan publicRoute(View view) {
        var sectors = new ArrayList<Sector>();
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (var p : view.route()) {
            if (p.radius() < BattlefieldPlan.MIN_RADIUS || p.radius() > BattlefieldPlan.MAX_RADIUS
                    || p.facing() == null) return null;
            Facing facing = switch (p.facing()) {
                case "north" -> Facing.NORTH;
                case "east" -> Facing.EAST;
                case "south" -> Facing.SOUTH;
                case "west" -> Facing.WEST;
                default -> null;
            };
            if (facing == null) return null;
            int n = sectors.size() + 1;
            String name = view.route().size() == 2 ? (n == 1 ? "Checkpoint" : "Village") : "Sector " + n;
            sectors.add(new Sector(name, new Point(p.x(), p.y(), p.z()), facing, p.radius()));
            x0 = Math.min(x0, p.x()); x1 = Math.max(x1, p.x());
            y0 = Math.min(y0, p.y()); y1 = Math.max(y1, p.y());
            z0 = Math.min(z0, p.z()); z1 = Math.max(z1, p.z());
        }
        try {
            Point min = new Point(Math.subtractExact(x0, 32), Math.subtractExact(y0, 8), Math.subtractExact(z0, 32));
            Point max = new Point(Math.addExact(x1, 32), Math.addExact(y1, 8), Math.addExact(z1, 32));
            return new BattlefieldPlan("Public route", view.dimension(), new Bounds(min, max), sectors);
        } catch (ArithmeticException invalidBounds) {
            return null;
        }
    }
}
