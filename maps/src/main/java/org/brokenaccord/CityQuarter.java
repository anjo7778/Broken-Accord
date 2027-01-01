package org.brokenaccord;

import java.util.Random;
import static org.brokenaccord.CityLayout.*;
import static org.brokenaccord.CityLayout.Tile.*;

/** Exchange Row. Depth runs inward, frontage spans -18..18, finished floors are five blocks apart. */
final class CityQuarter {
    private final CityLayout city;
    private final Lot lot;
    private final boolean home;
    private final int roof;
    private final Random random;
    private final Tile accent;

    static void build(CityLayout city, Lot lot, long seed) {
        new CityQuarter(city, lot, seed).build();
    }
    private CityQuarter(CityLayout city, Lot lot, long seed) {
        this.city = city;
        this.lot = lot;
        this.home = lot.district() == District.RESIDENTIAL;
        this.roof = 5 * lot.floors() - 1;

        this.random = new Random(seed + 119L * lot.side());
        accent = home ? COPPER : RUST;
    }
    private static Cell at(Lot lot, int d, int h, int w) {
        return new Cell(lot.front() + lot.side() * d, h, lot.mid() + w);
    }
    private void p(int d, int h, int w, Tile tile) {
        var c = at(lot, d, h, w);
        city.put(c.x(), c.h(), c.z(), tile);
    }
    private void row(int d, int h, int lo, int hi, Tile tile) {
        for (int w = lo; w <= hi; w++) p(d,h,w,tile);
    }
    private void run(int a, int b, int h, int w, Tile tile) {
        for (int d = a; d <= b; d++) p(d,h,w,tile);
    }
    private void column(int d, int bottom, int top, int w, Tile tile) {
        for (int h = bottom; h <= top; h++) p(d,h,w,tile);
    }
    private void build() {
        for (int d = -5; d <= 22; d++) row(d,-1,-21,21, d < 0 ? PAVING : STONE);
        for (int floor = 0; floor < lot.floors(); floor++) {
            int y = 5 * floor;
            envelope(y);
            circulation(y);
            for (int sign : new int[]{-1,1}) {
                if (home) {
                    if (floor == 0) retail(sign);
                    else apartment(y, sign);
                } else office(y, sign);
                rear(y, sign);
            }
        }
        skyline();
        street();
    }

    private Tile masonry() { return home ? BRICK : PANEL; }

    // Bay positions follow the room plan. Both wings share a single elevation.
    private boolean glazing(int d, int a, int y, int h) {
        if (h > 2) return false;
        if (d == 20) {
            // Slim stair and service lights, rear sink and high archive light.
            return (a == 3 && h >= 1) || (a == 10 && h >= 1)
                    || (y > 0 && a == 0 && h >= 1);
        }
        if (d == 0) {
            if (home && y > 0) {
                // The bedroom has one contiguous street window. The lounge opens onto the balcony.
                return h >= 1 && ((a >= 12 && a <= 14) || (a >= 3 && a <= 5) || a == 8 || a == 9);
            }
            if (home) return (a >= 3 && a <= 6) || (a >= 11 && a <= 13) || (a >= 15 && a <= 16);
            return (a <= 5 && a != 2 && y <= 5) || ((h >= 1 || y == 0) &&
                    ((a >= 3 && a <= 5) || (a >= 7 && a <= 9) ||
                     (a >= 11 && a <= 13) || (a >= 15 && a <= 17)));
        }
        // End walls stay solid behind the headboard and the rear shelving.
        if (home && y > 0 && d == 6) return h == 2;
        if (!home && d >= 2 && d <= 6) return h >= 1;
        return (d == 10 && y > 0 && h >= 1) || (d == 15 && h == 2);
    }

