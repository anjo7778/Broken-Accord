package org.brokenaccord;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import static org.brokenaccord.HostedDeployment.check;

/** Private demo only. Observe normal spawns, then use the owner's real stop and reset commands. */
final class HostedCapacity {
    private final String arm = System.getenv("BA_CAPACITY_SEARCH");
    private final boolean mods = Boolean.getBoolean("brokenaccord.expectCompat");
    private final HashMap<UUID, Vec3> origins = new HashMap<>();
    private final HashSet<UUID> moved = new HashSet<>();
    private int movedNato, movedEdc, peakNato, peakEdc, peakTogether, tick;
    private long maxRetry, earliestDue;
    private int firstLoss, firstReturn;

    void start(Battle battle, ServerPlayer player) {
        var counts = battle.profileCounters();
        check(counts.get("matchId") == 1 && counts.get("botsPerSide") == 256 && counts.get("battleTick") == 0
                && battle.ordersIssued == 0 && battle.squads == null && battle.lanes == null
                && battle.weapons.available() == mods && battle.weapons.ragdoll == mods
                && battle.round.sectors == 2 && battle.round.tickets() == 1000 && battle.round.seconds() == 120,
                "capacity before first order");
        check(net.neoforged.fml.ModList.get().isLoaded("brokenaccord_performance") == (arm != null),
                "unexpected targeting provider");
        if (arm != null) {
            var front = battle.front();
            boolean nearest = arm.equals("nearest");
            check(mods && (nearest || arm.equals("control")) && battle.activity != null && battle.activity.localTiming
                    && battle.targeting.hasLocalFactory() == nearest && battle.level.getSeed() == 21010074L
                    && player.getDirection() == front.forward() && Math.abs(player.getXRot()) < 0.01
                    && player.position().distanceToSqr(Vec3.atBottomCenterOf(front.center().relative(
                            front.forward().getOpposite(), front.radius() + 7))) < 0.0001, "capacity search setup");
            BrokenAccord.LOG.info("BA_CLIENT CAPACITY ROUTE seed={} origin={} facing={} player={}",
                    battle.level.getSeed(), xyz(front.center()), front.forward().name(), xyz(player.blockPosition()));
        }
        var commands = battle.level.getServer().getCommands().getDispatcher();
        var source = player.createCommandSourceStack().withSuppressedOutput();
        for (int bots : new int[] {0, 8, 32, 33, 256, 257}) {
            var parsed = commands.parse("ba start " + bots + " 30 120", source);
            boolean allowed = !parsed.getReader().canRead() && parsed.getContext().getCommand() != null;
            check(allowed == (bots <= 256), "command boundary " + bots);
        }
        BrokenAccord.LOG.info("BA_CLIENT CAPACITY START match=1 side=NATO bots=256 tickets=1000 seconds=120 sectors=2 commands=true squads=false mods={}", mods);
    }

