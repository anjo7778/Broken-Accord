package org.brokenaccord.smoke.projectile;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;
import org.brokenaccord.BrokenAccord;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/**
 * Read-only witness for one existing HostedGunplayChecks trial. Main supplies the isolated
 * opposing soldier, drives the input helper and removes the scene, including on failure.
 */
public final class HostedProjectileChecks implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final boolean MODS = Boolean.getBoolean("brokenaccord.expectCompat");
    private static final String BULLET = "com.tacz.guns.entity.EntityKineticBullet";
    private Session session;
    private CompletableFuture<Void> baseline;
    private CompletableFuture<String> result;

    /** Render thread, before Gunplay.begin. The baseline precedes Gunplay's queued server reads. */
    public void begin(Minecraft mc, View active, UUID targetUuid) throws IOException {
        require(session == null && Boolean.getBoolean("brokenaccord.projectileSmoke")
                && Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.gunplaySmoke")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "Hosted projectile smoke only");
        var server = mc.getSingleplayerServer();
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        require(server != null && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-")
                && home.resolve("saves").equals(server.getWorldPath(LevelResource.ROOT).toRealPath().getParent()),
                "Outside disposable client");
        require(mc.player != null && mc.player.isAlive() && targetUuid != null && active.stage() == Stage.ACTIVE
                && active.objective() != null && (active.role() == Role.EDC || MODS && active.role() == Role.NATO)
                && ModList.get().isLoaded("tacz") == MODS && ModList.get().isLoaded("activeragdoll") == MODS,
                "Unexpected deployment or mods");
        var binding = MODS ? Arrays.stream(mc.options.keyMappings)
                .filter(key -> "key.tacz.shoot.desc".equals(key.getName())).findFirst().orElseThrow()
                : mc.options.keyUse;
        Session s = new Session(server, mc.player.getUUID(), active, targetUuid, binding.getDefaultKey().getValue());
        session = s;
        try {
            NeoForge.EVENT_BUS.register(s);
            baseline = server.submit(s::start);
            LOG.info("BA_CLIENT PROJECTILE begin {} targetUuid={}", s.label(), targetUuid);
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    /** Call only after Gunplay.tick returned false. Never block the render thread. */
    public boolean tick(Minecraft mc) {
        Session s = session;
        require(s != null, "No active projectile check");
        try {
            require(mc.getSingleplayerServer() == s.server && mc.player != null && mc.player.isAlive()
                    && s.owner.equals(mc.player.getUUID()) && mc.screen == null && !mc.isPaused(), "Lost client");
            require(System.nanoTime() - s.startTime < 55_000_000_000L, "Projectile check timeout");
            if (!baseline.isDone()) return true;
            baseline.join();
            if (result == null) result = s.server.submit(s::finish);
            if (!result.isDone()) return true;
            String evidence = result.join();
            close();
            LOG.info("BA_CLIENT PROJECTILE PASS {} {} syntheticInput=true hitVerified=true", s.label(), evidence);
            return false;
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw new IllegalStateException("PROJECTILE " + s.label() + " " + failure, failure);
        }
    }

    @Override public void close() {
        Session s = session;
        if (s == null) return;
        s.closed = true;
        session = null;
        baseline = null;
        result = null;
        NeoForge.EVENT_BUS.unregister(s);
    }

    /** Dynamic listener. Only the trigger and cleanup flags change on the client. */
    public static final class Session {
        private final long startTime = System.nanoTime();
        private final MinecraftServer server;
        private final UUID owner, targetUuid, revision;
        private final Role role, enemy;
        private final int sector, button;
        private final String item;
        private volatile boolean triggered, closed;

        // Integrated server only. No entity is sent back to the client.
        private ServerPlayer player;
        private Pillager target;
        private Projectile shot;
        private long match;
        private float before, health;
        private int spawnTick, hitTick, parts;
        private String rejection, damageTypes;

        private Session(MinecraftServer server, UUID owner, View active, UUID targetUuid, int button) {
            this.server = server;
            this.owner = owner;
            this.targetUuid = targetUuid;
            this.button = button;
            revision = active.revision();
            sector = active.objective().sector();
            role = active.role();
            enemy = role == Role.NATO ? Role.EDC : Role.NATO;
            item = !MODS ? "minecraft:bow" : role == Role.NATO ? "tacz:m4a1" : "tacz:ak47";
        }

        private String label() {
            return "weapon=" + (MODS ? "tacz" : "bow") + " item=" + item + " role=" + role + " target=" + enemy;
        }

        private void start() {
            if (closed) return;
            player = server.getPlayerList().getPlayer(owner);
            match = BrokenAccord.profileCounters(server.overworld()).getOrDefault("matchId", -1L);
            require(server.overworld().getEntity(targetUuid) instanceof Pillager, "Missing designated soldier");
            target = (Pillager) server.overworld().getEntity(targetUuid);
            checkScene();
            before = health = target.getHealth();
            require(!triggered && before > 0 && before == target.getMaxHealth() && target.getAbsorptionAmount() == 0
                    && !target.isInvulnerable() && target.invulnerableTime == 0 && player.hasLineOfSight(target),
                    "Target not clean, visible and ready before input");
        }

        private void checkScene() {
            require(server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                    && server.getPlayerCount() == 1 && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                    && player != null && server.getPlayerList().getPlayer(owner) == player
                    && player.level() == server.overworld() && player.isAlive()
                    && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "Lost private Survival player");
            var reply = BattleMenu.handle(server, owner, null, Action.READ, null);
            View view = reply.view();
            require(reply.accepted() && view.stage() == Stage.ACTIVE && view.role() == role
                    && revision.equals(view.revision()) && view.objective() != null && view.objective().sector() == sector
                    && match > 0 && BrokenAccord.profileCounters(server.overworld()).getOrDefault("matchId", -1L) == match,
                    "Changed match, sector or faction");
            require(server.overworld().getEntity(targetUuid) == target && target.isAlive()
                    && target.getClass().getName().equals("org.brokenaccord.Soldier")
                    && !target.isAlliedTo(player), "Lost opposing soldier");
            // Soldier and Side are package-private. Check identity and faction, never a mutable display name.
            try {
                var battle = BrokenAccord.class.getDeclaredField("battle");
                var member = target.getClass().getDeclaredField("battle");
                var side = target.getClass().getDeclaredField("side");
                require(battle.trySetAccessible() && member.trySetAccessible() && side.trySetAccessible()
                        && battle.get(null) != null && member.get(target) == battle.get(null)
                        && enemy.name().equals(((Enum<?>) side.get(target)).name()), "Wrong soldier battle or side");
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Cannot verify soldier membership", failure);
            }
        }

        @SubscribeEvent(priority = EventPriority.HIGHEST)
        public void input(InputEvent.MouseButton.Pre event) {
            if (!closed && event.getButton() == button && event.getAction() == GLFW.GLFW_PRESS) triggered = true;
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void joined(EntityJoinLevelEvent event) {
            if (closed || !server.isSameThread() || event.getLevel() != server.overworld()
                    || !(event.getEntity() instanceof Projectile projectile)
                    || !(projectile.getOwner() instanceof ServerPlayer shooter) || !owner.equals(shooter.getUUID())) return;
            String type = BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType()).toString();
            if (!triggered || shooter != player || shot != null || event.loadedFromDisk() || projectile.tickCount != 0
                    || !(MODS ? type.equals("tacz:bullet") && projectile.getClass().getName().equals(BULLET)
                               : type.equals("minecraft:arrow") && projectile.getClass() == Arrow.class)) {
                reject("Unexpected player projectile type=" + type + " triggered=" + triggered + " prior=" + (shot != null));
                return;
            }
            if (MODS) {
                try {
                    if (!item.equals(String.valueOf(projectile.getClass().getMethod("getGunId").invoke(projectile)))) {
                        reject("Bullet from another rifle");
                        return;
                    }
                } catch (ReflectiveOperationException failure) {
                    reject("Cannot read bullet gun ID " + failure.getClass().getSimpleName());
                    return;
                }
            }
            shot = projectile;
            spawnTick = server.getTickCount();
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void damaged(LivingDamageEvent.Post event) {
            if (closed || !server.isSameThread() || event.getEntity() != target || rejection != null) return;
            var source = event.getSource();
            String type = source.typeHolder().unwrapKey().map(key -> key.location().toString()).orElse("unknown");
            int tick = server.getTickCount();
            boolean expected = MODS ? type.equals("tacz:bullet") || type.equals("tacz:bullet_ignore_armor")
                                    : type.equals("minecraft:arrow");
            boolean impact = realImpact();
            if (!expected || shot == null || source.getDirectEntity() != shot || source.getEntity() != player
                    || shot.getOwner() != player || tick < spawnTick || tick - spawnTick > 20
                    || !impact) {
                reject("Unrelated or unconfirmed damage type=" + type + " directMatch="
                        + (shot != null && source.getDirectEntity() == shot) + " playerMatch=" + (source.getEntity() == player)
                        + " impact=" + impact + " spawnTick=" + spawnTick + " damageTick=" + tick);
                return;
            }
            // TaCZ may apply normal and armor-piercing portions in the same collision.
            float amount = event.getNewDamage();
            float after = target.getHealth();
            if (!Float.isFinite(amount) || amount < 0 || !Float.isFinite(after)
                    || Math.abs((health - amount) - after) > 0.0001f
                    || parts > 0 && (!MODS || tick != hitTick || parts >= 2)) {
                reject("Inconsistent impact tick=" + tick + " before=" + health + " amount=" + amount + " after=" + after);
                return;
            }
            if (amount == 0) return;
            hitTick = tick;
            damageTypes = parts == 0 ? type : damageTypes + "," + type;
            parts++;
            health = after;
        }

        // A scripted hurt() with an otherwise plausible DamageSource is not a collision.
        // Both development paths apply damage synchronously inside the actual hit handler.
        private boolean realImpact() {
            String handler = MODS ? BULLET : AbstractArrow.class.getName();
            return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                    frame.getClassName().equals(handler) && frame.getMethodName().equals("onHitEntity")));
        }

        private void reject(String reason) {
            if (rejection == null) rejection = reason;
        }

        private String finish() {
            require(!closed, "Closed during verification");
            require(rejection == null, "Rejected hit " + rejection);
            checkScene();
            require(shot != null && parts > 0 && health < before && target.getHealth() == health,
                    "No matching server hit spawnTick=" + spawnTick + " parts=" + parts
                            + " baseline=" + before + " observed=" + health + " final=" + target.getHealth());
            return "match=" + match + " sector=" + sector + " ownerId=" + player.getId()
                    + " targetUuid=" + targetUuid + " projectile=" + BuiltInRegistries.ENTITY_TYPE.getKey(shot.getType())
                    + " projectileUuid=" + shot.getUUID() + " spawnTick=" + spawnTick + " hitTick=" + hitTick
                    + " damageEvents=" + parts + " sources=" + damageTypes + " health=" + before + "->" + health
                    + " damage=" + (before - health);
        }
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new IllegalStateException(detail);
    }
}
