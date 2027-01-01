package org.brokenaccord;

import org.brokenaccord.GreeneStreet.Lot;
import org.brokenaccord.CityDistrict.Use;

/** Furniture coordinates and walk reservations are relative to the current floor. */
final class CityInteriors {
    interface Place { void at(int u,int k,int d,String spec); }
    interface Walk { void at(int u,int d); }

    static boolean fit(Lot l,Use use,int floor,int theme,Place p,Walk walk) {
        int mid=l.width()/2, end=l.width()-2, back=l.depth()-2;
        if(use==Use.DEPOT || use==Use.WORKSHOPS) {
            // Two loading aisles connect the rear exit to the storefront.
            for(int d=3;d<=back-2;d+=5) {
                for(int u=1;u<=end;u+=4) {
                    if(Math.abs(u-mid)<=2 || u+1>end || u<=2 && d<=9) continue;
                    for(int j=0;j<2;j++) {
                        p.at(u,0,d+j,use==Use.DEPOT?"barrel facing=up":"crafting_table");
                        if(use==Use.DEPOT) p.at(u,1,d+j,"spruce_planks");
                    }
                    if(use==Use.WORKSHOPS) p.at(u+1,0,d,"smithing_table");
                }
            }
            for(int d=1;d<=back;d++) for(int u:new int[]{mid-1,mid+1}) walk.at(u,d);
            return true;
        }
        boolean home=use==Use.LOFTS || use==Use.GARDENS;
        if(floor==0 || !home && use!=Use.OFFICES) return false;
        // A room with exterior light, a door to the spine and a clear turning space.
        int rise=l.floor(floor+1)-l.floor(floor);
        String partition=home?"white_concrete":"light_gray_stained_glass";
        for(int k=0;k<rise-1;k++) {
            for(int d=1;d<=8;d++)
                p.at(mid+1,k,d,d==6 && k<2?"dark_oak_door facing=north half="+(k==0?"lower":"upper"):partition);
            for(int u=mid+2;u<=end;u++) p.at(u,k,8,partition);
        }
        for(int u=mid+2;u<=end;u++) walk.at(u,6);
        if(home) {
            String bed=theme==1?"blue_bed":"gray_bed";
            p.at(end,0,3,bed+" facing=north part=head");
            p.at(end-1,0,3,bed+" facing=north part=foot");
            p.at(end,0,4,"mcwfurnitures:dark_oak_end_table|dark_oak_planks");
            p.at(end,1,4,"refurbished_furniture:white_lamp|lantern");
            p.at(end,0,10,"refurbished_furniture:white_kitchen_sink facing=south|cauldron");
            p.at(end,0,11,"refurbished_furniture:white_kitchen_drawer facing=south|quartz_block");
            p.at(end,0,12,"refurbished_furniture:dark_stove facing=south|furnace facing=south");
            p.at(1,0,back-2,"refurbished_furniture:gray_sofa facing=north|dark_oak_stairs facing=south");
            p.at(3,0,back-2,"mcwfurnitures:spruce_table|spruce_slab type=top");
            walk.at(2,back-2);
        } else {
            int table=mid+3;
            for(int d=2;d<=4;d++) {
                p.at(table,0,d,"mcwfurnitures:spruce_table|spruce_slab type=top");
                for(int side:new int[]{-1,1}) p.at(table+side,0,d,side==1?
                        "mcwfurnitures:dark_oak_modern_chair facing=south|dark_oak_stairs facing=north":
                        "mcwfurnitures:dark_oak_modern_chair facing=north|dark_oak_stairs facing=south");
            }
            for(int d=11;d<back;d+=4) for(int u=1;u<end;u+=4) {
                if(u==mid || u+1==mid) continue;
                p.at(u,0,d,"mcwfurnitures:spruce_modern_desk facing=east connection=single|spruce_slab type=top");
                p.at(u,1,d,"refurbished_furniture:computer facing=north|potted_fern");
                p.at(u+1,0,d,"mcwfurnitures:dark_oak_modern_chair facing=south|dark_oak_stairs facing=north");
            }
        }
        return true;
    }
}