    boolean observe(Battle battle, ServerPlayer player, boolean hud) {
        check(!battle.closed && BrokenAccord.battle == battle && player != null, "capacity round");
        if (++tick % Battle.STEP != 0) return false;
        var counts = battle.profileCounters();
        check(counts.get("battleTick") == tick, "capacity clock");
        maxRetry = Math.max(maxRetry, counts.get("spawnRetries"));
        if (battle.deaths > 0 && firstReturn == 0) {
            long due = counts.get("nextReplacementTick");
            if (due > 0 && (earliestDue == 0 || due < earliestDue)) earliestDue = due;
            if (firstLoss == 0) {
                firstLoss = tick;
                BrokenAccord.LOG.info("BA_CLIENT CAPACITY LOSS tick={} nextDue={} pending={} retry={}",
                        firstLoss, due, counts.get("pendingReplacements"), counts.get("spawnRetries"));
            }
            if (battle.replacements > 0) {
                firstReturn = tick;
                BrokenAccord.LOG.info("BA_CLIENT CAPACITY RETURN tick={} firstLoss={} earliestDue={} retry={} replacements={}",
                        firstReturn, firstLoss, earliestDue, counts.get("spawnRetries"), battle.replacements);
                check(earliestDue > firstLoss && firstReturn >= earliestDue, "replacement before due tick");
            }
        }
        var area = new AABB(battle.front().center()).inflate(96);
        var bots = battle.level.getEntitiesOfClass(Soldier.class, area, s -> s.battle == battle && s.isAlive());
        int nato = 0, edc = 0;
        var feet = new HashSet<BlockPos>();
        if (tick == 5) feet.add(player.blockPosition());
        for (var bot : bots) {
            if (bot.side == Side.NATO) nato++; else edc++;
            if (tick == 5) {
                var offset = bot.blockPosition().subtract(battle.front().center());
                var facing = battle.front().forward();
                int forward = offset.getX() * facing.getStepX() + offset.getZ() * facing.getStepZ();
                check(feet.add(bot.blockPosition()) && bot.rifle == mods
                        && (bot.side == Side.NATO ? -forward : forward) >= battle.front().radius() + 3,
                        "overlap, loadout or wrong camp");
                origins.put(bot.getUUID(), bot.position());
            } else {
                var from = origins.get(bot.getUUID());
                if (from != null && bot.position().subtract(from).horizontalDistanceSqr() > 0.25 && moved.add(bot.getUUID())) {
                    if (bot.side == Side.NATO) movedNato++; else movedEdc++;
                }
            }
        }
        peakNato = Math.max(peakNato, nato);
        peakEdc = Math.max(peakEdc, edc);
        peakTogether = Math.max(peakTogether, nato + edc);
        if (tick == 5 || tick % 60 == 0) {
            BrokenAccord.LOG.info("BA_CLIENT CAPACITY SAMPLE tick={} assigned=256/256 deployed={}/{} live={}/{} retries={} failedAttempts={}/{} moved={}/{} orders={} tickets={} shots={} arrows={} hits={} deaths={} replacements={}",
                    tick, battle.natoDeployed, battle.edcDeployed, nato, edc, counts.get("spawnRetries"),
                    battle.natoSpawnRetries, battle.edcSpawnRetries, movedNato, movedEdc, battle.ordersIssued, battle.round.tickets(), battle.weapons.shots,
                    battle.weapons.arrows, battle.hits, battle.deaths, battle.replacements);
        }
        if (tick == 5) check(nato == 256 && edc == 256 && feet.size() == 513 && battle.ordersIssued == 512
                && counts.get("liveSoldiers") == 512 && maxRetry == 0, "first wave");
        // Bows can first kill near tick 240. Observe the real 80/140-tick return
        // instead of failing the opening sample or forcing a casualty.
        if (tick < 240) return false;
        if (firstReturn == 0 || battle.round.tickets() >= 1000 + 5 * battle.round.index()
                || !hud || !player.isAlive()) {
            check(tick < 720, "capacity return or ticket deadline");
            return false;
        }
        check(peakTogether == 512 && movedNato > 0 && movedEdc > 0 && battle.ordersIssued > 512
                && battle.fallbackScans + battle.providerTargets == battle.ordersIssued && battle.localTargets > 0
                && (arm == null ? battle.providerTargets == 0
                    : battle.providerTargets > 0 && battle.fallbackScans > 0 && battle.targeting.accepted > 0
                    && battle.targeting.applied > 0 && battle.targeting.hasLocalFactory() == arm.equals("nearest"))
                && battle.hits > 0 && battle.deaths > 0 && battle.replacements > 0 && battle.round.tickets() > 0
                && battle.round.tickets() < 1000 + 5 * battle.round.index(), "movement, combat or tickets");
        command(player, "ba stop");
        if (arm != null) checkDrain(battle);
        var row = BrokenAccord.lastRound(battle.level).orElseThrow();
        check(battle.closed && row.matchId() == 1 && row.winner() == BattleMenu.Role.NONE
                && row.natoDeployed() == 256 && row.edcDeployed() == 256 && row.natoPlayerSeconds() > 0
                && row.edcPlayerSeconds() == 0 && row.spectatorSeconds() == 0 && row.watcherSeconds() == 0
                && row.soldierFallbacks() == 0 && row.targetingFailures() == 0
                && (mods ? row.rifleShots() > 0 && row.arrowsFired() == 0 : row.rifleShots() == 0 && row.arrowsFired() > 0)
                && row.remainingSoldiers() == 0 && row.remainingArrows() == 0 && battle.arrows.isEmpty()
                && battle.level.getEntitiesOfClass(Soldier.class, area, s -> s.battle == battle && s.isAlive()).isEmpty(),
                "capacity stop");
        command(player, "ba reset");
        check(BrokenAccord.battle == null && BrokenAccord.lastRound(battle.level).isEmpty()
                && BrokenAccord.profileCounters(battle.level).isEmpty(), "capacity reset");
        BrokenAccord.LOG.info("BA_CLIENT CAPACITY RESET tick={} peak={}/{} together={} maxRetry={} failedAttempts={}/{} moved={}/{} orders={} localTargets={} providerTargets={} targetingFailures={} playerSeconds={} playerDeaths={} shots={} arrows={} hits={} deaths={} replacements={} tickets={} soldiers=0 arrowsLeft=0",
                tick, peakNato, peakEdc, peakTogether, maxRetry, battle.natoSpawnRetries, battle.edcSpawnRetries,
                movedNato, movedEdc, battle.ordersIssued, battle.localTargets, battle.providerTargets, row.targetingFailures(), row.natoPlayerSeconds(),
                row.playerDeaths(), row.rifleShots(), row.arrowsFired(), battle.hits, battle.deaths, battle.replacements,
                battle.round.tickets());
        return true;
    }

    private static String xyz(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private void checkDrain(Battle battle) {
        check(battle.level.getServer().isSameThread(), "capacity drain thread");
        try {
            var api = Class.forName("dev.brokenaccord.performance.TargetingApi");
            var stats = (java.util.Map<?, ?>)api.getMethod("stats", net.minecraft.server.level.ServerLevel.class)
                    .invoke(null, battle.level);
            BrokenAccord.LOG.info("BA_CLIENT CAPACITY DRAIN arm={} pending={} queued={}",
                    arm, stats.get("pending"), stats.get("queued"));
            check(Long.valueOf(2).equals(stats.get("workers")) && Long.valueOf(0).equals(stats.get("pending"))
                    && Long.valueOf(0).equals(stats.get("queued")), "capacity worker drain");
        } catch (ReflectiveOperationException | LinkageError error) {
            throw new IllegalStateException("Missing capacity provider diagnostics", error);
        }
    }

    private static void command(ServerPlayer player, String text) {
        var source = player.createCommandSourceStack().withSuppressedOutput();
        try {
            check(source.getServer().getCommands().getDispatcher().execute(text, source) == 1, text);
        } catch (CommandSyntaxException error) {
            throw new IllegalStateException(text, error);
        }
    }
}
