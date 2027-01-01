package org.brokenaccord;

import java.util.*;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.BlockState;
import static org.brokenaccord.CityLayout.Cell;
import static org.brokenaccord.GreeneStreet.Lot;

/** Private client study. World coordinates are relative to the middle of Greene Street. */
final class SohoStreet {
    private final CityFurnishing palette=new CityFurnishing();
    private final Map<String,BlockState> resolved=new HashMap<>();
    private final Map<Cell,BlockState> plan=new LinkedHashMap<>();
    private final Set<String> missing=new TreeSet<>();
    private final Set<Cell> paths=new LinkedHashSet<>();
    private final Set<Cell> reserved=new HashSet<>();
    private final Set<Cell> screens=new HashSet<>();
    private CityDistrict.Use use=CityDistrict.Use.GREENE;
    private static final String CREAM="smooth_sandstone", IRON="polished_blackstone";
    private static final String[] WALL={ "bricks","calcite",CREAM,"light_gray_concrete","terracotta",
        "granite","quartz_bricks","bricks","smooth_quartz","polished_andesite" };

    private BlockState resolve(String spec) {
        return resolved.computeIfAbsent(spec,key->{
            int split=key.indexOf('|');
            if(split<0) return palette.model("minecraft:"+key);
            String mod=key.substring(0,split);
            var id=ResourceLocation.parse(mod.split(" ")[0]);
            if(BuiltInRegistries.BLOCK.getOptional(id).isPresent()) return palette.model(mod);
            missing.add(id.toString());
            return palette.model("minecraft:"+key.substring(split+1));
        });
    }
    private void put(int x,int y,int z,String spec) { plan.put(new Cell(x,y,z),resolve(spec)); }
    private void at(Lot l,int u,int y,int d,String spec) { put(l.x(d),y,l.z(u),spec); }

    private void street(long seed) {
        Random r=new Random(seed);
        String pavement="cityparts:andesite_pavement|smooth_stone";
        for(int z=reserved.isEmpty()?-88:-80;z<=(reserved.isEmpty()?88:79);z++)
            for(int x=-43;x<=(reserved.isEmpty()?43:42);x++) {
            int a=Math.abs(x), b=Math.abs(z);
            String floor=pavement;
            if(b>=76 && b<=84) floor="roaddecor:asphalt|gray_concrete";
            else if(a<=4 && b<=84) floor=r.nextInt(5)==0?"andesite":"stone_bricks";
            else if(a==5 || b==75 || b==85) floor="polished_andesite";
            if((b==74 && a<=4 && x%2==0) || (a==7 && b>=76 && b<=84 && z%2==0))
                floor="white_concrete";
            put(x,-1,z,floor);
        }
        for(int side:new int[]{1,-1}) {
            String facing=side==1?"west":"east";
            int x=side*5;
            for(int z=-72;z<=72;z++) {
                paths.add(new Cell(6*side,0,z));
                paths.add(new Cell(41*side,0,z));
            }
            for(int i=0;i<7;i++) {
                int z=-63+i*20+(side>0?0:5);
                put(x,0,z,"mcwlights:classic_street_lamp part=base lit=true|polished_blackstone_wall");
                put(x,1,z,"mcwlights:classic_street_lamp part=top lit=true|lantern");
                put(x,0,z+4,"cityinfrastructure:parking_meter facing="+facing+"|polished_blackstone_wall");
                if(i%3==0) put(x,0,z+8,"cityinfrastructure:fire_hydrant facing="+facing+"|red_nether_brick_wall"); 
                else if(i%3==1) put(x,0,z+8,"cityinfrastructure:litter_bin|cauldron");
                else put(x,0,z+8,"cityinfrastructure:street_planter|flowering_azalea");
                put(x,0,z+12,"another_furniture:dark_oak_bench facing="+facing+"|dark_oak_stairs facing="+(side==1?"east":"west"));
                int start=z+2+(side<0 && i%2==0?-9:0);
                boolean free=true;
                for(int j=-1;j<=6;j++) if(reserved.contains(new Cell(3*side,0,start+j))) free=false;
                if(i!=3 && free) car(side,start,i==1 || i==5,i%3==0);
            }
            int end=side*72;
            for(int y=0;y<4;y++) put(x,y,end,"polished_blackstone_wall");
            put(x,4,end,"trafficcraft:traffic_light model=tripple facing="+(side==1?"north":"south")+"|redstone_lamp");
            put(x,2,end-side,"roaddecor:one_way_sign facing="+facing+"|black_concrete");
            for(int y=0;y<2;y++) put(x,y,end-side,"polished_blackstone_wall");
        }
        for(int z=-48;z<=48;z+=32)
            put(1,0,z,"trafficcraft:manhole_cover open=false facing=north|heavy_weighted_pressure_plate");
    }
    private void car(int side,int z,boolean van,boolean cab) {
        String body=van?"white_concrete":cab?"yellow_concrete":side==1?"blue_terracotta":"gray_concrete";
        for(int a=3;a<=4;a++) for(int i=0;i<(van?6:5);i++){
            int x=a*side;
            put(x,0,z+i,i==1||i==(van?4:3)?"black_concrete":body);
            if(van || i>0 && i<4) put(x,1,z+i,(van?i!=1:i!=2)?body:"light_blue_stained_glass");
            else put(x,1,z+i,i==0?"smooth_stone_slab":"polished_blackstone_slab");
            if(van || i>0 && i<4) put(x,2,z+i,van?"smooth_stone_slab":cab?"sandstone_slab":"polished_blackstone_slab");
        }
    }

