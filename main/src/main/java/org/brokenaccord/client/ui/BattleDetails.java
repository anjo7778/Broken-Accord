package org.brokenaccord.client.ui;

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

    /** Attack direction line that ends in an arrowhead. */
    private record Arrow(float x1, float y1, float x2, float y2, float dx, float dy, int size) {
        private static final int MIDDLE_SIZE = 5;

        /** A long line carries a second head halfway. */
        boolean repeats() { return Math.abs(x2 - x1) + Math.abs(y2 - y1) > 36; }

        /** Adds the ground this arrow paints: its line and each head with the dark rim. */
        void cover(List<Box> boxes) {
            float length = Mth.sqrt(Mth.square(x2 - x1) + Mth.square(y2 - y1));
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

    /** The player and the way they face. Beside names the marker they are at when their own spot is under it, or is -1. */
    private record Pointer(float x, float y, float dx, float dy, int beside) {}

    /** Every item's place on the map, settled before drawing. A null name had no free room. */
    private record Plan(double worldLeft, double worldTop, int[] x, int[] y, List<Arrow> arrows, Pointer player,
                        float size, Box[] names, List<Box> taken) {
        boolean complete() {
            for (Box name : names) if (name == null) return false;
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
        double scale = Math.min((right - left) / (double) (area[2] - area[0]), (floor - top) / (double) (area[3] - area[1]));
        Plan plan = plan(font, view, area, map, scale);

        g.fill(left, top, right, bottom, 0xFF1D2225);
        g.enableScissor(left, top, right, floor);
        BattleTerrain.draw(g, route, left, top, plan.worldLeft, plan.worldTop, scale);
        g.fill(left, top, right, floor, 0x28101315);
        grid(g, left, top, right, floor, plan.worldLeft, plan.worldTop, scale);

        int count = route.size();
        for (int i = 0; i < count; i++) zone(g, plan.x[i], plan.y[i], Math.max(4, route.get(i).radius() * scale));
        for (Arrow arrow : plan.arrows) draw(g, arrow);
        for (int i = count - 1; i >= 0; i--)
            marker(g, font, i + 1, plan.x[i], plan.y[i], plan.player != null && plan.player.beside == i);
        for (int i = 0; i < count; i++) if (plan.names[i] != null)
            name(g, font, BattleTheme.sector(i + 1, count), plan.names[i], plan.size);
        if (plan.player != null) draw(g, plan.player);
        if (BattleTerrain.partial() && bottom - top >= 70) unknown(g, font, map, plan.taken);
        g.disableScissor();
        key(g, font, left, floor, right, bottom, scale);
        g.renderOutline(left, top, right - left, bottom - top, 0x90F3EDE0);
    }

    // ---- Placement ----

    /**
     * Finds room for every name. Full size comes first, then a slight sideways shift of the map over ground that is
     * already pictured, then smaller letters that still land on whole screen pixels.
     */
    private static Plan plan(Font font, View view, int[] area, Box map, double scale) {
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
                Plan plan = arrange(font, view, area, map, scale, pixels / (float) pixel, shift, true);
                if (plan.complete()) return plan;
            }
        Plan plan = arrange(font, view, area, map, scale, 1, most, true);
        return plan.complete() ? plan : arrange(font, view, area, map, scale, 1, most, false);
    }

    private static Plan arrange(Font font, View view, int[] area, Box map, double scale, float size, double shift,
                                boolean avoidArrows) {
        List<Point> route = view.route();
        double worldLeft = (area[0] + area[2]) / 2.0 + (shift - (map.right - map.left) / 2.0) / scale;
        double worldTop = (area[1] + area[3]) / 2.0 - (map.bottom - map.top) / 2.0 / scale;
        int count = route.size();
        int[] x = new int[count];
        int[] y = new int[count];
        List<Box> taken = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            x[i] = map.left + (int) Math.round((route.get(i).x() + 0.5 - worldLeft) * scale);
            y[i] = map.top + (int) Math.round((route.get(i).z() + 0.5 - worldTop) * scale);
            taken.add(plate(x[i], y[i]));
        }

        List<Arrow> arrows = new ArrayList<>();
        for (int i = 1; i < count; i++) advance(arrows, x[i - 1], y[i - 1], x[i], y[i],
                (float) (route.get(i - 1).radius() * scale), (float) (route.get(i).radius() * scale));
        approach(arrows, route.getFirst(), x[0], y[0], scale);
        List<Box> lanes = new ArrayList<>();
        if (avoidArrows) for (Arrow arrow : arrows) {
            float length = Mth.sqrt(Mth.square(arrow.x2 - arrow.x1) + Mth.square(arrow.y2 - arrow.y1));
            for (float at = 0; at < length + 3; at += 3) {
                float reach = Math.min(at, length);
                lanes.add(Box.around(arrow.x1 + arrow.dx * reach, arrow.y1 + arrow.dy * reach, 5));
            }
        }

        Pointer player = player(view, map, worldLeft, worldTop, scale, x, y, arrows);
        if (player != null) taken.add(Box.around(player.x, player.y, 6));
        Box[] names = new Box[count];
        for (int i = 0; i < count; i++) {
            int wide = Mth.ceil(font.width(BattleTheme.sector(i + 1, count)) * size) + 3;
            names[i] = beside(map, x[i], y[i], wide, Mth.ceil(8 * size) + 2, taken, lanes);
            if (names[i] != null) taken.add(names[i]);
        }
        return new Plan(worldLeft, worldTop, x, y, arrows, player, size, names, taken);
    }

    /** Space kept free for a numbered marker, including the frame it gets when the player is there. */
    private static Box plate(int x, int y) { return new Box(x - 8, y - 8, x + 9, y + 9); }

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

    /**
     * The player's true position when it is clear of every marker. Otherwise the symbol stands next to that marker,
     * as near to the player's own side of it as the direction arrows allow, and is drawn hollow.
     * Null when the player is outside the map.
     */
    private static Pointer player(View view, Box map, double worldLeft, double worldTop, double scale, int[] x, int[] y,
                                  List<Arrow> arrows) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || !mc.level.dimension().location().toString().equals(view.dimension())) return null;
        float atX = map.left + (float) ((mc.player.getX() - worldLeft) * scale);
        float atY = map.top + (float) ((mc.player.getZ() - worldTop) * scale);
        Box spot = Box.around(atX, atY, 6);
        if (!map.holds(spot)) return null;
        float angle = mc.player.getYRot() * Mth.DEG_TO_RAD;
        float dx = -Mth.sin(angle);
        float dy = Mth.cos(angle);
        List<Box> plates = new ArrayList<>();
        int near = -1;
        for (int i = 0; i < x.length; i++) {
            plates.add(plate(x[i], y[i]));
            if (near < 0 && spot.touches(plates.get(i))) near = i;
        }
        if (near < 0) return new Pointer(atX, atY, dx, dy, -1);

        float sideX = atX - x[near];
        float sideY = atY - y[near];
        // On the exact middle there is no side, so stand behind the way the player faces.
        double bearing = Math.abs(sideX) + Math.abs(sideY) < 0.5F ? Math.atan2(-dy, -dx) : Math.atan2(sideY, sideX);
        List<Box> painted = new ArrayList<>();
        for (Arrow arrow : arrows) arrow.cover(painted);
        Pointer crowded = null;
        for (int turn : new int[] {0, 1, -1, 2, -2, 3, -3, 4}) {
            float outX = (float) Math.cos(bearing + turn * Math.PI / 4);
            float outY = (float) Math.sin(bearing + turn * Math.PI / 4);
            float reach = 15 / Math.max(Math.abs(outX), Math.abs(outY));
            Box place = Box.around(x[near] + outX * reach, y[near] + outY * reach, 6);
            if (!map.holds(place) || !place.clear(plates)) continue;
            Pointer pointer = new Pointer(x[near] + outX * reach, y[near] + outY * reach, dx, dy, near);
            if (place.clear(painted)) return pointer;
            if (crowded == null) crowded = pointer;
        }
        // Every side meets an arrow, so showing the player at all comes first.
        return crowded;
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
        arrows.add(new Arrow(x1 + dx * start, y1 + dy * start, x2 - dx * end, y2 - dy * end, dx, dy, Math.min(6, (int) room)));
    }

    private static void draw(GuiGraphics g, Arrow line) {
        BattleTheme.bar(g, line.x1, line.y1, line.x2, line.y2, 4, 0xC0101315);
        BattleTheme.bar(g, line.x1, line.y1, line.x2, line.y2, 2, BattleTheme.BLUE);
        arrow(g, line.x2, line.y2, line.dx, line.dy, line.size, BattleTheme.BLUE);
        if (line.repeats())
            arrow(g, (line.x1 + line.x2) / 2, (line.y1 + line.y2) / 2, line.dx, line.dy, Arrow.MIDDLE_SIZE, BattleTheme.BLUE);
    }

    /** Which way NATO faces when it attacks the first area. It is a direction, not a spawn position. */
    private static void approach(List<Arrow> arrows, Point first, int x, int y, double scale) {
        int dx = 0, dy = 0;
        switch (first.facing() == null ? "" : first.facing()) {
            case "north" -> dy = -1;
            case "south" -> dy = 1;
            case "west" -> dx = -1;
            case "east" -> dx = 1;
            default -> {
                return;
            }
        }
        float edge = (float) Math.max(first.radius() * scale + 3, 9);
        float endX = x - dx * edge, endY = y - dy * edge;
        arrows.add(new Arrow(endX - dx * 9, endY - dy * 9, endX, endY, dx, dy, scale < 1 ? 4 : 6));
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

    /** Numbered plate on the objective's exact position. A light frame means the player is at this marker. */
    private static void marker(GuiGraphics g, Font font, int number, int x, int y, boolean here) {
        if (here) g.fill(x - 8, y - 8, x + 9, y + 9, BattleTheme.TEXT);
        g.fill(x - 7, y - 7, x + 8, y + 8, DARK);
        g.fill(x - 6, y - 6, x + 7, y + 7, BattleTheme.AMBER);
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

    /** Solid at the player's true position. Hollow when it stands beside the marker that covers that position. */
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
