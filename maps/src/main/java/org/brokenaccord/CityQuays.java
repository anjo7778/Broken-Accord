package org.brokenaccord;

import java.util.*;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import static org.brokenaccord.CityLayout.Cell;
import static net.minecraft.world.level.block.Blocks.*;

/** Original river district. Offsets are relative to the preview origin, not an approved deployment plan. */
final class CityQuays {
    enum Use { GARDEN, LIBRARY, MARKET, STATION }
    record Quarter(int x,int z,int floors,Block wall,Block trim,Use use) {
        boolean tower(){return use==Use.STATION;}
        int top(){return (floors+(tower()?4:0))*5;}
        // Keep the corner lounges (at most 16+16) inside the diagonal wall.
        int cornerLimit(int v){
            return switch(use){
                case GARDEN -> 36;
                case LIBRARY -> 34;
                case MARKET -> v<0?33:35;
                case STATION -> v<0?34:36;
            };
        }
    }
    static final List<Quarter> QUARTERS=List.of(
        new Quarter(-61,-28,3,BRICKS,SMOOTH_SANDSTONE,Use.GARDEN),
        new Quarter(49,-28,4,LIGHT_GRAY_CONCRETE,SMOOTH_QUARTZ,Use.LIBRARY),
        new Quarter(-39,44,3,SMOOTH_SANDSTONE,BRICKS,Use.MARKET),
        new Quarter(51,44,4,POLISHED_ANDESITE,LIGHT_GRAY_CONCRETE,Use.STATION));
    private final Map<Cell,BlockState> tiles=new LinkedHashMap<>();
    private final Random rng;
    private CityQuays(long seed) { rng=new Random(seed); }
    static Map<Cell,BlockState> expand(long seed, Map<Cell,BlockState> street) {
        var q=new CityQuays(seed);
        q.ground();
        street.forEach((c,b)->{
            if(c.z()<=-10 || c.z()>=10)
                q.tiles.put(new Cell(c.x(),c.h(),c.z()>0?c.z()+16:c.z()),b);
        });
        for(var quarter:QUARTERS)q.block(quarter);
        q.waterfront();
        q.streetDetails();
        q.crossings();
        validateFurnished(q.tiles);
        return q.tiles;
    }
    private void p(int x,int h,int z,Block b){tiles.put(new Cell(x,h,z),b.defaultBlockState());}
    private void clear(int x,int h,int z){tiles.remove(new Cell(x,h,z));}
    private void face(int x,int h,int z,Block b,Direction dir){
        tiles.put(new Cell(x,h,z),b.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING,dir));
    }
    private void ground(){
        for(int z=-60;z<=76;z++) for(int x=-89;x<=79;x++){
            int line=z<7?-6:6;
            boolean cross=Math.abs(z+53)<=3||Math.abs(z-69)<=3;
            boolean outer=Math.abs(x+85)<=3||Math.abs(x-75)<=3;
            boolean road=cross||outer||Math.abs(x-line)<=6;
            boolean dash=(cross && (z==-53||z==69)&&x%6==0) ||
                    ((x==75||x==-85||x==line)&&z%6==0);
            p(x,-1,z,road?(dash?WHITE_CONCRETE:GRAY_CONCRETE):SMOOTH_STONE);
        }
    }
    private void block(Quarter q) {
        int cx=q.x(),cz=q.z(),floors=q.floors();
        Block wall=q.wall(),trim=q.trim();
        boolean tower=q.tower();
        Block pane=wall==BRICKS?GRAY_STAINED_GLASS:LIGHT_BLUE_STAINED_GLASS;
        int roof=floors*5;
        for(int u=-18;u<=18;u++) for(int v=-18;v<=18;v++){
            int x=cx+u,z=cz+v,a=Math.abs(u),b=Math.abs(v),r=Math.max(a,b);
            int bay=Math.min(a,b);
            if(r<10){
                p(x,-1,z,a<=2||b<=2?SMOOTH_STONE:r<=7?MOSS_BLOCK:STONE_BRICKS);
                continue;
            }
            int limit=q.cornerLimit(v);
            if(a+b>limit) {
                p(x,-1,z,q.trim());
                continue;
            }
            boolean chamfer=a+b==limit&&limit<36;
            boolean shaft=u>=3&&u<=7&&(v==13||v==14);
            boolean tall=tower&&u>=1&&v>=10;
            boolean terrace=q.use()==Use.MARKET && v<=-10;
            int levels=tall?floors+4:terrace?floors-1:floors;
            p(x,-1,z,SMOOTH_STONE);
            for(int f=0;f<levels;f++){
                int y=f*5;
                boolean inset=f>=floors;
                boolean skin=chamfer || (inset ? u==1||u==18||v==10||v==18 :
                        r==18||r==10||(q.use()==Use.MARKET&&v==-9&&f==floors-1));
                boolean jamb=bay==2||bay==9||bay==17;
                boolean passage=f==0&&bay<=1;
                if(!shaft) p(x,y+4,z,skin?wall:f==levels-1?SMOOTH_STONE:OAK_PLANKS);
                if(!skin && !shaft && a%6==0 && b%6==0)p(x,y+3,z,SEA_LANTERN);
                if(skin) for(int h=0;h<4;h++){
                    if(passage&&h<3)continue;
                    boolean window=!chamfer && !jamb && bay!=6 && bay!=13 && bay!=18 && h<=2 && (h>0||f==0);
                    if(chamfer&&a<18&&b<18)window=h==1||h==2;
                    p(x,y+h,z,window?pane:wall);
                }
                if(shaft) face(x,y+u-3,z,STONE_BRICK_STAIRS,Direction.EAST);
                // Fire walls between tenancies, with a broad internal gallery on every level.
                if(!skin && ((a==9&&b>10&&b!=12&&b!=13)||(b==9&&a>10&&a!=12&&a!=13)))
                    for(int h=0;h<4;h++) p(x,y+h,z,h<3?wall:trim);
                if(!skin && f==0 && bay==2 && (r==11||r==17))
                    for(int h=0;h<4;h++)p(x,h,z,h==2?OCHRE_FROGLIGHT:trim);
            }
            if(chamfer||r==18||r==10||(tall&&(u==1||v==10)))p(x,levels*5,z,wall);
        }
        // Connect the tower to the lower roof at the west wall of the landing.
        if(tower) {
            for(int y=roof;y<roof+3;y++) clear(cx+1,y,cz+12);
            for(int h=0;h<7;h++)p(cx+16,roof+21+h,cz+16,IRON_BARS);
            p(cx+16,roof+28,cz+16,REDSTONE_BLOCK);
        }
        for(int side:new int[]{-1,1}) {
            for(int along=-18;along<=18;along++){
                int x=cx+along,z=cz+19*side;
                int top=tower&&side>0&&along>=1?roof+20:q.use()==Use.MARKET&&side<0?roof-5:roof;
                if(Math.abs(along)+18<=q.cornerLimit(side))p(x,top-1,z,trim);
                if(Math.abs(along)<=2) p(x,3,z,trim);
                if(Math.abs(along)>=4&&Math.abs(along)<=8)
                    p(x,3,z,Math.abs(along)%2==0?WHITE_CONCRETE:(wall==BRICKS?RED_TERRACOTTA:CYAN_TERRACOTTA));
                if(Math.abs(along)==2||Math.abs(along)==9||Math.abs(along)==q.cornerLimit(side)-19)
                    for(int h=0;h<top-1;h++)p(x,h,z,wall);
                int far=cx+19*side;
                if(!(cz<0&&side==(cx<0?1:-1))) {
                    int eave=tower&&side>0&&along>=10?roof+20:q.use()==Use.MARKET&&along<=-10?roof-5:roof;
                    if(Math.abs(along)+18<=q.cornerLimit(along))p(far,eave-1,cz+along,trim);
                    if(Math.abs(along)<=2)p(far,3,cz+along,trim);
                }
            }
            // Only the stair-free bays get a storefront. Keep a solid back to the stair.
            for(int at:new int[]{-5,5}){
                if(side>0&&at>0)continue;
                for(int h=0;h<3;h++)clear(cx+at,h,cz+18*side);
                for(int h=0;h<3;h++)clear(cx+at,h,cz+10*side);
                for(int n:new int[]{10,18}){
                    int entryZ=cz+n*side;
                    var door=(q.use()==Use.GARDEN?SPRUCE_DOOR:OAK_DOOR).defaultBlockState()
                        .setValue(BlockStateProperties.HORIZONTAL_FACING,
                            (n==18)==(side>0)?Direction.NORTH:Direction.SOUTH);
                    tiles.put(new Cell(cx+at,0,entryZ),door);
                    tiles.put(new Cell(cx+at,1,entryZ),door.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER));
                    p(cx+at,2,entryZ,pane);
                }
                for(int sign:new int[]{-1,1}) {
                    int counter=cx+at+sign*2;
                    for(int i=13;i<=16;i++) {
                        p(counter,0,cz+i*side,sign<0?SPRUCE_PLANKS:SMOOTH_QUARTZ);
                        if(i==13||i==15)p(counter,1,cz+i*side,
                            switch(q.use()){
                                case MARKET -> i==13?MELON:PUMPKIN;
                                case GARDEN -> i==13?POTTED_FERN:POTTED_POPPY;
                                case LIBRARY -> BOOKSHELF;
                                case STATION -> BARREL;
                            });
                    }
                }
            }
            for(int end:new int[]{-1,1}) courtyard(q,side,end);
        }
        // A covered walk joins the existing front building at the rear entrance.
        if(cz<0) {
            int x=cx+(cx<0?19:-19);
            for(int v=-1;v<=1;v++)p(x,3,cz+v,trim);
        }
        // Wayfinding in the courtyard and light beneath the four gateways.
        for(int i:new int[]{-14,14}) {
            p(cx+i,3,cz,SEA_LANTERN);p(cx,3,cz+i,SEA_LANTERN);
        }
        for(int i=-2;i<=2;i++)for(int j=-2;j<=2;j++)
            if(Math.abs(i)+Math.abs(j)==2)p(cx+i,-1,cz+j,trim);
        roofscape(q);
        galleries(q);
        frontage(q);
    }
    private void courtyard(Quarter q,int sx,int sz) {
        int x=q.x()+sx*6,z=q.z()+sz*6;
        for(int i=-3;i<=3;i++)for(int j=-3;j<=3;j++)
            p(x+i,-1,z+j,q.use()==Use.GARDEN?MOSS_BLOCK:q.use()==Use.MARKET?CUT_SANDSTONE:SMOOTH_STONE);
        switch(q.use()) {
            case GARDEN -> {
                tree(x,z);
                for(int n=-2;n<=2;n++) {
                    if(n!=-2*sx)p(x+n,0,z+2*sz,rng.nextBoolean()?RED_TULIP:WHITE_TULIP);
                    face(x-2*sx,0,z+n,SPRUCE_STAIRS,sx>0?Direction.EAST:Direction.WEST);
                }
                lamp(x-3*sx,z-3*sz);
            }
            case MARKET -> {
                Block fabric=sx==sz?RED_TERRACOTTA:CYAN_TERRACOTTA;
                for(int i=-2;i<=2;i++) for(int j=-1;j<=1;j++) {
                    p(x+i,3,z+j,i%2==0?fabric:WHITE_CONCRETE);
                    if(Math.abs(i)==2&&j!=0)for(int h=0;h<3;h++)p(x+i,h,z+j,SPRUCE_FENCE);
                    if(Math.abs(i)<2&&j==-sz){
                        p(x+i,0,z+j,BARREL);
                        p(x+i,1,z+j,i==0?FLOWER_POT:sx>0?MELON:PUMPKIN);
                    }
                }
                p(x,2,z,OCHRE_FROGLIGHT);
            }
            case LIBRARY -> {
                // Stepped stone planters frame reading benches without obstructing either axis.
                for(int n=-2;n<=2;n++){
                    p(x+sx,0,z+n,SMOOTH_QUARTZ);
                    p(x+sx,1,z+n,n==0?OCHRE_FROGLIGHT:POTTED_FERN);
                    face(x-sx,0,z+n,SPRUCE_STAIRS,sx>0?Direction.EAST:Direction.WEST);
                }
                if(sz==sx)tree(x+2*sx,z);
                else lamp(x+2*sx,z);
            }
            case STATION -> {
                for(int n=-2;n<=2;n++){
                    p(x+n,0,z,GRAY_CONCRETE);
                    p(x+n,3,z,SMOOTH_STONE);
                    p(x+n,3,z-sz,LIGHT_BLUE_STAINED_GLASS);
                    if(Math.abs(n)==2)for(int h=1;h<=2;h++)p(x+n,h,z,IRON_BARS);
                    else p(x+n,1,z,n==0?YELLOW_CONCRETE:BLACK_CONCRETE);
                }
                p(x,2,z,SEA_LANTERN);
                lamp(x-3*sx,z-3*sz);
            }
        }
    }
    private void roofscape(Quarter q) {
        int x=q.x(),z=q.z(),y=q.floors()*5;
        // Roof access enclosure keeps the two landing tiles clear on the east.
        int top=q.top();
        for(int i=2;i<=9;i++)for(int j=12;j<=15;j++){
            p(x+i,top+3,z+j,q.trim());
            if((i==2||i==9||j==12||j==15)&&!(i==9&&(j==13||j==14)))
                for(int h=0;h<3;h++)p(x+i,top+h,z+j,h==1&&i==6?GLASS:q.wall());
        }
        p(x+8,top+3,z+13,SEA_LANTERN);
        for(int i:new int[]{-14,14}){
            int start=rng.nextInt(-6,-2);
            for(int j=0;j<5;j++){
                p(x+i,y,z+start+j,POLISHED_ANDESITE);
                p(x+i,y+1,z+start+j,j%2==0?CHISELED_TUFF_BRICKS:IRON_BLOCK);
                p(x+i+1,y,z+start+j,SMOOTH_STONE_SLAB);
            }
        }
        if(q.use()==Use.GARDEN){
            for(int i=-15;i<=15;i++) for(int j=0;j<=3;j++){
                for(int side:new int[]{-1,1}) {
                    int v=-14+side*(3-j);
                    p(x+i,y+j,z+v,DEEPSLATE_TILES);
                    if(Math.abs(i)==15)for(int h=0;h<j;h++)p(x+i,y+h,z+v,BRICKS);
                }
                if(j==3&&i%9==0)for(int h=0;h<=5;h++)p(x+i,y+h,z-14,BRICKS);
            }
        }else if(q.use()==Use.MARKET){
            for(int side:new int[]{-1,1}) {
                for(int h=0;h<=2;h++)clear(x+side*12,y-5+h,z-9);
                for(int n=3;n<=14;n++){
                    p(x+side*n,y-5,z-16,BRICKS);
                    p(x+side*n,y-4,z-16,n%4==0?OCHRE_FROGLIGHT:POTTED_FERN);
                }
            }
        }else {
            for(int i=-12;i<=12;i++)for(int j=-1;j<=1;j++) {
                p(x+i,y,z-14+j,i%4==0?POLISHED_DEEPSLATE:LIGHT_BLUE_STAINED_GLASS);
                p(x+i,y-1,z-14+j,i%4==0?POLISHED_DEEPSLATE:GLASS);
            }
        }
    }
    private void galleries(Quarter q) {
        int x=q.x(),z=q.z();
        // The side wings contain paired rooms with a two-block-wide internal gallery.
        for(int y=0;y<q.floors()*5;y+=5)for(int side:new int[]{-1,1})for(int end:new int[]{-1,1}){
            int v=z+end*6;
            for(int i=11;i<=17;i++)if(i!=12&&i!=13)
                for(int h=0;h<4;h++)p(x+side*i,y+h,z+end*3,h==2?GLASS:q.wall());
            if(q.use()==Use.LIBRARY||q.use()==Use.GARDEN){
                for(int n=-2;n<=2;n++)for(int h=0;h<3;h++)
                    p(x+11*side,y+h,v+n,h==2&&n==0?OCHRE_FROGLIGHT:BOOKSHELF);
            }else{
                for(int n=-1;n<=1;n++){
                    p(x+11*side,y,v+n,BARREL);
                    if(n!=0)p(x+11*side,y+1,v+n,n==side?BARREL:POTTED_FERN);
                }
            }
            for(int i=14;i<=16;i++)for(int j=-1;j<=1;j++)p(x+side*i,y-1,v+j,SPRUCE_PLANKS);
        }
    }
    private void frontage(Quarter q){
        int x=q.x(),z=q.z(),roof=q.floors()*5;
        // The river-facing threshold repeats the court material at both ends of the passage.
        int river=z<0?1:-1;
        for(int s:new int[]{-1,1})for(int d=10;d<=19;d++){
            p(x+2*s,-1,z+river*d,q.trim());
            if(d==10||d==18){
                p(x+s,3,z+river*d,q.trim());
                p(x,3,z+river*d,OCHRE_FROGLIGHT);
            }
        }
        switch(q.use()){
            case GARDEN -> {
                // Deep brick bays, with paired windows opening on flower balconies.
                for(int s:new int[]{-1,1})for(int at:new int[]{-12,12})
                    for(int y=5;y<roof;y+=5){
                        for(int i=-2;i<=2;i++){
                            int bx=x+at+i,bz=z+s*19;
                            p(bx,y-1,bz,BRICKS);
                            p(bx,y-1,bz+s,SMOOTH_SANDSTONE_SLAB);
                            p(bx,y,bz+s,IRON_BARS);
                            if(Math.abs(i)==2){
                                p(bx,y,bz,BRICKS);
                                p(bx,y+1,bz,s>0?POTTED_POPPY:POTTED_FERN);
                            }
                        }
                        for(int h=0;h<=1;h++)clear(x+at,y+h,z+18*s);
                        p(x+at,y+2,z+18*s,BRICKS);
                    }
            }
            case LIBRARY -> {
                // Glazed reading bays on the upper floors and a sheltered ground-floor arcade.
                for(int s:new int[]{-1,1}){
                    for(int i=-8;i<=8;i++){
                        int bx=x+i;
                        for(int j=19;j<=21;j++)p(bx,4,z+s*j,SMOOTH_QUARTZ);
                        if(Math.abs(i)==3||Math.abs(i)==8){
                            for(int h=0;h<=3;h++)p(bx,h,z+21*s,QUARTZ_PILLAR);
                            p(bx,3,z+20*s,OCHRE_FROGLIGHT);
                        }
                    }
                    for(int at:new int[]{-5,5}){
                        for(int h=5;h<roof;h++)for(int i=-2;i<=2;i++){
                            int bx=x+at+i;
                            boolean slab=h%5==4;
                            boolean end=Math.abs(i)==2;
                            if(!end&&!slab)clear(bx,h,z+s*18);
                            p(bx,h,z+s*19,slab||end?q.wall():h%5==0?q.trim():LIGHT_BLUE_STAINED_GLASS);
                        }
                    }
                }
            }
            case MARKET -> {
                // The recessed north wing forms a covered riverside walk.
                for(int s:new int[]{-1,1})for(int n=3;n<=14;n++){
                    int bx=x+s*n;
                    for(int d=19;d<=22;d++){
                        int h=d<21?4:3;
                        p(bx,h,z-d,n%2==0?WHITE_TERRACOTTA:RED_TERRACOTTA);
                    }
                    if(n==3||n==9||n==14){
                        for(int h=0;h<3;h++)p(bx,h,z-22,DARK_OAK_FENCE);
                        p(bx,3,z-20,OCHRE_FROGLIGHT);
                    }
                }
            }
            case STATION -> {
                // Recessed clock face with contrasting hour ticks above the north arch.
                for(int i=-4;i<=4;i++)for(int j=-4;j<=4;j++){
                    int r=i*i+j*j;
                    if(r>20)continue;
                    Block b=r>=14?POLISHED_DEEPSLATE:SMOOTH_QUARTZ;
                    if((i==0&&j>=0&&j<=3)||(j==0&&i<=0&&i>=-2)) b=BLACK_CONCRETE;
                    if(r==16)b=SEA_LANTERN;
                    p(x+i,10+j,z-19,b);
                }
                for(int i=-7;i<=7;i++)for(int n=19;n<=21;n++){
                    p(x+i,4,z-n,Math.abs(i)==7||n==21?YELLOW_CONCRETE:POLISHED_DEEPSLATE);
                    if(n==21&&Math.abs(i)==7)for(int h=0;h<4;h++)p(x+i,h,z-n,POLISHED_DEEPSLATE);
                }
                for(int y=roof+4;y<q.top();y+=5)for(int i=1;i<=18;i++)
                    p(x+i,y,z+19,i==1||i==18?YELLOW_CONCRETE:LIGHT_GRAY_CONCRETE);
            }
        }
    }
    private void tree(int x,int z){
        int height=5+rng.nextInt(3);
        for(int h=0;h<height;h++)p(x,h,z,OAK_LOG);
        for(int h=-2;h<=2;h++)for(int i=-2;i<=2;i++)for(int j=-2;j<=2;j++){
            if(i*i+j*j+h*h>6 || (i==0&&j==0&&h<0)) continue;
            tiles.put(new Cell(x+i,height+h,z+j),OAK_LEAVES.defaultBlockState().setValue(BlockStateProperties.PERSISTENT,true));
        }
    }
    private void lamp(int x,int z){
        p(x,0,z,POLISHED_DEEPSLATE);
        for(int h=1;h<=3;h++)p(x,h,z,POLISHED_BLACKSTONE_WALL);
        p(x,4,z,OCHRE_FROGLIGHT);
        p(x,5,z,DEEPSLATE_TILE_SLAB);
    }
    private static int avenue(int z){return Math.clamp(Math.floorDiv(z*2+1,3)-5,-6,6);}
    private static int foot(int z){return z<4?49:z<11?50:51;}
    private void waterfront(){
        for(int z=-9;z<=25;z++)for(int x=-89;x<=79;x++){
            int a=Math.abs(x-avenue(z)),b=Math.abs(x-foot(z));
            boolean river=z>=-2&&z<=16;
            if(river){
                p(x,-2,z,WATER);
                p(x,-1,z,AIR);
            }else p(x,-1,z,SMOOTH_STONE);
            if(a<=7||b<=3){
                p(x,-1,z,a<=5?(a==0&&z%4==0?WHITE_CONCRETE:GRAY_CONCRETE):b<=2?SPRUCE_PLANKS:STONE_BRICKS);
                if(river && (a==7||b==3)) {
                    p(x,0,z,STONE_BRICKS);
                    if(z==0||z==7||z==14)lamp(x,z);
                }
                if(river && (z==2||z==12))p(x,-2,z,STONE_BRICKS);
            }else if(z==-3||z==17) {
                if(x%10!=0)p(x,0,z,STONE_BRICK_WALL);
                else lamp(x,z);
            }
        }
        for(int x=-83;x<=74;x+=9)for(int z:new int[]{-6,20}){
            if(Math.abs(x-avenue(z))<10||Math.abs(x-foot(z))<6||Math.abs(x+61)<4||Math.abs(x+39)<4)continue;
            if(z==-6 && (Math.abs(x-49)<=11 || Math.abs(x+61)<=16 || Math.abs(x-24)<=7))continue;
            if(z==20 && (Math.abs(x+39)<=16 || Math.abs(x-51)<=10 || Math.abs(x+22)<=7))continue;
            tree(x,z);
            for(int i=-1;i<=1;i++) face(x+i,0,z+(z<0?1:-1),SPRUCE_STAIRS,z<0?Direction.NORTH:Direction.SOUTH);
        }
        for(int x:new int[]{-89,79})for(int z=-2;z<=16;z++) {
            p(x,-1,z,STONE_BRICKS);
            p(x,-2,z,STONE_BRICKS);
        }
    }
    private void streetDetails(){
        for(int s:new int[]{-1,1}){
            int z=s<0?-3:17,x=s<0?24:-22;
            for(int i=-5;i<=5;i++)for(int j=0;j<=3;j++){
                for(int h=0;h<=9;h++)clear(x+i,h,z+j*s);
                if(j==3)face(x+i,0,z+j*s,STONE_BRICK_STAIRS,s<0?Direction.SOUTH:Direction.NORTH);
                else {
                    p(x+i,0,z+j*s,STONE_BRICKS);
                    if(j==0||Math.abs(i)==5)p(x+i,1,z+j*s,STONE_BRICK_WALL);
                }
            }
            for(int i:new int[]{-4,4}) {
                p(x+i,1,z+s,SPRUCE_PLANKS);
                p(x+i,2,z+s,POTTED_FERN);
            }
            int row=s<0?3:12;
            for(int j=-1;j<=1;j++){
                int edge=foot(row+j)+2*s;
                p(edge,0,row+j,STONE_BRICKS);
                p(edge,1,row+j,j==0?CHISELED_STONE_BRICKS:STONE_BRICKS);
            }
            for(int i=-2;i<=2;i++){
                int curb=avenue(row+i)+s*5;
                p(curb,0,row+i,i==0?YELLOW_CONCRETE:LIGHT_GRAY_CONCRETE);
                if(Math.abs(i)<2)p(curb,1,row+i,POLISHED_ANDESITE);
            }

        }
        for(int x:new int[]{-72,-36,64}){
            int bank=x==-36?17:-3, dir=bank>0?-1:1;
            for(int i=-2;i<=2;i++)for(int j=0;j<=5;j++){
                if(j==0)for(int h=0;h<=5;h++)clear(x+i,h,bank);
                p(x+i,-1,bank+dir*j,SPRUCE_PLANKS);
                if(Math.abs(i)==2&&(j==1||j==5)){
                    p(x+i,-2,bank+dir*j,STRIPPED_SPRUCE_LOG);
                    p(x+i,0,bank+dir*j,STRIPPED_SPRUCE_LOG);
                }
            }
            p(x-1,0,bank+dir*3,BARREL);
            p(x-1,0,bank+dir*4,BARREL);
        }
    }
    private void crossings(){
        for(int s:new int[]{-1,1}){
            int z=s<0?-53:69;
            int center=s<0?-6:6;
            for(int dx=-6;dx<=6;dx+=2) for(int dz:new int[]{-5,-4,4,5})
                p(center+dx,-1,z+dz,WHITE_CONCRETE);
            for(int side:new int[]{-1,1}){
                int x=center+side*8;
                lamp(x,z-5);
                lamp(x,z+5);
                for(int i=-2;i<=2;i+=2) p(x+i,-1,z,WHITE_CONCRETE);
            }
            // Shorter rows of trees leave the junction corners open.
            for(int x=-77;x<=66;x+=11) {
                if(Math.abs(x-center)<13)continue;
                tree(x,z+6*s);
                p(x,-1,z+6*s,ROOTED_DIRT);
            }
        }
    }
    static Set<Cell> validateFurnished(Map<Cell,BlockState> plan){
        var routes=new LinkedHashSet<Cell>();
        for(var q:QUARTERS) {
            for(int v=13;v<=14;v++){
                for(int y=0;y<q.top();y+=5){
                    for(int i=0;i<5;i++){
                        var c=new Cell(q.x()+3+i,y+i,q.z()+v);
                        var step=plan.get(c);
                        if(step==null||!step.is(STONE_BRICK_STAIRS)||
                                step.getValue(BlockStateProperties.HORIZONTAL_FACING)!=Direction.EAST)
                            throw new IllegalStateException("Broken flight "+c);
                        headroom(plan,c.x(),c.h()+1,c.z());
                    }
                    headroom(plan,q.x()+2,y,q.z()+v);
                    headroom(plan,q.x()+8,y+5,q.z()+v);
                    for(int i=2;i<=8;i++)headroom(plan,q.x()+i,y,q.z()+12);
                }
                headroom(plan,q.x()+9,q.top(),q.z()+v);
            }
            for(int i=-18;i<=18;i++){
                clearance(plan,q.x()+i,q.z());
                clearance(plan,q.x(),q.z()+i);
            }
            for(int side:new int[]{-1,1})for(int at:new int[]{-5,5}){
                if(side>0&&at>0)continue;
                for(int d=11;d<=17;d++)clearance(plan,q.x()+at,q.z()+d*side);
            }
        }
        for(int z=-9;z<=25;z++) for(int center:new int[]{avenue(z),foot(z)})
            for(int dx=-1;dx<=1;dx++)clearance(plan,center+dx,z);
        // Prove a continuous walk with either crossing removed. Never count a swim or a jump.
        for(boolean useFoot:new boolean[]{false,true}){
            var reach=walk(plan,new Cell(49,0,-28),useFoot,routes);
            for(var q:QUARTERS){
                requirePath(reach,new Cell(q.x(),0,q.z()));
                requirePath(reach,new Cell(q.x()+2,0,q.z()+13));
                for(int side:new int[]{-1,1})for(int at:new int[]{-5,5}){
                    if(side>0&&at>0)continue;
                    requirePath(reach,new Cell(q.x()+at,0,q.z()+side*14));
                }
            }
        }
        for(var q:QUARTERS)for(int y=5;y<=q.top();y+=5){
            var reach=walk(plan,new Cell(q.x()+8,y,q.z()+13),true,routes);
            if(y==q.top()) {
                requirePath(reach,new Cell(q.x()+11,y,q.z()+13));
                continue;
            }
            requirePath(reach,new Cell(q.x()+2,y,q.z()+13));
            if(y<q.floors()*5)for(int s:new int[]{-1,1})for(int t:new int[]{-1,1})
                requirePath(reach,new Cell(q.x()+12*s,y,q.z()+6*t));
            if(q.use()==Use.MARKET && y==10)
                for(int s:new int[]{-1,1})requirePath(reach,new Cell(q.x()+12*s,y,q.z()-12));
        }
        return routes;
    }
    private record Reach(Map<Cell,Cell> previous,Set<Cell> routes){}
    private static void requirePath(Reach reach,Cell goal){
        if(!reach.previous().containsKey(goal))
            throw new IllegalStateException("Unreachable quay destination "+goal);
        for(Cell c=goal;c!=null;c=reach.previous().get(c))reach.routes().add(c);
    }
    private static Reach walk(Map<Cell,BlockState> plan,Cell start,boolean useFoot,Set<Cell> routes){
        var seen=new HashMap<Cell,Cell>();
        var queue=new ArrayDeque<Cell>();
        var from=new HashMap<Cell,Cell>();
        queue.add(start);
        from.put(start,null);
        while(!queue.isEmpty()){
            var c=queue.removeFirst();
            int x=c.x(),y=c.h(),z=c.z();
            if(plan.containsKey(c)||plan.containsKey(new Cell(x,y+1,z)))continue;
            if(y==0 && z>=-2 && z<=16 &&
                    Math.abs(x-(useFoot?foot(z):avenue(z)))>1)continue;
            var support=plan.get(new Cell(x,y-1,z));
            // Ignore furniture, roofs of doorways, and other incidental blocks as walkable floors.
            if(support==null||!(support.is(SMOOTH_STONE)||support.is(STONE_BRICKS)||
                    support.is(OAK_PLANKS)||support.is(SPRUCE_PLANKS)||support.is(GRAY_CONCRETE)||
                    support.is(WHITE_CONCRETE)||support.is(CUT_SANDSTONE)||support.is(MOSS_BLOCK)||
                    support.is(SMOOTH_SANDSTONE)||support.is(SMOOTH_QUARTZ)||support.is(BRICKS)||
                    support.is(LIGHT_GRAY_CONCRETE)))continue;
            seen.put(c,from.get(c));
            for(var next:List.of(new Cell(x+1,y,z),new Cell(x-1,y,z),new Cell(x,y,z+1),new Cell(x,y,z-1))){
                if(from.containsKey(next))continue;
                from.put(next,c);
                queue.add(next);
            }
        }
        return new Reach(seen,routes);
    }
    private static void clearance(Map<Cell,BlockState> plan,int x,int z){
        var ground=plan.get(new Cell(x,-1,z));
        if(ground==null||ground.isAir()||ground.is(WATER))throw new IllegalStateException("Missing paving "+x+","+z);
        headroom(plan,x,0,z);
    }
    private static void headroom(Map<Cell,BlockState> plan,int x,int y,int z){
        for(int h=y;h<=y+1;h++)if(plan.containsKey(new Cell(x,h,z)))
            throw new IllegalStateException("Blocked passage "+x+","+h+","+z);
    }
}
