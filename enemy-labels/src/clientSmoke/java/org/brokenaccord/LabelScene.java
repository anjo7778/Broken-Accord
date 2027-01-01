package org.brokenaccord;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import org.brokenaccord.BattleMenu.Role;
import static org.brokenaccord.HostedEnemyLabels.require;

/** One disposable roster pair. Only immutable samples leave the integrated server thread. */
final class LabelScene {
    enum Pose {
        BEFORE(-8), ENTER(-4), COVER(0), HOLD(0), EXIT(4), AFTER(8), COMBAT(8), RETURN(0), FINISH(0);
        final int offset;
        Pose(int offset) { this.offset = offset; }
    }
    record Actor(UUID uuid, int id, Role side, Vec3 feet) {}
    record Sample(long match, int tick, String dimension, int life, Pose pose, Actor viewer,
                  Actor opponent, Actor friend, Actor control, List<BlockPos> wall) {
        List<Actor> actors() { return List.of(opponent, friend, control); }
    }

    private final MinecraftServer server;
    private final UUID owner;
    private final Role role;
    private final boolean watcher;
    private final List<BlockPos> placed = new ArrayList<>();
    private List<BlockPos> wall;
    private Battle battle;
    private long match;
    private ServerPlayer original, replacement;
    private Soldier opponent, friend;
    private Pillager control;
    private Direction forward, right;
    private BlockPos origin;
    private Pose current;
    private boolean killed, retired;
    private int originalCooldown, friendlyCooldown;

    LabelScene(MinecraftServer server, UUID owner, Role role) {
        this.server = server;
        this.owner = owner;
        this.role = role;
        watcher = role == Role.SPECTATE;
    }

