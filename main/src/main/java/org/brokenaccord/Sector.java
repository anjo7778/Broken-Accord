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
        BlockPos start = center.relative(forward, (side == Side.NATO ? -1 : 1) * (radius + 7 + (slot / 5) * 2))
                .relative(forward.getClockWise(), (slot % 5 - 2) * 2);
        for (BlockPos pos : BlockPos.withinManhattan(start, 4, 4, 4)) {
            if (level.isOutsideBuildHeight(pos.above()) || !level.getWorldBorder().isWithinBounds(pos)) continue;
            var floor = level.getBlockState(pos.below());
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