    private void building(Lot l,int index,long seed,boolean overlook) {
        int w=l.width(), d=l.depth(), h=l.height(), mid=w/2;
        String wall=switch(use){
            case OFFICES -> index%2==0?"light_gray_concrete":"smooth_quartz";
            case WORKSHOPS,DEPOT -> index%2==0?"bricks":"polished_andesite";
            case GARDENS -> index%2==0?"terracotta":"smooth_sandstone";
            case STUDIOS -> index%2==0?"white_concrete":"gray_concrete";
            default -> WALL[index%WALL.length];
        };
        String trim=wall.equals("bricks")||wall.equals("granite")?IRON:"smooth_quartz";
        String direction=l.side()==1?"east":"west";
        for(int f=0;f<l.parcel().floors();f++) {
            int y=l.floor(f), rise=l.floor(f+1)-y;
            for(int u=0;u<w;u++) for(int j=0;j<d;j++) {
                boolean stair=u==1 && j>=3 && j<3+rise;
                if(f==0) at(l,u,-1,j,"polished_diorite");
                if(stair) at(l,u,y+j-3,j,"dark_oak_stairs facing="+direction);
                else at(l,u,y+rise-1,j,u==0||u==w-1?wall:y+rise==h?"stone_bricks":
                        f%2==0?"spruce_planks":"oak_planks");
                // Mount lights below the ceiling so the next floor and roof stay solid.
                if(rise>=4 && j%5==2 && j<d-1 && u>1 && u<w-1 && (u==w-3 || u%6==3))
                    at(l,u,y+rise-2,j,"lantern hanging=true");
                if(u==0||u==w-1) for(int k=0;k<rise-1;k++) {
                    boolean corner=Math.abs(l.z(u))==72;
                    at(l,u,y+k,j,corner && j%3!=0 && k>0 && j>1 && j<d-2?
                        "gray_stained_glass":wall);
                    if(!corner && w<=9 && j>0 && j<d-1) {
                        if(k==0) at(l,u,y,j,"stripped_spruce_log axis=x");
                        if(k==1 && j%6==2) at(l,u,y+k,j,"bookshelf");
                        if(k==2 && j%6==2) at(l,u,y+k,j,"ochre_froglight");
                    }
                }
            }
            for(int j=1;j<d-1;j++) paths.add(new Cell(l.x(j),y,l.z(mid)));
            for(int j=2;j<=9;j++) paths.add(new Cell(l.x(j),y,l.z(2)));
            for(int u=0;u<w;u++) {
                int edge=Math.min(u,w-1-u);
                boolean pier=f==0?edge==0 || edge%6==0 && edge>1 && w>=16:
                        edge%3==0 && !(w%2==1 && u==mid && edge>0);
                for(int k=0;k<rise;k++) {
                    boolean glass=!(f==0 && u==mid) && !pier && k<rise-1 && (f==0 || k>0);
                    String part=rise==3&&f>0?"base":k==(f==0?0:1)?"bottom":k==rise-2?"top":"middle";
                    String window="mcwwindows:metal_window facing=east part="+part+"|gray_stained_glass";
                    String front=glass?window:k==rise-1?trim:f==0?IRON:wall;
                    at(l,u,y+k,0,front);
                    at(l,u,y+k,d-1,glass?"light_gray_stained_glass":wall);
                    if(f==0 && u==mid && k<2) {
                        String half=" half="+(k==0?"lower":"upper");
                        String door=" facing="+direction+half;
                        at(l,u,k,0,"mcwdoors:oak_glass_door"+door+"|dark_oak_door"+door);
                        at(l,u,k,d-1,"spruce_door"+door);
                    }
                }
                if(rise>=4 && f==0 && edge>0)
                    at(l,u,rise-2,-1,index%3==0?"green_wool":index%3==1?"black_wool":"red_wool");
                if(f>0 && pier) {
                    // Project cast-iron pilasters around the inset glazing.
                    for(int k=0;k<rise-2;k++) at(l,u,y+k,-1,trim);
                    at(l,u,y+rise-2,-1,"smooth_quartz_stairs facing="+direction+" half=top");
                }
                if(f==0 && edge==0 && rise>=4) at(l,u,rise-2,-1,"lantern hanging=true");
                if(f==0 && u==mid && rise>=4) {
                    at(l,u,2,0,"ochre_froglight");
                    if(rise>=5) at(l,u,3,0,switch(index%4) {
                        case 0 -> "cyan_glazed_terracotta";
                        case 1 -> "yellow_glazed_terracotta";
                        case 2 -> "red_glazed_terracotta";
                        default -> "white_glazed_terracotta";
                    });
                }
                if(y+rise<h) at(l,u,y+rise-1,-1,"smooth_quartz_slab");
                else at(l,u,h-1,-1,"smooth_quartz");
            }
            furnish(l,f,y,use==CityDistrict.Use.OFFICES && f>0?2:Math.floorMod(Long.hashCode(seed)+index+f,3));
        }
        for(int u=0;u<w;u++) {
            at(l,u,h,0,trim);
            at(l,u,h,d-1,"stone_bricks");
            at(l,u,h,-1,"smooth_quartz_stairs facing="+direction+" half=top");
        }
        for(int j=1;j<d-1;j++) for(int u:new int[]{0,w-1}) at(l,u,h,j,"stone_brick_slab");
        if(w>=11 && index%3!=1 && use!=CityDistrict.Use.OFFICES) tank(l);
        if(overlook) overlook(l);
        else if(w>=10 && index%2==0) escape(l);
    }

