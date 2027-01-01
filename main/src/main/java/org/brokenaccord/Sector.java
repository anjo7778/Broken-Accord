package org.brokenaccord;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

record Sector(BlockPos center, Direction forward, int radius) {
    boolean contains(Entity actor) {
        Vec3 offset = actor.position().subtract(Vec3.atBottomCenterOf(center));
        return Math.abs(offset.y) <= 4 && offset.horizontalDistanceSqr() <= radius * radius;
    }

    Vec3 spawn(ServerLevel level, Side side, int slot) {
        return spawn(level, side, slot, null); // Route preflight is outside the measured match.
    }

    Vec3 spawn(ServerLevel level, Side side, int slot, Battle.Activity activity) {
        return find(level, side == Side.NATO, slot, 5, activity);
    }

    Vec3 spawnOwner(ServerLevel level, Side side, int bots, Battle.Activity activity) {
        return spawnOwner(level, side == Side.NATO, bots, activity);
    }

    Vec3 spawnOwner(ServerLevel level, boolean attacking, int bots, Battle.Activity activity) {
        int columns = DeploymentLayout.columns(bots);
        return find(level, attacking, columns / 2, columns, activity);
    }

    Vec3 spawnBot(ServerLevel level, Side side, int slot, int bots, Battle.Activity activity) {
        return spawnBot(level, side == Side.NATO, slot, bots, activity);
    }

    Vec3 spawnBot(ServerLevel level, boolean attacking, int slot, int bots, Battle.Activity activity) {
        if (bots <= 32) return find(level, attacking, slot, 5, activity);
        int columns = DeploymentLayout.columns(bots);
        return find(level, attacking, DeploymentLayout.cell(slot, columns), columns, activity);
    }

    private Vec3 find(ServerLevel level, boolean attacking, int cell, int columns, Battle.Activity activity) {
        BlockPos start = center.relative(forward, (attacking ? -1 : 1) * (radius + 7 + (cell / columns) * 2))
                .relative(forward.getClockWise(), (cell % columns - columns / 2) * 2);
        // Large camps span many columns. Stay on our side of the objective, check loaded
        // terrain only, and never move blocks or stack actors on an occupied cell.
        boolean large = columns > 5;
        int horizontal = large ? 7 : 4;
        int vertical = large ? 18 : 4;
        for (BlockPos pos : BlockPos.withinManhattan(start, horizontal, vertical, horizontal)) {
            if (level.isOutsideBuildHeight(pos.above()) || level.isOutsideBuildHeight(pos.below())
                    || !level.getWorldBorder().isWithinBounds(pos)) continue;
            if (large) {
                int projection = (pos.getX() - center.getX()) * forward.getStepX()
                        + (pos.getZ() - center.getZ()) * forward.getStepZ();
                if ((attacking ? -projection : projection) < radius + 3
                        || !level.hasChunkAt(pos)) continue;
            }
            var floor = level.getBlockState(pos.below());
            if (large && (!floor.getFluidState().isEmpty()
                    || floor.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)
                    || floor.is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
                    || floor.is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE))) continue;
            if (!floor.isFaceSturdy(level, pos.below(), Direction.UP) || !level.getBlockState(pos).isAir()
                    || !level.getBlockState(pos.above()).isAir()) continue;
            var space = new net.minecraft.world.phys.AABB(pos).expandTowards(0, 1, 0);
            if (activity != null) activity.spawnCollisionChecks++;
            if (!level.noCollision(space)) continue;
            if (activity != null) activity.spawnEntityQueries++;
            if (level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                    space, Entity::isAlive).isEmpty())
                return Vec3.atBottomCenterOf(pos);
        }
        return null;
    }
}
