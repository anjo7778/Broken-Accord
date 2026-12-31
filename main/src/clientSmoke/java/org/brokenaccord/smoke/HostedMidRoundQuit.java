package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;

/** Only the disposable development client. No reset, cleanup command or end action between saves. */
final class HostedMidRoundQuit {
    private static final String KEY = "brokenaccord_quit_probe";
    private static final Settings WORKLOAD = new Settings(4, 31, 120);
    private final String marker = UUID.randomUUID().toString();
    private final Set<UUID> actors = new HashSet<>();
    private final Set<BlockPos> locations = new HashSet<>();
    private final Path save;
    private final UUID owner;
    private final Point start;
    private final long expectedMatch;
    private final boolean mods;
    private MinecraftServer server;
    private CompletableFuture<Boolean> pending;
    private boolean deployed;
    private volatile boolean cancelled;
    private long clearSince = -1;

    HostedMidRoundQuit(Path save, UUID owner, Point start, long previousMatch, boolean mods) {
        this.save = save;
        this.owner = owner;
        this.start = start;
        this.expectedMatch = previousMatch + 1;
        this.mods = mods;
    }

    void reopen(Minecraft mc, MinecraftServer previous) throws IOException {
        Path root = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        check("github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && root.equals(mc.gameDirectory.toPath().toRealPath())
                && root.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && root.getFileName().toString().startsWith("ba-client-")
                && save.equals(root.resolve("saves/Broken Accord Demo"))
                && save.toRealPath().equals(save)
                && Files.isRegularFile(save.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS), "demo");
        check(previous.isStopped() && mc.level == null && mc.player == null
                && mc.getSingleplayerServer() == null && pending == null, "detach");
        server = null;
        mc.createWorldOpenFlows().openWorld(save.getFileName().toString(), () -> cancelled = true);
    }

    boolean loaded(Minecraft mc, MinecraftServer previous) throws IOException {
        check(!cancelled, "reopen_cancelled");
        var current = mc.getSingleplayerServer();
        if (current == null || mc.level == null || mc.player == null || mc.screen != null
                || mc.getOverlay() != null || mc.isPaused() || current.isPaused()) return false;
        check(current != previous && previous.isStopped() && owner.equals(mc.player.getUUID())
                && current.getWorldPath(LevelResource.ROOT).toRealPath().equals(save), "reopen_identity");
        server = current;
        return true;
    }

    // At most one server request is pending. Never wait for a tick on the render thread.
    boolean poll(Supplier<Boolean> task) {
        if (pending == null) pending = server.submit(task);
        Boolean ready = pending.getNow(null);
        if (ready == null) return false;
        pending = null;
        return ready;
    }

    private ServerPlayer player() {
        var p = server.getPlayerList().getPlayer(owner);
        check(server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                && server.getPlayerCount() == 1 && p != null && server.isSingleplayerOwner(p.getGameProfile())
                && p.level() == server.overworld() && p.isAlive(), "owner");
        return p;
    }

    private View view() {
        var reply = BattleMenu.handle(server, owner, null, Action.READ, null);
        check(reply.accepted(), "read");
        return reply.view();
    }

    private void idle(ServerPlayer p) {
        var state = view();
        var first = state.route().getFirst();
        check(state.stage() == Stage.SETUP && state.role() == Role.NONE && state.result() == null
                && state.objective() == null && state.settings().equals(Settings.DEFAULT)
                && !state.allows(Action.END) && !state.allows(Action.SUPPLY)
                && BrokenAccord.lastRound(server.overworld()).isEmpty()
                && BrokenAccord.profileCounters(server.overworld()).isEmpty()
                && state.route().size() == 2 && p.blockPosition().equals(new BlockPos(first.x(), first.y(), first.z())),
                "stale_setup");
    }

    boolean readyToPause() {
        var p = player();
        var level = server.overworld();
        if (!deployed) {
            idle(p);
            check(p.isSpectator(), "prior_camera");
            p.setGameMode(GameType.SURVIVAL);
            new HostedDeployment(server, p, WORKLOAD).enter(start, mods);
            p.getPersistentData().putString(KEY, marker);
            deployed = true;
            LogUtils.getLogger().info("BA_CLIENT MIDROUND begin match={} role=NATO botsPerSide=4 tickets=31", expectedMatch);
        }
        var counts = BrokenAccord.profileCounters(level);
        check(counts.getOrDefault("matchId", -1L) == expectedMatch && counts.get("battleTick") < 150, "live_match");
        if (counts.get("battleTick") < 20) return false;
        if (mods) return true;
        for (var e : level.getAllEntities())
            if (e instanceof Arrow arrow && arrow.isAlive() && arrow.getOwner() instanceof Pillager) return true;
        return false;
    }

    boolean rememberPaused() {
        var p = player();
        var level = server.overworld();
        var state = view();
        var counts = BrokenAccord.profileCounters(level);
        check(state.stage() == Stage.ACTIVE && state.role() == Role.NATO && state.objective() != null
                && state.settings().equals(WORKLOAD) && !p.isSpectator()
                && counts.getOrDefault("matchId", -1L) == expectedMatch && counts.get("orders") > 0, "paused");
        int allies = 0, enemies = 0, arrows = 0;
        for (var e : level.getAllEntities()) {
            if (!e.isAlive()) continue;
            if (e instanceof Pillager) {
                String team = e.getName().getString();
                if (team.equals("NATO")) allies++;
                else if (team.equals("EDC")) enemies++;
                else continue;
            } else if (e instanceof Arrow arrow && arrow.getOwner() instanceof Pillager) arrows++;
            else continue;
            actors.add(e.getUUID());
            locations.add(e.blockPosition());
        }
        LogUtils.getLogger().info("BA_CLIENT MIDROUND paused tick={} allies={} enemies={} soldierArrows={}",
                counts.get("battleTick"), allies, enemies, arrows);
        check(allies > 0 && enemies > 0 && counts.get("liveSoldiers") == allies + enemies
                && (mods ? arrows == 0 : arrows > 0), "paused_roster");
        return true;
    }

    boolean cleanAfterReopen() {
        var p = player();
        var level = server.overworld();
        check(marker.equals(p.getPersistentData().getString(KEY))
                && p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL && !actors.isEmpty(), "saved_owner");
        idle(p);
        for (var e : level.getAllEntities()) {
            check(!actors.contains(e.getUUID()), "saved_actor");
            check(!(e instanceof Pillager && e.hasCustomName()
                    && Set.of("NATO", "EDC").contains(e.getName().getString())), "saved_soldier");
        }
        // Give entity sections time to load. Do not force chunks or accept an empty unloaded arena.
        if (!locations.stream().allMatch(pos -> level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null
                && level.areEntitiesLoaded(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4)))) {
            clearSince = -1;
            return false;
        }
        long now = level.getGameTime();
        if (clearSince < 0) clearSince = now;
        return now - clearSince >= 40;
    }

    boolean startWalk() {
        var p = player();
        idle(p);
        check(clearSince >= 0 && marker.equals(p.getPersistentData().getString(KEY))
                && p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "walk_identity");
        return HostedAdvance.begin(p, start, expectedMatch + 1);
    }

    boolean finishedWalk() {
        return HostedAdvance.finished(player().serverLevel(), expectedMatch + 1);
    }

    private static void check(boolean ok, String detail) {
        if (!ok) throw new IllegalStateException("Mid-round quit check failed at " + detail);
    }
}
