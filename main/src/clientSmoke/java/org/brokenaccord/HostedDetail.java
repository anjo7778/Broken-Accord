package org.brokenaccord;

import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.client.RiflemanRenderer;
import org.brokenaccord.client.SoldierDetail;
import static org.brokenaccord.HostedDeployment.check;

/** Dedicated hosted 1v1 appearance comparison. Never used as a gait or combat receipt. */
public final class HostedDetail {
    private static final int[] DISTANCES = {40, 28, 12, 28, 40};
    private static final int APPROACH = 5, RETREAT = 6, STAND = 7, CROUCH = 8, STOP = 9;
    private final MinecraftServer server;
    private final UUID owner;
    private final boolean previousGui;
    private final DetailTiming timer = new DetailTiming();
    private final DetailDraw draw;
    private final String variant = System.getProperty("brokenaccord.soldierDetail");
    private final boolean hd = "hd1".equals(variant);
    private final Path folder;
    private final int[] bakes;
    private record Scene(DetailDraw.Identity nato, DetailDraw.Identity edc, Vec3 center, long seed, long thread) {}
    private volatile Scene scene;
    private volatile Throwable failure;
    private volatile int request;
    private volatile int acknowledged = -1;
    private volatile boolean done, canceled;
    private volatile long finalOrders;
    private volatile int tickets;

    // Server thread
    private long tickStart;
    private Battle battle;
    private ServerPlayer player;
    private Soldier nato, edc;
    private Vec3 center;

    // Render thread
    private final List<Object> geometry = new ArrayList<>();
    private int warmFrames;
    private long warmSince;
    private boolean attached;

    public HostedDetail(Minecraft mc) throws IOException {
        server = mc.getSingleplayerServer();
        check((hd || "control".equals(variant)) && variant.equals(System.getenv("BA_SOLDIER_DETAIL"))
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && "rifle".equals(System.getenv("BA_GAIT_LOADOUT"))
                && "with-gait".equals(System.getenv("BA_SOLDIER_SKINS"))
                && Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.expectCompat")
                && SoldierRoster.ENABLED && SoldierRoster.SKINS && mc.player != null && server != null
                && ModList.get().isLoaded("tacz") && !ModList.get().isLoaded("activeragdoll")
                && !ModList.get().isLoaded("ragdollified") && !ModList.get().isLoaded("brokenaccord_trauma")
                && !ModList.get().isLoaded("brokenaccord_performance"),
                "paired private loadout");
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        folder = home.resolve("frames");
        check(home.equals(mc.gameDirectory.toPath().toRealPath()) && folder.equals(folder.toRealPath())
                && Files.notExists(folder.resolve("hd1.json")), "private comparison home");
        owner = mc.player.getUUID();
        previousGui = mc.options.hideGui;
        bakes = RiflemanRenderer.detailBakes();
        check(bakes[0] > 0 && bakes[1] == (hd ? 0 : 2) && bakes[2] == (hd ? 2 : 0)
                && bakes[3] == (hd ? 2 : 0), "paired layer construction");
        draw = new DetailDraw(hd, folder);
        NeoForge.EVENT_BUS.register(this);
        attached = true;
        try {
            mc.options.hideGui = true;
            RiflemanRenderer.observe(draw);
            RiflemanRenderer.observeDetail(draw);
        } catch (RuntimeException | LinkageError problem) {
            detach(mc);
            throw problem;
        }
    }

    private void command(String line) throws Exception {
        check(server.getCommands().getDispatcher().execute(line,
                player.createCommandSourceStack().withSuppressedOutput()) == 1, line);
    }

