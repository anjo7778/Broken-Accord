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

/** Included in the development game test run only. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class BattleGameTest {
    private static List<Sector> route(GameTestHelper helper) {
        return List.of(new Sector(helper.absolutePos(new BlockPos(23, 1, 9)), Direction.EAST, 6),
                       new Sector(helper.absolutePos(new BlockPos(23, 1, 26)), Direction.EAST, 6));
    }

    @GameTest(template = "arena", timeoutTicks = 1680)
    public static void botBreakthrough(GameTestHelper helper) {
        boolean compat = Boolean.getBoolean("brokenaccord.expectCompat");
        boolean parallel = Boolean.getBoolean("brokenaccord.expectPerformance");
        helper.assertTrue(ModList.get().isLoaded("tacz") == compat, "Wrong TaCZ matrix leg");
        helper.assertTrue(ModList.get().isLoaded("activeragdoll") == compat, "Wrong Gore Ragdoll matrix leg");
        helper.assertTrue(ModList.get().isLoaded("brokenaccord_performance") == parallel, "Wrong targeting matrix leg");
        helper.assertTrue(BrokenAccord.battle == null, "Another battle is running");
        BlockPos mid = helper.absolutePos(new BlockPos(23, 1, 17));
        int bots = switch (System.getenv().getOrDefault("BA_SCALE", "full")) {
            case "tiny" -> 2;
            case "small" -> 4;
            default -> 8;
        };
        BrokenAccord.LOG.info("BA_GAME_TEST starting {} vs {}", bots, bots);
        Battle battle = new Battle(helper.getLevel(), route(helper), bots, 30, 35);
        BrokenAccord.battle = battle;
        helper.assertTrue(BrokenAccord.lastRound(helper.getLevel()).isEmpty(), "Stale result at start");
        var opening = BrokenAccord.profileCounters(helper.getLevel());
        helper.assertTrue(opening.get("matchId") > 0 && opening.get("botsPerSide") == bots
                && opening.get("orders") == 0 && opening.get("battleTick") == 0 && opening.get("sector") == 1
                && opening.get("lastAdvanceTick") == 0 && opening.get("redeployDueTick") == 0
                && opening.get("rosterRestoredTick") == 0 && opening.get("liveSoldiers") == 0,
                "Invalid initial battle counters");
        helper.runAfterDelay(12, () -> {
            var live = BrokenAccord.profileCounters(helper.getLevel());
            helper.assertTrue(opening.get("matchId").equals(live.get("matchId"))
                    && live.get("orders") > 0 && opening.get("orders") == 0
                    && live.get("orders") == live.get("fallbackScans") + live.get("providerTargets"),
                    "Invalid battle observation window");
        });
        // GameTest can compress 800 ticks into ~2 seconds. Give real-time weapon timers
        // a normal tick interval in the isolated compatibility harness only.
        if (compat && System.getProperty("brokenaccord.evidence") != null) {
            long[] previous = { System.nanoTime() };
            helper.onEachTick(() -> {
                if (battle.closed) return;
                long remaining = 50_000_000L - (System.nanoTime() - previous[0]);
                if (remaining > 0) java.util.concurrent.locks.LockSupport.parkNanos(remaining);
                previous[0] = System.nanoTime();
            });
        }
        helper.runAfterDelay(1500, () -> {
            BrokenAccord.LOG.info("BA_GAME_TEST compat={} parallel={} {} {}", compat, parallel, battle.status(), battle.evidence());
            helper.assertTrue(battle.closed && battle.round.winner() != null, "No natural winner");
            helper.assertTrue(BrokenAccord.battle == null, "Active match leaked");
            helper.assertTrue(BrokenAccord.profileCounters(helper.getLevel()).isEmpty(), "Counters leaked after match");
            var summary = BrokenAccord.lastRound(helper.getLevel()).orElseThrow();
            helper.assertTrue(summary.matchId() == opening.get("matchId") && summary.winner().name().equals(battle.round.winner().name())
                    && summary.natoDeployed() == bots && summary.edcDeployed() == bots
                    && summary.playerDeaths() == 0 && summary.playerCombatDeaths() == 0
                    && summary.remainingSoldiers() == 0 && summary.remainingArrows() == 0
                    && summary.soldierFallbacks() == 0 && summary.targetingFailures() == 0
                    && summary.rifleShots() == battle.weapons.shots && summary.arrowsFired() == battle.weapons.arrows,
                    "Invalid post-battle summary " + summary);
            helper.assertTrue(battle.natoDeployed == bots && battle.edcDeployed == bots, "Both squads must deploy every slot");
            helper.assertTrue(battle.hits > 0 && battle.deaths > 0, "No combat hits or casualties");
            if (compat) {
                helper.assertTrue(battle.weapons.shots > 0 && battle.weapons.arrows == 0 && battle.weapons.fallbacks == 0, "Expected TaCZ shots without fallback");
                helper.assertTrue(battle.weapons.ragdoll, "Gore Ragdoll missing");
            } else helper.assertTrue(battle.weapons.arrows > 0, "Vanilla fallback never fired");
            helper.assertTrue(battle.fallbackScans > 0 && battle.localTargets <= battle.fallbackScans
                    && battle.ordersIssued == battle.fallbackScans + battle.providerTargets,
                    "An order was missed or counted by both targeting paths");
            if (parallel) {
                helper.assertTrue(battle.targeting.accepted > 0 && battle.targeting.applied > 0
                        && battle.providerTargets > 0, "No parallel decision reached a soldier");
            } else {
                helper.assertTrue(battle.providerTargets == 0 && battle.localTargets > 0,
                        "Expected synchronous targeting only");
            }
            helper.assertTrue(helper.getLevel().getEntitiesOfClass(Soldier.class, new AABB(mid).inflate(40),
                    bot -> bot.battle == battle && bot.isAlive()).isEmpty(), "Surviving soldier leaked");
            int actualWorkers = parallel ? providerWorkers(helper) : 0;
            int expectedWorkers = Integer.getInteger("brokenaccord.workers", -1);
            helper.assertTrue(!parallel || (actualWorkers > 0 && actualWorkers == expectedWorkers),
                    "Expected " + expectedWorkers + " targeting workers, observed " + actualWorkers);
            String report = "BA_GAME_TEST PASS botsPerSide=" + bots + " compat=" + compat + " parallel=" + parallel
                    + " providerWorkers=" + actualWorkers
                    + " " + battle.status() + " " + battle.evidence();
            writeEvidence("brokenaccord.evidence", report);
            helper.succeed();
        });
    }

    // Only the combined fixture loads the optional provider. This is a pool limit, not a usage count.
    private static int providerWorkers(GameTestHelper helper) {
        try {
            var api = Class.forName("dev.brokenaccord.performance.TargetingApi");
            var method = api.getMethod("stats", net.minecraft.server.level.ServerLevel.class);
            var stats = (java.util.Map<?, ?>) method.invoke(null, helper.getLevel());
            return stats.get("workers") instanceof Number n ? n.intValue() : -1;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot read targeting pool size", error);
        }
    }

    // Separate batch because both fixtures exercise the same singleton round lifecycle.
    // These placements prove event timing and scoring, not autonomous tactical performance.
    @GameTest(template = "arena", batch = "brokenaccord.lifecycle", timeoutTicks = 480)
    public static void controlledFront(GameTestHelper helper) {
        var level = helper.getLevel();
        var sectors = route(helper);
        BlockPos first = sectors.getFirst().center(), last = sectors.getLast().center();
        helper.assertTrue(BrokenAccord.battle == null, "Overlapping battle");
        Battle match = new Battle(level, sectors, 3, 20, 30);
        BrokenAccord.battle = match;
        long id = BrokenAccord.profileCounters(level).get("matchId");
        helper.runAfterDelay(9, () -> place(helper, match, last, false));
        helper.runAfterDelay(29, () -> {
            helper.assertTrue(match.round.index() == 0 && match.round.progress() == 0,
                    "Attackers scored on a locked sector");
            place(helper, match, first, false);
        });
        helper.runAfterDelay(49, () -> {
            helper.assertTrue(match.round.progress() == 3, "Uncontested capture missing");
            place(helper, match, first, true);
        });
        helper.runAfterDelay(69, () -> {
            helper.assertTrue(match.round.progress() == 3 && match.contestedSeconds == 1,
                    "Contested progress did not freeze");
            place(helper, match, last, false);
        });
        helper.runAfterDelay(89, () -> {
            helper.assertTrue(match.round.progress() == 2, "Empty sector did not decay");
            place(helper, match, first, false);
        });
        helper.runAfterDelay(169, () -> {
            helper.assertTrue(match.round.index() == 1 && match.round.tickets() == 25
                    && match.round.progress() == 0 && match.round.seconds() == 30, "Wrong front transfer");
            var gap = BrokenAccord.profileCounters(level);
            helper.assertTrue(gap.get("matchId") == id, "ID changed at sector handoff");
            helper.assertTrue(gap.get("sector") == 2 && gap.get("lastAdvanceTick") > 0
                    && gap.get("lastAdvanceTick") <= gap.get("battleTick")
                    && gap.get("redeployDueTick") - gap.get("lastAdvanceTick") == 20
                    && gap.get("battleTick") < gap.get("redeployDueTick")
                    && gap.get("rosterRestoredTick") == 0 && gap.get("liveSoldiers") == 0,
                    "Unaccounted sector transfer gap");
            assertClear(helper, first);
        });
        helper.runAfterDelay(189, () -> {
            var restored = BrokenAccord.profileCounters(level);
            helper.assertTrue(restored.get("matchId") == id && restored.get("sector") == 2
                    && restored.get("redeployDueTick") > 0 && restored.get("redeployDueTick") <= restored.get("battleTick")
                    && restored.get("rosterRestoredTick").equals(restored.get("redeployDueTick"))
                    && restored.get("liveSoldiers") == 6, "Late or incomplete roster after sector advance");
            place(helper, match, last, false);
        });
        helper.runAfterDelay(279, () -> {
            helper.assertTrue(match.round.winner() == Side.NATO && BrokenAccord.battle == null,
                    "Both sectors must be captured in order");
            assertClear(helper, first);
        });
        var ids = new java.util.HashSet<Long>();
        ids.add(id);
        for (int round = 0; round < 3; round++) {
            int start = 300 + round * 40;
            helper.runAfterDelay(start, () -> {
                helper.assertTrue(BrokenAccord.battle == null, "Restart overlapped prior round");
                BrokenAccord.battle = new Battle(level, sectors, 1, 10, 30);
                helper.assertTrue(BrokenAccord.lastRound(level).isEmpty(), "Old result visible during replay");
                helper.assertTrue(ids.add(BrokenAccord.profileCounters(level).get("matchId")), "Reused a round ID");
            });
            helper.runAfterDelay(start + 12, () -> {
                var running = BrokenAccord.battle;
                helper.assertTrue(running != null && running.spawns == 2, "Expected one soldier on each side");
                running.close("Controlled stop");
            });
            helper.runAfterDelay(start + 22, () -> {
                helper.assertTrue(BrokenAccord.battle == null && BrokenAccord.profileCounters(level).isEmpty(),
                        "Stopped round still exposed");
                var stopped = BrokenAccord.lastRound(level).orElseThrow();
                helper.assertTrue(stopped.winner() == BattleMenu.Role.NONE && ids.contains(stopped.matchId())
                        && stopped.natoDeployed() == 1 && stopped.edcDeployed() == 1
                        && stopped.remainingSoldiers() == 0 && stopped.remainingArrows() == 0,
                        "Invalid stop summary " + stopped);
                assertClear(helper, first);
            });
        }
        helper.runAfterDelay(420, () -> {
            writeEvidence("brokenaccord.lifecycleEvidence", "BA_LIFECYCLE PASS controlled=true sectors=2 restarts=3");
            helper.succeed();
        });
    }

    private static void writeEvidence(String property, String report) {
        String output = System.getProperty(property);
        if (output == null) return;
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of(output), report);
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static void place(GameTestHelper helper, Battle match, BlockPos point, boolean contest) {
        var soldiers = helper.getLevel().getEntitiesOfClass(Soldier.class, new AABB(point).inflate(40),
                bot -> bot.battle == match && bot.isAlive());
        helper.assertTrue(soldiers.size() == 6, "Expected two controlled squads");
        int nato = 0, edc = 0;
        for (Soldier bot : soldiers) {
            bot.setNoAi(true);
            bot.cooldown = Integer.MAX_VALUE;
            bot.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            int lane = bot.side == Side.NATO ? nato++ : edc++;
            int x = bot.side == Side.NATO ? -2 : contest ? 2 : 11;
            bot.moveTo(point.getX() + x + 0.5, point.getY(), point.getZ() + lane * 2 - 1.5, 0, 0);
        }
        helper.assertTrue(nato == 3 && edc == 3, "Wrong controlled roster");
    }

    private static void assertClear(GameTestHelper helper, BlockPos center) {
        helper.assertTrue(helper.getLevel().getEntitiesOfClass(Soldier.class, new AABB(center).inflate(40),
                Soldier::isAlive).isEmpty(), "Soldiers leaked across rounds or sectors");
    }
}