    // A single recessed opening, with a second entrance off the service lane.
    // Keep the stair return and the full center aisle clear behind it.
    private void overlook(Lot l) {
        int u=l.width()/2, y=l.floor(1), rear=l.depth()-1;
        String out=l.side()==1?"east":"west";
        for(int k=y;k<l.floor(2)-1;k++) {
            plan.remove(new Cell(l.x(0),k,l.z(u)));
            plan.remove(new Cell(l.x(-1),k,l.z(u)));
            for(int du:new int[]{-1,1}) for(int d=-1;d<=0;d++) at(l,u+du,k,d,IRON);
            if(k<y+2) at(l,u,k,rear,"dark_oak_door facing="+out+" half="+(k==y?"lower":"upper"));
        }
        at(l,u,y-1,0,"polished_andesite");
        at(l,u,y,-1,"polished_andesite_slab");
        paths.add(new Cell(l.x(0),y,l.z(u)));
        for(int k=0;k<=y;k++) {
            at(l,u+1,k,rear,IRON);
            at(l,u+1,k,rear+1,"ladder facing="+out);
        }
        for(int d=rear+1;d<=rear+2;d++) {
            at(l,u,y-1,d,"polished_andesite");
            paths.add(new Cell(l.x(d),y,l.z(u)));
        }
        at(l,u+1,y-1,rear+2,"polished_andesite");
        for(int du=0;du<=1;du++) {
            at(l,u+du,y-1,rear+3,"polished_andesite");
            at(l,u+du,y,rear+3,"iron_bars north=true south=true");
        }
    }

