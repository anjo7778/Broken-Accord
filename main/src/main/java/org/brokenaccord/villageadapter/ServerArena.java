package org.brokenaccord.villageadapter;

import java.util.EnumMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.phys.AABB;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.placement.VillagePlacement.Cell;
import org.brokenaccord.placement.VillagePlacement.Terrain;
import org.brokenaccord.village.VillageBlueprint.Material;
import org.brokenaccord.village.VillageBlueprint.Placement;

/** Bound to a single server level. Reads never request generation or install chunk tickets. */
final class ServerArena implements VillageAdapter.Arena {
    private final ServerLevel level;
    private final EnumMap<Material, BlockState> palette = new EnumMap<>(Material.class);

    ServerArena(ServerLevel level) {
        this.level = level;
    }

    @Override public void requirePrivateFlatServer() {
        var server = level.getServer();
        if (!server.isSameThread() || !server.isRunning() || !server.isSingleplayer() || server.isPublished()
                || server.overworld() != level || level.dimension() != Level.OVERWORLD
                || !(level.getChunkSource().getGenerator() instanceof FlatLevelSource))
            throw new IllegalStateException("Require the private flat demo overworld on its server thread.");
    }

    @Override public long tick() {
        return level.getServer().getTickCount();
    }

    @Override public Bounds limits() {
        var border = level.getWorldBorder();
        return Bounds.fromWorld(border.getMinX(), border.getMinZ(), border.getMaxX(), border.getMaxZ(),
                level.getMinBuildHeight(), level.getMaxBuildHeight());
    }

    private LevelChunk loaded(int x, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
        if (chunk == null || !level.areEntitiesLoaded(ChunkPos.asLong(x, z)))
            throw new IllegalStateException("Unavailable demo chunk " + x + ", " + z);
        return chunk;
    }

    @Override public void requireLoaded(Bounds area) {
        for (int z = area.min().z() >> 4; z <= area.max().z() >> 4; z++)
            for (int x = area.min().x() >> 4; x <= area.max().x() >> 4; x++)
                loaded(x, z);
    }

    @Override public void resolvePalette() {
        // A new blueprint material must be explicitly reviewed before use here.
        for (Material material : Material.values()) {
            Block block = switch (material) {
                case GRASS -> Blocks.GRASS_BLOCK;
                case ROAD -> Blocks.GRAY_CONCRETE;
                case LANE -> Blocks.COARSE_DIRT;
                case FLOOR -> Blocks.SPRUCE_PLANKS;
                case WALL -> Blocks.MUD_BRICKS;
                case ROOF -> Blocks.DARK_OAK_PLANKS;
                case LAMP -> Blocks.GLOWSTONE;
                case BARRIER -> Blocks.LIGHT_GRAY_CONCRETE;
                case SANDBAG -> Blocks.SMOOTH_SANDSTONE;
                case CRATE -> Blocks.OAK_PLANKS;
                case HAY -> Blocks.HAY_BLOCK;
                case MASONRY -> Blocks.STONE_BRICKS;
            };
            BlockState state = block.defaultBlockState();
            if (!material.blockId().equals(String.valueOf(BuiltInRegistries.BLOCK.getKey(block)))
                    || state.isAir() || state.hasBlockEntity() || !state.getFluidState().isEmpty()
                    || !state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))
                throw new IllegalStateException("Unavailable or unsafe material " + material);
            palette.put(material, state);
        }
    }

    private static BlockPos pos(Point point) {
        return new BlockPos(point.x(), point.y(), point.z());
    }

    private boolean occupied(BlockPos pos) {
        return !level.getEntities((Entity) null, new AABB(pos), entity -> true).isEmpty();
    }

    @Override public Cell sample(Point point) {
        BlockPos pos = pos(point);
        LevelChunk chunk = loaded(point.x() >> 4, point.z() >> 4);
        BlockState block = chunk.getBlockState(pos);
        Terrain terrain = Terrain.OTHER;
        if (block.getFluidState().isEmpty()) {
            if (block == Blocks.AIR.defaultBlockState()) terrain = Terrain.AIR;
            else if (block == palette.get(Material.GRASS)) terrain = Terrain.GRASS_BLOCK;
        }
        return new Cell(terrain, occupied(pos), block.hasBlockEntity() || chunk.getBlockEntitiesPos().contains(pos));
    }

    @Override public boolean put(Placement placement) {
        Point point = placement.position();
        loaded(point.x() >> 4, point.z() >> 4);
        return level.setBlock(pos(point), palette.get(placement.material()),
                Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }

    @Override public boolean matches(Placement placement) {
        Point point = placement.position();
        BlockPos pos = pos(point);
        LevelChunk chunk = loaded(point.x() >> 4, point.z() >> 4);
        return chunk.getBlockState(pos) == palette.get(placement.material())
                && !chunk.getBlockEntitiesPos().contains(pos) && !occupied(pos);
    }
}
