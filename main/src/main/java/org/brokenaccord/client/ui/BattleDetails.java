package org.brokenaccord.client.ui;

import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Point;
import org.brokenaccord.BattleMenu.View;

/** Route wording and map, always taken from the server's view. */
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

    /** North-up plan of the actual objective positions, scaled to the available space. */
    static void map(GuiGraphics g, Font font, List<Point> route, int left, int top, int right, int bottom) {
        if (route.isEmpty() || bottom - top < 34 || right - left < 50) return;
        g.fill(left, top, right, bottom, 0xE0101315);
        BattleTheme.contours(g, left, top, right, bottom);
        g.renderOutline(left, top, right - left, bottom - top, BattleTheme.LINE);
        g.drawString(font, "N", right - 10, top + 3, BattleTheme.MUTED, false);

        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (Point point : route) {
            minX = Math.min(minX, point.x());
            maxX = Math.max(maxX, point.x());
            minZ = Math.min(minZ, point.z());
            maxZ = Math.max(maxZ, point.z());
        }
        double scale = Math.min((right - left - 32) / (double) Math.max(1, maxX - minX),
                (bottom - top - 22) / (double) Math.max(1, maxZ - minZ));
        double midX = (minX + maxX) / 2.0;
        double midZ = (minZ + maxZ) / 2.0;
        int centerX = (left + right) / 2;
        int centerY = (top + bottom) / 2;
        int lastX = 0;
        int lastY = 0;
        for (int i = 0; i < route.size(); i++) {
            Point point = route.get(i);
            int x = centerX + (int) Math.round((point.x() - midX) * scale);
            int y = centerY + (int) Math.round((point.z() - midZ) * scale);
            for (int dot = 1; i > 0 && dot < 8; dot++) {
                int dotX = lastX + (x - lastX) * dot / 8;
                int dotY = lastY + (y - lastY) * dot / 8;
                g.fill(dotX, dotY, dotX + 1, dotY + 1, BattleTheme.MUTED);
            }
            lastX = x;
            lastY = y;
        }
        for (int i = 0; i < route.size(); i++) {
            Point point = route.get(i);
            int x = centerX + (int) Math.round((point.x() - midX) * scale);
            int y = centerY + (int) Math.round((point.z() - midZ) * scale);
            g.fill(x - 6, y - 6, x + 7, y + 7, BattleTheme.SOLID);
            g.renderOutline(x - 6, y - 6, 13, 13, BattleTheme.AMBER);
            g.drawCenteredString(font, Integer.toString(i + 1), x + 1, y - 4, BattleTheme.TEXT);
        }
    }
}