    private void furnish(Lot l,int floor,int y,int theme) {
        if(CityInteriors.fit(l,use,floor,theme,
                (u,k,d,spec)->at(l,u,y+k,d,spec),
                (u,d)->paths.add(new Cell(l.x(d),y,l.z(u))))) return;
        // The center aisle and the return along the south wall stay clear on every floor.
        int mid=l.width()/2;
        if(l.width()>=14 && theme!=2) {
            // Leave a three-wide aisle. Group the service counter and its display together.
            int u=mid-2;
            for(int d=4;d<=8;d++) {
                at(l,u,y,d,theme==0?"stripped_dark_oak_log":"bookshelf");
                if(d==4 || d==8) at(l,u,y+1,d,"lantern");
                else if(d==6) at(l,u,y+1,d,theme==0?"cake":"potted_fern");
            }
        }
        // Keep the window display clear of the central doors and the stair approach.
        if(floor==0) {
            int display=l.width()-2;
            at(l,display,y,1,"mcwfurnitures:dark_oak_end_table|dark_oak_planks");
            at(l,display,y+1,1,switch(theme) {
                case 0 -> "cake";
                case 1 -> "potted_azalea_bush";
                default -> "refurbished_furniture:white_lamp|lantern";
            });
        }
        for(int u=1;u<l.width()-1;u+=5) {
            if(u==mid || u+1==mid || u+1>=l.width()-1) continue;
            int first=u==1 || theme!=2 && l.width()>=14 && u<=mid-2 && u+1>=mid-2?11:3;
            for(int j=first;j<l.depth()-2;j+=5) {
                if(floor==0 && theme==0) {
                    at(l,u,y,j,"mcwfurnitures:spruce_table|spruce_slab type=top");
                    at(l,u,y,j+1,"mcwfurnitures:dark_oak_modern_chair facing=north|dark_oak_stairs facing=south");
                    at(l,u,y,j-1,"mcwfurnitures:dark_oak_modern_chair facing=south|dark_oak_stairs facing=north");
                } else if(theme==1 && (u==1 || j%2==1)) {
                    at(l,u,y,j,"bookshelf");
                    at(l,u,y+1,j,"bookshelf");
                    at(l,u+1,y,j,"mcwfurnitures:spruce_end_table|spruce_planks");
                    at(l,u+1,y+1,j,"refurbished_furniture:white_lamp|lantern");
                } else {
                    at(l,u,y,j,"mcwfurnitures:spruce_modern_desk facing=east connection=single|spruce_slab type=top");
                    at(l,u,y+1,j,"refurbished_furniture:computer facing=north|potted_fern");
                    at(l,u+1,y,j,"mcwfurnitures:dark_oak_modern_chair facing=south|dark_oak_stairs facing=north");
                }
            }
        }
        if(l.width()>=9 && (l.width()-3)%5>1) {
            int u=l.width()-2;
            for(int j=4;j<l.depth()-2;j+=6) {
                at(l,u,y,j,"mcwfurnitures:dark_oak_end_table|dark_oak_planks");
                at(l,u,y+1,j,"potted_fern");
            }
        }
    }
    private void tank(Lot l) {
        int center=l.width()/2, rear=l.depth()-5, h=l.height();
        for(int i=-2;i<=2;i++) for(int j=-2;j<=2;j++) {
            if(i*i+j*j>5) continue;
            if(Math.abs(i)==1 && Math.abs(j)==1)
                for(int k=0;k<3;k++) at(l,center+i,h+k,rear+j,"polished_blackstone_wall");
            for(int k=3;k<=7;k++) at(l,center+i,h+k,rear+j,
                    k==3||k==7?IRON:"stripped_spruce_log");
            if(i*i+j*j<=2) at(l,center+i,h+8,rear+j,"polished_blackstone_slab");
        }
    }
    private void escape(Lot l) {
        String facing=l.side()==1?"west":"east";
        for(int f=1;f<l.parcel().floors();f++){
            int y=l.floor(f);
            // Viewed from the pavement, north is left on the east frontage.
            int first=l.side()==1?l.width()-5:1;
            for(int u=first;u<=first+3;u++) {
                for(int k=y;k<l.floor(f+1)-1;k++) plan.remove(new Cell(l.x(-1),k,l.z(u)));
                if(f==1 || u!=first+(f%2==0?3:0)) at(l,u,y-1,-1,"polished_blackstone_slab type=top");
                at(l,u,y-1,-2,"polished_blackstone_slab type=top");
                at(l,u,y,-2,"mcwfences:ornate_metal_fence north=true south=true|iron_bars north=true south=true");
            }
            int u=first+(f%2==0?0:3);
            int last=f==l.parcel().floors()-1?l.height():l.floor(f+1)-1;
            for(int k=y;k<=last;k++) {
                at(l,u,k,0,IRON);
                at(l,u,k,-1,"ladder facing="+facing);
            }
        }
    }

