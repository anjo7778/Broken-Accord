package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.brokenaccord.BattleMenu.*;

/** One temporary lane for a real player shot in the disposable Actions world only.
 * Package access lets us instantiate a Soldier in this battle without changing the
 * scored roster. The target receives no orders, health edits or scripted damage.
 */
public final class HostedShotScene {
    private final MinecraftServer server;
    private final UUID owner;
    private final net.minecraft.client.player.LocalPlayer client;
    private final View view;
    private final CompletableFuture<Placement> placement;
    private CompletableFuture<Boolean> settled;
    private CompletableFuture<Void> retiring, closing;

    // Mutable world references stay on the server thread.
    private Battle battle;
    private ServerPlayer player;
    private Vec3 original, originalLook;
    private Soldier target;
    private BlockPos step;
    private BlockState prior;
    private static final BlockState STAND = Blocks.SMOOTH_STONE_SLAB.defaultBlockState();

    private record Placement(UUID uuid, int id, Vec3 feet, Vec3 lane, Vec3 origin) {}

    public HostedShotScene(Minecraft mc, View view) throws IOException {
        require(Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.projectileSmoke")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "Hosted shot fixture only");
        server = mc.getSingleplayerServer();
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        require(mc.player != null && server != null && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-")
                && home.resolve("saves").equals(server.getWorldPath(LevelResource.ROOT).toRealPath().getParent()),
                "Not the disposable client");
        client = mc.player;
        owner = client.getUUID();
        this.view = view;
        placement = server.submit(this::place);
    }

    private void checkOwner() {
        require(server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && server.getPlayerCount() == 1 && player != null && server.getPlayerList().getPlayer(owner) == player
                && server.isSingleplayerOwner(player.getGameProfile()) && player.isAlive()
                && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                && player.level() == server.overworld() && battle != null && battle == BrokenAccord.battle
                && !battle.closed && battle.level == player.level() && battle.team(player) != null
                && view.role().name().equals(battle.team(player).name()), "Lost hosted player or battle");
        var reply = BattleMenu.handle(server, owner, null, Action.READ, null);
        require(reply.accepted() && reply.view().matches(view) && view.stage() == Stage.ACTIVE
                && reply.view().objective().sector() == view.objective().sector(), "Changed deployment");
    }

    private Placement place() {
        battle = BrokenAccord.battle;
        player = server.getPlayerList().getPlayer(owner);
        checkOwner();
        var level = battle.level;
        Vec3 origin = player.position();
        Vec3 look = player.getLookAngle();
        require(Math.abs(look.y) < 0.025, "Expected horizontal deployment view");
        Vec3 forward = new Vec3(look.x, 0, look.z).normalize();
        Vec3 lateral = new Vec3(-forward.z, 0, forward.x);
        step = BlockPos.containing(origin.add(lateral.scale(48)).add(forward.scale(4)));
        Vec3 base = Vec3.atBottomCenterOf(step);
        Vec3 lane = base.subtract(forward.scale(4));
        Vec3 feet = base.add(0, 0.5, 0);
        var floor = BlockPos.containing(lane).below();
        var space = new AABB(base, lane).inflate(1, 0, 1).expandTowards(0, 3, 0);
        require(level.hasChunkAt(step) && level.hasChunkAt(floor) && Math.abs(origin.y - lane.y) < 0.01
                && level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)
                && level.getBlockState(step.below()).isFaceSturdy(level, step.below(), Direction.UP)
                && level.noCollision(space) && level.getEntitiesOfClass(LivingEntity.class, space.inflate(8)).isEmpty()
                && level.getEntitiesOfClass(Projectile.class, space.inflate(8)).isEmpty(), "Blocked or occupied lane");
        for (var pos : BlockPos.betweenClosed(BlockPos.containing(space.minX, space.minY, space.minZ),
                BlockPos.containing(space.maxX, space.maxY, space.maxZ)))
            require(level.isEmptyBlock(pos), "Not a clear flat demo lane");

        // Raise the target by half a block so a level eye ray crosses the torso.
        prior = level.getBlockState(step);
        require(level.setBlockAndUpdate(step, STAND), "Could not place the temporary stand");
        original = origin;
        originalLook = look;
        player.teleportTo(level, lane.x, lane.y, lane.z, player.getYRot(), player.getXRot());
        target = new Soldier(battle, battle.team(player) == Side.NATO ? Side.EDC : Side.NATO);
        target.setNoAi(true);
        target.moveTo(feet.x, feet.y, feet.z, player.getYRot() + 180, 0);
        require(level.addFreshEntity(target) && battle.team(target) != battle.team(player)
                && target.battle == battle && target.getHealth() == target.getMaxHealth(), "Invalid lane target");
        return new Placement(target.getUUID(), target.getId(), feet, lane, origin);
    }

