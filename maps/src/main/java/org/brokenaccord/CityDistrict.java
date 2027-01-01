package org.brokenaccord;

import java.util.*;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Deployment;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;

/** Generated design coordinates only. Eligibility requires loaded-world review. */
final class CityDistrict {
    static final int WIDTH=86, LENGTH=160;
    // Keep a reserve row for an occupied slot in the 8v8 trial.
    static final Deployment REAR=new Deployment(32,0,0,5,3);
    static final int FIRST=6+REAR.gap(), LAST=FIRST+2*(REAR.rows()-1);
    enum Use { WORKSHOPS, OFFICES, MARKET, LOFTS, GREENE, GARDENS, DEPOT, STUDIOS, RETAIL }
    record Block(int column,int row,Use use,long seed) {
        int x(){return column*WIDTH;}
        int z(){return row*LENGTH;}
    }
    record Site(int x,int z) {}
    record Route(String id,BattlefieldPlan plan,List<Site> screens,Set<Site> walking) {}

    static List<Block> blocks(long seed) {
        var result=new ArrayList<Block>();
        for(int row=-1;row<=1;row++) for(int col=-1;col<=1;col++) {
            long local=seed+(col+3L*row)*0x9e3779b97f4a7c15L;
            result.add(new Block(col,row,Use.values()[4+3*row+col],local));
        }
        return List.copyOf(result);
    }
    static List<Route> routes(long seed,int y) {
        var out=new ArrayList<Route>();
        for(var b:blocks(seed)) {
            int span=26+2*Math.floorMod(Long.hashCode(b.seed()),2);
            out.add(route("city-1-"+seed+"-"+b.use().name().toLowerCase(Locale.ROOT),
                    b.x(),b.z(),y,span,(b.column()+b.row())%2==0?Facing.SOUTH:Facing.NORTH));
        }
        out.add(route("city-1-"+seed+"-north-cross",-43,-80,y,28,Facing.EAST));
        out.add(route("city-1-"+seed+"-south-cross",43,80,y,28,Facing.WEST));
        var walls=new HashSet<Site>();
        for(var r:out) for(var cell:r.screens())
            if(!walls.add(cell)) throw new IllegalStateException("Overlapping cover "+cell);
        for(var r:out) if(!Collections.disjoint(walls,r.walking()))
            throw new IllegalStateException("Blocked route "+r.id());
        return List.copyOf(out);
    }

    private static Route route(String id,int x,int z,int y,int span,Facing facing) {
        int dx=facing==Facing.EAST?1:facing==Facing.WEST?-1:0;
        int dz=facing==Facing.SOUTH?1:facing==Facing.NORTH?-1:0;
        var sectors=new ArrayList<Sector>();
        var screens=new ArrayList<Site>();
        var walking=new LinkedHashSet<Site>();
        for(int sign:new int[]{-1,1}) {
            int a=x+sign*dx*span,b=z+sign*dz*span;
            sectors.add(new Sector(sign<0?"Approach":"Junction",new Point(a,y,b),facing,6,REAR,REAR));
            for(int side:new int[]{-1,1}) {
                for(int k=-5;k<=5;k++) screens.add(new Site(a+dx*side*31-dz*k,b+dz*side*31+dx*k));
                for(int k=-6;k<=6;k++) {
                    walking.add(new Site(a-dz*k,b+dx*k));
                    for(int j=FIRST-2;j<=LAST+2;j++)
                        walking.add(new Site(a+dx*side*j-dz*k,b+dz*side*j+dx*k));
                }
            }
        }
        for(int side:new int[]{-6,6}) for(int j=-span-LAST-2;j<=span+LAST+2;j++)
            walking.add(new Site(x+dx*j-dz*side,z+dz*j+dx*side));
        var plan=new BattlefieldPlan(id,"minecraft:overworld",
                new Bounds(new Point(-129,y-BattlefieldPlan.CAPTURE_HEIGHT,-240),new Point(128,y+55,239)),List.copyOf(sectors));
        plan.requireValid();
        for(int i=0;i<2;i++) for(Team team:Team.values())
            for(Point p:plan.grid(i,team)) if(!walking.contains(new Site(p.x(),p.z())))
                throw new IllegalStateException("Deployment outside reserved aisle "+p);
        return new Route(id,plan,List.copyOf(screens),Collections.unmodifiableSet(walking));
    }
}