    private static void checkEntry(ServerLevel level,int base,Lot lot) {
        var pos=new BlockPos(lot.x(0),base,lot.z(lot.width()/2));
        var lower=level.getBlockState(pos);
        var upper=level.getBlockState(pos.above());
        if(!(lower.getBlock() instanceof DoorBlock door) || !upper.is(door))
            throw new IllegalStateException("Unsupported Greene entry "+lower+" at "+pos);
        try {
            door.setOpen(null,level,lower,pos,true);
            if(!level.getBlockState(pos).getValue(BlockStateProperties.OPEN)
                    ||!level.getBlockState(pos.above()).getValue(BlockStateProperties.OPEN))
                throw new IllegalStateException("Entry failed to open "+pos);
        } finally {
            door.setOpen(null,level,level.getBlockState(pos),pos,false);
        }
        if(!level.getBlockState(pos).equals(lower)||!level.getBlockState(pos.above()).equals(upper))
            throw new IllegalStateException("Entry failed to close "+pos);
        LogUtils.getLogger().info("GREENE_ENTRY address={} block={} opened=true restored=true",lot.parcel().address(),lower);
    }

    private void reserve(CityDistrict.Block b,List<CityDistrict.Route> routes) {
        for(var route:routes) {
            for(var site:route.walking()) {
                int x=site.x()-b.x(), z=site.z()-b.z();
                if(x>=-43 && x<=42 && z>=-80 && z<=79) {
                    var c=new Cell(x,0,z);
                    paths.add(c);
                    reserved.add(c);
                }
            }
            for(var site:route.screens()) {
                int x=site.x()-b.x(), z=site.z()-b.z();
                if(x>=-43 && x<=42 && z>=-80 && z<=79) {
                    var c=new Cell(x,0,z);
                    screens.add(c);
                    reserved.add(c);
                }
            }
        }
        for(int sign:new int[]{-1,1}) {
            for(int z=-80;z<=79;z++) paths.add(new Cell(sign*6,0,z));
            for(int x=-43;x<=42;x++) paths.add(new Cell(x,0,sign*74));
            if(use!=CityDistrict.Use.GREENE)
                for(int x=6;x<=41;x++) paths.add(new Cell(x*sign,0,0));
        }
    }
    private void finishStreet() {
        // Remove only street props before constructing any architecture.
        for(var c:reserved) for(int h=0;h<=4;h++) plan.remove(new Cell(c.x(),h,c.z()));
        // Box trucks across the deployment lanes, with both sidewalks left open.
        for(var c:screens) {
            boolean across=Math.abs(c.z())<74;
            int along=across?c.x():Math.floorMod(c.z(),160)-80;
            for(int k=0;k<2;k++) {
                int x=c.x()+(across?0:k),z=c.z()+(across?k:0);
                for(int h=0;h<4;h++) plan.remove(new Cell(x,h,z));
                put(x,0,z,along==-4 || along==2 || along==3?"black_concrete":"gray_concrete");
                put(x,1,z,along<=-3?"blue_concrete":"light_gray_concrete");
                put(x,2,z,along<=-3?"black_stained_glass":along%3==0?"smooth_stone":"white_concrete");
                put(x,3,z,along<=-3?"polished_blackstone_slab":"smooth_stone_slab");
            }
        }
        if(use==CityDistrict.Use.GARDENS)
            for(int side:new int[]{-1,1}) for(int x=11;x<=35;x+=6) for(int z:new int[]{-7,7}) {
                int cx=side*x;
                for(int u=-2;u<=2;u++) for(int v=-2;v<=2;v++) {
                    put(cx+u,-1,z+v,"moss_block");
                    for(int y=4;y<=6;y++) if(Math.abs(u)+Math.abs(v)+Math.abs(y-5)<=3)
                        put(cx+u,y,z+v,"oak_leaves persistent=true");
                }
                for(int y=0;y<5;y++) put(cx,y,z,"oak_log");
                put(cx,0,z-3,"another_furniture:dark_oak_bench facing=north|dark_oak_stairs facing=south");
            }
    }

