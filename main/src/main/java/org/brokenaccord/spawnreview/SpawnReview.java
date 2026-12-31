package org.brokenaccord.spawnreview;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Deployment;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import org.brokenaccord.village.VillageBlueprint;

/**
 * Offline map authoring check for spawn camping. It asks which deployment slots can be
 * seen from positions an opponent is expected to hold, and which ways out are obstructed.
 *
 * <p>Results are recommendations about static geometry for a map author. They do not
 * predict a match and must not drive spawning, targeting or bot knowledge. A report
 * lists both teams' positions, so never send one to a player, HUD or in-game map.
 *
 * <p>Sight ignores smoke, light, foliage, partial blocks, entities, weapon spread, posture,
 * leaning, jumping and edits made during a match. Only the listed zones are sampled, so an
 * unexposed slot is not proven safe from flanks, windows or roofs.
 */
public final class SpawnReview {
    private SpawnReview() {}

    /** Straight walk required beyond the deployment edge for a lane to count as open. */
    static final int EXIT_DEPTH = 3;
    /** Fewer open lanes than this on one side is a doorway an opponent can hold. */
    static final int MIN_OPEN_LANES = 2;
    static final int MIN_USABLE_EXITS = 2;
    /** Detour room around both deployments and the objective when walking. */
    static final int WALK_MARGIN = 16;
    /** Height searched above and below nominal levels. */
    private static final int LEVELS = 4;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Where an opponent is assumed to stand. */
    public enum Zone {
        /** Standable slots of the opposing deployment in the same sector. */
        OPPOSING_SPAWN("Add tall cover between the two deployments."),
        /** Reachable ground between the opposing deployment and the capture zone. */
        OPPOSING_APPROACH("Add tall cover between this slot and the opposing approach."),
        /** Reachable ground inside the capture radius, including on top of low cover. */
        OBJECTIVE("Consider taller or longer cover between this slot and the objective.");

        private final String recommendation;

        Zone(String recommendation) {
            this.recommendation = recommendation;
        }
    }

    /** Sides of a deployment as seen by a soldier in it who faces the objective. */
    public enum Exit { FRONT, REAR, LEFT, RIGHT }

    public enum Kind { SLOT_BLOCKED, SLOT_CUT_OFF, SLOT_EXPOSED, EXIT_OBSTRUCTED, FEW_EXITS }

    /** Nearest is the closest viewpoint with sight, present only when seen is positive. */
    public record Exposure(Zone zone, int seen, int viewpoints, Optional<Point> nearest) {
        public Exposure {
            Objects.requireNonNull(zone);
            Objects.requireNonNull(nearest);
        }
    }

    /**
     * Steps is the shortest walk to the capture zone, or empty if none was found nearby.
     * A slot that cannot be stood on has no exposures.
     */
    public record Slot(Point feet, boolean standable, OptionalInt steps, List<Exposure> exposures) {
        public Slot {
            Objects.requireNonNull(feet);
            Objects.requireNonNull(steps);
            exposures = List.copyOf(exposures);
        }

        public boolean exposedTo(Zone zone) {
            return exposures.stream().anyMatch(e -> e.zone == zone && e.seen > 0);
        }
    }

    /** One lane per cell along that side. Open lanes lead out and connect to the objective. */
    public record ExitLanes(Exit exit, int lanes, int open) {
        public ExitLanes {
            Objects.requireNonNull(exit);
        }

        public boolean usable() {
            return open >= Math.min(lanes, MIN_OPEN_LANES);
        }
    }

    /** Slot is present for slot findings, and viewpoint for exposed slots. */
    public record Finding(Kind kind, Optional<Point> slot, Optional<Zone> zone, Optional<Point> viewpoint,
                          Optional<Exit> exit, String recommendation) {}

    /** Slots keep the plan's own row-major order. */
    public record DeploymentReport(int sector, Team side, List<Slot> slots, List<ExitLanes> exits) {
        public DeploymentReport {
            Objects.requireNonNull(side);
            slots = List.copyOf(slots);
            exits = List.copyOf(exits);
        }

        /** Recommendations for the map author, in slot order and then exit order. */
        public List<Finding> findings() {
            var list = new ArrayList<Finding>();
            for (Slot slot : slots) {
                if (!slot.standable) {
                    list.add(slotFinding(Kind.SLOT_BLOCKED, slot, "Clear this slot or give it a solid floor."));
                    continue;
                }
                if (slot.steps.isEmpty())
                    list.add(slotFinding(Kind.SLOT_CUT_OFF, slot, "Open a walking route to the objective."));
                for (Exposure e : slot.exposures)
                    if (e.seen > 0)
                        list.add(new Finding(Kind.SLOT_EXPOSED, Optional.of(slot.feet), Optional.of(e.zone),
                                e.nearest, Optional.empty(), e.zone.recommendation));
            }
            for (ExitLanes lanes : exits)
                if (!lanes.usable())
                    list.add(new Finding(Kind.EXIT_OBSTRUCTED, Optional.empty(), Optional.empty(), Optional.empty(),
                            Optional.of(lanes.exit), "Widen or clear this side of the deployment."));
            if (exits.stream().filter(ExitLanes::usable).count() < MIN_USABLE_EXITS)
                list.add(new Finding(Kind.FEW_EXITS, Optional.empty(), Optional.empty(), Optional.empty(),
                        Optional.empty(), "Provide a second way out, so one position cannot hold every exit."));
            return List.copyOf(list);
        }

