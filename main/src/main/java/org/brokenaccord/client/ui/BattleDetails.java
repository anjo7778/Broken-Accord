package org.brokenaccord.client.ui;

import com.mojang.math.Axis;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import org.brokenaccord.BattleMenu.Point;
import org.brokenaccord.BattleMenu.View;

/** Route wording and map, always taken from the server's view and the client's loaded terrain. */
final class BattleDetails {
    private BattleDetails() {}

    static MutableComponent route(View view) {
        MutableComponent text = Component.empty();
        List<Point> route = view.route();
        for (int i = 0; i < route.size(); i++) {
            Point point = route.get(i);
            text.append(BattleTheme.text("route.point", "%s. %s: %s, %s, %s, facing %s, radius %s",
                    i + 1, BattleTheme.sector(i + 1, route.size()), point.x(), point.y(), point.z(),
                    point.facing(), point.radius())).append("\n");
        }
        return text.append(BattleTheme.text("route.labels",
                "Checkpoint and Village are scenario names. No structures are built.")).append("\n");
    }

    /** Height of the strip under the ground that holds the scale and the north mark, so neither covers an objective. */
    private static final int KEY = 11;
    private static final int DARK = 0xFF101315;

    private record Box(int left, int top, int right, int bottom) {
        static Box around(float x, float y, int reach) {
            int middleX = Math.round(x);
            int middleY = Math.round(y);
            return new Box(middleX - reach, middleY - reach, middleX + reach, middleY + reach);
        }

        boolean touches(Box other) {
            return left < other.right && other.left < right && top < other.bottom && other.top < bottom;
        }

        boolean holds(Box other) {
            return other.left > left && other.top > top && other.right < right && other.bottom <= bottom;
        }

        boolean clear(List<Box> taken) {
            for (Box other : taken) if (touches(other)) return false;
            return true;
        }
    }

    /** Attack direction line that ends in an arrowhead. The compact form includes its dark rim in both end points. */
    private record Arrow(float x1, float y1, float x2, float y2, float dx, float dy, int size, boolean compact) {
        private static final int MIDDLE_SIZE = 5;

        float length() { return Mth.sqrt(Mth.square(x2 - x1) + Mth.square(y2 - y1)); }

        /** A long line carries a second head halfway. */
        boolean repeats() { return !compact && Math.abs(x2 - x1) + Math.abs(y2 - y1) > 36; }

        /** True when the whole arrow is inside the border and some of its line shows behind the head. */
        boolean readable(Box map) {
            // Half a unit below the usual 9 against 6, so rounding never switches the layout.
            return length() >= size + 2.5F && inside(map, x1, y1) && inside(map, x2, y2);
        }

        private static boolean inside(Box map, float x, float y) {
            return x >= map.left + 1 && x <= map.right - 1 && y >= map.top + 1 && y <= map.bottom;
        }

        /** Adds the ground this arrow paints: its line and each head with the dark rim. */
        void cover(List<Box> boxes) {
            float length = length();
            for (float at = 0; at < length + 3; at += 3) {
                float reach = Math.min(at, length);
                boxes.add(Box.around(x1 + dx * reach, y1 + dy * reach, 3));
            }
            boxes.add(head(x2, y2, size));
            if (repeats()) boxes.add(head((x1 + x2) / 2, (y1 + y2) / 2, MIDDLE_SIZE));
        }

        private Box head(float x, float y, int size) {
            float frontX = x + dx * 2, frontY = y + dy * 2;
            float backX = x - dx * (size + 1), backY = y - dy * (size + 1);
            float half = (size + 2) * 0.62F + 1;
            float wide = Math.abs(dy) * half, tall = Math.abs(dx) * half;
            return new Box(Mth.floor(Math.min(frontX, backX - wide)), Mth.floor(Math.min(frontY, backY - tall)),
                    Mth.ceil(Math.max(frontX, backX + wide)), Mth.ceil(Math.max(frontY, backY + tall)));
        }
    }

