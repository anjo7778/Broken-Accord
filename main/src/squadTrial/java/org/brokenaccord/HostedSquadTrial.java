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

    @GameTest(template = "arena", batch = "brokenaccord.squads", timeoutTicks = 1680)
    public static void squadOrders(GameTestHelper helper) {
        int size = Integer.getInteger("brokenaccord.squadTrial", 0);
        helper.assertTrue((size == 2 || size == 8) && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && !ModList.get().isLoaded("tacz") && !ModList.get().isLoaded("activeragdoll")
                && !ModList.get().isLoaded("brokenaccord_performance"), "Expected hosted standalone trial");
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
        var battle = new Battle(level, route, size, 30, 35);
        battle.squads = new SquadRuntime(level);
        BrokenAccord.battle = battle;
        long match = BrokenAccord.profileCounters(level).get("matchId");
        BrokenAccord.LOG.info("BA_SQUAD START bots={} match={} sectors=2 tickets=30 seconds=35", size, match);
        int[] peak = {0};
        helper.onEachTick(() -> peak[0] = Math.max(peak[0], battle.round.progress()));
        helper.runAfterDelay(1500, () -> {
            var s = battle.squads.stats();
            String row = "bots=" + size + " match=" + match + " passes=" + s.passes()
                    + " orders=" + battle.ordersIssued + " natoOrders=" + s.natoOrders() + " edcOrders=" + s.edcOrders()
                    + " natoMoved=" + s.natoMoved() + " edcMoved=" + s.edcMoved() + " fallbacks=" + s.fallbacks()
                    + " probes=" + s.probes() + " paths=" + s.paths() + " totalNanos=" + s.totalNanos()
                    + " maxNanos=" + s.maxNanos() + " retained=" + s.retained() + " closed=" + s.closed()
                    + " natoReached=" + battle.natoOnPoint + " edcReached=" + battle.edcOnPoint
                    + " localTargets=" + battle.localTargets + " scans=" + battle.fallbackScans
                    + " arrows=" + battle.weapons.arrows + " hits=" + battle.hits + " deaths=" + battle.deaths
                    + " replacements=" + battle.replacements + " sector=" + (battle.round.index() + 1)
                    + " peakPoints=" + peak[0] + " contestedSeconds=" + battle.contestedSeconds
                    + " winner=" + battle.round.winner();
            BrokenAccord.LOG.info("BA_SQUAD OBSERVED {}", row);
            helper.assertTrue(battle.closed && battle.round.winner() != null && BrokenAccord.battle == null
                    && BrokenAccord.profileCounters(level).isEmpty(), "Squad battle did not end naturally");
            var summary = BrokenAccord.lastRound(level).orElseThrow();
            helper.assertTrue(summary.matchId() == match && summary.winner().name().equals(battle.round.winner().name())
                    && summary.natoDeployed() == size && summary.edcDeployed() == size
                    && summary.targetingFailures() == 0 && summary.soldierFallbacks() == 0 && summary.playerDeaths() == 0
                    && summary.arrowsFired() > 0 && summary.rifleShots() == 0 && summary.remainingSoldiers() == 0
                    && summary.remainingArrows() == 0 && battle.arrows.isEmpty(), "Wrong squad summary or cleanup");
            var area = new AABB(helper.absolutePos(new BlockPos(23, 1, 17))).inflate(40);
            helper.assertTrue(level.getEntitiesOfClass(Soldier.class, area, bot -> bot.battle == battle && bot.isAlive())
                    .isEmpty(), "Squad soldier leaked");
            helper.assertTrue(s.passes() > 0 && s.natoOrders() > 0 && s.edcOrders() > 0 && s.natoMoved() > 0
                    && s.edcMoved() > 0 && s.fallbacks() == 0 && s.natoOrders() + s.edcOrders() == battle.ordersIssued
                    && s.probes() > 0 && s.closed() && s.retained() == 0 && s.totalNanos() >= s.maxNanos() && s.maxNanos() > 0,
                    "Missing controller movement, inconsistent orders, fallback or stale history");
            helper.assertTrue(battle.natoOnPoint > 0 && battle.edcOnPoint > 0 && peak[0] > 0,
                    "Both sides must reach the objective and NATO must make real capture progress");
            helper.assertTrue(battle.fallbackScans == battle.ordersIssued && battle.providerTargets == 0
                    && battle.localTargets > 0 && battle.hits > 0 && battle.deaths > 0, "Missing synchronous combat");
            BrokenAccord.LOG.info("BA_SQUAD PASS {} cleaned=true", row);
            helper.succeed();
        });
    }
}
