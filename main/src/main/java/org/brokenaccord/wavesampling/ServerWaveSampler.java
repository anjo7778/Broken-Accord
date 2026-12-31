package org.brokenaccord.wavesampling;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.SpawnPreview.Sample;

/**
 * Loaded-only reader following ServerTerrainSampler's private collision and hazard rules.
 * No editor context, loading getter, chunk tickets, or block entity creation.
 */
public final class ServerWaveSampler {
    private ServerWaveSampler() {}

    /** Bind once on the server thread. Discard on match end or level replacement. */
    public static WaveSampler bind(ServerLevel level, Object round, WaveSampler.Authority authority, int budget) {
        return new WaveSampler(new WorldSource(Objects.requireNonNull(level)), round, authority, budget);
    }

    private record WorldSource(ServerLevel level) implements WaveSampler.Source {
        @Override public ServerLevel currentLevel() {
            // A replacement in the same dimension must never inherit this stream.
            return level.getServer().getLevel(level.dimension()) == level ? level : null;
        }

        @Override public boolean isServerThread() {
            return level.getServer().isSameThread();
        }

        @Override public String dimension() {
            return level.dimension().location().toString();
        }

        @Override public Bounds bounds() {
            WorldBorder border = level.getWorldBorder();
            return Bounds.fromWorld(border.getMinX(), border.getMinZ(), border.getMaxX(), border.getMaxZ(),
                    level.getMinBuildHeight(), level.getMaxBuildHeight());
        }

        @Override public boolean loaded(int chunkX, int chunkZ) {
            return level.getChunkSource().getChunkNow(chunkX, chunkZ) != null
                    && level.areEntitiesLoaded(ChunkPos.asLong(chunkX, chunkZ));
        }

        @Override public Optional<Sample> observe(Point point) {
            var feet = new BlockPos(point.x(), point.y(), point.z());
            var space = new LoadedSpace(level, feet);
            try {
                BlockPos below = feet.below();
                BlockState floor = space.getBlockState(below);
                BlockState lower = space.getBlockState(feet);
                BlockState upper = space.getBlockState(feet.above());
                // Omit impossible heights before computing actor boxes or querying entities.
                if (!lower.isAir() || !upper.isAir() || !lower.getFluidState().isEmpty()
                        || !upper.getFluidState().isEmpty() || !floor.getFluidState().isEmpty()
                        || !floor.isFaceSturdy(space, below, Direction.UP)
                        || dangerous(floor) || dangerous(lower) || dangerous(upper)) return Optional.empty();
                double x = point.x() + 0.5, z = point.z() + 0.5;
                AABB body = EntityType.PILLAGER.getDimensions().makeBoundingBox(x, point.y(), z)
                        .minmax(EntityType.PLAYER.getDimensions().makeBoundingBox(x, point.y(), z));
                if (body.minX < point.x() || body.minY < point.y() || body.minZ < point.z()
                        || body.maxX > point.x() + 1 || body.maxY > point.y() + 2 || body.maxZ > point.z() + 1)
                    return Optional.empty();
                return Optional.of(new Sample(true, true, true, space.noCollision(body),
                        level.getEntitiesOfClass(LivingEntity.class, body,
                                actor -> actor.isAlive() && !actor.isSpectator()).isEmpty(), true));
            } catch (Unavailable missing) {
                return Optional.empty();
            }
        }

        private static boolean dangerous(BlockState state) {
            return EntityType.PILLAGER.isBlockDangerous(state)
                    || EntityType.PLAYER.isBlockDangerous(state)
                    || state.is(BlockTags.FIRE) || state.is(Blocks.MAGMA_BLOCK)
                    || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)
                    || state.is(Blocks.CACTUS) || state.is(Blocks.SWEET_BERRY_BUSH)
                    || state.is(Blocks.WITHER_ROSE) || state.is(Blocks.POWDER_SNOW)
                    || state.is(Blocks.POINTED_DRIPSTONE) || state.is(Blocks.MOVING_PISTON)
                    || state.is(Blocks.END_PORTAL) || state.is(Blocks.END_GATEWAY)
                    || state.is(Blocks.NETHER_PORTAL);
        }
    }

    /**
     * Use the game's collision traversal without giving shape queries the live level or a
     * loading chunk getter. Missing dependencies must not be treated as empty space.
     */
    private record LoadedSpace(ServerLevel level, BlockPos feet) implements CollisionGetter {
        @Override public BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
            return this;
        }

        @Override public BlockState getBlockState(BlockPos pos) {
            // The collision cursor rounds outward with epsilon before adding its one-block
            // margin. An integral standing Y can therefore reach two blocks below the feet.
            if (Math.abs((long) pos.getX() - feet.getX()) > 1 || Math.abs((long) pos.getZ() - feet.getZ()) > 1
                    || pos.getY() < feet.getY() - 2 || pos.getY() > feet.getY() + 3)
                throw new Unavailable();
            var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null) throw new Unavailable();
            return chunk.getBlockState(pos);
        }

        @Override public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override public BlockEntity getBlockEntity(BlockPos pos) {
            // Even a getter can unpack or create a block entity. Leave this observation unknown.
            throw new Unavailable();
        }

        @Override public int getHeight() { return level.getHeight(); }
        @Override public int getMinBuildHeight() { return level.getMinBuildHeight(); }
        @Override public WorldBorder getWorldBorder() { return level.getWorldBorder(); }

        @Override public List<VoxelShape> getEntityCollisions(Entity entity, AABB box) {
            return level.getEntityCollisions(entity, box);
        }
    }

    private static final class Unavailable extends RuntimeException {}
}
