package org.brokenaccord.client.mapview;

import java.util.List;
import java.util.Optional;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.brokenaccord.tacmap.Heading;
import org.brokenaccord.tacmap.MapArea;
import org.brokenaccord.tacmap.MapPoint;
import org.brokenaccord.tacmap.Regroup;
import org.brokenaccord.tacmap.SectorCues;
import org.brokenaccord.tacmap.TacticalMap;
import org.brokenaccord.tacmap.TacticalMap.ObjectiveMark;
import org.brokenaccord.tacmap.TacticalMap.PlayerMark;
import org.brokenaccord.tacmap.TacticalMap.State;

/**
 * Client-only north-up map panel. Keep one instance per plan and layout, and render it
 * from a HUD layer or a screen. It reads no world, options, clock or input, and it
 * registers nothing. Coordinates are absolute GUI pixels: do not translate or scale the
 * pose around a call, because the scissor would not follow.
 *
 * Every state has its own shape: taken is a filled square, current a large diamond and
 * upcoming a hollow circle. All carry their sector number.
 */
public final class TacticalMapPanel {
    private static final int PANEL = 0xC0101315;
    private static final int FRAME = 0xFF0D0F10;
    private static final int FIELD = 0xFF1E2427;
    private static final int LINE = 0xFF6B757B;
    private static final int DARK = 0xFF0D0F10;
    private static final int TEXT = 0xFFE8EAEC;
    private static final int MUTED = 0xFFA4ADB2;
    private static final int AMBER = 0xFFF2B33D;
    private static final int ZONE = 0x40F2B33D;
    private static final int BLUE = 0xFF2F6DB5;

    private static final int PLAYER_ROOM = 10;

    private final MapLayout layout;
    private final TacticalMap map;

    public TacticalMapPanel(MapLayout layout, TacticalMap map) {
        if (!map.area().equals(layout.map()))
            throw new IllegalArgumentException("Build the tactical map with MapLayout.map().");
        this.layout = layout;
        this.map = map;
    }

    /** Compare with a fresh layout to detect a window or GUI scale change. */
    public MapLayout layout() { return layout; }

    public void render(GuiGraphics g, Font font, MapState state) {
        List<ObjectiveMark> marks = map.objectives(state.currentSector());
        ObjectiveMark current = null;
        for (ObjectiveMark mark : marks) if (mark.state() == State.CURRENT) current = mark;
        Optional<PlayerMark> player = state.player().flatMap(map::player);
        // A cue for another sector belongs to an older view and must not decorate this one.
        int number = current == null ? 0 : current.number();
        Optional<SectorCues.Frame> cue = state.cue().filter(frame -> frame.cue().to() == number);

        MapArea panel = layout.panel();
        MapArea frame = layout.frame();
        g.fill(panel.left(), panel.top(), panel.right(), panel.bottom(), PANEL);
        title(g, font, current, marks.size(), cue.isPresent());
        status(g, font, state, current);

        g.enableScissor(frame.left(), frame.top(), frame.right(), frame.bottom());
        try {
            ground(g, font, frame);
            for (ObjectiveMark mark : marks) zone(g, mark);
            if (current != null && player.isPresent() && state.regroup().isPresent() && !state.inside())
                guide(g, state.regroup().get(), player.get().point(), current, state.regrouping() ? AMBER : MUTED);
            // Later layers win when markers overlap. Lower upcoming numbers cover higher ones.
            for (int i = marks.size() - 1; i >= 0; i--)
                if (marks.get(i).state() == State.UPCOMING) marker(g, font, marks.get(i));
            for (ObjectiveMark mark : marks) if (mark.state() == State.TAKEN) marker(g, font, mark);
            // A heading dot can cross a digit even when the triangle itself is clear.
            player.ifPresent(p -> dots(g, p.point(), p.heading(), PLAYER_ROOM, PLAYER_ROOM + 6, 3, 1, TEXT));
            if (current != null) {
                MapArea tag = player.isEmpty() ? null : numberTag(font, current, player.get(), frame, marks);
                marker(g, font, current, tag == null);
                if (cue.isPresent()) cueRing(g, cue.get(), current, frame);
                if (tag != null) {
                    g.fill(tag.left(), tag.top(), tag.right(), tag.bottom(), DARK);
                    g.fill(tag.left() + 1, tag.top() + 1, tag.right() - 1, tag.bottom() - 1, AMBER);
                    g.drawString(font, Integer.toString(current.number()), tag.left() + 3, tag.top() + 3, DARK, false);
                }
            }
            if (player.isPresent()) player(g, player.get());
        } finally {
            g.disableScissor();
        }
        g.renderOutline(frame.left(), frame.top(), frame.width(), frame.height(), LINE);
    }

