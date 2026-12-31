package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BrokenAccord;
import org.brokenaccord.lanesampling.AllySnapshot;
import org.brokenaccord.lanesampling.EntitySnapshots;

/** Passive samples only. Server thread, no entity references carried between ticks or saves. */
@EventBusSubscriber(modid = "brokenaccord", value = Dist.CLIENT)
public final class HostedLaneMotion {
    private static final boolean ENABLED = Boolean.getBoolean("brokenaccord.clientSmoke")
            && "true".equals(System.getenv("GITHUB_ACTIONS"))
            && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
            && "Linux".equals(System.getenv("RUNNER_OS"))
            && "false".equals(System.getenv("BA_ISOLATED_SCENE"));
    private static final boolean MODS = Boolean.getBoolean("brokenaccord.expectCompat");
    private static final Shots NATO = new Shots(), EDC = new Shots();
    private static Walk walk;

    private HostedLaneMotion() {}

    private static boolean demo(MinecraftServer server) {
        return server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                && server.getPlayerCount() == 1 && "Broken Accord Demo".equals(server.getWorldData().getLevelName());
    }

    // Observe the actual projectile creation, independently of the soldier's selected weapon.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void launched(EntityJoinLevelEvent event) {
        if (!ENABLED || !(event.getLevel() instanceof ServerLevel level)
                || !(event.getEntity() instanceof Projectile shot) || event.loadedFromDisk()
                || shot.tickCount != 0 || !demo(level.getServer()) || level != level.getServer().overworld()
                || !(shot.getOwner() instanceof Pillager bot) || !bot.getClass().getName().equals("org.brokenaccord.Soldier")
                || bot.getCustomName() == null || !bot.isAlive()) return;
        if (MODS ? !shot.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet")
                 : shot.getClass() != Arrow.class) return;
        String side = bot.getCustomName().getString();
        Shots tally = side.equals("NATO") ? NATO : side.equals("EDC") ? EDC : null;
        if (tally == null || tally.count >= 64) return;
        long match = BrokenAccord.profileCounters(level).getOrDefault("matchId", -1L);
        if (match != (side.equals("NATO") ? 1 : 2)) return;
        var sample = EntitySnapshots.bot(bot, side);
        if (sample.presence() != AllySnapshot.Presence.ACTIVE || sample.tick() != level.getGameTime()) return;
        var before = sample.previous();
        var now = sample.position();
        double step = Math.hypot(now.x() - before.x(), now.z() - before.z());
        tally.count++;
        if (step > 0.02 && step <= 1) tally.moving++;
        if (!Double.isFinite(step) || step > 5) tally.outliers++;

        // Match 1 deploys NATO and match 2 EDC. Re-resolve the current player after respawn.
        if (level.players().size() != 1) return;
        ServerPlayer player = level.players().getFirst();
        var reply = BattleMenu.handle(level.getServer(), player.getUUID(), null, BattleMenu.Action.READ, null);
        if (!reply.accepted() || !reply.view().role().name().equals(side) || player.isPassenger()) return;
        var ally = EntitySnapshots.player(level, player.getUUID(), side);
        if (ally.presence() != AllySnapshot.Presence.ACTIVE || ally.tick() != sample.tick()) return;
        tally.withPlayer++;
        var motion = ally.knownMovement();
        if (Math.hypot(motion.x(), motion.z()) > 0.02) tally.playerMotion++;
    }

    private static final class Shots {
        int count, moving, outliers, withPlayer, playerMotion;
        void report(String side) {
            LogUtils.getLogger().info("BA_CLIENT MOTION shooter={} weapon={} samples={} moving={} outliers={} withPlayer={} playerMotion={}",
                    side, MODS ? "tacz" : "bow", count, moving, outliers, withPlayer, playerMotion);
            count = moving = outliers = withPlayer = playerMotion = 0;
        }
    }

    @SubscribeEvent
    public static void stopping(ServerStoppingEvent event) {
        if (!ENABLED || !event.getServer().isSameThread()) return;
        if (NATO.count + EDC.count != 0) {
            NATO.report("NATO");
            EDC.report("EDC");
        }
        walk = null;
    }

    static void begin(ServerPlayer p, long expected) {
        if (!ENABLED || !demo(p.serverLevel().getServer()) || walk != null)
            throw new IllegalStateException("Expected a fresh hosted movement trial");
        walk = new Walk(p.getUUID(), expected);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void afterOrders(ServerTickEvent.Post event) {
        if (!ENABLED || walk == null || !demo(event.getServer())) return;
        var level = event.getServer().overworld();
        var counts = BrokenAccord.profileCounters(level);
        if (counts.getOrDefault("matchId", -1L) != walk.match || counts.get("botsPerSide") != 0) return;
        var player = event.getServer().getPlayerList().getPlayer(walk.owner);
        if (player == null || player.level() != level || !player.isAlive() || player.isPassenger()) return;
        walk.observe(player, counts.get("battleTick"));
    }

    private static final class Walk {
        final UUID owner;
        final long match;
        long previousTick = -1;
        double previousZ;
        int moving, forward, stopped, quiet, still;
        Walk(UUID owner, long match) { this.owner = owner; this.match = match; }

        void observe(ServerPlayer player, long tick) {
            if (tick == previousTick) return;
            double dz = player.getZ() - previousZ;
            boolean consecutive = previousTick >= 0 && tick == previousTick + 1;
            previousZ = player.getZ();
            previousTick = tick;
            if (!consecutive || Math.abs(dz) > 0.001) still = 0;
            else still++;
            // Compare an independent one-tick position difference with the reported velocity
            // on the normal order cadence. Ignore deployment, braking and pre-walk idling.
            if (!consecutive || tick % 5 != 0) return;
            var level = player.serverLevel();
            var sample = EntitySnapshots.player(level, owner, "NATO");
            if (sample.presence() != AllySnapshot.Presence.ACTIVE || sample.tick() != level.getGameTime()) return;
            var motion = sample.knownMovement();
            if (dz > 0.02 && dz <= 1) {
                moving++;
                if (motion.z() > 0.02 && motion.z() <= 1) forward++;
            } else if (moving > 0 && still >= 20) {
                stopped++;
                if (Math.hypot(motion.x(), motion.z()) <= 0.001) quiet++;
            }
        }
    }

    static void finish(long expected) {
        Walk sample = walk;
        walk = null;
        if (sample == null || sample.match != expected) throw new IllegalStateException("Lost walk observer");
        LogUtils.getLogger().info("BA_CLIENT MOTION walk={} moving={} reportedForward={} stopped={} reportedQuiet={} guard=false",
                expected, sample.moving, sample.forward, sample.stopped, sample.quiet);
    }
}
