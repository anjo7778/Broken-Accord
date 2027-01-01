package org.brokenaccord;

import java.util.*;

/** Greene St, south to north. Measurements in feet until the shared boundaries are rounded. */
final class GreeneStreet {
    record Parcel(String address, double frontage, int depth, int floors, double roof) {}
    private static final List<Parcel> EAST = List.of(
        new Parcel("468 Broome",100.5,50,5,79.97),
        new Parcel("60 Greene",50.25,92,5,92),
        new Parcel("62 Greene",48,92,5,75),
        new Parcel("66 Greene",22.62,92,5,75.69),
        new Parcel("68 Greene",28.31,90,5,76.42),
        new Parcel("70 Greene",24.83,97,5,50.62),
        new Parcel("72 Greene",75,100,5,75.07),
        new Parcel("78 Greene",25,100,6,75.97),
        new Parcel("80 Greene",50,94,6,90.34),
        new Parcel("122 Spring",51.5,62,6,84.47));
    private static final List<Parcel> WEST = List.of(
        new Parcel("470 Broome",100,50,5,76.96),
        new Parcel("57 Greene",100,88,6,85.05),
        new Parcel("65 Greene",25,102,5,74.30),
        new Parcel("67 Greene",25,105,5,74.89),
        new Parcel("69 Greene",37.5,100,5,77.35),
        new Parcel("71 Greene",37.5,100,5,78.97),
        new Parcel("75 Greene",25,82,6,89.91),
        new Parcel("77 Greene",25,100,5,76.52),
        new Parcel("79 Greene",25,92,4,53.95),
        new Parcel("81 Greene",25,100,5,79.32),
        new Parcel("83 Greene",51,97,3,50.84));

    record Lot(Parcel parcel, int side, int south, int width, int depth, int height) {
        int x(int d) { return side * (8 + d); }
        int z(int u) { return south - u; }
        int floor(int i) {
            if (i==0) return 0;
            int n=parcel.floors()-1, lobby=Math.min(6,height-3*n);
            return lobby+Math.round((height-lobby)*(i-1)/(float)n);
        }
    }
    private static int meters(double feet) { return (int)Math.round(feet*0.3048); }
    static List<Lot> lots() {
        List<Lot> lots=new ArrayList<>();
        for(int side:new int[]{1,-1}) {
            double feet=0;
            for(Parcel p:(side==1?EAST:WEST)) {
                int start=meters(feet);
                feet+=p.frontage();
                Lot lot=new Lot(p,side,72-start,meters(feet)-start,meters(p.depth()),meters(p.roof()));
                if(lot.width()<6 || lot.depth()<15 || lot.height()<3*p.floors())
                    throw new IllegalArgumentException(p.address());
                lots.add(lot);
            }
            if(meters(feet)!=145) throw new IllegalStateException("Incorrect street length");
        }
        return List.copyOf(lots);
    }
}