    static void enqueueCity(ServerLevel level,int base,long seed,Queue<Runnable> edits) {
        var blocks=CityDistrict.blocks(seed);
        var routes=CityDistrict.routes(seed,base);
        // Expand only one block at a time so previous edit closures can be collected.
        var pending=new ArrayDeque<>(blocks);
        edits.add(new Runnable(){
            public void run(){
                if(pending.isEmpty()) {
                    for(var route:routes) LogUtils.getLogger().info(
                            "CITY_CANDIDATE id={} sectors={} reserved={} verified=false",
                            route.id(),route.plan().sectors(),route.walking().size());
                    return;
                }
                var block=pending.remove();
                level.getServer().getPlayerList().getPlayers().getFirst().teleportTo(block.x()+0.5,base,block.z()+0.5);
                enqueueBlock(level,base,block.seed(),edits,block,routes);
                edits.add(this);
            }
        });
    }

    static void enqueue(ServerLevel level,int base,long seed,Queue<Runnable> edits) {
        enqueueBlock(level,base,seed,edits,null,List.of());
    }
    private static void enqueueBlock(ServerLevel level,int base,long seed,Queue<Runnable> edits,
                                     CityDistrict.Block block,List<CityDistrict.Route> routes) {
        var city=new SohoStreet();
        int ox=block==null?0:block.x(), oz=block==null?0:block.z();
        if(block!=null) {
            city.use=block.use();
            city.reserve(block,routes);
            LogUtils.getLogger().info("CITY_BLOCK use={} x={} z={} seed={}",block.use(),ox,oz,seed);
        }
        city.street(seed);
        if(block!=null) city.finishStreet();
        var lots=block==null?GreeneStreet.lots():GreeneStreet.lots(block);
        int i=city.use==CityDistrict.Use.GREENE?0:Math.floorMod(Long.hashCode(seed),10);
        var overlooks=new HashSet<Lot>();
        if(block!=null && city.use!=CityDistrict.Use.GREENE) {
            var local=routes.stream().filter(r->r.plan().sectors().getFirst().center().x()==ox
                    && r.plan().sectors().getLast().center().x()==ox
                    && Math.abs(r.plan().sectors().getFirst().center().z()-oz)<40).findFirst().orElseThrow();
            for(var sector:local.plan().sectors()) {
                int target=sector.center().z()-oz;
                lots.stream().filter(l->l.side()==Integer.signum(target))
                        .min(Comparator.comparingInt(l->Math.abs(l.z(l.width()/2)-target)))
                        .filter(l->Math.abs(l.z(l.width()/2)-target)<=5).ifPresent(overlooks::add);
            }
        }
        for(var l:lots) city.building(l,i++,seed,overlooks.contains(l));
        for(var l:lots) {
            for(int d:new int[]{0,l.depth()-1}) for(int y=0;y<=1;y++) {
                var state=city.plan.get(new Cell(l.x(d),y,l.z(l.width()/2)));
                if(state==null || !BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().endsWith("_door"))
                    throw new IllegalStateException("Missing entry "+l.parcel().address());
            }
            for(int f=0;f<l.parcel().floors();f++) {
                int y=l.floor(f);
                for(int j=0;j<l.floor(f+1)-y;j++) {
                    int x=l.x(3+j),z=l.z(1);
                    if(!city.plan.get(new Cell(x,y+j,z)).is(net.minecraft.world.level.block.Blocks.DARK_OAK_STAIRS)
                            ||city.plan.containsKey(new Cell(x,y+j+1,z))||city.plan.containsKey(new Cell(x,y+j+2,z)))
                        throw new IllegalStateException("Stair obstruction "+l.parcel().address()+" floor "+f);
                }
            }
        }
        for(Cell c:city.paths) {
            if(city.plan.containsKey(c)||city.plan.containsKey(new Cell(c.x(),c.h()+1,c.z()))
                    ||!city.plan.containsKey(new Cell(c.x(),c.h()-1,c.z())))
                throw new IllegalStateException("Blocked Greene route "+c);
        }
        LogUtils.getLogger().info("GREENE_PLAN lots={} blocks={} fallback={}",lots.size(),city.plan.size(),city.missing);
        city.plan.entrySet().stream().sorted(Comparator.comparingInt(e->e.getKey().h())).forEach(e->{
            var c=e.getKey();
            var pos=new BlockPos(ox+c.x(),base+c.h(),oz+c.z());
            edits.add(()->{
                var before=level.getBlockState(pos);
                if(c.h()==-1?!before.is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK):!before.isAir())
                    throw new IllegalStateException("Unexpected Greene substrate "+pos);
                if(!level.setBlock(pos,e.getValue(),Block.UPDATE_CLIENTS))
                    throw new IllegalStateException("Greene placement failed "+pos);
            });
        });
        var counts=new TreeMap<String,Integer>();
        city.plan.forEach((c,wanted)->edits.add(()->{
            var pos=new BlockPos(ox+c.x(),base+c.h(),oz+c.z());
            var got=level.getBlockState(pos);
            if(!got.is(wanted.getBlock()) || got.hasBlockEntity() && level.getBlockEntity(pos)==null)
                throw new IllegalStateException("Greene readback "+pos+" expected "+wanted+" got "+got);
            for(var property:wanted.getProperties()) {
                switch(property.getName()) {
                    case "facing","axis","half","hinge","part","rotation" -> {
                        if(!Objects.equals(got.getValues().get(property),wanted.getValues().get(property)))
                            throw new IllegalStateException("Greene orientation "+pos+" expected "+wanted+" got "+got);
                    }
                }
            }
            counts.merge(BuiltInRegistries.BLOCK.getKey(got.getBlock()).getNamespace(),1,Integer::sum);
        }));
        if(city.use==CityDistrict.Use.GREENE) {
            var sample=lots.stream().filter(l->l.parcel().address().equals("62 Greene")).findFirst().orElseThrow();
            edits.add(()->checkEntry(level,base,sample));
        }
        for(Cell c:city.paths) edits.add(()->{
            var p=new BlockPos(ox+c.x(),base+c.h(),oz+c.z());
            if(!level.isEmptyBlock(p)||!level.isEmptyBlock(p.above())||
                !level.getBlockState(p.below()).isFaceSturdy(level,p.below(),net.minecraft.core.Direction.UP))
                throw new IllegalStateException("Greene walk failed "+p);
        });
        edits.add(()->LogUtils.getLogger().info("GREENE_READBACK lots={} pathCells={} counts={} fallback={}",
                lots.size(),city.paths.size(),counts,city.missing));
    }
}
