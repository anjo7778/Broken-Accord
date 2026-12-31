package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.FileUtil;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;

/** Identity issued before vanilla world creation. Opening a save by name can never grant a quick session. */
public final class QuickPlaySession {
    private final QuickPlayMaps map;
    private final Path directory;
    private final long seed;
    private boolean consumed;

    private QuickPlaySession(QuickPlayMaps map, Path directory, long seed) {
        this.map = map;
        this.directory = directory;
        this.seed = seed;
    }

    public static QuickPlaySession prepare(QuickPlayMaps map, Path saves, long seed) throws IOException {
        Path base = saves.toRealPath();
        String folder = FileUtil.findAvailableName(base, "Broken Accord - " + map.title(), "");
        Path directory = base.resolve(folder).normalize();
        if (!base.equals(directory.getParent()) || !Files.notExists(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Quick Play requires an unused folder directly under saves");
        return new QuickPlaySession(map, directory, seed);
    }

    public String folder() { return directory.getFileName().toString(); }
    public long seed() { return seed; }
    public QuickPlayMaps map() { return map; }

    public boolean unused() { return Files.notExists(directory, LinkOption.NOFOLLOW_LINKS); }

    /** Called once on the new integrated server, before any deployment or battle command. */
    public boolean bind(MinecraftServer server, UUID owner) {
        if (!server.isSameThread()) throw new IllegalStateException("Quick Play requires the server thread");
        if (consumed) return false;
        consumed = true;
        if (!server.isRunning() || !server.isSingleplayer() || server.isPublished() || server.getPlayerCount() != 1)
            return false;
        var player = server.getPlayerList().getPlayer(owner);
        var level = server.overworld();
        if (player == null || !player.isAlive() || !server.isSingleplayerOwner(player.getGameProfile())
                || player.level() != level || player.gameMode.getGameModeForPlayer() != GameType.SURVIVAL
                || !server.getWorldData().getLevelName().equals(folder()) || level.getSeed() != seed
                || map != QuickPlayMaps.FLAT || !(level.getChunkSource().getGenerator() instanceof FlatLevelSource))
            return false;
        try {
            if (!directory.equals(server.getWorldPath(LevelResource.ROOT).toRealPath())) return false;
        } catch (IOException error) {
            return false;
        }
        return BrokenAccord.menu().bindQuick(player, map);
    }
}
