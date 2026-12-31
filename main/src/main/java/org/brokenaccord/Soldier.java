package org.brokenaccord;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.*;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.Vec3;
import net.minecraft.ChatFormatting;

/** A transient vanilla pillager with objective orders instead of patrol/raid AI. */
final class Soldier extends Pillager {
    final Side side;
    final Battle battle;
    boolean rifle;
    int cooldown = 20, retries;

    Soldier(Battle battle, Side side) {
        super(EntityType.PILLAGER, battle.level);
        this.battle = battle;
        this.side = side;
        setPersistenceRequired();
        setCanJoinRaid(false);
        setCanPickUpLoot(false);
        setCustomName(Component.literal(side.name()).withStyle(side == Side.NATO ? ChatFormatting.AQUA : ChatFormatting.RED));
        setCustomNameVisible(true);
        setItemSlot(EquipmentSlot.HEAD, new ItemStack(side == Side.NATO ? Items.IRON_HELMET : Items.GOLDEN_HELMET));
        setDropChance(EquipmentSlot.HEAD, 0);
        setDropChance(EquipmentSlot.MAINHAND, 0);
        xpReward = 0;
    }

    @Override protected void registerGoals() { goalSelector.addGoal(0, new FloatGoal(this)); }
    @Override public boolean shouldBeSaved() { return false; }
    @Override public boolean canUsePortal(boolean allowPassengers) { return false; }
    @Override public boolean canJoinPatrol() { return false; }
    @Override public boolean isAlliedTo(Entity other) {
        if (other instanceof Soldier soldier) return soldier.side == side;
        return battle != null && battle.team(other) == side;
    }
    void arm(ItemStack item, boolean gun) {
        setItemSlot(EquipmentSlot.MAINHAND, item);
        rifle = gun;
        retries = 0;
    }

    void order(Vec3 destination, LivingEntity enemy, Weapons weapons) {
        if (distanceToSqr(destination) > 3) getNavigation().moveTo(destination.x, destination.y, destination.z, 1.05);
        else getNavigation().stop();
        setTarget(enemy);
        cooldown -= Battle.STEP;
        if (enemy == null || cooldown > 0) return;
        Vec3 aim = enemy.getBoundingBox().getCenter().subtract(getEyePosition());
        setYRot((float)Math.toDegrees(Math.atan2(-aim.x, aim.z)));
        setYHeadRot(getYRot());
        setXRot((float)-Math.toDegrees(Math.atan2(aim.y, aim.horizontalDistance())));
        cooldown = rifle ? 10 : 25;
        weapons.fire(this, enemy);
    }

    void arrow(LivingEntity enemy) {
        Arrow arrow = new Arrow(level(), this, new ItemStack(Items.ARROW), getMainHandItem());
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED;
        Vec3 aim = enemy.getBoundingBox().getCenter().subtract(arrow.position());
        arrow.shoot(aim.x, aim.y + aim.horizontalDistance() * 0.12, aim.z, 1.9f, 3);
        if (level().addFreshEntity(arrow)) battle.arrows.add(arrow);
        playSound(net.minecraft.sounds.SoundEvents.ARROW_SHOOT, 1f, 1f);
    }
}
