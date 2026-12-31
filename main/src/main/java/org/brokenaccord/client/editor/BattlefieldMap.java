package org.brokenaccord.client.editor;

import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;

/** North-up block geometry only. Never infer terrain or occupancy from a dot. */
final class BattlefieldMap {
    private static final int LINE = 0xFF48535A, INK = 0xFF101619, TEXT = 0xFFF3EDE0;
    private static final int NATO = 0xFF81BCF5, EDC = 0xFFFF9185, AMBER = 0xFFFFB32C;

    private final BattlefieldPlan plan;
    private final int selected;
    private final List<Point> nato, edc;

    /** Build once per valid change, outside the render loop. */
    BattlefieldMap(BattlefieldDraft draft) {
        plan = draft.plan();
        selected = draft.selected();
        nato = plan.grid(selected, Team.NATO);
        edc = plan.grid(selected, Team.EDC);
    }

    void draw(GuiGraphics g, Font font, int x, int y, int width, int height) {
        g.fill(x, y, x + width, y + height, INK);
        g.drawString(font, "N up  /  nominal", x + 4, y + 3, TEXT, false);
        int legend = y + height - 10;
        mark(g, x + 6, legend + 4, true);
        g.drawString(font, "NATO " + nato.size(), x + 11, legend, NATO, false);
        int split = x + width / 2;
        mark(g, split + 5, legend + 4, false);
        g.drawString(font, "EDC " + edc.size(), split + 10, legend, EDC, false);

        Point min = plan.bounds().min(), max = plan.bounds().max();
        int blocksX = max.x() - min.x() + 1, blocksZ = max.z() - min.z() + 1;
        double scale = Math.min((width - 16.0) / blocksX, (height - 42.0) / blocksZ);
        double left = x + (width - blocksX * scale) / 2, top = y + (height - blocksZ * scale) / 2;
        g.renderOutline((int) left, (int) top, Math.max(1, (int) (blocksX * scale)),
                Math.max(1, (int) (blocksZ * scale)), LINE);

        for (Team team : Team.values()) {
            for (Point p : team == Team.NATO ? nato : edc)
                mark(g, project(left, p.x(), min.x(), scale), project(top, p.z(), min.z(), scale), team == Team.NATO);
        }
        // Selected marker last so it stays legible when the arena is much larger than the route.
        for (int n = 1; n <= plan.sectors().size(); n++) {
            int index = (selected + n) % plan.sectors().size();
            Sector sector = plan.sectors().get(index);
            int cx = project(left, sector.center().x(), min.x(), scale);
            int cy = project(top, sector.center().z(), min.z(), scale);
            int color = index == selected ? AMBER : TEXT;
            double radius = sector.radius() * scale;
            for (int step = 0; step < 48; step++) {
                double angle = step * Math.PI / 24;
                int px = cx + (int) Math.round(radius * Math.cos(angle));
                int py = cy + (int) Math.round(radius * Math.sin(angle));
                g.fill(px, py, px + 1, py + 1, color);
            }
            String label = Integer.toString(index + 1);
            int tx = cx - font.width(label) / 2;
            g.fill(tx - 1, cy - 5, tx + font.width(label) + 1, cy + 5, INK);
            g.drawString(font, label, tx, cy - 4, color, false);
        }
    }

    private static int project(double start, int value, int min, double scale) {
        return (int) Math.round(start + (value - min + 0.5) * scale);
    }

    private static void mark(GuiGraphics g, int x, int y, boolean nato) {
        if (nato) g.fill(x - 1, y - 1, x + 1, y + 1, NATO);
        else {
            g.fill(x - 1, y, x + 2, y + 1, EDC);
            g.fill(x, y - 1, x + 1, y + 2, EDC);
        }
    }
}