    /**
     * The player's symbol and the way they face. Beside is the marker whose area they are in when that marker covers
     * them, or -1. The spot is their true place, which differs from the symbol's when a marker is in the way.
     */
    private record Pointer(float x, float y, float dx, float dy, int beside, float spotX, float spotY) {
        /** Outside every area, but too close to a marker for the symbol to stand on the true place. */
        boolean pinned() { return beside < 0 && (x != spotX || y != spotY); }
    }

    /** Every item's place on the map, settled before drawing. A null name had no free room. */
    private record Plan(double worldLeft, double worldTop, double scale, boolean compact, int[] x, int[] y,
                        List<Arrow> arrows, Pointer player, float size, Box[] names, List<Box> taken) {
        boolean complete() {
            for (Box name : names) if (name == null) return false;
            return true;
        }

        /** True when every expected arrow is there and can be read. */
        boolean readable(Box map, int expected) {
            if (arrows.size() < expected) return false;
            for (Arrow arrow : arrows) if (!arrow.readable(map)) return false;
            return true;
        }
    }

    /**
     * North-up map of the loaded ground with every objective area, the attack direction and the player.
     * Spawns are absent because the server only checks them on confirmation.
     */
    static void map(GuiGraphics g, Font font, View view, int left, int top, int right, int bottom) {
        List<Point> route = view.route();
        if (route.isEmpty() || bottom - top < 34 + KEY || right - left < 50) return;
        int floor = bottom - KEY;
        Box map = new Box(left, top, right, floor);
        int[] area = BattleTerrain.area(route);
        Plan plan = plan(font, view, area, map);
        double scale = plan.scale;

        g.fill(left, top, right, bottom, 0xFF1D2225);
        g.enableScissor(left, top, right, floor);
        BattleTerrain.draw(g, route, left, top, plan.worldLeft, plan.worldTop, scale);
        g.fill(left, top, right, floor, 0x28101315);
        grid(g, left, top, right, floor, plan.worldLeft, plan.worldTop, scale);

        int count = route.size();
        for (int i = 0; i < count; i++) zone(g, plan.x[i], plan.y[i], Math.max(4, route.get(i).radius() * scale));
        // Below the arrows and plates, so it never hides either.
        if (plan.player != null && plan.player.pinned()) pin(g, plan.player);
        for (Arrow arrow : plan.arrows) draw(g, arrow);
        for (int i = count - 1; i >= 0; i--)
            marker(g, font, i + 1, plan.x[i], plan.y[i], plan.player != null && plan.player.beside == i, plan.compact);
        for (int i = 0; i < count; i++) if (plan.names[i] != null)
            name(g, font, BattleTheme.sector(i + 1, count), plan.names[i], plan.size);
        if (plan.player != null) draw(g, plan.player);
        if (BattleTerrain.partial() && bottom - top >= 70) unknown(g, font, map, plan.taken);
        g.disableScissor();
        key(g, font, left, floor, right, bottom, scale);
        g.renderOutline(left, top, right - left, bottom - top, 0x90F3EDE0);
    }

    // ---- Placement ----

    /** Length of the compact approach arrow with its rim. */
    private static final int COMPACT_ARROW = 9;

    /** The usual layout, or the compact one when an arrow would be cut off or lose its line. */
    private static Plan plan(Font font, View view, int[] area, Box map) {
        List<Point> route = view.route();
        double scale = Math.min((map.right - map.left) / (double) (area[2] - area[0]),
                (map.bottom - map.top) / (double) (area[3] - area[1]));
        Plan plan = plan(font, view, area, map, scale, false);
        int[] facing = facing(route.getFirst());
        int expected = route.size() - 1 + (facing[0] == 0 && facing[1] == 0 ? 0 : 1);
        // Small plates hold a single digit.
        if (route.size() > 9 || plan.readable(map, expected)) return plan;
        return plan(font, view, area, map, compactScale(route, map, scale), true);
    }