    private void envelope(int y) {
        for (int d = 0; d <= 20; d++) for (int w = -18; w <= 18; w++) {
            int a = Math.abs(w);
            boolean stair = d >= 13 && d <= 17 && (w == -3 || w == -4);
            boolean voidAboveLobby = !home && y == 0 && d >= 1 && d <= 7 && a <= 5;
            if (y == 0) p(d,-1,w, home ? TILE : (a <= 1 || d == 10 ? LINO : WHITE));
            if (!stair && !voidAboveLobby) {
                Tile deck = y + 4 == roof ? STONE : home && d < 9 && a > 1 ? WOOD : PAVING;
                if ((d == 10 || d == 3 || d == 16 || d == 7) && (a == 0 || a == 6 || a == 14))
                    p(d,y+3,w,home ? WARM : LAMP);
                p(d,y+4,w,d==0 || d==20 || a==18 ? masonry() : deck);
            }
            boolean longFace = d == 0 || d == 20;
            if (!longFace && a != 18) continue;
            boolean main = longFace ? a <= 1 : d >= 9 && d <= 11;
            boolean shop = home && y == 0 && d == 0 && (a == 8 || a == 9);
            boolean balcony = home && d == 0 && y > 0 && (a == 6 || a == 7);
            boolean pier = a == 18 || a == 2 || a == 10 || (!home && a == 14);
            for (int h = 0; h < 4; h++) {
                if (h < 3 && ((y == 0 && (main || shop)) || balcony)) continue;
                boolean window = glazing(d,a,y,h);
                Tile wall = masonry();
                if (window) wall = home ? (y == 0 ? SMOKE : GLASS) : SMOKE;
                if (main && y == 0 && h == 3) wall = LIGHT;
                p(d,y+h,w,wall);
            }
            if (d == 0 || d == 20) {
                int outside = d == 0 ? -1 : 21;
                if (pier && !(d==20 && a==10)) column(outside,y,y+4,w,masonry());
            }
        }
        if (home && y > 0) for (int s : new int[]{-1,1}) {
            for (int d = -3; d < 0; d++) for (int n = 3; n <= 9; n++) {
                p(d,y-1,s*n,masonry());
                if (d == -3 || n == 3 || n == 9) p(d,y,s*n,n == 3 || n == 9 ? masonry() : GLASS);
            }
            p(-2,y,s*4,TIMBER);
            p(-2,y+1,s*4,random.nextBoolean() ? FLOWERS : POT);
            p(-1,y,s*8,SEAT);
        }
        if (!home && y == 5) {
            row(8,y,-6,6,CLEAR);
            for (int s : new int[]{-1,1}) run(1,7,y,s*6,CLEAR);
        }
    }

    private void circulation(int y) {
        // Two-wide continuous stair. Each landing returns along the central corridor.
        for (int d = 13; d <= 17; d++) {
            for (int w : new int[]{-4,-3}) {
                if (y == 0) column(d,0,d-14,w,TRIM);
                p(d,y+d-13,w,STEP);
            }
            for (int w : new int[]{-5,-2}) {
                p(d,y,w,TRIM);
                p(d,y+1,w,GLASS);
            }
        }
        for (int w : new int[]{-5,-2}) {
            column(15,y,y+3,w,accent);
            p(15,y+2,w,WARM);
        }
        for (int s : new int[]{-1,1}) {
            for (int w : new int[]{2,10,14}) column(8,y,y+3,s*w,home ? BRICK : PILLAR);
            // The residential spine opens to two independent front apartments.
            if (home) for (int d = 1; d <= 7; d++) column(d,y,y+3,2*s,PLASTER);
        }
        // Wall-mounted floor marker and illuminated wayfinding strip.
        column(12,y,y+3,2,accent);
        p(12,y+2,2,LIGHT);
        run(13,17,y,2,home ? TIMBER : TEAL);
        p(17,y+1,2,POT);
    }

