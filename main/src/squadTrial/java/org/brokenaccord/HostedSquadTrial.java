package org.brokenaccord;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.brokenaccord.squadruntime.SquadRuntime;

/** Opt-in diagnostic only. Leave the original four GameTests, including botBreakthrough, untouched. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class HostedSquadTrial {
    private static BlockPos feet(GameTestHelper helper, int x, int z) {
        var level = helper.getLevel();
        var base = helper.absolutePos(new BlockPos(x, 1, z));
        for (int rise = 0; rise <= 3; rise++) {
            var pos = base.above(rise);
            if (level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
                    && level.isEmptyBlock(pos) && level.isEmptyBlock(pos.above())) return pos;
        }
        throw new IllegalStateException("Squad arena missing clear feet column");
    }

    private static final class Trace implements Battle.ScoreObserver {
        final long match;
        final String arm;
        int peak, seconds;

        Trace(Battle battle, String arm) {
            match = battle.profileCounters().get("matchId");
            this.arm = arm;
            battle.scoreObserver = this;
        }

        @Override public void sample(int tick, int sector, int nato, int edc, int alive, int pending,
                                     int next, int returns, int points) {
            peak = Math.max(peak, points);
            seconds++;
            BrokenAccord.LOG.info("BA_SQUAD SCORE arm={} match={} tick={} sector={} nato={} edc={} edcAlive={} edcPending={} nextEdcIn={} edcReturns={} points={}",
                    arm, match, tick, sector, nato, edc, alive, pending, next, returns, points);
        }
    }

    private static boolean loadout(BrokenAccord.RoundSummary summary, Battle battle) {
        boolean rifle = Boolean.getBoolean("brokenaccord.expectCompat");
        return battle.weapons.available() == rifle && battle.weapons.fallbacks == 0
                && summary.arrowsFired() == battle.weapons.arrows && summary.rifleShots() == battle.weapons.shots
                && (rifle ? summary.rifleShots() > 0 && summary.arrowsFired() == 0
                          : summary.arrowsFired() > 0 && summary.rifleShots() == 0);
    }

    @GameTest(template = "arena", batch = "brokenaccord.squads", timeoutTicks = 3180)
    public static void squadOrders(GameTestHelper helper) {
        int size = Integer.getInteger("brokenaccord.squadTrial", 0);
        boolean rifle = Boolean.getBoolean("brokenaccord.expectCompat");
        helper.assertTrue((size == 2 || size == 8) && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && ModList.get().isLoaded("tacz") == rifle && ModList.get().isLoaded("activeragdoll") == rifle
                && !ModList.get().isLoaded("brokenaccord_performance")
                && (rifle ? "mods" : "standalone").equals(System.getenv("BA_SQUAD_LOADOUT"))
                && (!rifle || size == 8 && "symmetric".equals(System.getenv("BA_SQUAD_LAYOUT"))),
                "Unexpected hosted squad configuration");
        var level = helper.getLevel();
        helper.assertTrue(level.getServer().isSameThread() && BrokenAccord.battle == null, "Concurrent trial");
        var route = List.of(new Sector(feet(helper, 23, 9), Direction.EAST, 6),
                            new Sector(feet(helper, 23, 26), Direction.EAST, 6));
        // Two isolated posts off the opening 2v2 lanes, only in this temporary structure.
        var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
        for (int x : new int[] {12, 34}) {
            var base = feet(helper, x, 9);
            helper.assertTrue(level.setBlockAndUpdate(base, stone) && level.setBlockAndUpdate(base.above(), stone),
                    "Could not place squad cover");
        }
        String layout = System.getenv("BA_SQUAD_LAYOUT");
        helper.assertTrue("symmetric".equals(layout) || size == 8 && "approach".equals(layout),
                "Unexpected squad layout");
        if ("approach".equals(layout)) {
            // Outside the circle and clear of the deployment lines. Both ends have open walking routes.
            for (int z = 2; z <= 16; z++) {
                var base = feet(helper, 32, z);
                helper.assertTrue(level.setBlockAndUpdate(base, stone) && level.setBlockAndUpdate(base.above(), stone),
                        "Could not place approach screen");
            }
        }
        BrokenAccord.LOG.info("BA_SQUAD TERRAIN layout={} posts=2 screenBlocks={}", layout,
                "approach".equals(layout) ? 30 : 0);
        // Compare the ordinary movement path first in the exact same arena, including both posts.
        var control = new Battle(level, route, size, 30, 35);
        var baseline = new Trace(control, "control");
        BrokenAccord.battle = control;
        // Identical wall-clock allowance in both active battles for the TaCZ operator.
        // Skip the empty interval between the two scheduled checks.
        if (rifle) {
            long[] previous = { System.nanoTime() };
            helper.onEachTick(() -> {
                var current = BrokenAccord.battle;
                if (current == null || current.closed) return;
                long remaining = 50_000_000L - (System.nanoTime() - previous[0]);
                if (remaining > 0) java.util.concurrent.locks.LockSupport.parkNanos(remaining);
                previous[0] = System.nanoTime();
            });
        }
        BrokenAccord.LOG.info("BA_SQUAD LOADOUT rifle={} paceMillis={} targeting=local", rifle, rifle ? 50 : 0);
        BrokenAccord.LOG.info("BA_SQUAD BASE bots={} match={} sectors=2 tickets=30 seconds=35", size, baseline.match);
        Runnable[] finish = new Runnable[1];
        helper.runAfterDelay(1500, () -> {
            helper.assertTrue(control.closed && control.squads == null && control.scoreObserver == null
                    && control.round.winner() != null && BrokenAccord.battle == null
                    && BrokenAccord.profileCounters(level).isEmpty(), "Control battle did not end naturally");
            var summary = BrokenAccord.lastRound(level).orElseThrow();
            helper.assertTrue(summary.matchId() == baseline.match && summary.winner().name().equals(control.round.winner().name())
                    && summary.natoDeployed() == size && summary.edcDeployed() == size && baseline.seconds > 0
                    && summary.remainingArrows() == 0 && summary.remainingSoldiers() == 0 && control.arrows.isEmpty()
                    && summary.targetingFailures() == 0 && summary.soldierFallbacks() == 0 && summary.playerDeaths() == 0
                    && loadout(summary, control) && control.hits > 0
                    && control.ordersIssued == control.fallbackScans && control.providerTargets == 0,
                    "Control combat or cleanup failed");
            var area = new AABB(helper.absolutePos(new BlockPos(23, 1, 17))).inflate(40);
            helper.assertTrue(level.getEntitiesOfClass(Soldier.class, area, bot -> bot.battle == control && bot.isAlive())
                    .isEmpty(), "Control soldier leaked");
            BrokenAccord.LOG.info("BA_SQUAD CONTROL bots={} match={} seconds={} peakPoints={} contestedSeconds={} natoReached={} edcReached={} orders={} scans={} arrows={} shots={} waits={} weaponFallbacks={} hits={} deaths={} replacements={} winner={} cleaned=true",
                    size, baseline.match, baseline.seconds, baseline.peak, control.contestedSeconds,
                    control.natoOnPoint, control.edcOnPoint, control.ordersIssued, control.fallbackScans,
                    control.weapons.arrows, control.weapons.shots, control.weapons.waits, control.weapons.fallbacks,
                    control.hits, control.deaths, control.replacements, control.round.winner());
            finish[0] = startSquads(helper, route, size);
        });
        helper.runAfterDelay(3000, () -> finish[0].run());
    }

    private static Runnable startSquads(GameTestHelper helper, List<Sector> route, int size) {
        var level = helper.getLevel();
        var battle = new Battle(level, route, size, 30, 35);
        battle.squads = new SquadRuntime(level);
        var trace = new Trace(battle, "squad");
        BrokenAccord.battle = battle;
        long match = trace.match;
        BrokenAccord.LOG.info("BA_SQUAD START bots={} match={} sectors=2 tickets=30 seconds=35", size, match);
        return () -> {
            var s = battle.squads.stats();
            String row = "bots=" + size + " match=" + match + " passes=" + s.passes()
                    + " orders=" + battle.ordersIssued + " natoOrders=" + s.natoOrders() + " edcOrders=" + s.edcOrders()
                    + " natoMoved=" + s.natoMoved() + " edcMoved=" + s.edcMoved() + " fallbacks=" + s.fallbacks()
                    + " probes=" + s.probes() + " paths=" + s.paths() + " totalNanos=" + s.totalNanos()
                    + " maxNanos=" + s.maxNanos() + " retained=" + s.retained() + " closed=" + s.closed()
                    + " natoReached=" + battle.natoOnPoint + " edcReached=" + battle.edcOnPoint
                    + " localTargets=" + battle.localTargets + " scans=" + battle.fallbackScans
                    + " arrows=" + battle.weapons.arrows + " shots=" + battle.weapons.shots
                    + " waits=" + battle.weapons.waits + " weaponFallbacks=" + battle.weapons.fallbacks
                    + " hits=" + battle.hits + " deaths=" + battle.deaths
                    + " replacements=" + battle.replacements + " sector=" + (battle.round.index() + 1)
                    + " seconds=" + trace.seconds + " peakPoints=" + trace.peak + " contestedSeconds=" + battle.contestedSeconds
                    + " winner=" + battle.round.winner();
            BrokenAccord.LOG.info("BA_SQUAD OBSERVED {}", row);
            helper.assertTrue(battle.closed && battle.round.winner() != null && BrokenAccord.battle == null
                    && BrokenAccord.profileCounters(level).isEmpty(), "Squad battle did not end naturally");
            var summary = BrokenAccord.lastRound(level).orElseThrow();
            helper.assertTrue(summary.matchId() == match && summary.winner().name().equals(battle.round.winner().name())
                    && summary.natoDeployed() == size && summary.edcDeployed() == size
                    && summary.targetingFailures() == 0 && summary.soldierFallbacks() == 0 && summary.playerDeaths() == 0
                    && loadout(summary, battle) && summary.remainingSoldiers() == 0
                    && summary.remainingArrows() == 0 && battle.arrows.isEmpty(), "Wrong squad summary or cleanup");
            var area = new AABB(helper.absolutePos(new BlockPos(23, 1, 17))).inflate(40);
            helper.assertTrue(level.getEntitiesOfClass(Soldier.class, area, bot -> bot.battle == battle && bot.isAlive())
                    .isEmpty(), "Squad soldier leaked");
            helper.assertTrue(s.passes() > 0 && s.natoOrders() > 0 && s.edcOrders() > 0 && s.natoMoved() > 0
                    && s.edcMoved() > 0 && s.fallbacks() == 0 && s.natoOrders() + s.edcOrders() == battle.ordersIssued
                    && s.probes() > 0 && s.closed() && s.retained() == 0 && s.totalNanos() >= s.maxNanos() && s.maxNanos() > 0,
                    "Missing controller movement, inconsistent orders, fallback or stale history");
            helper.assertTrue(battle.scoreObserver == null && trace.seconds > 0, "Missing or retained score observer");
            BrokenAccord.LOG.info("BA_SQUAD CLEAN match={} cleaned=true", match);
            helper.assertTrue(battle.natoOnPoint > 0 && battle.edcOnPoint > 0 && trace.peak > 0,
                    "Both sides must reach the objective and NATO must make real capture progress");
            helper.assertTrue(battle.fallbackScans == battle.ordersIssued && battle.providerTargets == 0
                    && battle.localTargets > 0 && battle.hits > 0 && battle.deaths > 0, "Missing synchronous combat");
            BrokenAccord.LOG.info("BA_SQUAD PASS {} cleaned=true", row);
            helper.succeed();
        };
    }
}
