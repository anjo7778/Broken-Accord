package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;
import static org.brokenaccord.HostedDeployment.check;

/** Observe the real spectator HUD and result, with only the isolated fixture staging soldiers. */
public final class HostedDeadline {
    public static final BattleMenu.Settings SETTINGS = new BattleMenu.Settings(3, 30, 10);
    private final MinecraftServer server;
    private final UUID owner;
    private final java.util.List<BattleMenu.Point> route;
    private final int slots;
    private final Supplier<View> shown;
    private volatile Throwable failed;
    private volatile Timing timing;

    private record Timing(int arm, long match, int tick, long first, long transfer, long last, long result) {}
    // Server thread. No entity escapes to the render thread.
    private Battle battle;
    private BooleanSupplier monitor;
    private int completed;
    // Render thread.
    private int images;
    private UUID revision;

    public HostedDeadline(Minecraft mc, View initial, Supplier<View> shown) throws IOException {
        this.shown = shown;
        server = mc.getSingleplayerServer();
        check(Boolean.getBoolean("brokenaccord.sectorDeadline") && Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.expectCompat") && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE")) && "client".equals(System.getenv("BA_DEADLINE_MODE"))
                && mc.player != null && mc.player.isSpectator() && server != null && server.isSingleplayer()
                && !server.isPublished() && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(
                        mc.gameDirectory.toPath().toRealPath().resolve("saves/Broken Accord Demo"))
                && initial.route().size() == 2 && initial.stage() == Stage.SETUP, "private deadline demo");
        owner = mc.player.getUUID();
        route = initial.route();
        slots = initial.freeSlots();
        NeoForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void attach(ServerTickEvent.Post event) {
        if (event.getServer() != server || failed != null || battle != null || BrokenAccord.battle == null) return;
        try {
            var next = BrokenAccord.battle;
            var player = server.getPlayerList().getPlayer(owner);
            var snapshot = next.profileCounters();
            long match = snapshot.get("matchId");
            check(completed < 2 && server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                    && server.getPlayerCount() == 1 && player != null && player.isSpectator()
                    && server.isSingleplayerOwner(player.getGameProfile()) && next.team(player) == null
                    && next.level == server.overworld() && next.level.getChunkSource().getGenerator() instanceof FlatLevelSource
                    && snapshot.get("battleTick") == 0 && snapshot.get("botsPerSide") == 3
                    && (timing == null || match == timing.match + 1) && next.round.sectors == 2
                    && next.round.tickets() == 30 && next.round.seconds() == 10
                    && next.weapons.available() && next.weapons.ragdoll && next.lanes == null && next.squads == null,
                    "deadline launch");
            battle = next;
            timing = new Timing(completed, match, 0, 0, 0, 0, 0);
            // This class is deliberately absent from ordinary smoke compilation and all playable jars.
            monitor = (BooleanSupplier)Class.forName("org.brokenaccord.SectorDeadlineGameTest")
                    .getMethod("watch", ServerLevel.class, boolean.class).invoke(null, battle.level, completed == 1);
            check(monitor instanceof AutoCloseable, "deadline observer cleanup");
        } catch (Exception | LinkageError | AssertionError failure) { failed = failure; }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void observe(ServerTickEvent.Post event) {
        if (event.getServer() != server || failed != null || monitor == null) return;
        try {
            var old = timing;
            int tick = old.tick + 1;
            long now = System.nanoTime();
            boolean end = monitor.getAsBoolean();
            check(end == (tick == 400), "deadline result timing");
            if (end) {
                var row = BrokenAccord.lastRound(battle.level).orElseThrow();
                check(row.matchId() == old.match && row.winner() == (completed == 0 ? Role.NATO : Role.EDC)
                        && row.natoDeployed() == 3 && row.edcDeployed() == 3 && row.playerDeaths() == 0
                        && row.spectatorSeconds() == 20 && row.watcherSeconds() == 0 && row.soldierFallbacks() == 0
                        && row.targetingFailures() == 0 && row.remainingSoldiers() == 0 && row.remainingArrows() == 0
                        && row.rifleShots() == 0 && row.arrowsFired() == 0 && BrokenAccord.battle == null
                        && BrokenAccord.profileCounters(battle.level).isEmpty(), "deadline release");
                monitor = null;
                battle = null;
                completed++;
            }
            timing = new Timing(old.arm, old.match, tick, tick == 180 ? now : old.first,
                    tick == 200 ? now : old.transfer, tick == 380 ? now : old.last, end ? now : 0);
        } catch (Exception | LinkageError | AssertionError failure) { failed = failure; }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void hud(RenderGuiLayerEvent.Post event) {
        if (failed != null || !"brokenaccord:battle_hud".equals(event.getName().toString())) return;
        var mc = Minecraft.getInstance();
        var t = timing;
        if (t == null || t.result != 0 || mc.screen != null || mc.getOverlay() != null || mc.options.hideGui) return;
        // This is the exact immutable view the layer consumed, not a second server poll.
        var view = shown.get();
        var objective = view.objective();
        if (view.stage() != Stage.ACTIVE || objective == null) return;
        int index = images - t.arm * 4;
        boolean shift = index == 1;
        if (index < 0 || index > 2 || objective.sector() != (index == 0 ? 1 : 2)
                || objective.seconds() != (shift ? 10 : 1)) return;
        long stamp = index == 0 ? t.first : shift ? t.transfer : t.last;
        if (stamp == 0) return;
        try {
            check(view.role() == Role.SPECTATE && view.spectatorCamera() && view.settings().equals(SETTINGS)
                    && view.route().equals(route) && view.freeSlots() == slots && objective.count() == 2
                    && objective.tickets() == (index == 0 ? 30 : 35)
                    && objective.progress() == (shift ? 0 : 0.75)
                    && t.tick < (index == 0 ? 200 : shift ? 220 : 400), "deadline HUD window");
            long seen = System.nanoTime();
            event.getGuiGraphics().flush();
            save(mc, t, index == 0 ? "first" : shift ? "transfer" : "last", seen - stamp);
        } catch (Exception | LinkageError | AssertionError failure) { failed = failure; }
    }

    private void save(Minecraft mc, Timing t, String label, long latency) throws IOException {
        String name = "deadline-" + (t.arm == 0 ? "capture" : "miss") + "-" + t.match + "-" + label;
        check(latency >= 0, "deadline clock");
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(Path.of(System.getenv("BA_CLIENT_HOME"), "frames", name + ".png"));
        }
        images++;
        BrokenAccord.LOG.info("BA_CLIENT DEADLINE FRAME match={} phase={} tick={} sinceScoreMs={} file={}.png",
                t.match, label, t.tick, latency / 1000000, name);
    }

    public void requireHealthy() {
        Throwable issue = failed;
        if (issue == null) return;
        var t = timing;
        Throwable root = issue;
        for (int depth = 0; depth < 5 && root.getCause() != null; depth++) root = root.getCause();
        var site = java.util.Arrays.stream(root.getStackTrace())
                .filter(f -> f.getClassName().startsWith("org.brokenaccord."))
                .findFirst().orElse(null);
        BrokenAccord.LOG.info("BA_CLIENT DEADLINE ABORT match={} observedTick={} frames={} type={} method={} line={}",
                t == null ? 0 : t.match, t == null ? 0 : t.tick, images, root.getClass().getSimpleName(),
                site == null ? "unknown" : site.getMethodName(), site == null ? -1 : site.getLineNumber());
        throw new IllegalStateException("Deadline trial failed", issue);
    }

    public boolean result(Minecraft mc, boolean replay) throws IOException {
        requireHealthy();
        var t = timing;
        if (t == null || t.result == 0 || t.arm != (replay ? 1 : 0)) return false;
        View view = shown.get();
        var row = view.result();
        if (view.stage() != Stage.RESULT || row == null) return false;
        check(view.settings().equals(SETTINGS) && view.route().equals(route) && view.freeSlots() == slots
                && view.role() == Role.NONE && view.spectatorCamera() && view.objective() == null
                && mc.player != null && mc.player.isSpectator() && mc.getCameraEntity() == mc.player
                && row.sectors() == 2 && row.elapsedSeconds() == 20 && row.botDeaths() == 0 && row.replacements() == 0
                && row.sectorsTaken() == (replay ? 1 : 2) && row.winner() == (replay ? Role.EDC : Role.NATO)
                && row.reason().equals(replay ? "Time expired" : "All sectors taken"), "deadline result screen");
        if (images == t.arm * 4 + 3) {
            check(!view.revision().equals(revision), "deadline result reused");
            revision = view.revision();
            save(mc, t, "result", System.nanoTime() - t.result);
            BrokenAccord.LOG.info("BA_CLIENT DEADLINE RESULT match={} winner={} taken={} seconds={} staged=true",
                    t.match, row.winner(), row.sectorsTaken(), row.elapsedSeconds());
        }
        check(images == (t.arm + 1) * 4, "deadline missing HUD");
        return true;
    }

    public UUID revision() { return revision; }

    public void finish() {
        requireHealthy();
        check(timing != null && timing.arm == 1 && timing.tick == 400 && images == 8, "deadline replay incomplete");
        NeoForge.EVENT_BUS.unregister(this);
        BrokenAccord.LOG.info("BA_CLIENT DEADLINE PASS matches=2 frames=8 released=true");
    }

    public CompletableFuture<Void> abort() {
        NeoForge.EVENT_BUS.unregister(this);
        return server.submit(() -> {
            try {
                if (monitor instanceof AutoCloseable observer) observer.close();
            } catch (Exception error) {
                throw new IllegalStateException("Deadline observer cleanup", error);
            } finally {
                if (battle != null && battle == BrokenAccord.battle && !battle.closed)
                    battle.close("Deadline trial aborted");
            }
        });
    }
}