        private static Finding slotFinding(Kind kind, Slot slot, String recommendation) {
            return new Finding(kind, Optional.of(slot.feet), Optional.empty(), Optional.empty(),
                    Optional.empty(), recommendation);
        }
    }

    /** Sector order, NATO before EDC. */
    public record Report(List<DeploymentReport> deployments) {
        public Report {
            deployments = List.copyOf(deployments);
        }

        public DeploymentReport deployment(int sector, Team side) {
            return deployments.stream().filter(d -> d.sector == sector && d.side == side).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No such deployment."));
        }
    }

    public static Report review(VillageBlueprint village) {
        return review(Layout.of(village));
    }

    /** Bounded by the plan's own limits, but too slow for a server tick. Run it offline. */
    public static Report review(Layout layout) {
        var reports = new ArrayList<DeploymentReport>();
        for (int sector = 0; sector < layout.plan().sectors().size(); sector++) {
            var ground = new Ground(layout, sector);
            for (Team side : Team.values()) reports.add(ground.report(side));
        }
        return new Report(reports);
    }

    /** One sector's grids and every feet cell that can walk to its capture zone. */
    private static final class Ground {
        private final Layout layout;
        private final int index;
        private final Sector sector;
        private final Bounds region;
        private final Map<Point, Integer> steps;

        Ground(Layout layout, int index) {
            this.layout = layout;
            this.index = index;
            sector = layout.plan().sectors().get(index);
            region = region();
            steps = walk();
        }

        DeploymentReport report(Team side) {
            Team opponent = side == Team.NATO ? Team.EDC : Team.NATO;
            var viewpoints = new ArrayList<List<Point>>();
            for (Zone zone : Zone.values()) viewpoints.add(switch (zone) {
                case OPPOSING_SPAWN -> grid(opponent).stream().filter(layout::standable).toList();
                case OPPOSING_APPROACH -> approach(opponent);
                case OBJECTIVE -> objective();
            });

            var slots = new ArrayList<Slot>();
            for (Point feet : grid(side)) {
                if (!layout.standable(feet)) {
                    slots.add(new Slot(feet, false, OptionalInt.empty(), List.of()));
                    continue;
                }
                var exposures = new ArrayList<Exposure>();
                for (Zone zone : Zone.values()) exposures.add(expose(zone, feet, viewpoints.get(zone.ordinal())));
                Integer walk = steps.get(feet);
                slots.add(new Slot(feet, true, walk == null ? OptionalInt.empty() : OptionalInt.of(walk), exposures));
            }
            return new DeploymentReport(index, side, slots, exits(side));
        }

        private Exposure expose(Zone zone, Point slot, List<Point> viewpoints) {
            int seen = 0;
            Point nearest = null;
            for (Point viewpoint : viewpoints) {
                if (!Sight.sees(layout, viewpoint, slot)) continue;
                seen++;
                if (nearest == null
                        || Sight.distanceSquared(viewpoint, slot) < Sight.distanceSquared(nearest, slot))
                    nearest = viewpoint;
            }
            return new Exposure(zone, seen, viewpoints.size(), Optional.ofNullable(nearest));
        }

        private List<Point> grid(Team side) {
            return layout.plan().grid(index, side);
        }

        private Deployment area(Team side) {
            return side == Team.NATO ? sector.nato() : sector.edc();
        }

        /** Sign of the advance axis from the objective toward that team's deployment. */
        private static int away(Team side) {
            return side == Team.NATO ? -1 : 1;
        }

        /** Direction of forward and right offsets, matching the plan's grid orientation. */
        private int[] direction(int forward, int right) {
            int dx = 0, dz = 0;
            switch (sector.facing()) {
                case NORTH -> dz = -1;
                case EAST -> dx = 1;
                case SOUTH -> dz = 1;
                case WEST -> dx = -1;
            }
            return new int[]{dx * forward - dz * right, dz * forward + dx * right};
        }

        private Point at(int forward, int right, int up) {
            int[] offset = direction(forward, right);
            Point center = sector.center();
            return new Point(center.x() + offset[0], center.y() + up, center.z() + offset[1]);
        }