    /** The usual scale, reduced only when a long route leaves no room for the approach arrow and the outer plates. */
    private static double compactScale(List<Point> route, Box map, double scale) {
        for (int axis = 0; axis < 2; axis++) {
            int length = axis == 0 ? map.right - map.left : map.bottom - map.top;
            for (int i = 0; i < route.size(); i++) for (int j = 0; j < route.size(); j++) {
                double apart = middle(route.get(i), axis) - middle(route.get(j), axis);
                if (apart > 0) scale = Math.min(scale, (length - after(route, i, axis) - before(route, j, axis)) / apart);
            }
        }
        return scale;
    }

    /** Moves the map's west or north edge just far enough to keep compact plates and the approach arrow inside. */
    private static double settle(List<Point> route, int axis, int length, double scale, double edge) {
        double low = Double.NEGATIVE_INFINITY;
        double high = Double.POSITIVE_INFINITY;
        for (int i = 0; i < route.size(); i++) {
            low = Math.max(low, middle(route.get(i), axis) - (length - after(route, i, axis)) / scale);
            high = Math.min(high, middle(route.get(i), axis) - before(route, i, axis) / scale);
        }
        return Math.min(high, Math.max(low, edge));
    }

    private static double middle(Point point, int axis) { return (axis == 0 ? point.x() : point.z()) + 0.5; }

    /** Room west or north of a compact marker: its frame, a clear unit, the border and any approach arrow. */
    private static int before(List<Point> route, int i, int axis) {
        return 8 + (i == 0 && facing(route.getFirst())[axis] > 0 ? COMPACT_ARROW + 1 : 0);
    }

    /** The same east or south of it. */
    private static int after(List<Point> route, int i, int axis) {
        return 9 + (i == 0 && facing(route.getFirst())[axis] < 0 ? COMPACT_ARROW + 1 : 0);
    }

    /**
     * Finds room for every name. Full size comes first, then a slight sideways shift of the map over ground that is
     * already pictured, then smaller letters that still land on whole screen pixels.
     */
    private static Plan plan(Font font, View view, int[] area, Box map, double scale, boolean compact) {
        List<Point> route = view.route();
        double half = (map.right - map.left) / 2.0;
        double middle = (area[0] + area[2]) / 2.0;
        double need = 0;
        for (int i = 0; i < route.size(); i++)
            need = Math.max(need, (route.get(i).x() + 0.5 - middle) * scale + font.width(BattleTheme.sector(i + 1, route.size())) + 15 - half);
        // Shifting further than this would push an objective area off the map.
        double most = Math.min(need, Math.max(0, half - (area[2] - area[0]) / 2.0 * scale));
        double pictured = Mth.clamp(BattleTerrain.reach(area) * scale - half, 0, most);

        int pixel = Math.max(1, (int) Minecraft.getInstance().getWindow().getGuiScale());
        for (int pixels = pixel; pixels == pixel || pixels >= 2 && pixels * 2 >= pixel; pixels--)
            for (double shift : new double[] {0, pictured}) {
                Plan plan = arrange(font, view, area, map, scale, compact, pixels / (float) pixel, shift, true);
                if (plan.complete()) return plan;
            }
        Plan plan = arrange(font, view, area, map, scale, compact, 1, most, true);
        return plan.complete() ? plan : arrange(font, view, area, map, scale, compact, 1, most, false);
    }

    private static Plan arrange(Font font, View view, int[] area, Box map, double scale, boolean compact, float size,
                                double shift, boolean avoidArrows) {
        List<Point> route = view.route();
        double worldLeft = (area[0] + area[2]) / 2.0 + (shift - (map.right - map.left) / 2.0) / scale;
        double worldTop = (area[1] + area[3]) / 2.0 - (map.bottom - map.top) / 2.0 / scale;
        if (compact) {
            worldLeft = settle(route, 0, map.right - map.left, scale, worldLeft);
            worldTop = settle(route, 1, map.bottom - map.top, scale, worldTop);
        }
        int count = route.size();
        int[] x = new int[count];
        int[] y = new int[count];
        List<Box> taken = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            x[i] = map.left + (int) Math.round((route.get(i).x() + 0.5 - worldLeft) * scale);
            y[i] = map.top + (int) Math.round((route.get(i).z() + 0.5 - worldTop) * scale);
            taken.add(plate(x[i], y[i], PLATE));
        }