    private ServerPlayer player() {
        require(server.isSameThread() && !server.isPublished() && server.isSingleplayer()
                && server.getPlayerCount() == 1 && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName()), "isolation lost");
        var p = server.getPlayerList().getPlayer(owner);
        require(p != null && server.isSingleplayerOwner(p.getGameProfile()) && p.level() == server.overworld()
                && p.connection != null && p.connection.player == p, "owner disconnected");
        return p;
    }

    private void validateRole(ServerPlayer p) {
        var side = battle.team(p);
        require(watcher ? side == null && battle.watchers.contains(owner) && p.isSpectator()
                : side != null && side.name().equals(role.name()) && !battle.watchers.contains(owner)
                && p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "server role");
    }

    private Vec3 feet(int lateral, int depth) {
        return Vec3.atBottomCenterOf(origin.relative(forward, depth).relative(right, lateral));
    }

    private void clearSpace(Vec3 point) {
        var level = battle.level;
        var pos = BlockPos.containing(point);
        var box = new AABB(pos).expandTowards(0, 1, 0);
        require(level.hasChunkAt(pos) && level.getWorldBorder().isWithinBounds(pos)
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
                && !level.getBlockCollisions(null, box).iterator().hasNext()
                && level.getEntitiesOfClass(LivingEntity.class, box,
                        e -> e.isAlive() && e != original && e != friend && e != opponent).isEmpty(),
                "occupied staging position " + pos);
    }

    private void prepare(ServerPlayer p) {
        var counters = battle.profileCounters();
        match = counters.get("matchId");
        require(battle.round.sectors == 2 && battle.round.index() == 0 && battle.spawns == 2
                && counters.get("botsPerSide") == 1L && battle.natoDeployed == 1 && battle.edcDeployed == 1
                && battle.weapons.shots == 0 && battle.ordersIssued >= 2 && match == 1
                && BrokenAccord.lastRound(server.overworld()).isEmpty(), "fresh 1v1");
        original = p;
        var level = battle.level;
        var front = battle.front();
        var pair = level.getEntitiesOfClass(Soldier.class, new AABB(front.center()).inflate(32),
                s -> s.battle == battle && s.isAlive());
        require(pair.size() == 2, "live pair");
        for (var s : pair) {
            require(s.rifle && !s.isNoAi() && s.isCustomNameVisible(), "roster rifle");
            if (s.side == (role == Role.EDC ? Side.NATO : Side.EDC)) opponent = s;
            else friend = s;
        }
        require(opponent != null && friend != null, "missing side");
        originalCooldown = opponent.cooldown;
        friendlyCooldown = friend.cooldown;
        forward = role == Role.EDC ? front.forward().getOpposite() : front.forward();
        right = forward.getClockWise();
        // Align the wall with the real first replacement candidate. Never move the new body
        // until the client has recorded the covered return and a current HUD on that body.
        require(front.radius() == 6, "unexpected front");
        origin = front.center().relative(forward, -13);
        for (int x : new int[]{-8, -4, 0, 4, 8}) clearSpace(feet(x, 0));
        for (int x : new int[]{-3, 0, 3}) clearSpace(feet(x, 12));
        // Park the friendly outside the shooter's normal range during the real death only.
        if (!watcher) clearSpace(feet(-33, 12));
        List<BlockPos> cells = new ArrayList<>();
        for (int x = -2; x <= 2; x++) for (int y = 0; y < 5; y++) {
            var cell = origin.relative(forward, 5).relative(right, x).above(y);
            require(level.hasChunkAt(cell) && level.getWorldBorder().isWithinBounds(cell)
                    && !level.isOutsideBuildHeight(cell) && level.getBlockState(cell).is(Blocks.AIR)
                    && level.getEntities(null, new AABB(cell)).isEmpty(), "wall not empty " + cell);
            cells.add(cell);
        }
        wall = List.copyOf(cells);
        for (var cell : wall) {
            require(level.setBlock(cell, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL), "stone placement");
            placed.add(cell);
        }
        control = EntityType.PILLAGER.create(level);
        require(control != null && opponent.getCustomName() != null, "control creation");
        control.setCustomName(opponent.getCustomName());
        control.setCustomNameVisible(true);
        control.setNoAi(true);
        control.setPersistenceRequired();
        move(control, feet(3, 12));
        require(level.addFreshEntity(control) && battle.team(control) == null, "control registration");
        BrokenAccord.LOG.info("BA_CLIENT LABELS SETUP role={} match={} wall={} forward={} origin={} staged=true bots=1",
                role, match, wall.size(), forward, origin);
    }

    private void move(Pillager actor, Vec3 pos) {
        actor.getNavigation().stop();
        actor.setDeltaMovement(Vec3.ZERO);
        actor.moveTo(pos.x, pos.y, pos.z, forward.getOpposite().toYRot(), 0);
    }

    private Actor sample(Pillager actor) {
        require(actor.isAlive() && !actor.isRemoved() && actor.level() == battle.level
                && battle.level.getEntity(actor.getId()) == actor && battle.level.getEntity(actor.getUUID()) == actor,
                "stale actor " + actor.getUUID());
        var side = battle.team(actor);
        require(actor == control ? side == null : side == ((Soldier) actor).side, "team changed");
        return new Actor(actor.getUUID(), actor.getId(), side == null ? Role.NONE : Role.valueOf(side.name()), actor.position());
    }

    Sample observe(Pose requested) {
        require(server.isSameThread(), "server thread");
        if (retired) return null;
        if (battle == null) {
            if (BrokenAccord.battle == null) return null;
            battle = BrokenAccord.battle;
        }
        require(battle == BrokenAccord.battle && !battle.closed && battle.round.index() == 0 && battle.level == server.overworld()
                && battle.deaths == 0 && battle.spawns <= 2 && battle.weapons.fallbacks == 0
                && battle.weapons.arrows == 0 && battle.targeting.failures == 0, "changed battle");
        var p = player();
        if (battle.spawns == 0) return null;
        validateRole(p);
        if (original == null) prepare(p);
        opponent.getNavigation().stop();
        friend.getNavigation().stop();
        friend.cooldown = Integer.MAX_VALUE;
        if (requested != Pose.COMBAT || killed) opponent.cooldown = Integer.MAX_VALUE;
        if (requested == Pose.FINISH) {
            require(current == Pose.AFTER && (watcher || replacement != null), "early finish");
            return null;
        }
        if (killed && current == Pose.COMBAT && friend.distanceToSqr(feet(-3, 12)) > 1)
            move(friend, feet(-3, 12));
        if (killed && replacement == null) return null;
        require(p == (replacement == null ? original : replacement) && p.isAlive(), "wrong live body");
        if (replacement != null && current == Pose.COMBAT) {
            if (battle.rifleman.arriving(owner) || battle.lastReplacement() == null) return null;
            var choice = battle.lastReplacement().selected();
            require(choice != null && choice.occluded() == 1 && choice.risk() == 0 && !battle.rifleman.pending(owner)
                    && choice.position().distanceToSqr(feet(0, 0)) < .01 && p.position().distanceToSqr(choice.position()) < 0.04
                    && battle.playerCombatDeaths == 1 && battle.playerDeaths == 1, "automatic replacement");
            // Preserve the actual deployment view until the client has captured it.
            current = Pose.RETURN;
            BrokenAccord.LOG.info("BA_CLIENT LABELS REJOIN role={} tick={} uuid={} id={} pos={} sameOwner=true newBody=true choice={}",
                    role, server.getTickCount(), owner, p.getId(), p.position(), choice);
        }
        if (current == Pose.RETURN && requested == Pose.COMBAT) requested = Pose.RETURN;
        if (current != requested) {
            if (requested == Pose.BEFORE) {
                move(opponent, feet(0, 12));
                move(friend, feet(-3, 12));
            }
            if (requested == Pose.COMBAT) {
                require(current == Pose.AFTER && !watcher && !killed, "unexpected combat");
                move(friend, feet(-33, 12));
                opponent.cooldown = 0;
            } else if (requested != Pose.HOLD) {
                var goal = feet(requested.offset, 0);
                p.teleportTo(battle.level, goal.x, goal.y, goal.z, forward.toYRot(), 0);
            }
            current = requested;
            BrokenAccord.LOG.info("BA_CLIENT LABELS STAGE role={} tick={} pose={} viewer={} feet={} life={}",
                    role, server.getTickCount(), current, owner, p.position(), replacement == null ? 1 : 2);
        }
        if (current == Pose.COMBAT) return null;
        require(!battle.rifleman.arriving(owner) && opponent.position().distanceToSqr(feet(0, 12)) < .04
                && control.position().distanceToSqr(feet(3, 12)) < .04, "subject moved");
        require(p.position().distanceToSqr(feet(current.offset, 0)) < .04
                && friend.position().distanceToSqr(feet(-3, 12)) < .04, "staging drift");
        return new Sample(match, server.getTickCount(), battle.level.dimension().location().toString(),
                replacement == null ? 1 : 2, current, new Actor(owner, p.getId(), role, p.position()),
                sample(opponent), sample(friend), sample(control), wall);
    }

    void death(LivingDeathEvent event) {
        if (event.getEntity() != original || original == null) return;
        var source = event.getSource();
        require(current == Pose.COMBAT && !watcher && !killed && source.getEntity() == opponent
                && source.getDirectEntity() instanceof Projectile bullet && bullet.getOwner() == opponent
                && bullet.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet"), "uncredited death");
        killed = true;
        opponent.cooldown = Integer.MAX_VALUE;
        BrokenAccord.LOG.info("BA_CLIENT LABELS DEATH role={} owner={} shooter={} projectile={} tick={}",
                role, owner, opponent.getUUID(), source.getDirectEntity().getUUID(), server.getTickCount());
    }

    void respawn(ServerPlayer p, boolean end) {
        if (!owner.equals(p.getUUID())) return;
        require(!end && killed && replacement == null && original != p && battle.team(p) == battle.team(original),
                "invalid replacement");
        replacement = p;
    }

    void restore() {
        if (retired || battle == null) return;
        require(server.isSameThread() && battle.level == server.overworld() && !server.isPublished(), "cleanup context");
        if (control != null && !control.isRemoved()) control.discard();
        if (friend != null) friend.cooldown = friendlyCooldown;
        if (opponent != null) opponent.cooldown = originalCooldown;
        for (var cell : placed) {
            require(battle.level.hasChunkAt(cell) && battle.level.getBlockState(cell).is(Blocks.STONE)
                    && battle.level.setBlock(cell, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL)
                    && battle.level.getBlockState(cell).is(Blocks.AIR), "wall cleanup " + cell);
        }
        retired = true;
        BrokenAccord.LOG.info("BA_CLIENT LABELS RESTORE role={} cells={} controlRemoved={}", role, placed.size(),
                control == null || control.isRemoved());
    }

    void verify() {
        require(server.isSameThread() && retired && placed.size() == 25 && control.isRemoved()
                && BrokenAccord.profileCounters(server.overworld()).isEmpty() && battle.closed
                && opponent.isRemoved() && friend.isRemoved(), "incomplete cleanup");
        var summary = BrokenAccord.lastRound(server.overworld()).orElseThrow();
        require(summary.matchId() == match && summary.winner() == Role.NONE
                && summary.natoDeployed() == 1 && summary.edcDeployed() == 1
                && summary.playerDeaths() == (watcher ? 0 : 1) && summary.playerCombatDeaths() == summary.playerDeaths()
                && summary.remainingSoldiers() == 0 && summary.remainingArrows() == 0 && summary.arrowsFired() == 0
                && summary.soldierFallbacks() == 0 && summary.targetingFailures() == 0
                && (watcher ? summary.rifleShots() == 0 : summary.rifleShots() > 0), "round summary");
        var area = new AABB(origin).inflate(45, 8, 45);
        require(battle.level.getEntitiesOfClass(Soldier.class, area, bot -> bot.battle == battle).isEmpty()
                && battle.level.getEntitiesOfClass(Projectile.class, area,
                shot -> shot.getOwner() == opponent || shot.getOwner() == friend).isEmpty(), "residual soldier or shot");
        BrokenAccord.LOG.info("BA_CLIENT LABELS SUMMARY role={} {}", role, summary);
    }
}