    private void apartment(int y, int s) {
        // Front lounge and galley, back bath, separate bedroom.
        for (int n = 3; n <= 17; n++) {
            if (n != 5 && n != 6) column(8,y,y+3,s*n,PLASTER);
            else p(8,y+3,s*n,TIMBER);
        }
        for (int d = 1; d <= 7; d++) {
            if (d != 3 && d != 4) column(d,y,y+3,s*10,PLASTER);
            else p(d,y+3,s*10,TIMBER);
        }
        for (int d = 5; d <= 7; d++) column(d,y,y+3,s*14,TILE);
        for (int n = 15; n <= 17; n++) {
            if (n != 16) column(5,y,y+3,s*n,TILE);
            else p(5,y+3,s*n,TILE);
        }
        p(7,y,s*17,SINK);
        p(7,y,s*15,WHITE);
        p(7,y+1,s*15,WHITE);
        p(6,y+1,s*17,GLASS);
        p(6,y+3,s*16,WARM);
        for (int n : new int[]{11,12}) {
            p(1,y,s*n,CRATE);
            p(1,y+1,s*n,n == 11 ? WARM : FLOWERS);
        }
        // Head and foot agree with world south regardless of the wing.
        for (int d = 2; d <= 3; d++) {
            p(d,y,s > 0 ? 13 : -12,BED_HEAD);
            p(d,y,s > 0 ? 12 : -13,BED_FOOT);
        }
        column(7,y,y+2,s*11,SHELF);
        column(7,y,y+2,s*12,TIMBER);
        p(4,y,s*14,RUG);
        // The room entry at 5/6 stays open to the glazed balcony.
        run(2,4,y,s*3,s > 0 ? SEAT_N : SEAT);
        for (int d = 2; d <= 4; d++) for (int n = 4; n <= 5; n++) p(d,y,s*n,RUG);
        p(2,y,s*8,CRATE);
        p(3,y,s*8,DESK);
        p(4,y,s*8,CRATE);
        p(3,y+1,s*8,CONSOLE);
        p(7,y,s*7,BENCH);
        p(7,y,s*8,STOVE);
        p(7,y,s*9,SINK);
        row(7,y+2,Math.min(s*7,s*9),Math.max(s*7,s*9),TIMBER);
        p(6,y,s*3,CRATE);
        p(6,y+1,s*3,POT);
    }

    private void retail(int s) {
        for (int n = 3; n < 18; n++) {
            if (n != 6 && n != 7) column(8,0,3,s*n,TRIM);
        }
        for (int d = 2; d <= 6; d++) {
            column(d,0,2,s*17, s > 0 ? SHELF : CRATE);
            if (d == 3 || d == 5) run(d,d,0,s*12,CRATE);
        }
        for (int n = 4; n <= 7; n++) p(4,0,s*n,n == 4 || n == 7 ? TIMBER : DESK);
        p(4,1,s*4,CONSOLE);
        p(4,1,s*7,FLOWERS);
        for (int n = 4; n <= 16; n++) {
            p(-1,3,s*n,masonry());
            p(-2,3,s*n,masonry());
        }
    }

    private void office(int y, int s) {
        if (y == 0) {
            // Open lobby below a glass mezzanine, two reception stations, bench and planters.
            for (int n = 3; n <= 7; n++) {
                p(6,0,s*n, n == 3 || n == 7 ? TRIM : WHITE);
                p(6,1,s*n,n == 5 ? CONSOLE : CAP);
            }
            p(7,0,s*5,SEAT_E);
            column(2,0,8,s*4,PILLAR);
            column(7,0,8,s*4,PILLAR);
            run(3,5,0,s*9,s > 0 ? SEAT : SEAT_N);
            for (int d : new int[]{2,6}) {
                p(d,0,s*9,TRIM);
                column(d,1,2,s*9,HEDGE);
            }
            for (int d = 2; d <= 6; d++) p(d,0,s*2,MAT);
        }
        if (y > 5) {
            for (int d : new int[]{2,5}) desk(d,y,s*4,s);
        }
        if (y == 5) {
            // Pendant lamps in the double-height atrium.
            for (int d : new int[]{3,5}) {
                column(d,y+2,y+3,s*2,TRIM);
                p(d,y+1,s*2,LAMP);
            }
        }
        if ((s < 0 && y != 10) || y == 0 || y == 20) {
            // Glass meeting room with room for people to pass behind the chairs.
            for (int d = 1; d <= 8; d++) column(d,y,y+3,s*10,d % 4 == 0 ? TRIM : CLEAR);
            for (int n = 11; n <= 17; n++) {
                if (n != 13 && n != 14) column(8,y,y+3,s*n,n == 17 ? TRIM : CLEAR);
                else p(8,y+3,s*n,TRIM);
            }
            for (int d = 2; d <= 6; d++) {
                p(d,y,s*14,d == 2 || d == 6 ? TIMBER : DESK);
                if (d%2 == 0) {
                    p(d,y,s*13,s > 0 ? SEAT_N : SEAT);
                    p(d,y,s*15,s > 0 ? SEAT : SEAT_N);
                }
            }
            for (int n = 13; n <= 15; n++) column(1,y+1,y+2,s*n,CONSOLE);
            p(7,y,s*17,TRIM);
            p(7,y+1,s*17,POT);
        } else {
            for (int d : new int[]{2,5}) for (int n : new int[]{9,14}) desk(d,y,s*n,s);
        }
    }