    /** Render thread. Wait for both player teleport and target tracking before arming input. */
    public UUID ready(Minecraft mc) {
        require(mc.getSingleplayerServer() == server && mc.player != null && mc.level != null
                && owner.equals(mc.player.getUUID()) && mc.player.isAlive(), "Lost lane client");
        var p = placement.getNow(null);
        if (p == null) return null;
        var entity = mc.level.getEntity(p.id());
        if (entity == null || mc.player.position().distanceToSqr(p.lane()) > 0.01
                || entity.position().distanceToSqr(p.feet()) > 0.01) return null;
        require(p.uuid().equals(entity.getUUID()), "Lane target ID reused");
        if (settled == null) settled = server.submit(() -> {
            checkOwner();
            if (target.tickCount < 6) return false;
            boolean identity = battle.level.getEntity(p.uuid()) == target;
            double targetError = target.position().distanceToSqr(p.feet());
            double playerError = player.position().distanceToSqr(p.lane());
            boolean sight = player.hasLineOfSight(target);
            var look = player.getLookAngle();
            double dot = originalLook.dot(look);
            var ray = player.getEyePosition().add(look.scale(4));
            boolean torso = target.getBoundingBox().contains(ray);
            BrokenAccord.LOG.info("BA_CLIENT LANE_POSE role={} tick={} age={} identity={} alive={} idle={} targetErrorSq={} playerErrorSq={} sight={} dot={} torso={} stand={}",
                    view.role(), server.getTickCount(), target.tickCount, identity, target.isAlive(),
                    target.getTarget() == null, targetError, playerError, sight, dot, torso,
                    battle.level.getBlockState(step) == STAND);
            BrokenAccord.LOG.info("BA_CLIENT LANE_GEOMETRY original={} lane={} actual={} motion={} intended={} target={} targetMotion={} initialLook={} look={} ray={} bounds={}",
                    p.origin(), p.lane(), player.position(), player.getDeltaMovement(), p.feet(), target.position(),
                    target.getDeltaMovement(), originalLook, look, ray, target.getBoundingBox());
            require(identity && target.isAlive() && targetError < 0.001 && target.getTarget() == null
                    && playerError < 0.001 && sight && dot > 0.99999 && torso,
                    "Target or player pose changed");
            return true;
        });
        if (!settled.isDone()) return null;
        if (settled.join()) return p.uuid();
        settled = null;
        return null;
    }

    /** Render thread only. Compare against immutable positions published by the placement task. */
    public boolean sameClient(Minecraft mc) {
        return mc.getSingleplayerServer() == server && mc.level != null && mc.player == client
                && owner.equals(client.getUUID()) && client.isAlive() && client.getHealth() > 0;
    }

    public double offset(Minecraft mc, boolean returning) {
        require(sameClient(mc), "Changed or dead client during pause");
        var points = placement.getNow(null);
        require(points != null, "Missing placement");
        return client.position().distanceTo(returning ? points.origin() : points.lane());
    }

    /** Called on normal exit and on failure, including partial placement. Queue after setup. */
    public CompletableFuture<Void> closeAsync() {
        if (closing == null) closing = server.submit(this::restore);
        return closing;
    }

    /** Retire the target before reload input. Keep the character clear of combat until done. */
    public CompletableFuture<Void> retireTargetAsync() {
        if (retiring == null) retiring = server.submit(this::retireTarget);
        return retiring;
    }

    private void retireTarget() {
        if (target != null && !target.isRemoved()) target.discard();
        if (prior != null && battle.level.getBlockState(step) == STAND)
            battle.level.setBlockAndUpdate(step, prior);
        require((target == null || target.isRemoved()) && (prior == null || battle.level.getBlockState(step) == prior),
                "Failed to retire lane");
    }

    private void restore() {
        try {
            retireTarget();
        } finally {
            if (original != null) {
                require(server.getPlayerList().getPlayer(owner) == player && player.isAlive()
                        && player.level() == battle.level, "Player changed before restoration");
                player.teleportTo(battle.level, original.x, original.y, original.z, player.getYRot(), player.getXRot());
                require(player.position().distanceToSqr(original) < 0.001 && player.isAlive()
                        && player.connection != null && player.connection.player == player, "Failed to restore player");
                com.mojang.logging.LogUtils.getLogger().info(
                        "BA_CLIENT LANE serverReturn role={} tick={} health={} samePlayer=true deaths={}",
                        view.role(), server.getTickCount(), player.getHealth(), battle.playerDeaths);
            }
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("Shot scene: " + reason);
    }
}
