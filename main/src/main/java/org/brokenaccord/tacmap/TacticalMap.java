package org.brokenaccord.tacmap;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;

/**
 * Immutable north-up projection of a plan's public objectives. One scale serves both
 * axes, so a non-square battlefield is centered with margins and never stretched.
 * Deployment areas are left out because they would reveal the opposing spawn.
 * Incomplete drafts are accepted. Cache one instance per plan and map area.
 */
public final class TacticalMap {
    // Hides floating-point noise at exact pixel edges.
    private static final double EDGE = 1e-6;

    public enum State { TAKEN, CURRENT, UPCOMING }

    /**
     * Number is one-based. Radius is unclipped pixels around the center. Zone is the
     * visible part of the capture circle's square, for use as a scissor. It is empty
     * when nothing is visible. Advance is the NATO attack direction as a heading.
     */
    public record ObjectiveMark(int number, String name, State state, MapPoint center,
                                double radius, Optional<MapArea> zone, double advance) {}

    /** The player can stand outside the battlefield and still be visible in the map margin. */
    public record PlayerMark(MapPoint point, double heading, boolean insideBattlefield) {}

    private final List<Sector> sectors;
    private final Bounds bounds;
    private final MapArea area;
    private final double scale;
    private final double originX;
    private final double originY;

    public TacticalMap(BattlefieldPlan plan, MapArea area) {
        this.sectors = plan.sectors();
        this.bounds = plan.bounds();
        this.area = Objects.requireNonNull(area);
        // Bounds are inclusive block cells. Doubles keep extreme drafts from overflowing.
        double worldWidth = (double) bounds.max().x() - bounds.min().x() + 1;
        double worldDepth = (double) bounds.max().z() - bounds.min().z() + 1;
        scale = Math.min(area.width() / worldWidth, area.height() / worldDepth);
        originX = area.left() + (area.width() - worldWidth * scale) / 2;
        originY = area.top() + (area.height() - worldDepth * scale) / 2;
    }

    public MapArea area() { return area; }

    public double pixelsPerBlock() { return scale; }

    /** Battlefield outline inside the map area. */
    public MapArea battlefield() {
        return clip(bounds.min().x(), bounds.min().z(), bounds.max().x() + 1.0, bounds.max().z() + 1.0).orElse(area);
    }

    /** Continuous world coordinates. The center of block x is x + 0.5. */
    public MapPoint project(double worldX, double worldZ) {
        if (!Double.isFinite(worldX) || !Double.isFinite(worldZ))
            throw new IllegalArgumentException("Map coordinates must be finite.");
        return clamp(screenX(worldX), screenY(worldZ));
    }

    /**
     * Current sector is one-based, matching BattleMenu.Objective. Use 0 without an active
     * battle. A number this plan does not contain marks nothing as taken or current.
     */
    public List<ObjectiveMark> objectives(int currentSector) {
        boolean known = currentSector >= 1 && currentSector <= sectors.size();
        var marks = new ArrayList<ObjectiveMark>(sectors.size());
        for (int i = 0; i < sectors.size(); i++) {
            Sector sector = sectors.get(i);
            int number = i + 1;
            State state = !known || number > currentSector ? State.UPCOMING
                    : number == currentSector ? State.CURRENT : State.TAKEN;
            double x = sector.center().x() + 0.5;
            double z = sector.center().z() + 0.5;
            int radius = Math.max(0, sector.radius());
            marks.add(new ObjectiveMark(number, sector.name(), state, project(x, z), radius * scale,
                    clip(x - radius, z - radius, x + radius, z + radius), Heading.of(sector.facing())));
        }
        return List.copyOf(marks);
    }

    /** Empty when the position is not finite, as can happen briefly while a world changes. */
    public Optional<PlayerMark> player(LocalPlayer player) {
        if (!player.finite()) return Optional.empty();
        boolean inside = player.x() >= bounds.min().x() && player.x() < bounds.max().x() + 1.0
                && player.z() >= bounds.min().z() && player.z() < bounds.max().z() + 1.0;
        return Optional.of(new PlayerMark(project(player.x(), player.z()), Heading.fromYaw(player.yaw()), inside));
    }

    /** End of a direction line drawn from a mark, kept inside the map area. */
    public MapPoint tip(MapPoint from, double heading, double pixels) {
        double angle = Math.toRadians(heading);
        return clamp(from.x() + Math.sin(angle) * pixels, from.y() - Math.cos(angle) * pixels);
    }

    private double screenX(double worldX) { return originX + (worldX - bounds.min().x()) * scale; }
    private double screenY(double worldZ) { return originY + (worldZ - bounds.min().z()) * scale; }

    private MapPoint clamp(double x, double y) {
        boolean clipped = x < area.left() - EDGE || x > area.right() + EDGE
                || y < area.top() - EDGE || y > area.bottom() + EDGE;
        // Right and bottom are exclusive, so the last position still floors to the last pixel.
        return new MapPoint(Math.clamp(x, (double) area.left(), Math.nextDown((double) area.right())),
                Math.clamp(y, (double) area.top(), Math.nextDown((double) area.bottom())), clipped);
    }

    private Optional<MapArea> clip(double minX, double minZ, double maxX, double maxZ) {
        int left = (int) Math.floor(screenX(minX) + EDGE);
        int top = (int) Math.floor(screenY(minZ) + EDGE);
        // Keep at least one pixel when a small zone is drawn on a very large map.
        int right = Math.max((int) Math.ceil(screenX(maxX) - EDGE), left + 1);
        int bottom = Math.max((int) Math.ceil(screenY(maxZ) - EDGE), top + 1);
        left = Math.max(left, area.left());
        top = Math.max(top, area.top());
        right = Math.min(right, area.right());
        bottom = Math.min(bottom, area.bottom());
        return left < right && top < bottom ? Optional.of(new MapArea(left, top, right, bottom)) : Optional.empty();
    }
}