    private void desk(int d, int y, int w, int s) {
        for (int n = -1; n <= 1; n++) p(d+n,y,w,n == 0 ? DESK : TIMBER);
        p(d,y+1,w,MONITOR);
        p(d,y,w+s,s > 0 ? SEAT : SEAT_N);
        p(d-1,y+1,w,random.nextBoolean() ? POT : PAPER);
    }

    private void rear(int y, int s) {
        // Service cores off the cross hall. Laundry, caretaker store, break room or archive.
        for (int d = 12; d < 20; d++) column(d,y,y+3,7*s,home ? PLASTER : PANEL);
        for (int n = 8; n <= 17; n++) {
            if (n != 10 && n != 11) column(12,y,y+3,n*s,home ? PLASTER : (n%3 == 0 ? TRIM : GLASS));
            else p(12,y+3,n*s,accent);
        }
        if (s < 0) {
            for (int n = 9; n < 17; n++) {
                p(19,y,-n,home ? (n%3 == 0 ? SINK : STEEL) : CRATE);
                if (!home && n!=10) column(19,y+1,y+2,-n,SHELF);
            }
            for (int d = 14; d <= 17; d++) column(d,y,y+1,-16,home ? CRATE : SHELF);
            for (int n = 10; n <= 14; n++) p(16,y,-n,n == 10 || n == 14 ? TIMBER : DESK);
        } else {
            for (int n = 9; n < 16; n++) p(19,y,n,n == 10 ? SINK : n == 14 ? STOVE : TIMBER);
            for (int n = 10; n <= 14; n++) {
                p(16,y,n,n == 10 || n == 14 ? TIMBER : DESK);
                if (n % 2 == 0) {
                    p(15,y,n,lot.side() > 0 ? SEAT_W : SEAT_E);
                    p(17,y,n,lot.side() > 0 ? SEAT_E : SEAT_W);
                }
            }
            p(14,y,16,TRIM);
            p(14,y+1,16,HEDGE);
        }
    }

    private void skyline() {
        for (int d = 0; d <= 20; d++) for (int w = -18; w <= 18; w++) {
            if (d == 0 || d == 20 || Math.abs(w) == 18) p(d,roof+1,w,masonry());
        }
        // Stair enclosure opens onto the landing. A separate line of air handlers leaves a clear roof route.
        for (int d = 12; d <= 19; d++) for (int w = -5; w <= -2; w++) {
            if (d == 12 || d == 19 || w == -5 || w == -2) {
                if (!(d == 18 && w == -2)) column(d,roof+1,roof+3,w,PANEL);
            }
            p(d,roof+4,w,TRIM);
        }
        for (int w : new int[]{-14,8,12}) {
            for (int d = 5; d <= 9; d++) {
                row(d,roof+1,w,w+2,STEEL);
                row(d,roof+2,w,w+2,d == 5 || d == 9 ? VENT : GRILLE);
            }
            run(10,14,roof+1,w,TRIM);
        }
        for (int w : new int[]{-16,16}) {
            column(17,roof+1,roof+5,w,TRIM);
            p(17,roof+6,w,RED);
        }
    }

