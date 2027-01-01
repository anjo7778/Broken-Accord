package org.brokenaccord;

import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import static org.brokenaccord.CityLayout.*;

/** Private Exchange preview palette. Resolve registry entries before making any world edits. */
final class CityFurnishing {
    private static final String R = "refurbished_furniture:", M = "mcwfurnitures:", W = "mcwwindows:";
    private final Map<Cell,BlockState> plan = new LinkedHashMap<>();
    private final Map<String,BlockState> cache = new HashMap<>();
    private Lot lot;
    private int variant;

    static Map<Cell,BlockState> generate(Layout city) {
        var kit = new CityFurnishing();
        city.tiles().forEach((c,t) -> kit.plan.put(c,CityBlocks.state(c,t)));
        for (Lot l : city.lots()) if (l.depth() == 20) kit.fit(city,l);
        return kit.plan;
    }
    static void fitQuays(Map<Cell,BlockState> target,long seed) {
        var kit=new CityFurnishing();
        Random pick=new Random(seed ^ 0x531AA249L);
        for(var q:CityQuays.QUARTERS) {
            for(int level=0;level<q.floors();level++) for(int side:new int[]{-1,1})
                for(int wing:new int[]{-1,1}) {
                    int y=level*5, x=q.x()+16*side, z=q.z()+6*wing;
                    String inward=side>0?" facing=west":" facing=east";
                    String outward=side>0?" facing=east":" facing=west";
                    String wood=pick.nextBoolean()?"spruce":"dark_oak";
                    if(q.use()==CityQuays.Use.GARDEN && level>0){
                        String bed="minecraft:"+(level==1?"blue":"gray")+"_bed"+outward;
                        target.put(new Cell(x,y,z),kit.model(bed+" part=head"));
                        target.put(new Cell(x-side,y,z),kit.model(bed+" part=foot"));
                        for(int dir:new int[]{-1,1}){
                            target.put(new Cell(x,y,z+dir),kit.model(M+wood+"_end_table"));
                            target.put(new Cell(x,y+1,z+dir),kit.model(dir==wing?R+"white_lamp":"minecraft:potted_fern"));
                        }
                    }else if(q.use()==CityQuays.Use.STATION||q.use()==CityQuays.Use.LIBRARY&&level>0){
                        target.put(new Cell(x,y,z),kit.model(M+wood+"_modern_desk facing=north connection=single"));
                        target.put(new Cell(x,y+1,z),kit.model(R+"computer"+inward));
                        target.put(new Cell(x-side,y,z),kit.model(M+wood+"_modern_chair"+outward));
                        target.put(new Cell(x,y,z+wing),kit.model(M+wood+"_end_table"));
                        target.put(new Cell(x,y+1,z+wing),kit.model(R+"white_lamp"));
                    }else{
                        target.put(new Cell(x-side,y,z),kit.model(M+wood+"_table"));
                        for(int dir:new int[]{-1,1})
                            target.put(new Cell(x-side,y,z+dir),kit.model(M+wood+"_modern_chair"+kit.face(-dir)));
                        target.put(new Cell(x-side,y+1,z),kit.model("minecraft:potted_fern"));
                    }
                }
            // Outer corners leave both the lengthwise gallery and cross passage free.
            for(int level=0;level<q.top()/5;level++)for(int side:new int[]{-1,1})for(int end:new int[]{-1,1}){
                if(level>=q.floors()&&(side<0||end<0))continue;
                if(q.use()==CityQuays.Use.MARKET&&level==q.floors()-1&&end<0)continue;
                int y=5*level,x=q.x()+14*side,z=q.z()+15*end;
                if(q.use()==CityQuays.Use.STATION&&level>=q.floors()){
                    for(int i=-2;i<=2;i++) {
                        target.put(new Cell(x+i,y,z),kit.model(M+"dark_oak_glass_table west="+(i>-2)+" east="+(i<2)));
                        if(i%2==0)for(int d:new int[]{-1,1})
                            target.put(new Cell(x+i,y,z+d),kit.model(M+"dark_oak_modern_chair"+kit.face(-d)));
                    }
                }else{
                    for(int i=-1;i<=1;i++){
                        String arm=i==0?"middle":i*end>0?"right":"left";
                        target.put(new Cell(x+i,y,z+end),kit.model(R+"gray_sofa"+kit.face(-end)+" shape="+arm));
                    }
                    target.put(new Cell(x,y,z-end),kit.model(M+"spruce_coffee_table connection=with_leg"));
                    target.put(new Cell(x+side*2,y,z+end),kit.model(M+"spruce_end_table"));
                    target.put(new Cell(x+side*2,y+1,z+end),kit.model(R+"white_lamp"));
                }
            }
        }
    }
    private static <T extends Comparable<T>> BlockState set(BlockState b, Property<T> p, String value) {
        return b.setValue(p,p.getValue(value).orElseThrow(() -> new IllegalArgumentException(b+" "+value)));
    }
    BlockState model(String spec) {
        return cache.computeIfAbsent(spec,key -> {
            String[] parts = key.split(" ");
            var id = ResourceLocation.parse(parts[0]);
            var block = BuiltInRegistries.BLOCK.getOptional(id).orElseThrow(() -> new IllegalArgumentException(key));
            BlockState state = block.defaultBlockState();
            for (int i=1;i<parts.length;i++) {
                var pair = parts[i].split("=");
                // Refurbished stores the direction toward the supporting wall.
                if (key.startsWith(R) && pair[0].equals("facing"))
                    pair[1]=net.minecraft.core.Direction.byName(pair[1]).getOpposite().getName();
                state = set(state,Objects.requireNonNull(block.getStateDefinition().getProperty(pair[0]),key),pair[1]);
            }
            return state;
        });
    }
    private Cell at(int d,int h,int w) { return new Cell(lot.front()+lot.side()*d,h,lot.mid()+w); }
    private void put(int d,int h,int w,String spec) { plan.put(at(d,h,w),model(spec)); }
    private String face(int s) { return s>0 ? " facing=south" : " facing=north"; }
    private void fit(Layout city,Lot l) {
        lot=l;
        variant=Math.floorMod(Long.hashCode(city.seed()),3);
        boolean home = l.district()==District.RESIDENTIAL;
        city.tiles().forEach((c,t)->{
            int d=(c.x()-l.front())*l.side(), w=c.z()-l.mid();
            if (d < -3 || d>21 || Math.abs(w)>18) return;
            if (t==Tile.COPPER) plan.put(c,Blocks.POLISHED_ANDESITE.defaultBlockState());
            if ((t!=Tile.GLASS && t!=Tile.SMOKE) || c.h()<5 ||
                    (d!=0 && d!=20 && Math.abs(w)!=18)) return;
            // Resizable panes use an axis, encoded by just two facing values.
            String facing = d==0 || d==20 ? "east" : "north";
            boolean up=city.tiles().get(at(d,c.h()+1,w))==t, down=city.tiles().get(at(d,c.h()-1,w))==t;
            String part=up?(down?"middle":"bottom"):(down?"top":"base");
            put(d,c.h(),w,W+(home?"spruce_window":"metal_window")+" facing="+facing+" part="+part);
        });
        leaf(18,l.floors()*5,-2,"spruce_door","south","right");
        for(int y=0;y<l.floors()*5;y+=5) {
            for(int s:new int[]{1,-1}) {
                if(home && y>0) flat(y,s);
                if(!home) office(y,s);
            }
            doors(y,home);
            String front=home?" facing=east":" facing=west";
            for(int n=9;n<=14;n++)
                put(19,y,n,R+switch(n){
                    case 10 -> "white_kitchen_sink";
                    case 12 -> "dark_stove";
                    default -> "white_kitchen_drawer";
                }+front);
            refrigerator(19,y,15,front);
            put(19,y+1,14,R+"dark_microwave"+front);
            put(19,y+2,12,R+"dark_range_hood"+front);
            // Back the extractor with a masonry chase between two equal window bays.
            for(int h=0;h<3;h++) put(20,y+h,12,home?"minecraft:bricks":"minecraft:light_gray_concrete");
            if(home) for(int n=9;n<=16;n++)
                put(19,y,-n,R+(n==10||n==14?"white_kitchen_sink":"white_kitchen_drawer")+front);
            for(int n=10;n<=14;n++) {
                put(16,y,n,M+"spruce_table north="+(n>10)+" south="+(n<14));
                if(n%2==0) for(int dir:new int[]{-1,1})
                    put(16+dir,y,n,M+"spruce_modern_chair facing="+(dir*l.side()>0?"west":"east"));
            }
        }
    }
    private void doors(int y,boolean home) {
        String entry=home?"spruce_door":"oak_door";
        if(y==0) {
            for(int d:new int[]{0,20}) {
                centeredEntry(d,0,0,1,entry,(d==0)==home?"west":"east");
            }
        }
        for(int s:new int[]{-1,1}) {
            if(y==0) {
                centeredEntry(10,18*s,1,0,entry,s>0?"north":"south");
                if(home) {
                    pair(0,0,8*s,0,s,"oak_door");
                    pair(8,0,6*s,0,s,"spruce_door");
                }
            }
            pair(12,y,10*s,0,s,"birch_door");
            if(home && y>0) {
                pair(8,y,5*s,0,s,"dark_oak_door");
                pair(0,y,6*s,0,s,"oak_door");
                pair(3,y,10*s,1,0,"birch_door");
                leaf(5,y,16*s,"birch_door","east",s>0?"left":"right");
            } else if(!home && ((s<0 && y!=10)||y==0||y==20)) {
                // The structural column at bay 14 is the second jamb.
                leaf(8,y,13*s,"oak_door","east",s>0?"right":"left");
            }
        }
    }
    private void centeredEntry(int d,int w,int dd,int dw,String type,String facing) {
        leaf(d,0,w,type,facing,"left");
        for(int side:new int[]{-1,1}) for(int h=0;h<=2;h++)
            put(d+side*dd,h,w+side*dw,"minecraft:light_gray_stained_glass");
        for(int h=0;h<=2;h++) {
            if(!plan.get(at(d-dd,h,w-dw)).equals(plan.get(at(d+dd,h,w+dw))))
                throw new IllegalStateException("Asymmetric entrance glazing");
        }
    }
    private void pair(int d,int y,int w,int dd,int dw,String type) {
        // Second leaf lies clockwise from the facing vector. Hinges go on the outer jambs.
        String facing=dd==0?(dw>0?"east":"west"):(lot.side()>0?"north":"south");
        leaf(d,y,w,type,facing,"left");
        leaf(d+dd,y,w+dw,type,facing,"right");
    }
    private void leaf(int d,int y,int w,String type,String facing,String hinge) {
        for(int h=0;h<2;h++) {
            Cell c=at(d,y+h,w);
            if(plan.containsKey(c)) throw new IllegalStateException("Door overlaps "+c+" "+plan.get(c));
            put(d,y+h,w,"minecraft:"+type+" facing="+facing+" hinge="+hinge+" half="+(h==0?"lower":"upper"));
        }
        put(d,y+2,w,"minecraft:light_gray_stained_glass");
    }
    private void refrigerator(int d,int y,int w,String front) {
        // Refurbished omits the adjoining faces, even when the doors are open.
        put(d,y,w,R+"dark_freezer"+front);
        put(d,y+1,w,R+"dark_fridge"+front);
    }
    private void flat(int y,int s) {
        String east=" facing=east";
        int style=Math.floorMod(y/5+(s<0?1:0)+variant,3);
        String fabric=switch(style){case 0 -> "gray"; case 1 -> "blue"; default -> "brown";};
        for(int d=2;d<=4;d++) plan.remove(at(d,y,8*s));
        plan.remove(at(3,y+1,8*s));
        plan.remove(at(4,y,3*s));
        for(int d=1;d<=3;d++) {
            put(d,y,3*s,R+fabric+"_sofa"+face(s)+" shape="+
                    (d==2?"middle":((d-2)*s>0?"left":"right")));
            if(d==2) put(d,y,9*s,M+"spruce_end_table");
            for(int n=4;n<=5;n++) {
                plan.remove(at(4,y,n*s));
                put(d,y,n*s,"minecraft:"+(s>0?"red":"light_gray")+"_carpet");
            }
        }
        put(2,y,5*s,M+"spruce_coffee_table connection=with_leg");
        put(2,y+1,9*s,R+"television"+face(-s));
        put(6,y,3*s,M+"spruce_end_table");
        refrigerator(7,y,4*s,east);
        put(7,y,7*s,R+"white_kitchen_drawer"+east);
        put(7,y+1,7*s,R+"dark_microwave"+east);
        put(7,y,8*s,R+"dark_stove"+east);
        put(7,y,9*s,R+"white_kitchen_sink"+east);
        for(int n=7;n<=9;n++) put(7,y+2,n*s,R+(n==8?"dark_range_hood":"spruce_kitchen_storage_cabinet")+east);
        put(7,y,17*s,R+"white_basin"+east);
        put(7,y,15*s,R+"white_toilet"+east);
        plan.remove(at(7,y+1,15*s));
        plan.remove(at(6,y+1,17*s));
        for(int n:new int[]{11,12}) {
            for(int h=0;h<3;h++) put(7,y+h,n*s,M+"spruce_modern_wardrobe facing=north connection="+
                    (h==0?"bottom":h==1?"middle":"top")+" hinge="+((n==11)==(s>0)?"left":"right"));
            for(int h=0;h<2;h++) plan.remove(at(1,y+h,n*s));
        }
        for(int d:new int[]{2,3}) {
            for(int n:new int[]{12,13}) plan.remove(at(d,y,n*s));
            put(d,y,17*s,"minecraft:"+fabric+"_bed"+face(s)+" part=head");
            put(d,y,16*s,"minecraft:"+fabric+"_bed"+face(s)+" part=foot");
            // Keep a continuous brick skin. The open panel hugs the inside face above the pillow.
            for(int h=0;h<=3;h++) put(d,y+h,18*s,"minecraft:bricks");
            put(d,y+1,17*s,"minecraft:spruce_trapdoor open=true"+face(-s));
        }
        // Center the bedroom ceiling lights one block forward of both bedside tables.
        plan.remove(at(3,y+3,14*s));
        for(int d:new int[]{1,4}) put(d,y+3,16*s,"minecraft:ochre_froglight");
        for(int d:new int[]{1,4}) put(d,y,17*s,M+"spruce_end_table");
        put(1,y+1,17*s,R+"white_lamp");
        put(4,y+1,17*s,R+"white_lamp");
        for(int d=6;d<=7;d++) for(int n=15;n<=17;n++)
            put(d,y-1,s*n,"minecraft:smooth_quartz");
        put(6,y+2,s*18,"minecraft:white_stained_glass");
        // Keep a clear central aisle from the bedroom door to the bed and bathroom.
        if(style==0) {
            put(1,y,12*s,M+"spruce_modern_desk facing=north connection=single");
            put(1,y+1,12*s,R+"computer facing=west");
            put(2,y,12*s,M+"spruce_modern_chair facing=east");
        } else if(style==1) {
            put(1,y,12*s,M+"spruce_modern_chair facing=west");
            put(1,y,13*s,M+"spruce_end_table");
            put(1,y+1,13*s,"minecraft:potted_fern");
        } else {
            put(7,y,13*s,M+"spruce_end_table");
            put(7,y+1,13*s,"minecraft:potted_azalea_bush");
        }
    }
    private void office(int y,int s) {
        if (y==0) {
            put(6,1,5*s,R+"computer facing=east");
            put(7,0,5*s,M+"dark_oak_modern_chair facing=west");
            for(int d=3;d<=5;d++) put(d,y,s*9,R+"black_sofa"+face(-s)+" shape="+
                    (d==4?"middle":((d-4)*s>0?"right":"left")));
        }
        if(y>5) for(int d:new int[]{2,5}) desk(d,y,4*s,s);
        if(y==15 && s>0) {
            // A project room with a shared table replaces the second row of desks.
            for(int d=1;d<=6;d++) for(int n=14;n<=15;n++) for(int h=0;h<2;h++)
                plan.remove(at(d,y+h,s*n));
            for(int d=2;d<=5;d++) {
                put(d,y,14,M+"spruce_table west="+(d>2)+" east="+(d<5));
                if(d==2||d==5) for(int dir:new int[]{1,-1})
                    put(d,y,14+dir,M+"spruce_modern_chair"+face(-dir));
            }
            for(int d:new int[]{2,5}) desk(d,y,9,s);
            return;
        }
        if((s<0 && y!=10)||y==0||y==20) {
            for(int d=2;d<=6;d++) {
                put(d,y,s*14,M+"dark_oak_glass_table west="+(d>2)+" east="+(d<6));
                if(d%2==0) for(int dir:new int[]{-1,1})
                    put(d,y,14*s+dir,M+"dark_oak_modern_chair"+face(-dir));
            }
            for(int n=13;n<=15;n++) for(int h=1;h<=2;h++) plan.remove(at(1,y+h,n*s));
            put(1,y,14*s,M+"dark_oak_end_table");
            put(1,y+1,14*s,R+"television facing=east");
        } else for(int d:new int[]{2,5}) for(int n:new int[]{9,14}) desk(d,y,s*n,s);
    }
    private void desk(int d,int y,int w,int s) {
        for(int i=-1;i<=1;i++) put(d+i,y,w,M+"dark_oak_modern_desk facing=east connection="+
                (i==0?"middle":(i>0?"right":"left")));
        put(d,y+1,w,R+"computer"+face(s));
        put(d,y,w+s,M+"dark_oak_modern_chair"+face(-s));
    }
}
