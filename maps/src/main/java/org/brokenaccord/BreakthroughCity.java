package org.brokenaccord;

import java.util.List;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import static org.brokenaccord.CityLayout.*;
import static org.brokenaccord.CityLayout.Tile.*;

/** Breakthrough owns objective order, protected deployments and the required walking corridors. */
final class BreakthroughCity {
    static BattlefieldPlan plan(long seed, int feet) {
        boolean offset = (seed & 1) == 0;
        int bend = offset ? 6 : 0;
        var plan = new BattlefieldPlan(offset ? "Exchange Row" : "Foundry Avenue", "minecraft:overworld",
                new Bounds(new Point(-WIDTH, feet - 4, -LENGTH), new Point(WIDTH, feet + TOP, LENGTH)),
                List.of(new Sector(offset ? "Arcade" : "Freight gate", new Point(-bend, feet, -28), Facing.SOUTH, 6),
                        new Sector(offset ? "Exchange" : "Casting hall", new Point(bend, feet, 28), Facing.SOUTH, 6)));
        plan.requireValid();
        return plan;
    }

    static void fortify(CityLayout city, Point c) {
        Tile accent = c.z() < 0 ? OCHRE : BLUE;
        for (int side : new int[]{-1, 1}) {
            for (int x = -6; x <= 6; x++)
                city.put(c.x() + x, -1, c.z() + side * (6 - Math.abs(x)), accent);
            for (int x = -5; x <= 5; x++) {
                city.put(c.x() + x, 0, c.z() + side * 10, COVER);
                city.put(c.x() + x, 1, c.z() + side * 10, Math.abs(x) == 5 ? accent : TRIM);
            }
            for (int i = 2; i <= 4; i++) city.put(c.x() + side * i, 0, c.z() + side * 2, COVER);
        }
    }

    // Fail before writing blocks. This proves reserved geometry only, not live AI or spawn safety.
    static void validate(Layout layout) {
        var plan = layout.plan();
        plan.requireValid();
        if (plan.sectors().size() != 2) throw new IllegalArgumentException("Expected two fronts");
        for (int i = 0; i < 2; i++) {
            var c = plan.sectors().get(i).center();
            for (Team team : Team.values()) {
                int sign = team == Team.NATO ? -1 : 1;
                for (var p : plan.grid(i, team)) clear(layout, p.x(), p.z());
                // Off-axis shots can pass between grid columns. Check the complete wall.
                int screenZ = c.z() + sign * 10;
                for (int dx = -5; dx <= 5; dx++) {
                    int x = c.x() + dx;
                    Tile upper = Math.abs(dx) == 5 ? (c.z() < 0 ? OCHRE : BLUE) : TRIM;
                    if (layout.tiles().get(new Cell(x, 0, screenZ)) != COVER
                            || layout.tiles().get(new Cell(x, 1, screenZ)) != upper)
                        throw new IllegalArgumentException("Deployment screen missing at " + x + "," + screenZ);
                }
                for (int row = 13; row <= 25; row++)
                    for (int x = -9; x <= 9; x++) clear(layout, c.x() + x, c.z() + sign * row);
            }
            for (int x = -9; x <= 9; x++) clear(layout, c.x() + x, c.z());
            for (int side : new int[]{-1, 1})
                for (int dx = 7; dx <= 9; dx++)
                    for (int dz = -25; dz <= 25; dz++)
                        clear(layout, c.x() + side * dx, c.z() + dz);
        }
        var a = plan.sectors().getFirst().center();
        var b = plan.sectors().getLast().center();
        if (b.z() - a.z() != 56 || Math.abs(a.x() - b.x()) > 12)
            throw new IllegalArgumentException("Cross street cannot keep two separate approaches");
        for (int side : new int[]{-1, 1})
            for (int z = a.z() + 25; z <= b.z() - 25; z++)
                for (int x = Math.min(a.x(), b.x()) - 1; x <= Math.max(a.x(), b.x()) + 1; x++)
                    clear(layout, x + side * 8, z);
        for (var lot : layout.lots()) {
            if (lot.depth() == 20) {
                CityQuarter.validate(layout, lot);
                continue;
            }
            for (int d = -2; d <= lot.depth(); d++) clear(layout, lot.front() + lot.side() * d, lot.mid());
            for (int w = -5; w <= 5; w++) clear(layout, lot.front() + lot.side() * 6, lot.mid() + w);
            clear(layout, lot.front() + lot.side(), lot.mid() - 3);
            for (int w = -2; w <= 0; w++) clear(layout, lot.front() + lot.side(), lot.mid() + w);
            for (int h = 0; h < lot.floors() * 4; h += 4) {
                for (int w = 0; w <= 2; w++) indoor(layout, lot, 3, h, w);
                for (int d = 1; d <= 4; d++) indoor(layout, lot, d, h, 2);
            }
            if (lot.floors() == 2) {
                for (int w = -3; w <= 0; w++) indoor(layout, lot, 6, 4, w);
                for (int d = -1; d <= 6; d++) indoor(layout, lot, d, 4, 0);
            }
            int landing = lot.front() + lot.side() * 6;
            if (layout.tiles().get(new Cell(landing, 3, lot.mid() - 3)) != DECK)
                throw new IllegalArgumentException("No stair landing");
            headroom(layout, landing, 4, lot.mid() - 3);
            for (int d = 2; d <= 5; d++) {
                int x = lot.front() + lot.side() * d, z = lot.mid() - 3;
                if (layout.tiles().get(new Cell(x, d - 2, z)) != STEP)
                    throw new IllegalArgumentException("Stair missing");
                headroom(layout, x, d - 1, z);
            }
        }
    }

    private static void indoor(Layout layout, Lot lot, int d, int h, int w) {
        int x = lot.front() + lot.side() * d, z = lot.mid() + w;
        Tile floor = layout.tiles().get(new Cell(x, h - 1, z));
        if (floor == null || floor == PIT) throw new IllegalArgumentException("Missing interior floor");
        headroom(layout, x, h, z);
    }

    private static void clear(Layout layout, int x, int z) {
        Tile floor = layout.tiles().get(new Cell(x, -1, z));
        if (floor == null || floor == PIT) throw new IllegalArgumentException("Missing floor at " + x + "," + z);
        headroom(layout, x, 0, z);
    }

    private static void headroom(Layout layout, int x, int h, int z) {
        if (layout.tiles().containsKey(new Cell(x, h, z)) || layout.tiles().containsKey(new Cell(x, h + 1, z)))
            throw new IllegalArgumentException("Blocked lane at " + x + "," + h + "," + z);
    }
}