    // ---- Text rows ----

    private void title(GuiGraphics g, Font font, ObjectiveMark current, int count, boolean cue) {
        Component label;
        if (current == null)
            label = count == 1 ? text("route_one", "Route: %s sector", count)
                    : text("route", "Route: %s sectors", count);
        else
            label = cue ? text("next", "New: %s %s", current.number(), current.name())
                    : text("sector", "%s/%s %s", current.number(), count, current.name());
        g.drawString(font, shorten(font, label.getString(), layout.textWidth()),
                layout.textLeft(), layout.titleY(), cue ? AMBER : TEXT, false);
    }

    private void status(GuiGraphics g, Font font, MapState state, ObjectiveMark current) {
        if (current == null) return;
        String label;
        int color = TEXT;
        if (state.inside()) {
            label = text("inside", "In the sector").getString();
        } else if (state.regroup().isEmpty()) {
            label = text("unknown", "Position unavailable").getString();
            color = MUTED;
        } else {
            Regroup regroup = state.regroup().get();
            label = distance(regroup, state.regrouping()).getString();
            // Even a compact reading must be distinct from the server's 3D center distance.
            if (regroup.distanceToZone() > 0 && font.width(label) > layout.textWidth()) {
                int gap = blocks(regroup.distanceToZone());
                label = text("edge_compact", "Edge %s %s", regroup.compass().name(), gap).getString();
                if (font.width(label) > layout.textWidth())
                    label = text("edge_short", "Edge %s", gap).getString();
            }
            if (state.regrouping()) color = AMBER;
        }
        g.drawString(font, shorten(font, label, layout.textWidth()), layout.textLeft(), layout.statusY(), color, false);
    }

    /** Measured to the edge of the capture zone. Above or below matters once that is reached. */
    private static Component distance(Regroup regroup, boolean regrouping) {
        if (regroup.distanceToZone() > 0) {
            String direction = regroup.compass().name();
            int blocks = blocks(regroup.distanceToZone());
            if (regrouping) return text("regroup_edge", "Regroup: %s, %s to edge", direction, blocks);
            return blocks == 1 ? text("edge_block", "Zone edge: %s, %s block", direction, blocks)
                    : text("edge_blocks", "Zone edge: %s, %s blocks", direction, blocks);
        }
        int height = (int) Math.round(regroup.height());
        if (height > 0) return text("above", "Zone: %s blocks above", height);
        if (height < 0) return text("below", "Zone: %s blocks below", -height);
        return text("edge", "At the zone");
    }

    /** Rounds up so an unreached zone never reads as zero blocks away. */
    private static int blocks(double distance) { return (int) Math.ceil(distance); }

    private static String shorten(Font font, String label, int width) {
        if (font.width(label) <= width) return label;
        return font.plainSubstrByWidth(label, Math.max(0, width - font.width("..."))) + "...";
    }

    private static Component text(String key, String fallback, Object... args) {
        return Component.translatableWithFallback("brokenaccord.mapview." + key, fallback, args);
    }

    // ---- Map layers ----