    private void setup() throws Exception {
        var level = server.overworld();
        player = server.getPlayerList().getPlayer(owner);
        check(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && player != null && player.level() == level && !player.isCreative() && !player.isSpectator()
                && server.isSingleplayerOwner(player.getGameProfile()) && BrokenAccord.battle == null
                && level.getChunkSource().getGenerator() instanceof FlatLevelSource
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && level.getSeed() == 2026123101L, "paired world and seed");
        level.getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
        level.setDayTime(6000L);
        int floor = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, 0, 0);
        player.teleportTo(level, 0.5, floor, 0.5, 0, 0);
        command("ba sector 3");
        command("ba start 1 30 300");
        battle = BrokenAccord.battle;
        check(battle != null && battle.squads == null && battle.lanes == null && battle.team(player) == null
                && battle.weapons.available() && !battle.weapons.ragdoll, "paired battle");
        center = Vec3.atBottomCenterOf(battle.front().center());
        check(center.equals(new Vec3(0.5, floor, 0.5)), "paired sector");
        camera(0);
    }

    private void camera(int index) {
        player.teleportTo(battle.level, center.x, center.y, center.z - DISTANCES[index], 0, 0);
    }

    private DetailDraw.Identity bind(Soldier bot, int offset) {
        check(bot.rifle && !bot.isNoAi(), "paired soldier");
        bot.cooldown = Integer.MAX_VALUE;
        bot.setLeftHanded(false);
        return new DetailDraw.Identity(bot.side.name(), bot.getId(), bot.getUUID(), battle.matchId(),
                center.add(offset, 0, 0));
    }

    private void stage(Soldier bot, Vec3 origin, int target) {
        check(bot.isAlive() && bot.rifle && bot.battle == battle && !bot.isNoAi(), "lost soldier");
        if (target < APPROACH || target >= STAND) {
            if (target >= STAND) {
                bot.setSprinting(false);
                bot.setShiftKeyDown(target == CROUCH);
                bot.setPose(target == CROUCH ? net.minecraft.world.entity.Pose.CROUCHING
                                            : net.minecraft.world.entity.Pose.STANDING);
            }
            bot.getNavigation().stop();
            bot.setDeltaMovement(Vec3.ZERO);
            bot.moveTo(origin.x, origin.y, origin.z, 180, 0);
            bot.setYHeadRot(180);
            bot.setYBodyRot(180);
        } else {
            double z = target == APPROACH ? origin.z - 21 : origin.z;
            // Reassert this diagnostic lane after ordinary sector orders. Do not animate by teleporting.
            if (Math.abs(bot.getZ() - z) > 0.8) {
                check(bot.getNavigation().moveTo(origin.x, origin.y, z, 0.95), "paired walking path");
            } else bot.getNavigation().stop();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void beforeTick(ServerTickEvent.Pre event) {
        if (event.getServer() == server) tickStart = System.nanoTime();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void afterTick(ServerTickEvent.Post event) {
        if (event.getServer() != server || canceled || failure != null || done) return;
        try {
            if (battle == null) {
                setup();
                return;
            }
            check(BrokenAccord.battle == battle && !battle.closed && !server.isPublished() && player.isAlive()
                    && battle.weapons.fallbacks == 0 && battle.targeting.failures == 0 && battle.deaths == 0
                    && battle.level.getDayTime() == 6000 && !battle.level.isRaining(), "paired round");
            if (battle.spawns == 0) return;
            check(battle.spawns == 2 && battle.ordersIssued >= 2 && battle.round.tickets() == 30, "paired roster");
            if (scene == null) {
                var actors = battle.level.getEntitiesOfClass(Soldier.class, new AABB(battle.front().center()).inflate(32),
                        bot -> bot.battle == battle && bot.isAlive());
                check(actors.size() == 2, "paired spawn count");
                for (var bot : actors) if (bot.side == Side.NATO) nato = bot; else edc = bot;
                check(nato != null && edc != null, "both factions");
                scene = new Scene(bind(nato, -2), bind(edc, 2), center, battle.level.getSeed(),
                        Thread.currentThread().threadId());
                BrokenAccord.LOG.info("BA_CLIENT DETAIL START arm={} seed={} match={} nato={} edc={} noon=true",
                        variant, scene.seed, battle.matchId(), nato.getUUID(), edc.getUUID());
            }
            int target = request;
            if (target == STOP) {
                finalOrders = battle.ordersIssued;
                tickets = battle.round.tickets();
                command("ba stop");
                var row = BrokenAccord.lastRound(battle.level).orElseThrow();
                check(row.remainingSoldiers() == 0 && row.remainingArrows() == 0 && row.playerDeaths() == 0
                        && row.rifleShots() == 0 && row.arrowsFired() == 0, "paired cleanup");
                command("ba reset");
                check(BrokenAccord.battle == null && BrokenAccord.lastRound(battle.level).isEmpty(), "paired reset");
                done = true;
                return;
            }
            if (target != acknowledged && target > 0 && target < APPROACH) camera(target);
            if (target != acknowledged && target == STAND) camera(2);
            stage(nato, scene.nato.origin(), target);
            stage(edc, scene.edc.origin(), target);
            acknowledged = target;
            timer.tick(tickStart);
        } catch (Exception | LinkageError problem) {
            failure = problem;
        }
    }

    @SubscribeEvent
    public void beginFrame(RenderFrameEvent.Pre event) {
        if (scene != null && draw.nato.who == null) {
            draw.nato.bind(scene.nato);
            draw.edc.bind(scene.edc);
        }
        draw.begin();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void endFrame(RenderFrameEvent.Post event) {
        if (canceled || failure != null || request == STOP || draw.nato.who == null) return;
        try {
            if (draw.problem != null) throw new IllegalStateException("paired renderer", draw.problem);
            var mc = Minecraft.getInstance();
            check(mc.screen == null && !mc.isPaused() && mc.level != null && mc.player != null
                    && mc.getCameraEntity() == mc.player && mc.options.getCameraType().isFirstPerson()
                    && mc.options.fov().get() == 70 && !mc.player.isUsingItem()
                    && mc.getWindow().getWidth() == 1280 && mc.getWindow().getHeight() == 720,
                    "paired camera interrupted");
            if (request < APPROACH) hold(mc);
            else if (request >= STAND) posture(mc);
            else {
                draw.walk(mc);
                if (request == APPROACH && draw.nato.swaps == 1 && draw.edc.swaps == 1
                        && draw.nato.d2 < 484 && draw.edc.d2 < 484) request = RETREAT;
                if (request == RETREAT && draw.pastBoth()) {
                    draw.walking = false;
                    draw.flush();
                    warmFrames = 0;
                    request = STAND;
                }
            }
        } catch (Exception | LinkageError problem) {
            failure = problem;
        }
    }

    private void hold(Minecraft mc) throws IOException {
        int index = request;
        if (acknowledged != index) return;
        var n = draw.nato;
        var e = draw.edc;
        boolean close = index == 2 || index == 3;
        Vec3 eye = scene.center.add(0, mc.player.getEyeHeight(), -DISTANCES[index]);
        boolean ready = n.settledAt(eye, close) && e.settledAt(eye, close)
                && n.generation == e.generation && RiflemanRenderer.retainedDetail() == 2
                && Math.abs(mc.player.getXRot()) < 0.001 && Math.abs(mc.player.getYRot()) < 0.001;
        if (!timer.active()) {
            if (!ready) {
                warmFrames = 0;
                return;
            }
            if (warmFrames == 0) warmSince = System.nanoTime();
            if (++warmFrames < 10 || System.nanoTime() - warmSince < 1_000_000_000L) return;
            String name = DetailTiming.NAMES.get(index);
            if (geometry.size() == index) {
                draw.still(mc, name);
                geometry.add(List.of(name, DetailDraw.xyz(n.camera), Map.of(
                        "NATO", DetailDraw.xyz(n.position), "EDC", DetailDraw.xyz(e.position))));
                warmFrames = 0;
                return;
            }
            check(Arrays.equals(bakes, RiflemanRenderer.detailBakes()), "reload before hold");
            timer.anchor(draw.serial, scene.thread);
            return;
        }
        check(ready, "missing or contradictory paired frame");
        if (!timer.frame(draw.serial, draw.count(SoldierDetail.CONTROL), draw.count(SoldierDetail.NEAR),
                draw.count(SoldierDetail.FAR), n.repeats + e.repeats)) return;
        check(Arrays.equals(bakes, RiflemanRenderer.detailBakes()), "model rebaked during hold");
        var row = timer.holds.get(index);
        BrokenAccord.LOG.info("BA_CLIENT DETAIL HOLD arm={} name={} frames={} ticks={} natoD2={} edcD2={}",
                variant, row.name(), row.frameNanos().length, row.tickNanos().length, n.d2, e.d2);
        check(row.tickNanos().length > 0, "no server ticks in hold");
        warmFrames = 0;
        if (index == DISTANCES.length - 1) draw.walking = true;
        request = index + 1;
    }

    // Untimed visual pair after both motion captures have been drained. Use the same
    // actors, origins and near camera. Neither frame contributes to the five holds.
    private record Posture(String file, String pose, DetailDraw.Observation nato, DetailDraw.Observation edc,
                           float natoSink, float edcSink) {}
    private final List<Posture> postures = new ArrayList<>();

    private static boolean posed(DetailDraw.Actor actor, Vec3 eye, boolean low) {
        return actor.settledAt(eye, true) && actor.bound.isCrouching() == low
                && actor.bound.getPose() == (low ? net.minecraft.world.entity.Pose.CROUCHING
                                                : net.minecraft.world.entity.Pose.STANDING)
                && !actor.bound.isSprinting() && actor.bound.onGround()
                && Math.abs(actor.y - actor.beforeY - (low ? 3f : 0f)) < 0.001f;
    }

    private void posture(Minecraft mc) throws IOException {
        int target = request;
        boolean low = target == CROUCH;
        var n = draw.nato;
        var e = draw.edc;
        Vec3 eye = scene.center.add(0, mc.player.getEyeHeight(), -DISTANCES[2]);
        if (acknowledged != target || !posed(n, eye, low) || !posed(e, eye, low)
                || n.generation != e.generation || RiflemanRenderer.retainedDetail() != 2
                || Math.abs(mc.player.getXRot()) > 0.001 || Math.abs(mc.player.getYRot()) > 0.001) {
            warmFrames = 0;
            return;
        }
        if (warmFrames == 0) warmSince = System.nanoTime();
        if (++warmFrames < 10 || System.nanoTime() - warmSince < 1_000_000_000L) return;
        check(!timer.active() && draw.pastBoth() && postures.size() == (low ? 1 : 0)
                && Arrays.equals(bakes, RiflemanRenderer.detailBakes()), "posture outside completed motion");
        String pose = low ? "crouch" : "stand";
        String file = "posture-" + pose + ".png";
        long now = System.nanoTime();
        var row = new Posture(file, pose, n.observation(now), e.observation(now),
                n.y - n.beforeY, e.y - e.beforeY);
        try (var image = net.minecraft.client.Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(folder.resolve(file));
        }
        postures.add(row);
        BrokenAccord.LOG.info("BA_CLIENT DETAIL POSTURE arm={} pose={} serial={} natoD2={} edcD2={} natoSink={} edcSink={}",
                variant, pose, draw.serial, n.d2, e.d2, row.natoSink(), row.edcSink());
        warmFrames = 0;
        if (low) {
            try (var out = Files.newBufferedWriter(folder.resolve("postures.json"), StandardOpenOption.CREATE_NEW)) {
                new GsonBuilder().create().toJson(Map.of("arm", variant, "seed", scene.seed,
                        "rows", postures, "sha", System.getenv("GITHUB_SHA"),
                        "run", System.getenv("GITHUB_RUN_ID"), "attempt", System.getenv("GITHUB_RUN_ATTEMPT")), out);
            }
            request = STOP;
        } else request = CROUCH;
    }

    private void report(boolean passed) throws IOException {
        Map<String,Object> data = new LinkedHashMap<>();
        for (String key : List.of("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_JOB"))
            data.put(key, System.getenv(key));
        data.put("arm", variant);
        data.put("complete", passed);
        data.put("seed", scene == null ? null : scene.seed);
        data.put("modelBakes", bakes);
        data.put("holds", timer.holds);
        data.put("geometry", geometry);
        data.put("settled", draw.settled);
        data.put("motion", draw.motion);
        data.put("originals", draw.originals);
        data.put("orders", finalOrders);
        data.put("tickets", tickets);
        data.put("retainedBeforeDisconnect", RiflemanRenderer.retainedDetail());
        try (var out = Files.newBufferedWriter(folder.resolve("hd1.json"), StandardOpenOption.CREATE_NEW)) {
            new GsonBuilder().serializeNulls().create().toJson(data, out);
        }
    }

    private void detach(Minecraft mc) {
        if (!attached) return;
        attached = false;
        NeoForge.EVENT_BUS.unregister(this);
        RiflemanRenderer.observeDetail(null);
        RiflemanRenderer.observe(null);
        draw.close();
        mc.options.hideGui = previousGui;
    }

    public boolean finished(Minecraft mc) throws IOException {
        if (failure != null) throw new IllegalStateException("paired observation failed", failure);
        if (draw.problem != null) throw new IllegalStateException("paired renderer failed", draw.problem);
        if (!done || RiflemanRenderer.retainedDetail() != 0) return false;
        check(mc.getSingleplayerServer() == server && mc.level != null && mc.player != null
                && timer.holds.size() == 5 && geometry.size() == 5 && draw.pastBoth() && postures.size() == 2
                && Arrays.equals(bakes, RiflemanRenderer.detailBakes()),
                "paired retained actors");
        if (mc.level.getEntity(scene.nato.id()) != null || mc.level.getEntity(scene.edc.id()) != null) return false;
        report(true);
        detach(mc);
        NeoForge.EVENT_BUS.addListener(this::stopped);
        BrokenAccord.LOG.info("BA_CLIENT DETAIL PASS arm={} holds=5 actors=2 reset=true retained=0", variant);
        return true;
    }

    private void stopped(ServerStoppedEvent event) {
        if (event.getServer() == server) BrokenAccord.LOG.info("BA_CLIENT DETAIL CLOSED arm={}", variant);
    }

    public CompletableFuture<Void> abort(Minecraft mc) {
        canceled = true;
        try {
            timer.interrupt(mc.isPaused());
            report(false);
        } catch (Exception diagnostic) {
            BrokenAccord.LOG.warn("BA_CLIENT DETAIL partial report unavailable", diagnostic);
        } finally {
            detach(mc);
        }
        return server.submit(() -> {
            if (battle != null && battle == BrokenAccord.battle && !battle.closed) battle.close("Detail trial aborted");
        });
    }
}