        float[] spot = spot(view, map, worldLeft, worldTop, scale);
        int near = spot == null ? -1 : near(spot, route, x, y, compact ? COMPACT_PLATE : PLATE);
        // Covering the symbol is about screen room. Only the distance in blocks says whether the player is there.
        int here = near >= 0 && inside(route.get(near)) ? near : -1;
        List<Arrow> arrows = new ArrayList<>();
        if (compact) {
            for (int i = 1; i < count; i++) compactAdvance(arrows, x[i - 1], y[i - 1], x[i], y[i], here == i - 1, here == i);
            compactApproach(arrows, route.getFirst(), x[0], y[0], here == 0);
        } else {
            for (int i = 1; i < count; i++) advance(arrows, x[i - 1], y[i - 1], x[i], y[i],
                    (float) (route.get(i - 1).radius() * scale), (float) (route.get(i).radius() * scale));
            approach(arrows, route.getFirst(), x[0], y[0], scale, map);
        }
        List<Box> lanes = new ArrayList<>();
        if (avoidArrows) for (Arrow arrow : arrows) {
            float length = arrow.length();
            for (float at = 0; at < length + 3; at += 3) {
                float reach = Math.min(at, length);
                lanes.add(Box.around(arrow.x1 + arrow.dx * reach, arrow.y1 + arrow.dy * reach, 5));
            }
        }