    private void ground(GuiGraphics g, Font font, MapArea frame) {
        g.fill(frame.left(), frame.top(), frame.right(), frame.bottom(), FRAME);
        MapArea field = map.battlefield();
        g.fill(field.left(), field.top(), field.right(), field.bottom(), FIELD);
        g.renderOutline(field.left(), field.top(), field.width(), field.height(), LINE);
        // In the marker margin, clear of the projected area.
        g.drawString(font, "N", frame.right() - 9, frame.top() + 3, TEXT, false);
        arrow(g, frame.right() - 14, frame.top() + 7, 0, 4, 3, 3, TEXT);
    }

    private static void zone(GuiGraphics g, ObjectiveMark mark) {
        // A clipped center was moved to the edge, so a circle around it would be wrong.
        if (mark.zone().isEmpty() || mark.center().clipped()) return;
        MapArea visible = mark.zone().get();
        double x = mark.center().x();
        double y = mark.center().y();
        boolean current = mark.state() == State.CURRENT;
        if (current) ring(g, x, y, mark.radius(), mark.radius(), visible, ZONE);
        ring(g, x, y, mark.radius(), 1, visible, current ? AMBER : LINE);
    }

    /**
     * Dotted straight line with an arrow toward the current sector. It is cut where the
     * true line leaves the map, so its angle always matches the bearing.
     */
    private void guide(GuiGraphics g, Regroup regroup, MapPoint from, ObjectiveMark current, int color) {
        MapPoint target = current.center();
        double bearing = regroup.bearing();
        double length = regroup.distance() * map.pixelsPerBlock();
        int markerRoom = reach(current) + 5;
        if (!from.clipped()) {
            double edge = toEdge(from, bearing);
            double end = target.clipped() ? edge : Math.min(length, edge) - markerRoom;
            // Too close for a separate line. The two markers already show the way.
            if (end < PLAYER_ROOM + 4) {
                if (target.clipped()) pointer(g, along(from, bearing, end), bearing, color);
                return;
            }
            dots(g, from, bearing, PLAYER_ROOM, end - 5, 5, 2, color);
            pointer(g, along(from, bearing, end), bearing, color);
        } else if (!target.clipped()) {
            // The player is off the map, so only the end near the sector can be exact.
            double back = Heading.normalize(bearing + 180);
            double end = Math.min(length, toEdge(target, back));
            if (end < markerRoom) return;
            dots(g, target, back, markerRoom + 5, end, 5, 2, color);
            pointer(g, along(target, back, markerRoom), bearing, color);
        } else {
            pointer(g, target, bearing, color);
        }
    }

    private static void marker(GuiGraphics g, Font font, ObjectiveMark mark) {
        marker(g, font, mark, true);
    }

    private static void marker(GuiGraphics g, Font font, ObjectiveMark mark, boolean showNumber) {
        int x = mark.center().column();
        int y = mark.center().row();
        int size = reach(mark);
        State state = mark.state();
        blob(g, state, x, y, size, state == State.CURRENT ? DARK : TEXT);
        blob(g, state, x, y, size - 1, switch (state) {
            case TAKEN -> BLUE;
            case CURRENT -> AMBER;
            case UPCOMING -> DARK;
        });
        if (!showNumber) return;
        String number = Integer.toString(mark.number());
        // Digits are seven pixels high and end with one empty column.
        g.drawString(font, number, x - (font.width(number) - 1) / 2, y - 3, state == State.CURRENT ? DARK : TEXT, false);
    }