        /** Both grids and the capture zone with detour room, clipped to the battlefield. */
        private Bounds region() {
            Point c = sector.center();
            int r = sector.radius();
            int x0 = c.x() - r, x1 = c.x() + r, z0 = c.z() - r, z1 = c.z() + r, y0 = c.y(), y1 = c.y();
            for (Team side : Team.values()) {
                for (Point p : grid(side)) {
                    x0 = Math.min(x0, p.x());
                    x1 = Math.max(x1, p.x());
                    y0 = Math.min(y0, p.y());
                    y1 = Math.max(y1, p.y());
                    z0 = Math.min(z0, p.z());
                    z1 = Math.max(z1, p.z());
                }
            }
            Point low = layout.plan().bounds().min(), high = layout.plan().bounds().max();
            return new Bounds(
                    new Point(Math.max(low.x(), x0 - WALK_MARGIN), Math.max(low.y(), y0 - LEVELS),
                            Math.max(low.z(), z0 - WALK_MARGIN)),
                    new Point(Math.min(high.x(), x1 + WALK_MARGIN), Math.min(high.y(), y1 + LEVELS),
                            Math.min(high.z(), z1 + WALK_MARGIN)));
        }

        /** Breadth-first from capture cells at the objective's own level. */
        private Map<Point, Integer> walk() {
            var found = new HashMap<Point, Integer>();
            var queue = new ArrayDeque<Point>();
            Point c = sector.center();
            int r = sector.radius();
            for (int dz = -r; dz <= r; dz++) {
                for (int dx = -r; dx <= r; dx++) {
                    var feet = new Point(c.x() + dx, c.y(), c.z() + dz);
                    if (dx * dx + dz * dz > r * r || !layout.standable(feet)) continue;
                    found.put(feet, 0);
                    queue.add(feet);
                }
            }
            while (!queue.isEmpty()) {
                Point from = queue.remove();
                int next = found.get(from) + 1;
                for (int[] side : SIDES)
                    layout.step(from, side[0], side[1])
                            .filter(region::contains)
                            .filter(to -> found.putIfAbsent(to, next) == null)
                            .ifPresent(queue::add);
            }
            return found;
        }

        private List<Point> objective() {
            var cells = new ArrayList<Point>();
            Point c = sector.center();
            int r = sector.radius();
            for (int dz = -r; dz <= r; dz++)
                for (int dx = -r; dx <= r; dx++)
                    if (dx * dx + dz * dz <= r * r)
                        addReached(cells, c.x() + dx, c.z() + dz, c.y() - LEVELS, c.y() + LEVELS);
            return cells;
        }

        /** Strip between the capture edge and the opponent's front row, as wide as both. */
        private List<Point> approach(Team opponent) {
            Deployment area = area(opponent);
            int r = sector.radius(), half = area.columns() / 2 * 2;
            var cells = new ArrayList<Point>();
            for (int forward = r + 1; forward < r + area.gap(); forward++) {
                for (int right = Math.min(-r, area.right() - half); right <= Math.max(r, area.right() + half); right++) {
                    Point column = at(away(opponent) * forward, right, 0);
                    addReached(cells, column.x(), column.z(), region.min().y(), region.max().y());
                }
            }
            return cells;
        }

        private void addReached(List<Point> cells, int x, int z, int low, int high) {
            for (int y = low; y <= high; y++) {
                var feet = new Point(x, y, z);
                if (steps.containsKey(feet)) cells.add(feet);
            }
        }

        private List<ExitLanes> exits(Team side) {
            Deployment area = area(side);
            int away = away(side), half = area.columns() / 2 * 2;
            int near = away * (sector.radius() + area.gap());
            int far = near + away * 2 * (area.rows() - 1);
            int low = area.right() - half, high = area.right() + half;
            var list = new ArrayList<ExitLanes>();
            for (Exit exit : Exit.values()) {
                int lanes = 0, open = 0;
                if (exit == Exit.FRONT || exit == Exit.REAR) {
                    int edge = exit == Exit.FRONT ? near : far;
                    int[] out = direction(exit == Exit.FRONT ? -away : away, 0);
                    for (int right = low; right <= high; right++, lanes++)
                        if (open(at(edge, right, area.up()), out)) open++;
                } else {
                    // NATO faces along the advance axis and EDC against it.
                    int outward = exit == Exit.RIGHT ? -away : away;
                    int[] out = direction(0, outward);
                    for (int forward = Math.min(near, far); forward <= Math.max(near, far); forward++, lanes++)
                        if (open(at(forward, outward > 0 ? high : low, area.up()), out)) open++;
                }
                list.add(new ExitLanes(exit, lanes, open));
            }
            return list;
        }

        private boolean open(Point edge, int[] out) {
            if (!layout.standable(edge)) return false;
            Point feet = edge;
            for (int i = 0; i < EXIT_DEPTH; i++) {
                Optional<Point> next = layout.step(feet, out[0], out[1]);
                if (next.isEmpty()) return false;
                feet = next.get();
            }
            return steps.containsKey(feet);
        }
    }
}
