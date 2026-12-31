package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu.Role;

/** Observe a real menu deployment. No entity orders, movement overrides or scripted damage. */
public final class HostedDeployment {
    public static final BattleMenu.Settings CAPACITY = new BattleMenu.Settings(256, 1000, 120);
    private final HostedCapacity capacity;
    private final HostedCapacityPhases phases;
    private final HostedSquadDeployment squad;
    private volatile boolean hud;
    public static final BattleMenu.Settings SETTINGS = new BattleMenu.Settings(8, 30, 35);
    private final MinecraftServer server;
    private final UUID owner;
    private volatile RuntimeException failure;
    private volatile Role winner;
    private boolean registered;
    private Object respawning;
    private int returns;

    // Integrated server thread only.
    private Battle battle;
    private int present;

    public HostedDeployment(Minecraft mc, boolean large) throws IOException {
        capacity = large ? new HostedCapacity() : null;
        phases = large && System.getenv("BA_CAPACITY_SEARCH") != null ? new HostedCapacityPhases() : null;
        squad = large ? null : new HostedSquadDeployment();
        server = mc.getSingleplayerServer();
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        check(server != null && mc.player != null && !mc.player.isSpectator() && !mc.player.isCreative()
                && Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.squadOrders") == !large
                && (large || Boolean.getBoolean("brokenaccord.expectCompat")) && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "Linux".equals(System.getenv("RUNNER_OS")) && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE")) && "true".equals(System.getenv(large ? "BA_CAPACITY" : "BA_SQUAD_DEPLOY"))
                && System.getenv(large ? "BA_SQUAD_DEPLOY" : "BA_CAPACITY") == null
                && "false".equals(System.getenv("BA_RAGDOLL_CONTROL")) && "false".equals(System.getenv("BA_LATE_OBSERVATION"))
                && System.getenv("BA_RAGDOLL_COMBAT") == null && System.getenv("BA_CROSSING") == null
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && mc.gameDirectory.toPath().toRealPath().equals(home)
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo")),
                "isolation");
        owner = mc.player.getUUID();
        NeoForge.EVENT_BUS.register(this);
        registered = true;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void levelStart(LevelTickEvent.Pre event) {
        if (phases != null && server.isSameThread() && event.getLevel() == server.overworld())
            phases.levelStart(server.getTickCount());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void levelEnd(LevelTickEvent.Post event) {
        if (phases != null && server.isSameThread() && event.getLevel() == server.overworld())
            phases.levelEnd(server.getTickCount());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void before(ServerTickEvent.Post event) {
        if (phases != null && event.getServer() == server) phases.postStart();
        if (event.getServer() != server || failure != null || winner != null) return;
        try {
            var current = BrokenAccord.battle;
            if (current == null && battle == null) return;
            check(server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                    && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                    && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource
                    && current != null && current.level == server.overworld(), "world");
            var player = server.getPlayerList().getPlayer(owner);
            check(player != null && server.getPlayerCount() == 1 && player.level() == current.level
                    && server.isSingleplayerOwner(player.getGameProfile())
                    && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL && current.team(player) == Side.NATO,
                    "NATO owner");
            if (battle == null) {
                battle = current;
                if (capacity != null) capacity.start(current, player);
                else squad.start(current);
            }
            check(current == battle && !battle.closed && battle.weapons.fallbacks == 0
                    && battle.targeting.failures == 0, "battle changed");
            if (player.isAlive()) present++;
        } catch (RuntimeException error) { failure = error; }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void after(ServerTickEvent.Post event) {
        if (event.getServer() != server || failure != null || winner != null || battle == null) return;
        try {
            if (capacity != null) {
                if (phases != null) phases.postEnd(battle, server.getTickCount());
                if (capacity.observe(battle, server.getPlayerList().getPlayer(owner), hud)) winner = Role.NONE;
            } else if (battle.closed) winner = squad.finish(battle, present);
        } catch (RuntimeException error) { failure = error; }
    }

    public void sawHud() { hud = true; }

    public Role tick(Minecraft mc) {
        if (failure != null) throw failure;
        check(mc.getSingleplayerServer() == server && mc.player != null && owner.equals(mc.player.getUUID()), "owner");
        if (mc.screen instanceof DeathScreen screen && mc.player.isDeadOrDying() && mc.player != respawning
                && mc.getOverlay() == null) {
            String label = Component.translatable("deathScreen.respawn").getString();
            for (var child : screen.children()) {
                if (child instanceof AbstractButton button && button.active && button.visible
                        && label.equals(button.getMessage().getString())) {
                    respawning = mc.player;
                    check(screen.mouseClicked(button.getX() + button.getWidth() / 2.0,
                            button.getY() + button.getHeight() / 2.0, 0), "respawn button");
                    returns++;
                    break;
                }
            }
        }
        return winner;
    }

    public void close() {
        if (registered) NeoForge.EVENT_BUS.unregister(this);
        registered = false;
    }

    public int respawns() { return returns; }

    public CompletableFuture<Void> abort() {
        close();
        return server.submit(() -> {
            if (battle != null && BrokenAccord.battle == battle && !battle.closed) {
                var player = server.getPlayerList().getPlayer(owner);
                if (player != null && server.isSingleplayer() && !server.isPublished()
                        && server.isSingleplayerOwner(player.getGameProfile())) {
                    battle.close("Hosted deployment aborted");
                }
            }
        });
    }

    static void check(boolean valid, String label) {
        if (!valid) throw new IllegalStateException("Hosted deployment failed at " + label);
    }
}
