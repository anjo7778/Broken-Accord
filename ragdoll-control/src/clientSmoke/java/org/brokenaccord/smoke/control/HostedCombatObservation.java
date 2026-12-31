package org.brokenaccord.smoke.control;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BrokenAccord;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.Logger;

/** Read-only observation of one real player kill. All scene actions and render hooks belong to Main. */
public final class HostedCombatObservation implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final long MS = 1_000_000;
    private record Identity(UUID uuid, int id) {}
    private record Roster(int outgoing, int firstTick, long orders, int processedTick) {}
    private record Death(int tick, long time, Vec3 center, String source, UUID projectile) {}
    private record Rejection(int tick, int id, String type, float amount, String direct,
                             boolean registered, boolean ownerMatch, boolean causeMatch,
                             int age, int shots, int priorParts) {}
    private record Pixel(int x, int y) {}
    private record Frame(NativeImage image, long render, long read, long end, int tick,
                         Pixel pixel, String state, int nearby) {}

    private MinecraftServer server;
    private UUID owner;
    private String role;
    private volatile boolean active, armed, confirmed;
    private volatile Identity identity;
    private volatile Death death;
    private volatile int tick;
    private volatile String limit;
    private volatile RuntimeException failure;
    private volatile Rejection rejected;
    private volatile Roster roster;
    private boolean rosterMode;
    // Server only. A TaCZ hit can report multiple damage portions from one projectile.
    private Pillager target;
    private final IdentityHashMap<Projectile, Integer> shots = new IdentityHashMap<>();
    private UUID lastImpact;
    private int impactTick, parts, lethalShots, lethalParts;
    private int outgoing, firstShotTick, processedTick;

    private ClientLevel level;
    private LocalPlayer viewer;
    private Path output;
    private Vec3 eye;
    private long start, renderStart;
    private boolean captured;
    private int reads;
    private final List<Frame> frames = new ArrayList<>();

    public void begin(Minecraft mc) throws IOException {
        role = CombatReview.role();
        rosterMode = role.equals("roster");
        require(server == null && Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.expectCompat") && ModList.get().isLoaded("tacz")
                && ModList.get().isLoaded("activeragdoll"), "Hosted mods only");
        server = mc.getSingleplayerServer();
        viewer = mc.player;
        level = mc.level;
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        output = home.resolve("frames");
        require(server != null && viewer != null && level != null && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && home.resolve("saves/Broken Accord Demo").equals(server.getWorldPath(LevelResource.ROOT).toRealPath())
                && Files.isDirectory(output, LinkOption.NOFOLLOW_LINKS), "Expected private demo");
        try (var files = Files.list(output)) {
            require(files.findAny().isEmpty(), "Stale frames");
        }
        checkClient(mc);
        owner = viewer.getUUID();
        start = System.nanoTime();
        active = true;
        NeoForge.EVENT_BUS.register(this);
        LOG.info("BA_CLIENT COMBAT_OBS begin role={} tacz=true activeragdoll=true limitMs=25000", role);
    }

    private void checkClient(Minecraft mc) {
        require(mc.getSingleplayerServer() == server && mc.level == level && mc.player == viewer
                && viewer.isAlive() && !viewer.isSpectator() && !viewer.isCreative() && mc.getCameraEntity() == viewer
                && mc.options.getCameraType().isFirstPerson() && mc.screen == null && mc.getOverlay() == null
                && !mc.isPaused(), "Lost Survival camera");
    }

    private void checkServer() {
        var p = server.getPlayerList().getPlayer(owner);
        require(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource
                && p != null && p.level() == server.overworld() && p.isAlive()
                && p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                && server.isSingleplayerOwner(p.getGameProfile()), "Lost private Survival demo");
    }

    public void subject(Pillager actor) {
        require(active && server.isSameThread() && identity == null, "Expected one subject");
        checkServer();
        require((role.equals("vanilla") ? actor.getClass() == Pillager.class
                        : actor.getClass().getName().equals("org.brokenaccord.Soldier"))
                && actor.getType() == EntityType.PILLAGER && server.overworld().getEntity(actor.getId()) == actor
                && !actor.isNoAi() && equipped(actor) && actor.isAlive()
                && actor.hurtTime == 0 && actor.getHealth() == actor.getMaxHealth(), "Wrong live subject");
        target = actor;
        identity = new Identity(actor.getUUID(), actor.getId());
    }

    private boolean equipped(Pillager actor) {
        if (!rosterMode) return actor.getMainHandItem().is(Items.CROSSBOW);
        if (actor.getCustomName() == null || !"EDC".equals(actor.getCustomName().getString())
                || !actor.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET)) return false;
        // Same read-only IGun calls as the hosted gunplay checks, with no optional compile dependency.
        try {
            var stack = actor.getMainHandItem();
            Class<?> api = Class.forName("com.tacz.guns.api.item.IGun");
            var gun = api.getMethod("getIGunOrNull", ItemStack.class).invoke(null, stack);
            return gun != null && "tacz:ak47".equals(String.valueOf(
                    api.getMethod("getGunId", ItemStack.class).invoke(gun, stack)));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("COMBAT_OBS cannot identify AK-47", e);
        }
    }

    public boolean ready() { return active && armed && death == null && failure == null && limit == null; }
    public boolean captured() { return captured; }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void joined(EntityJoinLevelEvent event) {
        if (!active || !server.isSameThread() || event.getLevel() != server.overworld()
                || !(event.getEntity() instanceof Projectile shot) || shot.getOwner() == null) return;
        boolean fromSubject = rosterMode && shot.getOwner() == target;
        if (!fromSubject && !owner.equals(shot.getOwner().getUUID())) return;
        try {
            String gunId = fromSubject ? "tacz:ak47" : "tacz:m4a1";
            if ((!fromSubject && (!armed || shots.size() >= 64)) || event.loadedFromDisk() || shot.tickCount != 0
                    || !shot.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet")
                    || !gunId.equals(String.valueOf(shot.getClass().getMethod("getGunId").invoke(shot)))) {
                stop("unexpected_projectile");
                return;
            }
            if (fromSubject) {
                if (death != null || !target.isAlive()) stop("shot_after_death");
                else if (outgoing++ == 0) firstShotTick = server.getTickCount();
            } else shots.put(shot, server.getTickCount());
        } catch (ReflectiveOperationException problem) {
            stop("unverified_weapon");
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void damaged(LivingDamageEvent.Post event) {
        if (!active || !server.isSameThread() || event.getEntity() != target || confirmed || rejected != null
                || event.getNewDamage() <= 0) return;
        var source = event.getSource();
        var player = server.getPlayerList().getPlayer(owner);
        int now = server.getTickCount();
        var direct = source.getDirectEntity();
        Projectile shot = direct instanceof Projectile p ? p : null;
        Integer joined = shots.get(shot);
        int age = joined == null ? -1 : now - joined;
        boolean ownerMatch = player != null && shot != null && shot.getOwner() == player;
        boolean causeMatch = player != null && source.getEntity() == player;
        String type = damageType(source);
        if (shot == null || !ownerMatch || !causeMatch || joined == null || age < 0 || age > 20
                || !Float.isFinite(event.getNewDamage())
                || !(type.equals("tacz:bullet") || type.equals("tacz:bullet_ignore_armor"))) {
            String kind = direct == null ? "none" : shot == null ? "non_projectile"
                    : shot.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet")
                    ? "tacz_bullet" : "other_projectile";
            rejected = new Rejection(now, target.getId(), type, event.getNewDamage(), kind, joined != null,
                    ownerMatch, causeMatch, age, shots.size(), parts);
            stop("unmatched_damage");
            return;
        }
        lastImpact = shot.getUUID();
        impactTick = now;
        parts++;
    }

    private static String damageType(net.minecraft.world.damagesource.DamageSource source) {
        String key = source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("unknown");
        return switch (key) {
            case "tacz:bullet", "tacz:bullet_ignore_armor", "minecraft:generic", "minecraft:generic_kill",
                    "minecraft:arrow", "minecraft:player_attack", "minecraft:mob_attack", "minecraft:fall",
                    "minecraft:in_wall", "minecraft:magic", "minecraft:in_fire", "minecraft:on_fire",
                    "minecraft:thorns", "minecraft:cramming", "unknown" -> key;
            default -> key.startsWith("activeragdoll:") ? "activeragdoll_other"
                    : key.startsWith("minecraft:") ? "minecraft_other"
                    : key.startsWith("tacz:") ? "tacz_other" : "other";
        };
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void dying(LivingDeathEvent event) {
        if (!active || !server.isSameThread() || event.getEntity().level() != server.overworld()) return;
        long now = System.nanoTime();
        if (event.getEntity() != target) {
            if (event.getEntity() instanceof Pillager) stop("other_pillager_death");
            return;
        }
        var source = event.getSource();
        String type = damageType(source);
        var player = server.getPlayerList().getPlayer(owner);
        if (!armed || death != null || player == null || source.getEntity() != player
                || !(source.getDirectEntity() instanceof Projectile bullet) || bullet.getOwner() != player
                || !bullet.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet")
                || !(type.equals("tacz:bullet") || type.equals("tacz:bullet_ignore_armor"))) {
            stop("unattributed_death");
            return;
        }
        death = new Death(server.getTickCount(), now, target.getBoundingBox().getCenter(), type, bullet.getUUID());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void afterTick(ServerTickEvent.Post event) {
        if (!active || event.getServer() != server || limit != null || failure != null) return;
        try {
            checkServer();
            if (identity == null) return;
            int now = server.getTickCount();
            if (rosterMode) observeRoster(now);
            if (death == null) {
                if (target.isNoAi() || !target.isAlive() || server.overworld().getEntity(identity.id) != target)
                    stop("lost_live_actor");
                else if (!armed && (target.hurtTime != 0 || target.getHealth() != target.getMaxHealth()))
                    stop("prior_damage");
            } else if (!confirmed) {
                if (target.isDeadOrDying() && target.getHealth() <= 0 && target.deathTime > 0
                        && death.projectile.equals(lastImpact) && impactTick == death.tick) {
                    lethalShots = shots.size();
                    lethalParts = parts;
                    confirmed = true;
                } else if (now - death.tick > 3) stop("unconfirmed_death");
            }
            tick = now;
        } catch (RuntimeException problem) {
            failure = problem;
        }
    }

    private void observeRoster(int now) {
        var counters = BrokenAccord.profileCounters(server.overworld());
        require(counters.getOrDefault("matchId", -1L) == 1 && counters.getOrDefault("botsPerSide", -1L) == 1,
                "Lost 1v1 roster");
        long deaths = counters.getOrDefault("soldierDeaths", -1L);
        if (death == null) {
            if (deaths != 0) stop("prior_casualty");
            return;
        }
        if (deaths == 0 && processedTick == 0 && now - death.tick <= 5) return;
        long orders = counters.getOrDefault("orders", 0L);
        if (deaths != 1 || counters.getOrDefault("liveSoldiers", -1L) != 1
                || counters.getOrDefault("pendingReplacements", -1L) != 1) stop("unexpected_roster_loss");
        else if (outgoing == 0 || orders <= 0) stop("no_ordered_rifle_fire");
        else if (processedTick == 0) {
            processedTick = now;
            roster = new Roster(outgoing, firstShotTick, orders, now);
        }
    }

    public void frame(RenderLevelStageEvent event) {
        if (!active || limit != null || failure != null || frames.size() == CombatReview.COUNT) return;
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            renderStart = System.nanoTime();
            return;
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || renderStart == 0 || tick == 0) return;
        try {
            sample(event);
        } catch (RuntimeException problem) {
            failure = problem;
        } finally {
            renderStart = 0;
        }
    }

    private void sample(RenderLevelStageEvent event) {
        var mc = Minecraft.getInstance();
        checkClient(mc);
        var buffer = mc.getMainRenderTarget();
        require(buffer.width == 1280 && buffer.height == 720, "Changed framebuffer");
        var current = level.getEntity(identity.id);
        if (current != null && (!(current instanceof Pillager) || !current.getUUID().equals(identity.uuid))) {
            stop("reused_id");
            return;
        }
        Vec3 origin = event.getCamera().getPosition();
        if (eye != null && eye.distanceToSqr(origin) > 0.25) {
            stop("viewer_moved");
            return;
        }
        var d = death;
        int index = frames.size();
        Vec3 center;
        String state;
        if (d == null) {
            if (!(current instanceof Pillager p) || !p.isAlive() || p.tickCount < 6) return;
            if (index > 0 && renderStart - frames.getLast().end < 70 * MS) return;
            if (index == 0 && (!equipped(p) || p.isNoAi() || p.hurtTime != 0)) return;
            center = p.getBoundingBox().getCenter();
            state = p.hurtTime > 0 ? "hurt" : "live";
        } else {
            if (index < 2) { stop("no_live_baseline"); return; }
            if (renderStart - d.time < CombatReview.targetMs(index) * MS || (current != null && current.isAlive())) return;
            center = d.center;
            state = current == null ? "absent" : "dead";
        }
        var matrix = new Matrix4f(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
        Pixel pixel = project(center, origin, matrix);
        if (pixel == null || pixel.x < 128 || pixel.x > 1152 || pixel.y < 128 || pixel.y > 592) {
            if (d != null && renderStart - d.time >= CombatReview.endMs(index) * MS) stop("off_screen_" + index);
            return;
        }
        if (level.clip(new ClipContext(origin, center, ClipContext.Block.VISUAL,
                ClipContext.Fluid.NONE, viewer)).getType() != HitResult.Type.MISS) {
            stop("blocked_view");
            return;
        }
        int nearby = 0;
        for (var entity : level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity other) || other == viewer || other == current) continue;
            var p = project(other.getBoundingBox().getCenter(), origin, matrix);
            if (p != null && Math.abs(p.x - pixel.x) < 180 && Math.abs(p.y - pixel.y) < 180) nearby++;
        }
        if (d == null && nearby > 0) { stop("occupied_lane"); return; }
        if (++reads > 250) { stop("read_limit"); return; }
        int observedTick = tick;
        long read = System.nanoTime();
        NativeImage image = Screenshot.takeScreenshot(buffer);
        long end = System.nanoTime();
        if (d == null && death != null) {
            image.close(); // a lethal callback crossed this live read
            return;
        }
        Frame f = new Frame(image, renderStart, read, end, observedTick, pixel, state, nearby);
        if (d == null && index == 2) frames.set(1, f).image.close();
        else frames.add(f);
        if (d == null) {
            if (eye == null) eye = origin;
            if (frames.size() == 2) armed = true;
        } else if (end - d.time >= CombatReview.endMs(index) * MS) stop("late_window_" + index);
    }

    private static Pixel project(Vec3 point, Vec3 origin, Matrix4f matrix) {
        Vec3 d = point.subtract(origin);
        var v = matrix.transform(new Vector4f((float) d.x, (float) d.y, (float) d.z, 1));
        if (!(v.w > 0 && Math.abs(v.z) < v.w)) return null;
        return new Pixel(Math.round((1 + v.x / v.w) * 640), Math.round((1 - v.y / v.w) * 360));
    }

    public boolean tick(Minecraft mc) throws IOException {
        if (!active) return false;
        checkClient(mc);
        if (failure != null) throw failure;
        if (System.nanoTime() - start >= 25_000 * MS) stop("timeout");
        if (limit == null && (!confirmed || frames.size() < CombatReview.COUNT || (rosterMode && roster == null))) return true;
        try {
            save();
            if (failure != null) throw failure;
            captured = limit == null;
            if (captured) LOG.info("BA_CLIENT COMBAT_OBS CAPTURE frames=9 review=pending");
            else LOG.warn("BA_CLIENT COMBAT_OBS INCONCLUSIVE reason={} frames={} confirmed={} reads={}",
                    limit, frames.size(), confirmed, reads);
        } finally {
            close();
        }
        return false;
    }

    private void save() throws IOException {
        Death d = death;
        Roster observed = roster;
        if (observed != null) {
            LOG.info("BA_CLIENT COMBAT_ROSTER subject={} id={} match=1 bots=1 side=EDC gun=tacz:ak47 "
                            + "outgoing={} firstTick={} orders={} processedTick={} deaths=1 live=1 pending=1",
                    identity.uuid, identity.id, observed.outgoing, observed.firstTick, observed.orders, observed.processedTick);
        }
        Rejection r = rejected;
        if (r != null) {
            LOG.warn("BA_CLIENT COMBAT_REJECT tick={} id={} type={} amount={} direct={} registered={} "
                            + "ownerMatch={} causeMatch={} age={} shots={} priorParts={}",
                    r.tick, r.id, r.type, r.amount, r.direct, r.registered, r.ownerMatch, r.causeMatch,
                    r.age, r.shots, r.priorParts);
        }
        if (d != null) {
            LOG.info("BA_CLIENT COMBAT_OBS subject={} id={} role={} tick={} source={} projectile={} "
                            + "gun=tacz:m4a1 shots={} damageParts={} confirmed={}",
                    identity.uuid, identity.id, role, d.tick, d.source, d.projectile, lethalShots, lethalParts, confirmed);
        }
        for (int i = 0; i < frames.size(); i++) {
            var f = frames.get(i);
            Path path = Files.createFile(output.resolve("combat-" + i + ".png"));
            f.image.writeToFile(path);
            if (d != null) {
                LOG.info("BA_CLIENT COMBAT_OBS frame={} subject={} renderUs={} readUs={} dtUs={} "
                                + "tick={} x={} y={} state={} nearby={} sha256={}",
                        i, identity.uuid, (f.render - d.time) / 1000, (f.read - d.time) / 1000,
                        (f.end - d.time) / 1000, f.tick, f.pixel.x, f.pixel.y, f.state, f.nearby,
                        CombatReview.digest(Files.readAllBytes(path)));
            }
        }
    }

    private void stop(String reason) { if (limit == null) limit = reason; }
    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("COMBAT_OBS " + reason);
    }
    @Override public void close() {
        if (!active) return;
        active = false;
        try {
            NeoForge.EVENT_BUS.unregister(this);
        } finally {
            frames.forEach(f -> f.image.close());
            frames.clear();
        }
    }
}
