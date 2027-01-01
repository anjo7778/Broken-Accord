package org.brokenaccord.soak;

import java.nio.file.Files;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;

/** Observer for a real default Quick demo. Does not construct a world, set a camera or direct combat. */
@Mod(value = "ba_packaged_observer", dist = Dist.CLIENT)
public final class PackagedPlayer {
    private enum Phase { TITLE, PLAY, SETUP, EFFECTS, DEPLOY, LIVE, CLEAN, EXIT, DONE }
    private final boolean provider = "ragdollified".equals(System.getenv("BA_SOAK_VARIANT"));
    private final AtomicBoolean failed = new AtomicBoolean();
    private final PlayerFrames frames = new PlayerFrames();
    private volatile Phase phase = Phase.TITLE;
    private volatile long tick;
    private long match, orders, casualties;
    private int bulletDeaths;
    private UUID owner;
    private MinecraftServer server;
    private PackagedEvidence evidence;
    private Phase seen;
    private long since;
    private boolean hud, captured;

    public PackagedPlayer() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::client);
        bus.addListener(this::frame);
        bus.addListener(EventPriority.LOWEST, this::post);
        bus.addListener(EventPriority.LOWEST, this::death);
    }

    private void failure(Throwable error) {
        if (!failed.compareAndSet(false, true)) return;
        System.out.println("BA_PLAYER_FAILED phase=" + phase + " tick=" + tick + " type="
                + error.getClass().getSimpleName());
        for (var site : error.getStackTrace()) {
            if (site.getClassName().startsWith("org.brokenaccord.soak."))
                System.out.println("BA_PLAYER_SITE class=" + site.getClassName() + " line=" + site.getLineNumber());
        }
    }

    private void client(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        try {
            if (!failed.get()) advance(mc);
        } catch (Exception | LinkageError error) {
            failure(error);
        }
        if (failed.get() || phase == Phase.DONE) {
            frames.close();
            mc.stop();
        }
    }

    private void advance(Minecraft mc) throws Exception {
        Phase current = phase;
        long now = System.nanoTime();
        if (current != seen) {
            since = now;
            seen = current;
            System.out.println("BA_PLAYER_PHASE " + current);
        }
        long ms = (now - since) / 1_000_000;
        check(ms < 180_000);
        if (mc.getOverlay() != null) return;
        switch (current) {
            case TITLE -> {
                if (!screen(mc, "BattleTitleScreen")) return;
                check("1".equals(System.getenv("BA_PLAYER_DEMO"))
                        && (provider || "mods".equals(System.getenv("BA_SOAK_VARIANT"))));
                evidence = new PackagedEvidence(mc);
                frames.start(evidence.home.resolve("frames"));
                click(mc, "Play Broken Accord", Phase.PLAY, null);
            }
            case PLAY -> {
                if (screen(mc, "BattlePlayScreen")) click(mc, "Quick demo world", Phase.SETUP, null);
            }
            case SETUP -> {
                if (!screen(mc, "BattleSetupScreen") || !mc.isPaused() || mc.player == null) return;
                owner = mc.player.getUUID();
                server = mc.getSingleplayerServer();
                check(server != null);
                effects("before");
                if (!provider) {
                    mc.player.connection.sendCommand("ragdoll gore off");
                    System.out.println("BA_PLAYER_COMMAND requested=gore-off");
                }
                phase = Phase.EFFECTS;
            }
            case EFFECTS -> {
                if (ms >= 1200 && screen(mc, "BattleSetupScreen")) {
                    View preview = org.brokenaccord.client.ui.BattleUi.shownView();
                    if (preview == null) return;
                    check(preview.stage() == Stage.SETUP && preview.ragdoll());
                    click(mc, "Choose side", Phase.DEPLOY, "setup");
                }
            }
            case DEPLOY -> {
                if (ms >= 750 && screen(mc, "BattleDeployScreen"))
                    click(mc, "Deploy", Phase.LIVE, "deploy");
            }
            case LIVE -> {
                if (mc.screen instanceof DeathScreen && mc.player != null && mc.player.isDeadOrDying()) {
                    frames.interrupt("respawn");
                    click(mc, Component.translatable("deathScreen.respawn").getString(), Phase.LIVE, null);
                } else if (!hud && mc.screen == null && tick >= 12 && mc.player != null
                        && mc.player.isAlive() && gun(mc.player.getMainHandItem()).equals("tacz:m4a1")) {
                    check(mc.getCameraEntity() == mc.player && mc.options.getCameraType().isFirstPerson()
                            && !mc.options.hideGui && !mc.player.isSpectator());
                    effects("live");
                    frames.screen(mc, "hud");
                    System.out.println("BA_PLAYER_CAMERA firstPerson=true hud=true gun=tacz:m4a1");
                    hud = true;
                }
            }
            case CLEAN -> {
                check(mc.level != null && mc.getSingleplayerServer() == server);
                effects("end");
                captured = frames.finish();
                phase = Phase.EXIT;
                mc.level.disconnect();
                mc.disconnect(new TitleScreen());
                mc.setScreen(new TitleScreen());
            }
            case EXIT -> {
                if (mc.level != null || mc.player != null || mc.getSingleplayerServer() != null
                        || !server.isStopped()) return;
                check(Files.isRegularFile(evidence.home.resolve("saves/Broken Accord Demo/level.dat")));
                System.out.println("BA_PLAYER_SHUTDOWN saved=true stopped=true hud=" + hud + " captured=" + captured);
                // Fail missing visual evidence only after observing the actual save and server stop.
                check(hud && captured);
                System.out.println("BA_PLAYER_COMPLETE saved=true stopped=true visualReview=pending");
                phase = Phase.DONE;
            }
            default -> {}
        }
    }

    private void effects(String stage) throws Exception {
        if (provider) {
            var mods = net.neoforged.fml.ModList.get();
            check(mods.isLoaded("ragdollified") && mods.isLoaded("tacz") && !mods.isLoaded("activeragdoll")
                    && !mods.isLoaded("brokenaccord_performance") && !mods.isLoaded("brokenaccord_trauma"));
            System.out.println("BA_PLAYER_PROVIDER stage=" + stage
                    + " ragdollified=true tacz=true gore=false trauma=false performance=false");
            return;
        }
        var path = evidence.home.resolve("config/activeragdoll.properties");
        var flags = new Properties();
        if (Files.isRegularFile(path) && !Files.isSymbolicLink(path)) {
            try (var reader = Files.newInputStream(path)) { flags.load(reader); }
        }
        var values = new java.util.TreeMap<String, Boolean>();
        for (String key : flags.stringPropertyNames()) {
            String value = flags.getProperty(key).trim();
            if (key.matches("[A-Za-z0-9._-]{1,64}") && value.matches("(?i)true|false")
                    && key.matches("(?i).*(gore|blood|physics|ragdoll|dismember|wound|stain|enabled).*"))
                values.put(key, Boolean.parseBoolean(value));
        }
        System.out.println("BA_PLAYER_EFFECTS stage=" + stage + " flags=" + values);
    }

    private void click(Minecraft mc, String label, Phase next, String picture) throws Exception {
        var screen = mc.screen;
        for (var child : screen.children()) {
            if (child instanceof AbstractButton b && b.active && b.visible && label.equals(b.getMessage().getString())) {
                if (picture != null) frames.screen(mc, picture);
                phase = next;
                check(screen.mouseClicked(b.getX() + b.getWidth() / 2.0, b.getY() + b.getHeight() / 2.0, 0));
                System.out.println("BA_PLAYER_CLICK " + label);
                return;
            }
        }
    }

    private static boolean screen(Minecraft mc, String type) {
        return mc.screen != null && mc.screen.getClass().getSimpleName().equals(type);
    }

    private void frame(RenderFrameEvent.Post event) {
        if (!failed.get() && phase == Phase.LIVE && tick >= 2) {
            try { frames.observe(Minecraft.getInstance(), tick); }
            catch (Exception | LinkageError error) { failure(error); }
        }
    }

    private void post(ServerTickEvent.Post event) {
        if (failed.get() || phase != Phase.LIVE) return;
        try {
            check(event.getServer() == server);
            var level = server.overworld();
            var counters = BrokenAccord.profileCounters(level);
            if (!counters.isEmpty()) {
                tick = counters.get("battleTick");
                // The default roster first runs on battle tick five, after the menu action returns.
                if (match == 0 && tick < 5) return;
                if (match == 0) {
                    check(tick == 5);
                    match = counters.get("matchId");
                    check(match > 0 && counters.get("botsPerSide") == 8 && counters.get("liveSoldiers") == 16);
                    verifyStart(level);
                }
                check(match == counters.get("matchId") && counters.get("providerTargets") == 0);
                orders = counters.get("orders");
                casualties = counters.get("soldierDeaths");
                if (tick < 600 && (tick < 240 || !frames.enough)) return;
                var view = live();
                check(BattleMenu.handle(server, owner, view, Action.END, view.settings()).accepted());
            }
            if (match == 0) return;
            var result = BrokenAccord.lastRound(level).orElseThrow();
            System.out.println("BA_PLAYER_RESULT tick=" + tick + " orders=" + orders + " casualties=" + casualties
                    + " bulletDeaths=" + bulletDeaths + " summary=" + result);
            check(result.matchId() == match && orders > 0 && casualties > 0 && bulletDeaths > 0);
            check(result.natoDeployed() == 8 && result.edcDeployed() == 8 && result.natoPlayerSeconds() > 0
                    && result.edcPlayerSeconds() == 0 && result.spectatorSeconds() == 0 && result.watcherSeconds() == 0);
            check(result.rifleShots() > 0 && result.arrowsFired() == 0 && result.soldierFallbacks() == 0
                    && result.targetingFailures() == 0 && result.remainingSoldiers() == 0 && result.remainingArrows() == 0
                    && BrokenAccord.profileCounters(level).isEmpty());
            phase = Phase.CLEAN;
        } catch (Exception | LinkageError error) { failure(error); }
    }

    private View live() {
        var read = BattleMenu.handle(server, owner, null, Action.READ, null);
        check(read.accepted() && read.view().stage() == Stage.ACTIVE && read.view().role() == Role.NATO);
        return read.view();
    }

    private void verifyStart(ServerLevel level) throws Exception {
        var player = server.getPlayerList().getPlayer(owner);
        check(server.getPlayerCount() == 1 && player != null && player.level() == level
                && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(evidence.home.resolve("saves/Broken Accord Demo"))
                && level.getChunkSource().getGenerator() instanceof FlatLevelSource);
        View view = live();
        check(view.settings().equals(new Settings(8, 30, 120)) && view.route().size() == 2
                && view.ragdoll() && !view.spectatorCamera() && view.objective().sector() == 1);
        check(gun(player.getMainHandItem()).equals("tacz:m4a1"));
        int nato = 0, edc = 0;
        for (var entity : level.getAllEntities()) {
            if (soldier(entity)) {
                Pillager bot = (Pillager)entity;
                check(bot.isAlive() && !bot.isNoAi());
                var weapon = gun(bot.getMainHandItem());
                if (bot.getName().getString().equals("NATO") && weapon.equals("tacz:m4a1")) nato++;
                else if (bot.getName().getString().equals("EDC") && weapon.equals("tacz:ak47")) edc++;
                else throw new IllegalStateException();
            }
        }
        check(nato == 8 && edc == 8);
        System.out.println("BA_PLAYER_START match=" + match + " quickDemo=true survival=true role=NATO gun=tacz:m4a1"
                + " natoM4=8 edcAK=8 ai=true tickets=30 seconds=120 sectors=2 "
                + (provider ? "provider=ragdollified" : "ragdollLoaded=true"));
    }

    private static String gun(ItemStack item) throws ReflectiveOperationException {
        var api = Class.forName("com.tacz.guns.api.item.IGun");
        var gun = api.getMethod("getIGunOrNull", ItemStack.class).invoke(null, item);
        return gun == null ? "" : api.getMethod("getGunId", ItemStack.class).invoke(gun, item).toString();
    }

    private static boolean soldier(Entity entity) {
        return entity instanceof Pillager && entity.getClass().getName().equals("org.brokenaccord.Soldier");
    }

    private void death(LivingDeathEvent event) {
        if (phase != Phase.LIVE || failed.get() || !server.isSameThread() || event.isCanceled()) return;
        var victim = event.getEntity();
        var source = event.getSource();
        var actor = source.getEntity();
        if (victim.level() != server.overworld() || !soldier(victim) || !soldier(actor)
                || !(source.getDirectEntity() instanceof Projectile bullet) || bullet.getOwner() != actor
                || !bullet.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet")) return;
        String type = source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
        if (!type.equals("tacz:bullet") && !type.equals("tacz:bullet_ignore_armor")) return;
        String side = victim.getName().getString();
        String shooter = actor.getName().getString();
        if (!(side.equals("NATO") && shooter.equals("EDC") || side.equals("EDC") && shooter.equals("NATO"))) return;
        bulletDeaths++;
        frames.death(victim.getId(), victim.getUUID(), tick);
        System.out.println("BA_PLAYER_DEATH tick=" + tick + " id=" + victim.getId() + " uuid=" + victim.getUUID()
                + " side=" + side + " shooter=" + actor.getId() + " from=" + shooter + " source=" + type);
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalStateException();
    }
}
