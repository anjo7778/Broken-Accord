package org.brokenaccord.client.ui;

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

    /**
     * North-up map of the loaded ground with every objective area, the attack direction and the player.
     * Spawns are absent because the server only checks them on confirmation.
     */
    static void map(GuiGraphics g, Font font, View view, int left, int top, int right, int bottom) {
        List<Point> route = view.route();
        if (route.isEmpty() || bottom - top < 34 || right - left < 50) return;
        int width = right - left;
        int height = bottom - top;
        int[] area = BattleTerrain.area(route);
        double scale = Math.min(width / (double) (area[2] - area[0]), height / (double) (area[3] - area[1]));
        double worldLeft = (area[0] + area[2]) / 2.0 - width / scale / 2;
        double worldTop = (area[1] + area[3]) / 2.0 - height / scale / 2;

        g.fill(left, top, right, bottom, 0xFF1D2225);
        g.enableScissor(left, top, right, bottom);
        BattleTerrain.draw(g, route, left, top, worldLeft, worldTop, scale);
        g.fill(left, top, right, bottom, 0x28101315);
        grid(g, left, top, right, bottom, worldLeft, worldTop, scale);

        int[] x = new int[route.size()];
        int[] y = new int[route.size()];
        for (int i = 0; i < x.length; i++) {
            x[i] = left + (int) Math.round((route.get(i).x() + 0.5 - worldLeft) * scale);
            y[i] = top + (int) Math.round((route.get(i).z() + 0.5 - worldTop) * scale);
        }
        for (int i = 0; i < x.length; i++) zone(g, x[i], y[i], Math.max(4, route.get(i).radius() * scale));
        for (int i = 1; i < x.length; i++) advance(g, x[i - 1], y[i - 1], x[i], y[i],
                (float) (route.get(i - 1).radius() * scale), (float) (route.get(i).radius() * scale));
        approach(g, route.getFirst(), x[0], y[0], scale);
        for (int i = x.length - 1; i >= 0; i--) marker(g, font, i + 1, x.length, x[i], y[i], left, right);
        player(g, view, left, top, right, bottom, worldLeft, worldTop, scale);
        g.disableScissor();
        frame(g, font, left, top, right, bottom, scale);
    }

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

    /** NATO's advance from one area to the next, with arrowheads along the way. */
    private static void advance(GuiGraphics g, int x1, int y1, int x2, int y2, float from, float to) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float length = Mth.sqrt(dx * dx + dy * dy);
        if (length - from - to < 6) return;
        dx /= length;
        dy /= length;
        float startX = x1 + dx * (from + 2), startY = y1 + dy * (from + 2);
        float endX = x2 - dx * (to + 3), endY = y2 - dy * (to + 3);
        BattleTheme.bar(g, startX, startY, endX, endY, 4, 0xC0101315);
        BattleTheme.bar(g, startX, startY, endX, endY, 2, BattleTheme.BLUE);
        arrow(g, endX, endY, dx, dy, 6, BattleTheme.BLUE);
        float room = length - from - to;
        if (room > 40) arrow(g, (startX + endX) / 2, (startY + endY) / 2, dx, dy, 5, BattleTheme.BLUE);
    }

    /** Which way NATO faces when it attacks the first area. It is a direction, not a spawn position. */
    private static void approach(GuiGraphics g, Point first, int x, int y, double scale) {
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
        float edge = (float) (Math.max(4, first.radius() * scale) + 3);
        float endX = x - dx * edge, endY = y - dy * edge;
        BattleTheme.bar(g, endX - dx * 9, endY - dy * 9, endX, endY, 4, 0xC0101315);
        BattleTheme.bar(g, endX - dx * 9, endY - dy * 9, endX, endY, 2, BattleTheme.BLUE);
        arrow(g, endX, endY, dx, dy, 6, BattleTheme.BLUE);
    }

    /** Solid arrowhead with its tip at the point. */
    private static void arrow(GuiGraphics g, float x, float y, float dx, float dy, int size, int color) {
        for (int pass = 0; pass < 2; pass++) {
            int reach = pass == 0 ? size + 2 : size;
            for (int back = 0; back <= reach; back++) {
                float alongX = x - dx * (back - (pass == 0 ? 1 : 0));
                float alongY = y - dy * (back - (pass == 0 ? 1 : 0));
                float half = back * 0.62F;
                BattleTheme.bar(g, alongX - dy * half, alongY + dx * half, alongX + dy * half, alongY - dx * half, 2,
                        pass == 0 ? 0xFF101315 : color);
            }
        }
    }

    private static void marker(GuiGraphics g, Font font, int number, int count, int x, int y, int left, int right) {
        g.fill(x - 7, y - 7, x + 8, y + 8, 0xFF101315);
        g.fill(x - 6, y - 6, x + 7, y + 7, BattleTheme.AMBER);
        String digits = Integer.toString(number);
        g.drawString(font, digits, x + 1 - font.width(digits) / 2, y - 3, 0xFF101315, false);
        Component name = BattleTheme.sector(number, count);
        int wide = font.width(name);
        if (wide + 12 > right - left) return;
        // The label sits beside the marker and moves to the other side near an edge.
        int from = x + 10 + wide + 4 <= right ? x + 10 : x - 10 - wide - 4;
        from = Mth.clamp(from, left + 1, right - wide - 5);
        g.fill(from, y - 6, from + wide + 4, y + 6, 0xD8101315);
        g.drawString(font, name, from + 2, y - 4, BattleTheme.TEXT, false);
    }

    private static void player(GuiGraphics g, View view, int left, int top, int right, int bottom,
                               double worldLeft, double worldTop, double scale) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || !mc.level.dimension().location().toString().equals(view.dimension())) return;
        float x = left + (float) ((mc.player.getX() - worldLeft) * scale);
        float y = top + (float) ((mc.player.getZ() - worldTop) * scale);
        if (x < left + 4 || x > right - 4 || y < top + 4 || y > bottom - 4) return;
        float angle = mc.player.getYRot() * Mth.DEG_TO_RAD;
        float dx = -Mth.sin(angle);
        float dy = Mth.cos(angle);
        arrow(g, x + dx * 4, y + dy * 4, dx, dy, 7, BattleTheme.TEXT);
    }

    /** North mark, scale bar and a note when part of the ground is unknown. */
    private static void frame(GuiGraphics g, Font font, int left, int top, int right, int bottom, double scale) {
        g.renderOutline(left, top, right - left, bottom - top, 0x90F3EDE0);
        g.fill(right - 14, top + 1, right - 1, top + 21, 0xB0101315);
        arrow(g, right - 7.5F, top + 3, 0, -1, 4, BattleTheme.TEXT);
        g.drawString(font, "N", right - 10, top + 11, BattleTheme.TEXT, false);

        int blocks = 16;
        while (blocks * scale < 18) blocks *= 2;
        Component length = BattleTheme.text("map.scale", "%s blocks", blocks);
        int wide = Math.max((int) Math.round(blocks * scale), font.width(length));
        boolean note = BattleTerrain.partial() && bottom - top >= 70;
        if (wide + 8 < right - left) {
            int base = bottom - (note ? 14 : 3);
            g.fill(left + 1, base - 15, left + wide + 8, base + 1, 0xB0101315);
            g.drawString(font, length, left + 4, base - 13, BattleTheme.TEXT, false);
            g.fill(left + 4, base - 3, left + 4 + (int) Math.round(blocks * scale), base - 1, BattleTheme.TEXT);
        }
        if (!note) return;
        String text = BattleTheme.shorten(font, BattleTheme.text("map.unknown", "Hatched: ground not loaded").getString(), right - left - 8);
        g.fill(left + 1, bottom - 13, right - 1, bottom - 1, 0xD0101315);
        g.drawString(font, text, left + 4, bottom - 11, BattleTheme.MUTED, false);
    }
}
