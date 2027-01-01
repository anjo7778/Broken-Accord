package org.brokenaccord;

import java.util.*;
import org.brokenaccord.battlefield.BattlefieldPlan;

/** Original city kit. Heights are relative to the first walking surface. */
final class CityLayout {
    static final long FOUNDRY = 2026123101L, MARKET = 2026123102L;
    static final int WIDTH = 43, LENGTH = 54, TOP = 31;
    enum Tile { ROAD, STRIPE, PAVING, BRICK, STONE, TRIM, GLASS, COVER, OCHRE, BLUE,
        TIMBER, PLASTER, STEEL, CRATE, DESK, SHELF, LIGHT, RUBBLE, EARTH, TURF, PIT, STEP, DECK,
        SEAT, BENCH, FORGE, SINK, MAP_TABLE, TOOL_TABLE, HAY, BED_HEAD, BED_FOOT, POT, RAIL,
        WHITE, BASALT, COPPER, SMOKE, CLEAR, PANEL, WOOD, LINO, TILE, WARM, MOSS, HEDGE,
        SILL, CAP, SEAT_N, SEAT_E, SEAT_W, RUST, TEAL, ASH, CONSOLE, MONITOR, PAPER, VENT, GRILLE,
        PILLAR, BLACK, RED, STRAP, STOVE, LAMP, ARCHIVE, EQUIPMENT, FLOWERS, RUG, MAT, SHADE }
    enum Damage { INTACT }
    enum District { PORT, INDUSTRIAL, DOWNTOWN, COMMERCIAL, RESIDENTIAL, SUBURBAN, RURAL, MILITARY }
    record Cell(int x, int h, int z) {}
    record Lot(int front, int mid, int side, District district, int depth, int floors) {}
    record Layout(long seed, Damage damage, BattlefieldPlan plan, List<Lot> lots, Map<Cell,Tile> tiles) {
        Layout {
            lots = List.copyOf(lots);
            tiles = Collections.unmodifiableMap(new LinkedHashMap<>(tiles));
        }
    }

    private final Map<Cell,Tile> tiles = new LinkedHashMap<>();
    private final List<Lot> lots = new ArrayList<>();
    private final long seed;

    private CityLayout(long seed, Damage damage) {
        this.seed = seed;
        Objects.requireNonNull(damage);
    }

    static Layout generate(long seed, int feet) {
        return generate(seed, feet, Damage.INTACT);
    }

    static Layout generate(long seed, int feet, Damage damage) {
        var city = new CityLayout(seed, damage);
        var plan = BreakthroughCity.plan(seed, feet);
        var a = plan.sectors().getFirst().center();
        var b = plan.sectors().getLast().center();
        for (int z = -3; z <= 3; z++)
            for (int x = a.x() - 9; x <= b.x() + 9; x++)
                city.put(x, -1, z, z == 0 && x % 4 == 0 ? Tile.STRIPE : Tile.ROAD);
        for (int i = 0; i < plan.sectors().size(); i++) {
            var c = plan.sectors().get(i).center();
            city.district(c.x(), c.z(), i);
            BreakthroughCity.fortify(city, c);
        }
        var layout = new Layout(seed, damage, plan, city.lots, city.tiles);
        BreakthroughCity.validate(layout);
        return layout;
    }

    private void district(int cx, int cz, int index) {
        for (int dz = -25; dz <= 25; dz++) for (int dx = -9; dx <= 9; dx++) {
            Tile tile = Math.abs(dx) >= 7 ? Tile.PAVING : Tile.ROAD;
            if (dx == 0 && Math.abs(dz) % 5 < 2 && Math.abs(dz) > 6) tile = Tile.STRIPE;
            put(cx + dx, -1, cz + dz, tile);
        }
        // Coherent district pairs, with independent random streams for each lot.
        var types = District.values();
        int pair = seed == FOUNDRY ? 0 : seed == MARKET ? 1 : Math.floorMod(seed, 4);
        var district = types[2 * pair + index];
        if (seed == MARKET && index == 0) {
            for (int side : new int[]{-1, 1}) {
                var lot = new Lot(cx + side * 15, cz, side,
                        side < 0 ? District.RESIDENTIAL : District.DOWNTOWN, 20, side < 0 ? 4 : 5);
                lots.add(lot);
                CityQuarter.build(this, lot, seed);
            }
            return;
        }
        for (int side : new int[]{-1, 1}) {
            for (int row = -1; row <= 1; row++) {
                int mid = cz + row * 14;
                var rng = new Random(seed ^ (mid * 0x9E3779B97F4A7C15L) ^ (side * 7919L));
                int depth = 8 + rng.nextInt(3);
                int floors = switch (district) {
                    case DOWNTOWN, RESIDENTIAL -> 2;
                    case COMMERCIAL, SUBURBAN -> rng.nextBoolean() ? 2 : 1;
                    default -> 1;
                };
                var lot = new Lot(cx + side * 12, mid, side, district, depth, floors);
                lots.add(lot);
                CityBuildings.build(this, lot);
                // Leave the facade entrances and cross alleys open.
                int offset = rng.nextBoolean() ? 3 : -3;
                for (int i = -1; i <= 1; i++)
                    put(cx + side * 10, 0, mid + offset + i, Tile.STONE);
                // Low stepped terrain at the back, separated from the rear door by a service lane.
                for (int w = -5; w <= 5; w++) {
                    if (Math.abs(w) <= 1) continue;
                    int x = cx + side * 24;
                    put(x, 0, mid + w, Tile.EARTH);
                    if (rng.nextBoolean()) put(x, 1, mid + w, Tile.TURF);
                }

            }
        }
    }

    void put(int x, int h, int z, Tile tile) {
        if (Math.abs(x) > WIDTH || Math.abs(z) > LENGTH || h < -1 || h > TOP)
            throw new IllegalArgumentException("District outside reserved footprint");
        tiles.put(new Cell(x, h, z), tile);
    }
}