        Pointer player = spot == null ? null : player(map, spot, near, here >= 0, route, x, y, arrows);
        if (player != null) taken.add(Box.around(player.x, player.y, 6));
        if (player != null && player.pinned()) taken.add(Box.around(player.spotX, player.spotY, 2));
        Box[] names = new Box[count];
        for (int i = 0; i < count; i++) {
            int wide = Mth.ceil(font.width(BattleTheme.sector(i + 1, count)) * size) + 3;
            names[i] = beside(map, x[i], y[i], wide, Mth.ceil(8 * size) + 2, taken, lanes);
            if (names[i] != null) taken.add(names[i]);
        }
        return new Plan(worldLeft, worldTop, scale, compact, x, y, arrows, player, size, names, taken);
    }

    /** Reach of a numbered marker, including the frame it gets when the player is there. */
    private static final int PLATE = 8;
    /** Reach of a small marker without a frame, plus one clear unit. */
    private static final int COMPACT_PLATE = 6;

    private static Box plate(int x, int y, int reach) { return new Box(x - reach, y - reach, x + reach + 1, y + reach + 1); }

    /** Free place for a name: right, left, below or above its marker. Null when every one is taken. */
    private static Box beside(Box map, int x, int y, int wide, int tall, List<Box> taken, List<Box> lanes) {
        int across = Math.max(map.left + 1, Math.min(x - wide / 2, map.right - 1 - wide));
        int[][] corners = {{x + 9, y - tall / 2}, {x - 8 - wide, y - tall / 2}, {across, y + 9}, {across, y - 8 - tall}};
        for (int[] corner : corners) {
            Box box = new Box(corner[0], corner[1], corner[0] + wide, corner[1] + tall);
            if (map.holds(box) && box.clear(taken) && box.clear(lanes)) return box;
        }
        return null;
    }

    /** The player's true place on the map as x and y, or null when they are outside it. */
    private static float[] spot(View view, Box map, double worldLeft, double worldTop, double scale) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || !mc.level.dimension().location().toString().equals(view.dimension())) return null;
        float atX = map.left + (float) ((mc.player.getX() - worldLeft) * scale);
        float atY = map.top + (float) ((mc.player.getZ() - worldTop) * scale);
        return map.holds(Box.around(atX, atY, 6)) ? new float[] {atX, atY} : null;
    }

    /** The marker that would cover the player's symbol, or -1. One whose area holds the player goes first, then the nearest. */
    private static int near(float[] spot, List<Point> route, int[] x, int[] y, int reach) {
        Box symbol = Box.around(spot[0], spot[1], 6);
        int best = -1;
        for (int i = 0; i < x.length; i++) {
            if (!symbol.touches(plate(x[i], y[i], reach))) continue;
            if (best < 0) {
                best = i;
                continue;
            }
            boolean holds = inside(route.get(i)), held = inside(route.get(best));
            if (holds != held ? holds : away(route.get(i)) < away(route.get(best))) best = i;
        }
        return best;
    }

    /** Blocks east and south from the middle of an objective to the player. */
    private static double[] offset(Point point) {
        var player = Minecraft.getInstance().player;
        return new double[] {player.getX() - middle(point, 0), player.getZ() - middle(point, 1)};
    }

    private static double away(Point point) {
        double[] offset = offset(point);
        return Math.sqrt(offset[0] * offset[0] + offset[1] * offset[1]);
    }

    /** True when the player stands within the circle the map draws, whatever the map's scale. */
    private static boolean inside(Point point) { return away(point) <= point.radius(); }

    /**
     * The player's true position when it is clear of every marker. Otherwise the symbol stands next to that marker,
     * as near to the player's own side of it as the direction arrows allow. It is hollow for a player in that area.
     * For a player outside it stays solid, and a pin shows the true position.
     */
    private static Pointer player(Box map, float[] spot, int near, boolean inside, List<Point> route,
                                  int[] x, int[] y, List<Arrow> arrows) {
        float angle = Minecraft.getInstance().player.getYRot() * Mth.DEG_TO_RAD;
        float dx = -Mth.sin(angle);
        float dy = Mth.cos(angle);
        Pointer exact = new Pointer(spot[0], spot[1], dx, dy, -1, spot[0], spot[1]);
        if (near < 0) return exact;
        List<Box> plates = new ArrayList<>();
        for (int i = 0; i < x.length; i++) plates.add(plate(x[i], y[i], PLATE));

        // Measured in blocks, because marker positions are rounded to whole units.
        double[] side = offset(route.get(near));
        // Around the middle there is no side, so stand behind the way the player faces.
        double bearing = away(route.get(near)) < 1 ? Math.atan2(-dy, -dx) : Math.atan2(side[1], side[0]);
        List<Box> painted = new ArrayList<>();
        for (Arrow arrow : arrows) arrow.cover(painted);
        Pointer best = null;
        int lowest = Integer.MAX_VALUE;
        for (int turn : new int[] {0, 1, -1, 2, -2, 3, -3, 4}) {
            float outX = (float) Math.cos(bearing + turn * Math.PI / 4);
            float outY = (float) Math.sin(bearing + turn * Math.PI / 4);
            float reach = 15 / Math.max(Math.abs(outX), Math.abs(outY));
            float atX = x[near] + outX * reach;
            float atY = y[near] + outY * reach;
            Box place = Box.around(atX, atY, 6);
            if (!map.holds(place) || !place.clear(plates)) continue;
            // Clear arrows matter most, then a place that cannot be read as belonging to another marker.
            int cost = (place.clear(painted) ? 0 : 2) + (inside && between(atX, atY, near, x, y) ? 1 : 0);
            if (cost >= lowest) continue;
            lowest = cost;
            best = new Pointer(atX, atY, dx, dy, inside ? near : -1, spot[0], spot[1]);
        }
        return best == null && !inside ? exact : best;
    }

    /** True when another marker is less than one and a half times as far from this place as the player's own. */
    private static boolean between(float atX, float atY, int own, int[] x, int[] y) {
        float limit = (Mth.square(atX - x[own]) + Mth.square(atY - y[own])) * 2.25F;
        for (int i = 0; i < x.length; i++)
            if (i != own && Mth.square(atX - x[i]) + Mth.square(atY - y[i]) < limit) return true;
        return false;
    }

    // ---- Drawing ----

    private static void grid(GuiGraphics g, int left, int top, int right, int bottom,
                             double worldLeft, double worldTop, double scale) {
        int spacing = 16;
        while (spacing * scale < 14) spacing *= 2;
        for (long line = (long) Math.ceil(worldLeft / spacing) * spacing; ; line += spacing) {
            int x = left + (int) Math.round((line - worldLeft) * scale);
            if (x >= right) break;
            g.fill(x, top, x + 1, bottom, 0x24F3EDE0);
        }
        for (long line = (long) Math.ceil(worldTop / spacing) * spacing; ; line += spacing) {
            int y = top + (int) Math.round((line - worldTop) * scale);
            if (y >= bottom) break;
            g.fill(left, y, right, y + 1, 0x24F3EDE0);
        }
    }

    /** Tinted capture area with a dark and an amber rim, readable over any ground. */
    private static void zone(GuiGraphics g, int x, int y, double radius) {
        int reach = (int) Math.round(radius);
        for (int row = -reach; row <= reach; row++) {
            int half = (int) Math.round(Math.sqrt(Math.max(0, radius * radius - row * row)));
            g.fill(x - half, y + row, x + half + 1, y + row + 1, 0x38FFB32C);
        }
        int parts = Math.max(16, reach * 5);
        for (int i = 0; i < parts; i++) {
            float angle = i * Mth.TWO_PI / parts;
            float across = Mth.cos(angle);
            float down = Mth.sin(angle);
            int outerX = x + Math.round(across * (reach + 1));
            int outerY = y + Math.round(down * (reach + 1));
            g.fill(outerX, outerY, outerX + 1, outerY + 1, 0xC0101315);
            int rimX = x + Math.round(across * reach);
            int rimY = y + Math.round(down * reach);
            g.fill(rimX, rimY, rimX + 1, rimY + 1, BattleTheme.AMBER);
        }
    }

    /** NATO's advance from one area to the next. It starts and ends clear of the numbered markers. */
    private static void advance(List<Arrow> arrows, int x1, int y1, int x2, int y2, float from, float to) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float length = Mth.sqrt(dx * dx + dy * dy);
        float start = Math.max(from + 2, 8);
        float end = Math.max(to + 3, 9);
        float room = length - start - end;
        if (room < 3) return;
        dx /= length;
        dy /= length;
        arrows.add(new Arrow(x1 + dx * start, y1 + dy * start, x2 - dx * end, y2 - dy * end, dx, dy, Math.min(6, (int) room), false));
    }

    /** The same advance between two small plates, using all the room but one clear unit at each end. */
    private static void compactAdvance(List<Arrow> arrows, int x1, int y1, int x2, int y2, boolean framedFrom, boolean framedTo) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float length = Mth.sqrt(dx * dx + dy * dy);
        if (length < 1) return;
        dx /= length;
        dy /= length;
        float start = clearance(dx, dy, framedFrom);
        float end = clearance(dx, dy, framedTo);
        // Rim, two units of line, the head and its rim are the least that reads as an arrow.
        if (length - start - end < 7) return;
        arrows.add(new Arrow(x1 + 0.5F + dx * start, y1 + 0.5F + dy * start, x2 + 0.5F - dx * end, y2 + 0.5F - dy * end,
                dx, dy, 3, true));
    }

    /** Distance from the middle of a small plate that leaves one clear unit beside it, at any angle. */
    private static float clearance(float dx, float dy, boolean framed) {
        float across = Math.abs(dx), down = Math.abs(dy);
        return ((framed ? 6.5F : 5.5F) + 1 + 2 * Math.min(across, down)) / Math.max(across, down);
    }

    private static void compactApproach(List<Arrow> arrows, Point first, int x, int y, boolean framed) {
        int[] facing = facing(first);
        int dx = facing[0], dy = facing[1];
        if (dx == 0 && dy == 0) return;
        float edge = clearance(dx, dy, framed);
        float endX = x + 0.5F - dx * edge, endY = y + 0.5F - dy * edge;
        arrows.add(new Arrow(endX - dx * COMPACT_ARROW, endY - dy * COMPACT_ARROW, endX, endY, dx, dy, 3, true));
    }

    /** Line and head share one dark rim, so the line stays visible at a few units of length. */
    private static void compact(GuiGraphics g, Arrow line) {
        int length = Math.round(line.length());
        g.pose().pushPose();
        g.pose().translate(line.x1, line.y1, 0);
        g.pose().mulPose(Axis.ZP.rotation((float) Math.atan2(line.dy, line.dx)));
        g.fill(0, -2, length - 4, 2, DARK);
        for (int back = 0; back <= 4; back++) {
            int half = Math.min(4, back + 1);
            g.fill(length - 1 - back, -half, length - back, half, DARK);
        }
        g.fill(1, -1, length - 4, 1, BattleTheme.BLUE);
        for (int back = 1; back <= 3; back++) g.fill(length - 1 - back, -back, length - back, back, BattleTheme.BLUE);
        g.pose().popPose();
    }

    private static void draw(GuiGraphics g, Arrow line) {
        if (line.compact) {
            compact(g, line);
            return;
        }
        BattleTheme.bar(g, line.x1, line.y1, line.x2, line.y2, 4, 0xC0101315);
        BattleTheme.bar(g, line.x1, line.y1, line.x2, line.y2, 2, BattleTheme.BLUE);
        arrow(g, line.x2, line.y2, line.dx, line.dy, line.size, BattleTheme.BLUE);
        if (line.repeats())
            arrow(g, (line.x1 + line.x2) / 2, (line.y1 + line.y2) / 2, line.dx, line.dy, Arrow.MIDDLE_SIZE, BattleTheme.BLUE);
    }

    /** Which way NATO faces when it attacks the first area. It is a direction, not a spawn position. */
    private static void approach(List<Arrow> arrows, Point first, int x, int y, double scale, Box map) {
        int[] facing = facing(first);
        int dx = facing[0], dy = facing[1];
        if (dx == 0 && dy == 0) return;
        float edge = (float) Math.max(first.radius() * scale + 3, 9);
        float endX = x - dx * edge, endY = y - dy * edge;
        float length = 9;
        // The head hides most of a 9 unit line, so small windows show more of it wherever the ground behind has room.
        if (Minecraft.getInstance().getWindow().getGuiScaledWidth() < 400) {
            float room = dx > 0 ? endX - map.left : dx < 0 ? map.right - endX : dy > 0 ? endY - map.top : map.bottom - endY;
            length = Mth.clamp(room - 2, 9, 14);
        }
        arrows.add(new Arrow(endX - dx * length, endY - dy * length, endX, endY, dx, dy, scale < 1 ? 4 : 6, false));
    }

    /** Facing as a step east and a step south. Both are zero when the server gave no direction. */
    private static int[] facing(Point point) {
        return switch (point.facing() == null ? "" : point.facing()) {
            case "north" -> new int[] {0, -1};
            case "south" -> new int[] {0, 1};
            case "west" -> new int[] {-1, 0};
            case "east" -> new int[] {1, 0};
            default -> new int[] {0, 0};
        };
    }

    /** Solid arrowhead with a dark rim and its tip at the point. */
    private static void arrow(GuiGraphics g, float x, float y, float dx, float dy, int size, int color) {
        head(g, x + dx, y + dy, dx, dy, size + 2, DARK);
        head(g, x, y, dx, dy, size, color);
    }

    private static void head(GuiGraphics g, float x, float y, float dx, float dy, int size, int color) {
        for (int back = 0; back <= size; back++) {
            float alongX = x - dx * back;
            float alongY = y - dy * back;
            float half = back * 0.62F;
            BattleTheme.bar(g, alongX - dy * half, alongY + dx * half, alongX + dy * half, alongY - dx * half, 2, color);
        }
    }

    /** Numbered plate on the objective's exact position. A light frame means the player is in this area, under the plate. */
    private static void marker(GuiGraphics g, Font font, int number, int x, int y, boolean here, boolean compact) {
        // The number keeps its size. Only the amber around it gets narrower.
        int half = compact ? 4 : 6;
        if (here) g.fill(x - half - 2, y - half - 2, x + half + 3, y + half + 3, BattleTheme.TEXT);
        g.fill(x - half - 1, y - half - 1, x + half + 2, y + half + 2, DARK);
        g.fill(x - half, y - half, x + half + 1, y + half + 1, BattleTheme.AMBER);
        String digits = Integer.toString(number);
        g.drawString(font, digits, x + 1 - font.width(digits) / 2, y - 3, DARK, false);
    }

    private static void name(GuiGraphics g, Font font, Component text, Box box, float size) {
        g.fill(box.left, box.top, box.right, box.bottom, 0xD8101315);
        g.pose().pushPose();
        g.pose().translate(box.left + 2, box.top + 1, 0);
        g.pose().scale(size, size, 1);
        g.drawString(font, text, 0, 0, BattleTheme.TEXT, false);
        g.pose().popPose();
    }

    /** Dot on the player's true position with a thin line to the symbol that had to move aside. */
    private static void pin(GuiGraphics g, Pointer player) {
        BattleTheme.bar(g, player.spotX, player.spotY, player.x, player.y, 3, DARK);
        BattleTheme.bar(g, player.spotX, player.spotY, player.x, player.y, 1, BattleTheme.TEXT);
        int x = Math.round(player.spotX);
        int y = Math.round(player.spotY);
        g.fill(x - 2, y - 2, x + 2, y + 2, DARK);
        g.fill(x - 1, y - 1, x + 1, y + 1, BattleTheme.TEXT);
    }

    /** Solid for a player outside the areas, or inside one with room to show it. Hollow beside the framed marker that covers them. */
    private static void draw(GuiGraphics g, Pointer player) {
        float tipX = player.x + player.dx * 3.5F;
        float tipY = player.y + player.dy * 3.5F;
        arrow(g, tipX, tipY, player.dx, player.dy, 6, BattleTheme.TEXT);
        if (player.beside >= 0) head(g, tipX - player.dx * 2, tipY - player.dy * 2, player.dx, player.dy, 3, DARK);
    }

    /** Explains the hatching along whichever edge is free of markers and names. */
    private static void unknown(GuiGraphics g, Font font, Box map, List<Box> taken) {
        Box low = new Box(map.left + 1, map.bottom - 10, map.right - 1, map.bottom);
        Box high = new Box(map.left + 1, map.top + 1, map.right - 1, map.top + 11);
        Box box = low.clear(taken) ? low : high;
        if (!box.clear(taken)) return;
        String text = BattleTheme.shorten(font, BattleTheme.text("map.unknown", "Hatched: ground not loaded").getString(),
                box.right - box.left - 6);
        g.fill(box.left, box.top, box.right, box.bottom, 0xD0101315);
        g.drawString(font, text, box.left + 3, box.top + 1, BattleTheme.MUTED, false);
    }

    /** Scale bar with its length, and north. */
    private static void key(GuiGraphics g, Font font, int left, int top, int right, int bottom, double scale) {
        g.fill(left, top, right, bottom, DARK);
        g.drawString(font, "N", right - 17, top + 1, BattleTheme.TEXT, false);
        head(g, right - 6.5F, top + 3, 0, -1, 4, BattleTheme.TEXT);

        int blocks = 16;
        while (blocks * scale < 12) blocks *= 2;
        int bar = (int) Math.round(blocks * scale);
        Component length = BattleTheme.text("map.scale", "%s blocks", blocks);
        int from = left + 4;
        if (from + bar + 4 + font.width(length) > right - 19) return;
        g.fill(from, top + 5, from + bar, top + 6, BattleTheme.TEXT);
        g.fill(from, top + 3, from + 1, top + 8, BattleTheme.TEXT);
        g.fill(from + bar - 1, top + 3, from + bar, top + 8, BattleTheme.TEXT);
        g.drawString(font, length, from + bar + 4, top + 1, BattleTheme.TEXT, false);
    }
}
