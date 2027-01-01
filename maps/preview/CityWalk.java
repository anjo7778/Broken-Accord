package org.brokenaccord;

import java.nio.file.*;
import java.util.*;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Private visual inspection only. Never include in the playable jar. */
@Mod("citywalk")
public final class CityWalk {
    private static final boolean HOSTED = Boolean.getBoolean("brokenaccord.mapPreview")
            && "true".equals(System.getenv("GITHUB_ACTIONS"))
            && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
            && "Linux".equals(System.getenv("RUNNER_OS"));
    private static final boolean SOHO = !"quays".equals(System.getProperty("citywalk.layout"));
    private static final boolean CITY=SOHO && (HOSTED ? "city".equals(System.getenv("BA_GREENE_LAYOUT"))
            : !"greene".equals(System.getProperty("citywalk.layout")));
    private static final String WORLD = CITY ? "SoHo-District-11" : SOHO ? "Greene-Street-11" : "Alder-Quays-10";
    private static final int Y = -60;
    private volatile Path target;
    private boolean started, built;
    private final Queue<Runnable> edits = new ArrayDeque<>();
    private Runnable finish;
    private volatile int shot;
    private int frames, waitTicks;
    private static final double[][] VIEWS = CITY ? new double[][] {
        {0.5,24,65.5,180,48}, {-85.5,-14,-79.5,-90,34}, {86.5,-17,80.5,90,32},
        {0.5,-60,46.5,173,-9}, {86.5,-60,0.5,-90,-5}, {-85.5,-60,0.5,90,-7},
        {0.5,-60,-159.5,120,-22}, {-85.5,-60,-159.5,-55,-4}, {86.5,-60,-159.5,55,-6},
        {-85.5,-60,160.5,125,-4}, {0.5,-60,160.5,40,-9}, {86.5,-60,160.5,130,-8}
    } : SOHO ? new double[][] {
        {0.5,-18,88.5,180,37}, {-4.5,-49,20.5,-90,1}, {3.5,-47,-52.5,90,6},
        {0.5,-60,68.5,180,-10}, {5.5,-60,19.5,-90,-21}, {9.5,-60,19.5,-90,4},
        {0.5,-60,46.5,173,-9},
        {0.5,-60,-69.5,0,-11}, {-5.5,-60,-25.5,65,-12},
        {10.5,-54,19.5,-90,6}, {9.5,-60,8.5,-90,5}, {0.5,-60,-4.5,140,-18}
    } : new double[][] {
        {3,-4,72,180,36}, {-45,-10,7,-90,37}, {49,-26,-28,0,79},
        {-61,-35,-28,176,60}, {-39,-35,44,180,70}, {51,-31,44,0,60},
        {15,-37,-9,-44,6}, {-6,-46,22,180,22},
        {-62,-51,6,180,4}, {49,-49,8,180,7}, {-39,-53,8,0,4}, {51,-49,6,0,3},
        {49.5,-60,-27.5,0,0}, {49.5,-60,-6.5,0,0}, {51.5,-60,30.5,0,-4},
        {-61.5,-60,-27.5,-90,0}, {22.5,-59,-4.5,90,0},
        {-39.5,-60,44.5,130,7}, {51.5,-60,44.5,46,5},
        {-48.5,-55,-21.5,-90,12}, {62.5,-55,-21.5,-90,12},
        {59.5,-20,57.5,-90,4}, {-38.5,-50,30.5,90,11},
        {0.5,-60,7.5,145,-9}
    };
    private boolean keyDown, graded, initialized;
    private void grade(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (HOSTED) {
            if (target != null && mc.player != null) mc.options.hideGui = true;
            return;
        }
        if (target == null || mc.player == null || mc.screen != null || mc.getOverlay() != null) return;
        boolean down = org.lwjgl.glfw.GLFW.glfwGetKey(mc.getWindow().getWindow(),
                org.lwjgl.glfw.GLFW.GLFW_KEY_G) == org.lwjgl.glfw.GLFW.GLFW_PRESS;
        if (!initialized || (down && !keyDown)) {
            if (graded) mc.gameRenderer.shutdownEffect();
            else mc.gameRenderer.loadEffect(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(
                    "citywalk", "shaders/post/front.json"));
            graded = mc.gameRenderer.currentEffect() != null;
            if (initialized) mc.player.displayClientMessage(Component.literal(graded ? "Field lighting" : "Natural lighting"), true);
            initialized = true;
            LogUtils.getLogger().info("QUARTER_GRADE active={}",graded);
        }
        keyDown = down;
    }
    public CityWalk() {
        NeoForge.EVENT_BUS.addListener(this::open);
        NeoForge.EVENT_BUS.addListener(this::grade);
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::frame);
    }
    private void frame(net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
        int i = shot - 1;
        var mc = Minecraft.getInstance();
        if (i < 0 || mc.screen != null || mc.getOverlay() != null || mc.player == null) return;
        var v = VIEWS[i];
        if (mc.player.distanceToSqr(v[0], v[1], v[2]) > 0.25
                || Math.abs(net.minecraft.util.Mth.wrapDegrees(mc.player.getYRot()-(float)v[3]))>1
                || Math.abs(mc.player.getXRot()-v[4])>1) {
            frames=0;
            return;
        }
        if (++frames < (HOSTED ? 24 : 42)) return;
        try (var image = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(mc.gameDirectory.toPath().resolve("walk-" + i + ".png"));
            LogUtils.getLogger().info("GREENE_FRAME index={} camera={} width={} height={}",
                    i,Arrays.toString(v),image.getWidth(),image.getHeight());
        } catch (Exception e) {
            if (HOSTED) throw new IllegalStateException("Failed city frame "+i,e);
            LogUtils.getLogger().warn("Preview capture", e);
        }
        frames = 0;
        shot = 0;
    }
    private int nextView;
    private void open(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (started || mc.screen==null || mc.getOverlay() != null || mc.level != null) return;
        var title=mc.screen;
        if (!(title instanceof TitleScreen) && !(HOSTED && title.getClass().getName()
                .equals("org.brokenaccord.client.ui.BattleTitleScreen"))) return;
        started = true;
        try {
            var home = mc.gameDirectory.toPath().toRealPath();
            if (HOSTED && (!SOHO || !home.equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath())
                    || !home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                    || !home.getFileName().toString().startsWith("ba-client-map-"))) return;
            if (!Files.isRegularFile(home.resolve("citywalk.private")) || mc.getSingleplayerServer() != null) return;
            var saves = mc.getLevelSource().getBaseDir().toRealPath();
            if (!saves.equals(home.resolve("saves")) || !Files.notExists(saves.resolve(WORLD), LinkOption.NOFOLLOW_LINKS)) return;
            target = saves.resolve(WORLD);
            var rules = new GameRules();
            rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
            rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
            rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
            var settings = new LevelSettings(WORLD, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                    true, rules, WorldDataConfiguration.DEFAULT);
            mc.createWorldOpenFlows().createFreshLevel(WORLD, settings,
                    new WorldOptions(CityLayout.MARKET, false, false),
                    reg -> reg.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT)
                            .value().createWorldDimensions(), title);
        } catch (Exception failure) {
            LogUtils.getLogger().error("City Walk creation failed", failure);
        }
    }
    private void tick(ServerTickEvent.Post event) {
        if (built || target == null) return;
        var server = event.getServer();
        if (server.getPlayerCount() != 1) return;
        var level = server.overworld();
        try {
            if (!server.isSingleplayer() || server.isPublished() || !target.equals(server.getWorldPath(LevelResource.ROOT).toRealPath())
                    || level.getSeed() != CityLayout.MARKET || !(level.getChunkSource().getGenerator() instanceof FlatLevelSource)) return;
        } catch (Exception e) { throw new IllegalStateException(e); }
        var player = server.getPlayerList().getPlayers().getFirst();
        if (!server.isSingleplayerOwner(player.getGameProfile()) || player.level() != level) return;
        if (finish == null && SOHO) {
            level.setDayTime(8500);
            player.teleportTo(0.5,Y,0.5);
            if(CITY) SohoStreet.enqueueCity(level,Y,level.getSeed(),edits);
            else SohoStreet.enqueue(level,Y,level.getSeed(),edits);
            finish = () -> {
                if(CITY) {
                    player.sendSystemMessage(Component.literal("SoHo | Gardens east, lofts west, offices north. Double-tap Space to fly."));
                    LogUtils.getLogger().info("CITY_WALK_READY revision=11 layout=city origin={}",target.getFileName());
                    return;
                }
                player.sendSystemMessage(Component.literal("Greene Street | Broome behind you, Spring ahead. G toggles lighting."));
                LogUtils.getLogger().info("CITY_WALK_READY revision=11 layout=greene origin={}",target.getFileName());
            };
        }
        if (finish == null) {
            level.setDayTime(10800);
            player.teleportTo(-6.5, Y, -22.5);
            var lots = List.of(CityLayout.generate(CityLayout.MARKET, Y));
            int[] offsets = {0};
            for (int i = 0; i < lots.size(); i++) {
                var layout = lots.get(i);
                int offset = offsets[i];
                var furnished = CityQuays.expand(layout.seed(), CityFurnishing.generate(layout));
                CityFurnishing.fitQuays(furnished,layout.seed());
                var routes=CityQuays.validateFurnished(furnished);
                LogUtils.getLogger().info("QUAYS_PLAN revision=10 cells={} courts=4 crossings=2 flights=18 shops=12", furnished.size());
                for (var lot : layout.lots()) if (lot.depth()==20) {
                    for(int floor=1;floor<lot.floors();floor++) {
                        int h=floor*5+2;
                        for(int sign:new int[]{-1,1}) {
                            for(int[] opening:new int[][]{{0,4},{0,13},{20,3},{20,10},{10,18}}) {
                                var cell=new CityLayout.Cell(lot.front()+opening[0]*lot.side(),h,lot.mid()+sign*opening[1]);
                                var state=furnished.get(cell);
                                if (state==null || !net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock())
                                        .getNamespace().equals("mcwwindows")) throw new IllegalStateException("Missing daylight "+cell);
                            }
                        }
                    }
                }
                for (var entry : furnished.entrySet()) {
                    var c = entry.getKey();
                    var pos = new BlockPos(offset + c.x(), Y + c.h(), c.z());
                    var state = entry.getValue();
                    edits.add(() -> {
                        var original = level.getBlockState(pos);
                        if (c.h()==-2 ? !original.is(Blocks.DIRT) : c.h()==-1 ? !original.is(Blocks.GRASS_BLOCK) : !original.isAir())
                            throw new IllegalStateException("Unexpected substrate at " + pos + ": " + original);
                        if (!level.setBlock(pos, state, Block.UPDATE_CLIENTS))
                            throw new IllegalStateException("Placement failed " + pos);
                    });
                }
                edits.add(() -> {
                    var counts = new java.util.TreeMap<String,Integer>();
                    furnished.forEach((c,state) -> {
                        var pos = new BlockPos(offset+c.x(), Y+c.h(), c.z());
                        String ns = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace();
                        if (ns.equals("minecraft") && !(state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock)) {
                            if (state.is(Blocks.STONE_BRICK_STAIRS) || state.is(Blocks.WATER)) {
                                if (!level.getBlockState(pos).equals(state))
                                    throw new IllegalStateException("Quay readback failed "+pos);
                                counts.merge(state.is(Blocks.WATER)?"water_cells":"stone_steps",1,Integer::sum);
                            }
                            return;
                        }
                        if (ns.equals("minecraft")) {
                            if (!level.getBlockState(pos).equals(state)) throw new IllegalStateException("Door state at "+pos);
                            var half = net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF;
                            if (state.getValue(half)==net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER) {
                                if (!level.getBlockState(pos.above()).equals(state.setValue(half,
                                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER)))
                                    throw new IllegalStateException("Mismatched leaves at "+pos);
                                // Exercise only the apartment front door to avoid a burst of door sounds.
                                if(c.h()!=0 || c.x()!=layout.lots().getFirst().front() || c.z()!=layout.lots().getFirst().mid()) {
                                    counts.merge("door_halves",1,Integer::sum);
                                    return;
                                }
                                var door = (net.minecraft.world.level.block.DoorBlock)state.getBlock();
                                door.setOpen(null,level,state,pos,true);
                                var opened=level.getBlockState(pos);
                                if (!opened.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN))
                                    throw new IllegalStateException("Door did not open "+pos);
                                door.setOpen(null,level,opened,pos,false);
                                if (!level.getBlockState(pos).equals(state)) throw new IllegalStateException("Door did not close "+pos);
                                counts.merge("front_door_cycle",1,Integer::sum);
                            }
                            ns="door_halves";
                        }
                        if (!level.getBlockState(pos).is(state.getBlock()) ||
                                (state.hasBlockEntity() && level.getBlockEntity(pos)==null))
                            throw new IllegalStateException("Furniture readback failed " + pos + " " + state);
                        if (ns.equals("refurbished_furniture")) {
                            String path=net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
                            if (path.equals("dark_freezer") || path.equals("dark_fridge")) {
                                boolean base=path.equals("dark_freezer");
                                var other=level.getBlockState(base?pos.above():pos.below());
                                var id=net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(other.getBlock());
                                if (!id.toString().equals("refurbished_furniture:"+(base?"dark_fridge":"dark_freezer")) ||
                                        !state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)
                                        .equals(other.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)))
                                    throw new IllegalStateException("Unpaired refrigerator "+pos);
                                if(base) counts.merge("refrigerator_pairs",1,Integer::sum);
                            }
                        }
                        counts.merge(ns,1,Integer::sum);
                    });
                    for(var c:routes){
                        var feet=new BlockPos(offset+c.x(),Y+c.h(),c.z());
                        var support=feet.below();
                        var floor=level.getBlockState(support);
                        if(!level.hasChunkAt(feet)||!level.isEmptyBlock(feet)||!level.isEmptyBlock(feet.above())
                                ||!floor.isFaceSturdy(level,support,net.minecraft.core.Direction.UP)
                                ||!floor.getFluidState().isEmpty())
                            throw new IllegalStateException("Quay route failed readback at "+feet);
                    }
                    LogUtils.getLogger().info("QUAYS_READBACK revision=10 distinctRouteCells={} {}",routes.size(),counts);
                    LogUtils.getLogger().info("FURNITURE_READBACK {}",counts);
                });
            }
            finish = () -> {
                player.sendSystemMessage(Component.literal("Alder Quays 10  |  Footbridge east. Library north, station south. G toggles the color grade."));
                player.sendSystemMessage(Component.literal("Follow the arches through the courtyards. Double-tap Space to fly."));
                LogUtils.getLogger().info("CITY_WALK_READY revision=10 courts=4 bridges=2 origin={} feet={}", target.getFileName(), player.blockPosition());
            };
        }
        for (int n = 0; n < 1900 && !edits.isEmpty(); n++) edits.remove().run();
        if (edits.isEmpty()) {
            if (shot != 0) {
                if (++waitTicks < (HOSTED ? 1200 : 100)) return;
                if (HOSTED) throw new IllegalStateException("City camera timeout "+(shot-1));
            }
            if (nextView < VIEWS.length) {
                var view = VIEWS[nextView++];
                player.getAbilities().flying = nextView <= (SOHO ? 3 : 12);
                player.onUpdateAbilities();
                player.connection.teleport(view[0], view[1], view[2], (float)view[3], (float)view[4]);
                waitTicks = 0;
                shot = nextView;
                return;
            }
            shot = 0;
            built = true;
            Minecraft.getInstance().execute(() -> Minecraft.getInstance().getWindow().setTitle(WORLD + " | Minecraft 1.21.1"));
            finish.run();
            finish = null;
            if (HOSTED) Minecraft.getInstance().execute(() -> Minecraft.getInstance().stop());
        }
    }
}
