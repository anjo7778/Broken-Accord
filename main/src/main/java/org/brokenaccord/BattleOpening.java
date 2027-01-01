package org.brokenaccord;

import java.lang.reflect.Method;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Optional handshake for the hosted spectator-8 trial only. No provider types in Main's signatures. */
final class BattleOpening implements AutoCloseable {
    private final UUID viewer;
    private final Sector first;
    private final AutoCloseable session;
    private final Method abort, terrain, deployed, view, release;
    private boolean waiting;

    static BattleOpening begin(ServerPlayer player, int bots, int tickets, int seconds,
                               java.util.List<Sector> route) throws ReflectiveOperationException {
        String arm = System.getenv("BA_PRESENTATION_ARM");
        if (arm == null || !"true".equals(System.getenv("GITHUB_ACTIONS"))
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !"Linux".equals(System.getenv("RUNNER_OS"))
                || !"spectator-8".equals(System.getenv("BA_PROFILE_DRIVE"))
                || !"60".equals(System.getenv("BA_PROFILE_SECONDS"))
                || Boolean.getBoolean("brokenaccord.clientSmoke")) return null;
        var level = player.serverLevel();
        var server = level.getServer();
        if (!server.isSameThread() || !server.isSingleplayer() || server.isPublished()
                || server.getPlayerCount() != 1 || server.overworld() != level
                || !server.isSingleplayerOwner(player.getGameProfile()) || !player.isSpectator()
                || level.getSeed() != 21010074L || !"BA-spectator-diagnostic".equals(server.getWorldData().getLevelName())
                || bots != 8 || tickets != 250 || seconds != 300 || route.size() != 12
                || !Boolean.getBoolean("brokenaccord.activity"))
            throw new IllegalStateException("Expected the private spectator-8 trial");
        boolean staged = switch (arm) {
            case "loading", "combined" -> true;
            case "control", "audio" -> false;
            default -> throw new IllegalArgumentException("Unknown presentation arm");
        };
        boolean audio = "audio".equals(arm) || "combined".equals(arm);
        Class<?> api;
        try {
            api = Class.forName("dev.brokenaccord.performance.BattlePresentation");
        } catch (ClassNotFoundException absent) {
            // Preserve ordinary starts. An opted-in observer will reject a missing provider.
            return null;
        }
        return new BattleOpening(api, player, route.getFirst(), bots * 2, staged, audio);
    }

    private BattleOpening(Class<?> api, ServerPlayer player, Sector sector, int total, boolean staged, boolean audio)
            throws ReflectiveOperationException {
        viewer = player.getUUID();
        first = sector;
        waiting = staged;
        // Resolve the complete contract before asking the provider to own a session.
        var begin = api.getMethod("begin", MinecraftServer.class, int.class, boolean.class, boolean.class);
        abort = api.getMethod("abortRequested");
        terrain = api.getMethod("terrainReady", BlockPos.class);
        deployed = api.getMethod("deployed", int.class);
        view = api.getMethod("waitForView", int.class, UUID.class, int.class, UUID.class);
        release = api.getMethod("release");
        if (begin.getReturnType() != api || !AutoCloseable.class.isAssignableFrom(api)
                || abort.getReturnType() != boolean.class || release.getReturnType() != boolean.class)
            throw new NoSuchMethodException("Incompatible presentation API");
        session = (AutoCloseable) java.util.Objects.requireNonNull(
                begin.invoke(null, player.serverLevel().getServer(), total, staged, audio));
    }

    boolean waiting() { return waiting; }

    boolean valid(Battle battle, UUID following) throws ReflectiveOperationException {
        var server = battle.level.getServer();
        var player = server.getPlayerList().getPlayer(viewer);
        return !(boolean) abort.invoke(session) && server.getPlayerCount() == 1
                && viewer.equals(following) && battle.watchers.contains(viewer) && battle.players.isEmpty()
                && player != null && player.serverLevel() == battle.level && !player.isRemoved()
                && player.isAlive() && player.isSpectator() && player.getCamera() == player
                && battle.front() == first && battle.level.hasChunkAt(first.center());
    }

    void terrainReady() throws ReflectiveOperationException {
        terrain.invoke(session, first.center());
    }

    void awaitView(int total, Soldier nato, Soldier edc) throws ReflectiveOperationException {
        deployed.invoke(session, total);
        view.invoke(session, nato.getId(), nato.getUUID(), edc.getId(), edc.getUUID());
    }

    boolean ready() throws ReflectiveOperationException {
        if (!(boolean) release.invoke(session)) return false;
        waiting = false;
        return true;
    }

    @Override public void close() {
        try {
            session.close();
        } catch (Exception | LinkageError failure) {
            BrokenAccord.LOG.error("Could not detach spectator presentation", failure);
        }
    }
}
