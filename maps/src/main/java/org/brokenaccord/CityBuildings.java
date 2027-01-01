package org.brokenaccord;


import static org.brokenaccord.CityLayout.*;
import static org.brokenaccord.CityLayout.Tile.*;

/** Local lot axes run from the street to the back door and along the frontage. */
final class CityBuildings {
    private record Kit(Tile wall, Tile accent) {}
    private static Kit kit(District district) {
        return switch (district) {
            case PORT -> new Kit(STEEL, BLUE);
            case INDUSTRIAL -> new Kit(BRICK, OCHRE);
            case DOWNTOWN -> new Kit(PLASTER, TRIM);
            case COMMERCIAL -> new Kit(STONE, BLUE);
            case RESIDENTIAL -> new Kit(BRICK, PLASTER);
            case SUBURBAN -> new Kit(PLASTER, TIMBER);
            case RURAL -> new Kit(TIMBER, OCHRE);
            case MILITARY -> new Kit(STONE, STEEL);
        };
    }

    private final CityLayout city;
    private final Lot lot;

    private CityBuildings(CityLayout city, Lot lot) {
        this.city = city;
        this.lot = lot;
    }

    static void build(CityLayout city, Lot lot) {
        new CityBuildings(city, lot).construct();
    }

    private void set(int d, int h, int w, Tile tile) {
        city.put(lot.front() + lot.side() * d, h, lot.mid() + w, tile);
    }

    private void construct() {
        Kit kit = kit(lot.district());
        int depth = lot.depth(), roof = lot.floors() * 4 - 1;


        int opening = 6; // The stair run ends at depth five.
        for (int d = -2; d <= -1; d++)
            for (int w = -1; w <= 1; w++) set(d, -1, w, PAVING);
        for (int d = 0; d <= depth; d++) for (int w = -5; w <= 5; w++) {
            set(d, -1, w, PAVING);
            boolean facade = d == 0 || d == depth;
            boolean edge = Math.abs(w) == 5;

            if (!facade && !edge) {
                // A four-rise stair reaches the upper room or a one-storey roof.
                boolean stair = w == -3 && d >= 2 && d <= 5;
                if (stair) {
                    for (int h = 0; h < d - 2; h++) set(d, h, w, STONE);
                    set(d, d - 2, w, STEP);
                } else if (roof > 3) set(d, 3, w, DECK);

                if (roof > 3 || !stair) set(d, roof, w, DECK);
                continue;
            }
            for (int h = 0; h <= roof; h++) {
                boolean loadingBay = lot.district() == District.PORT || lot.district() == District.INDUSTRIAL;
                boolean entry = (facade && Math.abs(w) <= (loadingBay ? 1 : 0)) || (edge && d == opening);
                if (entry && h < (loadingBay ? 3 : 2)) continue;
                if (roof > 3 && d == 0 && w == 0 && (h == 4 || h == 5)) continue;

                boolean window = facade && Math.abs(w) == 3 && (h % 4 == 1 || h % 4 == 2);

                Tile tile = h == roof ? TRIM : h == 3 ? kit.accent() : kit.wall();
                set(d, h, w, window ? GLASS : tile);
            }
        }
        if (roof > 3) {
            for (int w = -2; w <= 2; w++) {
                set(-1, 3, w, DECK);
                set(-2, 3, w, DECK);
                set(-2, 4, w, kit.accent());
            }
        }
        for (int base = 0; base < roof; base += 4) furnish(base, depth, kit);
        // Guard the open stairwell, leaving the landing at depth six clear.
        for (int d = 1; d <= 5; d++) set(d, 4, -2, RAIL);
        for (int d = 1; d <= 5; d++) set(d, 4, -4, RAIL);
        set(1, 4, -3, RAIL);
        landmark(depth, roof);



    }