    /**
     * Keep both positions exact. If the player's outlined triangle can touch the digit,
     * move just the number to an amber tab. Prefer a side clear of other objectives.
     */
    private static MapArea numberTag(Font font, ObjectiveMark current, PlayerMark player,
                                     MapArea frame, List<ObjectiveMark> marks) {
        int x = current.center().column(), y = current.center().row();
        int px = player.point().column(), py = player.point().row();
        int digits = font.width(Integer.toString(current.number())) - 1;
        // The nose extends 8 pixels, the rear corners just under 8 at any rotation.
        if (Math.abs(px - x) > 8 + (digits + 1) / 2 || Math.abs(py - y) > 8 + 3) return null;
        int width = digits + 6;
        int gap = reach(current) + 1;
        int right = Math.max(x + gap, px + 9), left = Math.min(x - gap, px - 9);
        int below = Math.max(y + gap, py + 9), above = Math.min(y - gap, py - 9);
        int start = x - width / 2;
        MapPoint facing = along(player.point(), player.heading(), PLAYER_ROOM + 3);
        MapArea best = null;
        int bestScore = Integer.MAX_VALUE;
        for (MapArea box : List.of(
                new MapArea(right, y - 6, right + width, y + 7),
                new MapArea(left - width + 1, y - 6, left + 1, y + 7),
                new MapArea(start, below, start + width, below + 13),
                new MapArea(start, above - 12, start + width, above + 1))) {
            if (box.left() <= frame.left() || box.right() >= frame.right()
                    || box.top() <= frame.top() || box.bottom() >= frame.bottom()) continue;
            // Favor an attached tab clear of the facing dots and north indicator.
            int score = 0;
            if (box.left() > x + gap || box.right() <= x - gap
                    || box.top() > y + gap || box.bottom() <= y - gap) score++;
            if (box.left() <= facing.column() && facing.column() < box.right()
                    && box.top() <= facing.row() && facing.row() < box.bottom()) score += 2;
            if (box.right() > frame.right() - 18 && box.top() < frame.top() + 11) score += 4;
            for (ObjectiveMark other : marks) {
                if (other == current) continue;
                int ox = other.center().column(), oy = other.center().row(), radius = reach(other);
                if (ox + radius >= box.left() && ox - radius < box.right()
                        && oy + radius >= box.top() && oy - radius < box.bottom()) score += 8;
            }
            if (score == 0) return box;
            if (score < bestScore) {
                best = box;
                bestScore = score;
            }
        }
        return best;
    }

    /** Pixels from the marker's center to its edge. Two-digit numbers need more room. */
    private static int reach(ObjectiveMark mark) {
        boolean wide = mark.number() > 9;
        return switch (mark.state()) {
            case TAKEN -> wide ? 7 : 5;
            case CURRENT -> wide ? 10 : 8;
            case UPCOMING -> wide ? 8 : 6;
        };
    }

    /** All movement comes from the cue frame, which stays still with reduced motion. */
    private static void cueRing(GuiGraphics g, SectorCues.Frame cue, ObjectiveMark current, MapArea frame) {
        int alpha = (int) Math.round(255 * Math.clamp(cue.opacity(), 0.0, 1.0));
        if (alpha == 0) return;
        ring(g, current.center().column() + 0.5, current.center().row() + 0.5, (reach(current) + 4) * cue.scale(), 2,
                frame, alpha << 24 | AMBER & 0xFFFFFF);
    }

    private static void player(GuiGraphics g, PlayerMark mark) {
        MapPoint at = mark.point();
        double heading = mark.heading();
        arrow(g, at.x(), at.y(), heading, 8, 5, 6, DARK);
        arrow(g, at.x(), at.y(), heading, 6, 4, 4, TEXT);
        // Hollow when the real position is beyond this edge.
        if (at.clipped()) arrow(g, at.x(), at.y(), heading, 3, 2.5, 2, DARK);
    }

    private static void pointer(GuiGraphics g, MapPoint at, double heading, int color) {
        arrow(g, at.x(), at.y(), heading, 7, 4, 5.5, DARK);
        arrow(g, at.x(), at.y(), heading, 5, 3, 4, color);
    }

    // ---- Geometry ----

    private static MapPoint along(MapPoint from, double heading, double pixels) {
        double angle = Math.toRadians(heading);
        return new MapPoint(from.x() + Math.sin(angle) * pixels, from.y() - Math.cos(angle) * pixels, false);
    }