    private void street() {
        // Deep porch, lit soffit and contrasting fins make the entry visible from the opposite curb.
        for (int d = -4; d < 0; d++) {
            row(d,3,-3,3,masonry());
            row(d,-1,-1,1,home ? TILE : LINO);
        }
        for (int w : new int[]{-3,3}) {
            column(-4,0,2,w,masonry());
            p(-4,2,w,WARM);
        }
        for (int h = 4; h <= roof; h++) {
            p(-1,h,-2,masonry());
            p(-1,h,2,masonry());
            if (h % 5 == 3) p(-1,h,0,WARM);
        }
        for (int s : new int[]{-1,1}) {
            for (int n = 5; n <= 10; n++) {
                p(-5,0,n*s,TRIM);
                p(-5,1,n*s,HEDGE);
            }
            column(-5,0,5,s*14,BASALT);
            run(-7,-5,6,s*14,TRIM);
            p(-7,5,s*14,WARM);
            for (int n = 15; n <= 18; n++) {
                p(-4,0,s*n,TIMBER);
                p(-4,1,s*n,HEDGE);
            }
        }
        // Side streets, concrete barriers outside the reserved approaches.
        for (int w : new int[]{-23,-22,-21,-20,20,21,22,23})
            run(-5,22,-1,w,Math.abs(w) == 22 ? ROAD : LINO);
        for (int d = -4; d <= 21; d+=4) {
            p(d,-1,22,STRIPE);
            p(d,-1,-22,STRIPE);
        }
        for (int d = 2; d <= 6; d++) {
            p(d,0,20,d%2==0 ? OCHRE : TRIM);
            p(d,1,20,d%2==0 ? STRAP : BASALT);
        }

    }

    // Validate each storey separately. Only the stair runs link adjacent floors.
    static void validate(Layout city, Lot lot) {
        for (int floor = 0; floor <= lot.floors(); floor++) {
            int y = floor * 5;
            var seen = new java.util.HashSet<Cell>();
            var pending = new java.util.ArrayDeque<Cell>();
            pending.add(at(lot,18,y,-3));
            while (!pending.isEmpty()) {
                var cell = pending.removeFirst();
                int d = (cell.x() - lot.front()) * lot.side();
                int w = cell.z() - lot.mid();
                if (d < -2 || d > 20 || Math.abs(w) > 18 || seen.contains(cell)) continue;
                if (d < 0 && (y == 0 || lot.district() != District.RESIDENTIAL || Math.abs(w) < 3 || Math.abs(w)>9)) continue;
                Tile support = city.tiles().get(at(lot,d,y-1,w));
                Tile feet = city.tiles().get(cell);
                if (support == null || support == PIT || support == STEP || (feet != null && feet != RUG && feet != MAT)
                        || city.tiles().containsKey(at(lot,d,y+1,w))) continue;
                seen.add(cell);
                pending.add(at(lot,d+1,y,w));
                pending.add(at(lot,d-1,y,w));
                pending.add(at(lot,d,y,w+1));
                pending.add(at(lot,d,y,w-1));
            }
            check(seen,lot,18,y,0);
            if (floor == lot.floors()) {
                check(seen,lot,3,y,0);
                continue;
            }
            for (int w : new int[]{-3,-4}) {
                check(seen,lot,12,y,w);
                for (int d = 13; d <= 17; d++) {
                    int h = y+d-13;
                    if (city.tiles().get(at(lot,d,h,w)) != STEP) throw new IllegalArgumentException("Stair break");
                    for (int i = 1; i <= 2; i++) if (city.tiles().containsKey(at(lot,d,h+i,w)))
                        throw new IllegalArgumentException("Low stair ceiling");
                }
            }
            if (y == 0) {
                check(seen,lot,0,y,0);
                check(seen,lot,20,y,0);
            }
            for (int s : new int[]{-1,1}) {
                if (y == 0) check(seen,lot,10,y,18*s);
                check(seen,lot,14,y,10*s);
                if (lot.district() == District.RESIDENTIAL && y > 0) {
                    check(seen,lot,4,y,11*s);
                    check(seen,lot,6,y,16*s);
                    check(seen,lot,6,y,8*s);
                    check(seen,lot,-2,y,6*s);
                } else check(seen,lot,4,y,11*s);
            }
        }
    }
    private static void check(java.util.Set<Cell> seen, Lot lot, int d, int y, int w) {
        var point = at(lot,d,y,w);
        if (!seen.contains(point)) throw new IllegalArgumentException("Disconnected " + lot.district() + " room " + point);
    }
}