    private void furnish(int base, int depth, Kit kit) {
        // The long hall at w=0 and the transverse passage at d=6 connect all exits.
        // Depth three is the room entrance. The aisle at w=2 reaches every station.
        boolean upstairs = base > 0;
        boolean open = switch (lot.district()) {
            case PORT, INDUSTRIAL, RURAL -> true;
            case COMMERCIAL -> !upstairs;
            default -> false;
        };
        if (!open) {
            for (int h = 0; h < 3; h++) {
                for (int d = 1; d <= 5; d++)
                    if (d != 3 || h == 2)
                        set(d, base + h, 1, h == 1 && d == 2 && lot.district() == District.DOWNTOWN ? GLASS : kit.wall());
                for (int w = 2; w <= 4; w++) set(5, base + h, w, kit.wall());
            }
        }
        // Recessed lights keep floor and head space free.
        set(4, base + 3, 0, LIGHT);
        set(3, base + 3, 2, LIGHT);
        switch (lot.district()) {
            case PORT -> {
                set(depth - 1, base, 2, MAP_TABLE);
                set(depth - 1, base, 4, CRATE);
                set(depth - 1, base + 1, 4, CRATE);
            }
            case INDUSTRIAL -> {
                set(1, base, 4, SINK);
                set(2, base, 4, FORGE);
                set(3, base, 4, TOOL_TABLE);
                set(4, base, 4, BENCH);
                set(depth - 1, base, -4, STEEL);
            }
            case DOWNTOWN, COMMERCIAL -> {
                if (lot.district() == District.COMMERCIAL && !upstairs) {
                    for (int d = 1; d <= 4; d++) {
                        set(d, base, 4, SHELF);
                        set(d, base + 1, 4, SHELF);
                    }
                    set(1, base, 1, CRATE);
                    set(2, base, 1, DESK);
                    set(depth - 1, base, 4, CRATE);
                } else {
                    set(1, base, 4, SHELF);
                    set(1, base + 1, 4, SHELF);
                    set(2, base, 3, CRATE);
                    set(3, base, 3, upstairs ? MAP_TABLE : DESK);
                    set(3, base, 4, SEAT);
                    set(depth - 1, base, 4, upstairs ? CRATE : POT);
                }
            }
            case RESIDENTIAL, SUBURBAN -> {
                if (upstairs) {
                    set(2, base, 4, BED_HEAD);
                    set(2, base, 3, BED_FOOT);
                    set(1, base, 4, CRATE);
                    set(4, base, 4, SHELF);
                    set(4, base + 1, 4, SHELF);
                } else {
                    set(1, base, 4, SINK);
                    set(2, base, 4, FORGE);
                    set(3, base, 4, BENCH);
                    set(4, base, 4, CRATE);
                    set(depth - 1, base, 2, TIMBER);
                    set(depth - 1, base, 3, DESK);
                    set(depth - 1, base, 4, SEAT);
                }
            }
            case RURAL -> {
                set(1, base, 4, BENCH);
                set(2, base, 4, SINK);
                for (int d = 3; d <= 4; d++) set(d, base, 4, HAY);
                set(4, base + 1, 4, HAY);
                set(depth - 1, base, -4, CRATE);
            }
            case MILITARY -> {
                set(1, base, 3, SHELF);
                set(2, base, 3, DESK);
                set(3, base, 3, MAP_TABLE);
                set(3, base, 4, SEAT);
                set(depth - 1, base, -4, TOOL_TABLE);
                set(depth - 1, base, 4, CRATE);
            }
        }
    }

    private void landmark(int depth, int roof) {
        switch (lot.district()) {
            case PORT -> {
                // Stack corrugated cargo against the back corner.
                for (int d = 2; d <= 4; d++) for (int w = 3; w <= 4; w++) {
                    set(d, 0, w, BLUE);
                    set(d, 1, w, d == 3 ? STEEL : BLUE);
                }
            }
            case INDUSTRIAL -> {
                for (int h = roof + 1; h <= TOP; h++)
                    set(depth - 1, h, 4, h % 3 == 0 ? PLASTER : BRICK);
            }
            case DOWNTOWN -> {
                for (int w = -4; w <= 4; w++)
                    set(depth, roof + 1, w, Math.abs(w) == 4 ? LIGHT : TRIM);
            }
            case COMMERCIAL -> {
                for (int w = -4; w <= 4; w++)
                    set(-1, 3, w, w % 2 == 0 ? PLASTER : BLUE);
            }
            case RESIDENTIAL -> {
                for (int w : new int[]{-2, 2}) {
                    set(-1, 4, w, TIMBER);
                    set(-1, 5, w, TURF);
                }
            }
            case SUBURBAN -> {
                for (int w : new int[]{-4, -3, 3, 4}) set(depth + 1, 0, w, TURF);
            }
            case RURAL -> {
                for (int d = 2; d <= depth; d++)
                    for (int w = -2; w <= 2; w++)
                        set(d, roof + 1, w, TIMBER);
            }
            case MILITARY -> {
                for (int w : new int[]{-4, -3, 3, 4}) {
                    set(depth + 1, 0, w, COVER);
                    if (Math.abs(w) == 4) set(depth + 1, 1, w, TRIM);
                }
            }
        }
    }
}
