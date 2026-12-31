package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;

/** A lateral obstacle only in the fresh GitHub-hosted pacing demo. No battle or actor edits. */
final class HostedPacingCamp {
    private static final String MODE = System.getenv("BA_PACING_CASE");
    private static CompletableFuture<HostedPacingCamp> setup;
    private final MinecraftServer server;
    private final UUID owner;
    private final Role role;
    private final List<Point> route;
    private final List<BlockPos> cells = new ArrayList<>(35);
    private int written;
    private boolean finished;

    static boolean ready(Minecraft mc, Role role, View view) throws IOException {
        if (MODE == null) return true;
        var server = mc.getSingleplayerServer();
        require(("OPEN".equals(MODE) || "COVER".equals(MODE)) && role.name().equals(System.getenv("BA_PLAYER_PACING"))
                && (role == Role.NATO || role == Role.EDC) && Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.expectCompat") && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && "true".equals(System.getenv("GITHUB_ACTIONS")) && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")) && "anjo7778/Broken-Accord".equals(System.getenv("GITHUB_REPOSITORY"))
                && mc.isSameThread() && mc.player != null && mc.isPaused() && server != null && server.isPaused(),
                "context");
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        require(home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-"), "home");
        UUID id = mc.player.getUUID();
        if (setup == null) {
            setup = server.submit(() -> new HostedPacingCamp(server, id, role, view.route(), home));
            return false;
        }
        if (!setup.isDone()) return false;
        var camp = setup.join();
        require(camp.server == server && camp.owner.equals(id) && camp.role == role && camp.route.equals(view.route())
                && !camp.finished, "changed demo");
        return true;
    }

    private HostedPacingCamp(MinecraftServer server, UUID owner, Role role, List<Point> route, Path home) {
        this.server = server;
        this.owner = owner;
        this.role = role;
        this.route = List.copyOf(route);
        var level = server.overworld();
        try {
            require(server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo")),
                    "private world");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        require(server.isSameThread() && server.isPaused() && server.isSingleplayer() && !server.isPublished()
                && server.getPlayerCount() == 1 && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && level.getChunkSource().getGenerator() instanceof FlatLevelSource
                && BrokenAccord.profileCounters(level).isEmpty() && BrokenAccord.lastRound(level).isEmpty(), "fresh setup");
        var player = server.getPlayerList().getPlayer(owner);
        require(player != null && player.level() == level && server.isSingleplayerOwner(player.getGameProfile())
                && player.isAlive() && !player.isCreative() && !player.isSpectator(), "owner");
        checkRoute();
        var front = route.getFirst();
        var forward = Direction.byName(front.facing());
        require(forward != null && forward.getAxis().isHorizontal() && front.radius() == 6, "front");
        var anchor = new BlockPos(front.x(), front.y(), front.z())
                .relative(forward, role == Role.NATO ? -front.radius() : front.radius());
        for (int side = 0; side <= 7; side++) {
            var floor = anchor.relative(forward.getClockWise(), side);
            require(level.hasChunkAt(floor) && level.getWorldBorder().isWithinBounds(floor)
                    && level.getBlockState(floor.below()).isFaceSturdy(level, floor.below(), Direction.UP), "floor");
            for (int h = 0; h < 5; h++) {
                var pos = floor.above(h);
                require(!level.isOutsideBuildHeight(pos) && level.getBlockState(pos).is(Blocks.AIR)
                        && level.getEntitiesOfClass(LivingEntity.class, new AABB(pos), LivingEntity::isAlive).isEmpty(),
                        "occupied fixture");
                if (side != 0) cells.add(pos);
            }
        }
        if ("COVER".equals(MODE)) {
            for (var pos : cells) {
                require(level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL), "placement");
                written++;
            }
        }
        checkRoute();
        LogUtils.getLogger().info("BA_CLIENT PACING_FIXTURE READY role={} case={} blocks={} depth={} lateral=1,7 height=0,4 centralOpen=true",
                role, MODE, written, role == Role.NATO ? -front.radius() : front.radius());
    }

    private void checkRoute() {
        var reply = BattleMenu.handle(server, owner, null, Action.READ, null);
        require(reply.accepted() && reply.view().stage() == Stage.SETUP && reply.view().role() == Role.NONE
                && reply.view().settings().equals(new Settings(8, 30, 120)) && reply.view().ragdoll()
                && "M4A1 / bow fallback".equals(reply.view().natoWeapon())
                && "AK-47 / bow fallback".equals(reply.view().edcWeapon())
                && route.size() == 2 && route.equals(reply.view().route()), "route");
    }

    static void finish(MinecraftServer server) {
        if (MODE == null) return;
        require(server.isSameThread() && setup != null && setup.isDone(), "teardown");
        var camp = setup.join();
        var level = server.overworld();
        require(camp.server == server && !camp.finished && !server.isPublished()
                && BrokenAccord.profileCounters(level).isEmpty()
                && BrokenAccord.lastRound(level).orElseThrow().matchId() == 1, "summary");
        for (var pos : camp.cells) {
            require(level.hasChunkAt(pos), "unloaded fixture");
            if (camp.written != 0) {
                require(level.getBlockState(pos).is(Blocks.STONE)
                        && level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL), "changed wall");
            }
            require(level.getBlockState(pos).is(Blocks.AIR), "uncleared fixture");
        }
        camp.finished = true;
        LogUtils.getLogger().info("BA_CLIENT PACING_FIXTURE CLOSED role={} case={} restored={} clear=true",
                camp.role, MODE, camp.written);
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException("Pacing fixture " + reason);
    }
}