    /** Pixels from a point inside the map to the map edge along a heading. */
    private double toEdge(MapPoint from, double heading) {
        MapArea area = map.area();
        double dx = Math.sin(Math.toRadians(heading));
        double dy = -Math.cos(Math.toRadians(heading));
        double x = Math.abs(dx) < 1e-9 ? Double.MAX_VALUE : ((dx > 0 ? area.right() : area.left()) - from.x()) / dx;
        double y = Math.abs(dy) < 1e-9 ? Double.MAX_VALUE : ((dy > 0 ? area.bottom() : area.top()) - from.y()) / dy;
        return Math.max(0, Math.min(x, y));
    }

    // ---- Pixels ----

    /** Callers bound the end by the map edge, so the number of dots stays small. */
    private static void dots(GuiGraphics g, MapPoint from, double heading, double start, double end,
                             int step, int size, int color) {
        for (double at = start; at <= end; at += step) {
            MapPoint dot = along(from, heading, at);
            int x = (int) Math.floor(dot.x() - (size - 1) / 2.0);
            int y = (int) Math.floor(dot.y() - (size - 1) / 2.0);
            g.fill(x, y, x + size, y + size, color);
        }
    }

    /** Square, diamond or circle, drawn as one run per row around a center pixel. */
    private static void blob(GuiGraphics g, State state, int x, int y, int size, int color) {
        for (int row = -size; row <= size; row++) {
            int half = switch (state) {
                case TAKEN -> size;
                case CURRENT -> size - Math.abs(row);
                case UPCOMING -> (int) Math.sqrt((size + 0.5) * (size + 0.5) - row * row);
            };
            g.fill(x - half, y + row, x + half + 1, y + row + 1, color);
        }
    }

    /** Triangle around a point, with its nose toward the heading. */
    private static void arrow(GuiGraphics g, double x, double y, double heading,
                              double front, double back, double halfWidth, int color) {
        double sin = Math.sin(Math.toRadians(heading));
        double cos = Math.cos(Math.toRadians(heading));
        double extent = Math.max(front, Math.hypot(back, halfWidth));
        int left = (int) Math.floor(x - extent);
        int right = (int) Math.ceil(x + extent);
        int bottom = (int) Math.ceil(y + extent);
        for (int row = (int) Math.floor(y - extent); row < bottom; row++) {
            int first = right;
            int last = left - 1;
            for (int column = left; column < right; column++) {
                double dx = column + 0.5 - x;
                double dy = row + 0.5 - y;
                double forward = dx * sin - dy * cos;
                double side = Math.abs(dx * cos + dy * sin);
                if (forward < -back || side > halfWidth * (front - forward) / (front + back)) continue;
                first = Math.min(first, column);
                last = column;
            }
            if (first <= last) g.fill(first, row, last + 1, row + 1, color);
        }
    }

    /** Circle outline, or a disc when the thickness reaches the center. Only visible rows are visited. */
    private static void ring(GuiGraphics g, double x, double y, double radius, double thickness, MapArea visible, int color) {
        double inner = radius - thickness;
        int top = Math.max(visible.top(), (int) Math.floor(y - radius));
        int bottom = Math.min(visible.bottom(), (int) Math.ceil(y + radius));
        for (int row = top; row < bottom; row++) {
            double dy = row + 0.5 - y;
            double outerSquare = radius * radius - dy * dy;
            if (outerSquare <= 0) continue;
            double outerHalf = Math.sqrt(outerSquare);
            double innerSquare = inner <= 0 ? 0 : inner * inner - dy * dy;
            if (innerSquare <= 0) {
                run(g, x - outerHalf, x + outerHalf, row, visible, color);
            } else {
                double innerHalf = Math.sqrt(innerSquare);
                run(g, x - outerHalf, x - innerHalf, row, visible, color);
                run(g, x + innerHalf, x + outerHalf, row, visible, color);
            }
        }
    }

    private static void run(GuiGraphics g, double from, double to, int row, MapArea visible, int color) {
        int left = (int) Math.max(visible.left(), Math.round(from));
        int right = (int) Math.min(visible.right(), Math.round(to));
        if (left < right) g.fill(left, row, right, row + 1, color);
    }
}
