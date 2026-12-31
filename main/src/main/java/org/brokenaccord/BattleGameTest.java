package org.brokenaccord;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.ChunkPos;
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

    // Keep the actual targeting, visibility, operator, projectile and damage paths running.
    // Only the two soldiers' poses, the obstruction and the target's health are controlled.
    @GameTest(template = "arena", batch = "brokenaccord.volley", timeoutTicks = 980)
    public static void controlledVolley(GameTestHelper helper) {
        helper.assertTrue(BrokenAccord.battle == null, "Overlapping volley");
        var trial = new WeaponTrial(helper);
        BrokenAccord.battle = trial.match;
        helper.runAfterDelay(9, trial::arrange);
        helper.runAfterDelay(59, trial::openLane);
        helper.onEachTick(trial::observe);
        helper.runAfterDelay(940, () -> {
            throw new IllegalStateException("Volley incomplete " + trial.match.status()
                    + " spent=" + trial.spent + " empty=" + trial.empty + " refilled=" + trial.refilled);
        });
    }

    private static final class WeaponTrial {
        final GameTestHelper helper;
        final Battle match;
        final boolean compat = Boolean.getBoolean("brokenaccord.expectCompat");
        Soldier shooter, target;
        boolean open, spent, empty, refilled;
        long last = System.nanoTime();
        int ticks, refillTick, delay;
        float damage;
        java.lang.reflect.Method magazine, chamber;

        WeaponTrial(GameTestHelper helper) {
            this.helper = helper;
            match = new Battle(helper.getLevel(), route(helper), 1, 30, 60);
        }

        void arrange() {
            for (var soldier : helper.getLevel().getEntitiesOfClass(Soldier.class,
                    new AABB(match.front().center()).inflate(28), s -> s.battle == match)) {
                if (soldier.side == Side.NATO) shooter = soldier;
                else target = soldier;
                soldier.setNoAi(true);
                soldier.getNavigation().stop();
                soldier.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
                var pos = helper.absolutePos(new BlockPos(soldier.side == Side.NATO ? 19 : 27, 1, 9));
                soldier.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
            }
            helper.assertTrue(shooter != null && target != null && shooter.rifle == compat && target.rifle == compat,
                    "Missing expected volley equipment");
            shooter.cooldown = 0;
            target.cooldown = Integer.MAX_VALUE;
            target.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH).setBaseValue(1000);
            target.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
            target.setHealth(1000);
            wall(true);
            helper.assertTrue(!shooter.hasLineOfSight(target), "Invalid obstruction");
            if (compat) {
                try {
                    var api = Class.forName("com.tacz.guns.api.item.IGun");
                    var stack = net.minecraft.world.item.ItemStack.class;
                    magazine = api.getMethod("getCurrentAmmoCount", stack);
                    chamber = api.getMethod("hasBulletInBarrel", stack);
                } catch (ReflectiveOperationException error) {
                    throw new IllegalStateException("Missing TaCZ ammunition reader", error);
                }
                helper.assertTrue(rounds() == 30, "Incorrect initial magazine plus chamber");
            }
        }

        void wall(boolean solid) {
            for (int y = 1; y <= 3; y++) for (int z = 8; z <= 10; z++)
                helper.setBlock(new BlockPos(23, y, z), solid ? net.minecraft.world.level.block.Blocks.STONE
                        : net.minecraft.world.level.block.Blocks.AIR);
        }

        int rounds() {
            var held = shooter.getMainHandItem();
            try {
                return ((Number) magazine.invoke(held.getItem(), held)).intValue()
                        + ((Boolean) chamber.invoke(held.getItem(), held) ? 1 : 0);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot observe TaCZ ammunition", error);
            }
        }

        void openLane() {
            helper.assertTrue(shooter.getTarget() == null && !shooter.hasLineOfSight(target)
                    && match.weapons.shots == 0 && match.weapons.arrows == 0 && match.hits == 0
                    && target.getHealth() == 1000 && (!compat || rounds() == 30), "Shot through a solid wall");
            wall(false);
            helper.assertTrue(shooter.hasLineOfSight(target), "Firing lane did not clear");
            open = true;
        }

        void observe() {
            ticks++;
            if (compat && System.getProperty("brokenaccord.evidence") != null) {
                long remaining = 50_000_000L - (System.nanoTime() - last);
                if (remaining > 0) java.util.concurrent.locks.LockSupport.parkNanos(remaining);
                last = System.nanoTime();
            }
            var weapons = match.weapons;
            if (match.closed && damage > 0 && BrokenAccord.battle == null) {
                var result = BrokenAccord.lastRound(helper.getLevel()).orElseThrow();
                helper.assertTrue(result.remainingArrows() == 0 && result.remainingSoldiers() == 0, "Dirty volley cleanup");
                BrokenAccord.LOG.info("BA_VOLLEY PASS compat={} blocked=true damage={} shots={} arrows={} ammo={} resupplies={} delay={}",
                        compat, damage, weapons.shots, weapons.arrows, compat ? "30-29-0-30-29" : "bow",
                        weapons.resupplies, delay);
                helper.succeed();
                return;
            }
            if (!open) return;
            helper.assertTrue(!match.closed && shooter.isAlive() && target.isAlive() && match.spawns == 2
                    && weapons.fallbacks == 0 && match.targeting.failures == 0, "Lost controlled combatants");
            if (compat) {
                helper.assertTrue(weapons.arrows == 0 && shooter.rifle && weapons.resupplies <= 1,
                        "Unexpected rifle fallback or resupply");
                int left = rounds();
                if (!refilled && weapons.resupplies == 0) {
                    if (weapons.shots == 1 && left == 29) spent = true;
                    if (weapons.shots == 30 && left == 0) empty = true;
                    return;
                }
                if (!refilled) {
                    helper.assertTrue(spent && empty && weapons.shots == 30 && left == 30,
                            "Resupply without measured magazine exhaustion");
                    refilled = true;
                    refillTick = ticks;
                }
                if (weapons.shots < 31 || left != 29) return;
                helper.assertTrue(weapons.shots == 31 && ticks - refillTick >= 50,
                        "Firing delay skipped after resupply");
            } else if (weapons.arrows == 0 || weapons.shots != 0) return;
            if (match.hits == 0 || target.getHealth() >= 1000) return;
            helper.assertTrue(shooter.getTarget() == target && target.getHealth() < target.getMaxHealth(),
                    "No damage to the intended target");
            damage = target.getMaxHealth() - target.getHealth();
            delay = compat ? ticks - refillTick : 0;
            open = false;
            match.close("Controlled volley");
        }
    }

    // Controlled loss of every slot distinguishes replacement waits from front transfers.
    @GameTest(template = "arena", batch = "brokenaccord.replacement", timeoutTicks = 210)
    public static void replacementDeadlines(GameTestHelper helper) {
        helper.assertTrue(BrokenAccord.battle == null, "Overlapping replacement check");
        var level = helper.getLevel();
        var match = new Battle(level, route(helper), 1, 10, 30);
        BrokenAccord.battle = match;
        long[] due = new long[2];
        long id = BrokenAccord.profileCounters(level).get("matchId");
        long[] observed = {-1, -1}; // tick of forced loss, last contiguous tick
        helper.runAfterDelay(9, () -> {
            var actors = level.getEntitiesOfClass(Soldier.class, new AABB(match.front().center()).inflate(28),
                    s -> s.battle == match && s.isAlive());
            helper.assertTrue(actors.size() == 2, "Missing initial replacement actors");
            for (Soldier soldier : actors) soldier.setHealth(0);
            var before = BrokenAccord.profileCounters(level);
            helper.assertTrue(before.get("unprocessedDeaths") == 2 && before.get("liveSoldiers") == 0
                    && before.get("pendingReplacements") == 0 && before.get("nextReplacementTick") == 0,
                    "Lost unprocessed casualties");
            long update = (before.get("battleTick") / Battle.STEP + 1) * Battle.STEP;
            due[0] = update + 80;
            due[1] = update + 140;
            observed[0] = observed[1] = before.get("battleTick");
        });
        // The two later spot checks alone could miss an early or late wave. Observe
        // the actual world and the independent slot counters on every battle tick.
        helper.onEachTick(() -> {
            if (observed[0] < 0 || observed[1] >= due[1]) return;
            var row = BrokenAccord.profileCounters(level);
            helper.assertTrue(row.getOrDefault("matchId", -1L) == id, "Changed match during replacement");
            long tick = row.get("battleTick");
            if (tick == observed[0]) return; // Same GameTest tick as the forced loss.
            helper.assertTrue(tick == observed[1] + 1, "Missing replacement observation at " + (observed[1] + 1));
            observed[1] = tick;
            boolean processed = tick >= due[0] - 80;
            int expected = tick < due[0] ? 0 : tick < due[1] ? 1 : 2;
            var actors = level.getEntitiesOfClass(Soldier.class, new AABB(match.front().center()).inflate(28),
                    s -> s.battle == match && s.isAlive());
            helper.assertTrue(actors.size() == expected
                    && actors.stream().filter(s -> s.side == Side.NATO).count() == Math.min(expected, 1)
                    && row.get("liveSoldiers") == expected && match.replacements == expected
                    && row.get("pendingReplacements") == (processed ? 2 - expected : 0)
                    && row.get("unprocessedDeaths") == (processed ? 0 : 2)
                    && row.get("soldierDeaths") == (processed ? 2 : 0)
                    && row.get("nextReplacementTick") == (processed && expected < 2 ? due[expected] : 0)
                    && row.get("lastReplacementTick") == (processed && expected < 2 ? due[1] : 0)
                    && row.get("spawnRetries") == 0 && row.get("lastAdvanceTick") == 0
                    && match.round.tickets() == (processed ? 9 : 10), "Replacement mismatch at " + tick + " " + row);
        });
        helper.runAfterDelay(19, () -> {
            var empty = BrokenAccord.profileCounters(level);
            helper.assertTrue(empty.get("unprocessedDeaths") == 0 && empty.get("soldierDeaths") == 2
                    && empty.get("pendingReplacements") == 2 && empty.get("spawnRetries") == 0
                    && empty.get("liveSoldiers") == 0 && empty.get("lastAdvanceTick") == 0
                    && empty.get("nextReplacementTick") == due[0] && empty.get("lastReplacementTick") == due[1]
                    && match.round.tickets() == 9, "Unexpected replacement delays or ticket cost");
        });
        helper.runAfterDelay(99, () -> {
            var first = BrokenAccord.profileCounters(level);
            helper.assertTrue(first.get("liveSoldiers") == 1 && first.get("pendingReplacements") == 1
                    && first.get("nextReplacementTick") == due[1] && first.get("lastReplacementTick") == due[1],
                    "NATO replacement missed its wave");
            for (Soldier bot : level.getEntitiesOfClass(Soldier.class, new AABB(match.front().center()).inflate(28),
                    s -> s.battle == match && s.isAlive())) {
                helper.assertTrue(bot.side == Side.NATO, "Wrong first replacement faction");
                bot.cooldown = Integer.MAX_VALUE;
            }
        });
        helper.runAfterDelay(159, () -> {
            var both = BrokenAccord.profileCounters(level);
            helper.assertTrue(both.get("liveSoldiers") == 2 && both.get("pendingReplacements") == 0
                    && both.get("nextReplacementTick") == 0 && both.get("lastReplacementTick") == 0
                    && both.get("spawnRetries") == 0 && both.get("soldierDeaths") == 2 && match.replacements == 2,
                    "EDC replacement or bookkeeping failed");
            helper.assertTrue(observed[1] == due[1], "Missing final replacement observation");
            BrokenAccord.LOG.info("BA_REPLACEMENT_WINDOW loss={} first={} second={} contiguous={} retries=0",
                    observed[0], due[0], due[1], observed[1] - observed[0]);
            match.close("Controlled replacements");
        });
        helper.runAfterDelay(165, () -> {
            helper.assertTrue(BrokenAccord.battle == null, "Replacement round not closed");
            assertClear(helper, match.front().center());
            BrokenAccord.LOG.info("BA_REPLACEMENT PASS deaths=2 pending=2 natoDelay=80 edcDelay=140 cost=1");
            helper.succeed();
        });
    }

    // Keep just the bystander's chunk ticking while battle-owned region tickets
    // move or disappear. Expiry is a backstop if another fixture assertion aborts.
    private static final TicketType<ChunkPos> CONTROL = TicketType.create("brokenaccord_test_control",
            java.util.Comparator.comparingLong(ChunkPos::toLong), 720);

    private static void checkControl(GameTestHelper helper, Pig original, java.util.UUID id,
                                     float health, ChunkPos chunk, boolean checkpoint) {
        var level = helper.getLevel();
        var found = level.getEntity(id);
        boolean valid = found == original && original.isAlive() && !original.isRemoved()
                && original.getUUID().equals(id) && original.getHealth() == health
                && (BrokenAccord.battle == null || BrokenAccord.battle.team(original) == null);
        if (!valid || checkpoint) {
            var source = original.getLastDamageSource();
            String detail = "tick=" + helper.getTick() + " age=" + original.tickCount
                    + " lookup=" + (found == null ? "missing" : found == original ? "same" : "different")
                    + " uuidSame=" + original.getUUID().equals(id) + " removed=" + original.getRemovalReason()
                    + " alive=" + original.isAlive() + " health=" + health + "->" + original.getHealth()
                    + " chunkSame=" + chunk.equals(original.chunkPosition())
                    + " loaded=" + level.hasChunkAt(original.blockPosition())
                    + " animals=" + level.getServer().isSpawningAnimals()
                    + " inWall=" + original.isInWall()
                    + " damage=" + (source == null ? "none" : source.getMsgId())
                    + " side=" + (BrokenAccord.battle == null ? null : BrokenAccord.battle.team(original));
            BrokenAccord.LOG.info("BA_NEUTRAL {}", detail);
            if (!valid) {
                level.getChunkSource().removeRegionTicket(CONTROL, chunk, 2, chunk, true);
                helper.fail("Neutral entity changed " + detail);
            }
        }
    }

    // Separate batch because all fixtures exercise the same singleton round lifecycle.
    // These placements prove event timing and scoring, not autonomous tactical performance.
    @GameTest(template = "arena", batch = "brokenaccord.lifecycle", timeoutTicks = 710)
    public static void controlledFront(GameTestHelper helper) {
        var level = helper.getLevel();
        var sectors = route(helper);
        BlockPos first = sectors.getFirst().center(), last = sectors.getLast().center();
        helper.assertTrue(BrokenAccord.battle == null, "Overlapping battle");
        // Join only after the arena and initial roster are live. Keep the original
        // identity and health through transfer, all three stops and both defenses.
        var column = first.offset(7, 0, 3);
        var controlChunk = new ChunkPos(column);
        level.getChunkSource().addRegionTicket(CONTROL, controlChunk, 2, controlChunk, true);
        var neutral = new Pig(EntityType.PIG, level);
        neutral.setNoAi(true);
        neutral.setPersistenceRequired();
        var originalId = neutral.getUUID();
        float initialHealth = neutral.getHealth();
        Battle match = new Battle(level, sectors, 3, 20, 30);
        BrokenAccord.battle = match;
        long id = BrokenAccord.profileCounters(level).get("matchId");
        helper.runAfterDelay(9, () -> {
            place(helper, match, last, false);
            // Diagnose the old placement before adding anything to the world. A
            // pig's eyes are in the first block, below a pillager's eye height.
            neutral.moveTo(column.getX() + 0.5, column.getY(), column.getZ() + 0.5, 0, 0);
            boolean oldInWall = neutral.isInWall();
            var feet = fixtureFeet(helper, column);
            neutral.moveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0, 0);
            BrokenAccord.LOG.info("BA_CONTROL_SITE oldBlock={} oldInWall={} rise={} inWall={}",
                    level.getBlockState(column).getBlock(), oldInWall, feet.getY() - column.getY(), neutral.isInWall());
            helper.assertTrue(!neutral.isInWall() && level.noCollision(neutral.getBoundingBox()),
                    "Obstructed neutral control");
            helper.assertTrue(level.addFreshEntity(neutral) && !neutral.isInvulnerable(), "Missing neutral control");
            checkControl(helper, neutral, originalId, initialHealth, controlChunk, true);
        });
        helper.onEachTick(() -> {
            long tick = helper.getTick();
            if (tick <= 9 || tick >= 660) return;
            boolean checkpoint = tick == 169 || tick == 279 || tick == 322 || tick == 362
                    || tick == 402 || tick == 429 || tick == 445;
            checkControl(helper, neutral, originalId, initialHealth, controlChunk, checkpoint);
        });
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
                    && gap.get("rosterRestoredTick") == 0 && gap.get("liveSoldiers") == 0
                    && gap.get("pendingReplacements") == 0 && gap.get("nextReplacementTick") == 0
                    && gap.get("lastReplacementTick") == 0 && gap.get("spawnRetries") == 0,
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
        // Force each defensive ending independently, using ordinary server roster updates.
        Battle[] endings = new Battle[2];
        helper.runAfterDelay(420, () -> {
            helper.assertTrue(BrokenAccord.battle == null, "Prior round still active");
            endings[0] = new Battle(level, sectors, 3, 1, 10);
            BrokenAccord.battle = endings[0];
            helper.assertTrue(ids.add(BrokenAccord.profileCounters(level).get("matchId")), "Reused ticket round ID");
        });
        helper.runAfterDelay(429, () -> {
            var ticket = endings[0];
            place(helper, ticket, first, true);
            var squad = level.getEntitiesOfClass(Soldier.class, new AABB(first).inflate(8),
                    soldier -> soldier.battle == ticket && soldier.isAlive());
            checkControl(helper, neutral, originalId, initialHealth, controlChunk, false);
            helper.assertTrue(ticket.team(neutral) == null, "Neutral entity joined a faction");
            for (Side side : Side.values()) {
                var friends = squad.stream().filter(bot -> bot.side == side).toList();
                helper.assertTrue(friends.size() == 3, "Missing controlled side");
                var attacker = friends.getFirst();
                var ally = friends.get(1);
                var enemy = squad.stream().filter(bot -> bot.side != side).findFirst().orElseThrow();
                var source = level.damageSources().mobAttack(attacker);
                float friendlyHealth = ally.getHealth(), enemyHealth = enemy.getHealth();
                helper.assertTrue(!ally.hurt(source, 2) && ally.getHealth() == friendlyHealth
                        && !neutral.hurt(source, 2) && neutral.getHealth() == initialHealth,
                        "Scripted friendly or unrelated hit from " + side + " was not blocked");
                helper.assertTrue(enemy.hurt(source, 2) && enemy.getHealth() < enemyHealth && enemy.isAlive(),
                        "Scripted opposing hit from " + side + " did not land");
            }
            helper.assertTrue(ticket.hits == 2 && ticket.round.tickets() == 1, "Incorrect hit accounting");
            squad.stream().filter(bot -> bot.side == Side.NATO).findFirst().orElseThrow().setHealth(0);
        });
        helper.runAfterDelay(445, () -> {
            var ticket = endings[0];
            helper.assertTrue(ticket.closed && ticket.round.winner() == Side.EDC && ticket.round.tickets() == 0
                    && ticket.round.seconds() > 0 && ticket.deaths == 1 && ticket.replacements == 0
                    && BrokenAccord.battle == null && BrokenAccord.lastRound(level).orElseThrow().winner() == BattleMenu.Role.EDC,
                    "Final ticket did not end the battle cleanly");
            assertClear(helper, first);
        });
        helper.runAfterDelay(450, () -> {
            endings[1] = new Battle(level, sectors, 3, 10, 10);
            BrokenAccord.battle = endings[1];
            helper.assertTrue(ids.add(BrokenAccord.profileCounters(level).get("matchId")), "Reused timeout round ID");
        });
        helper.runAfterDelay(459, () -> place(helper, endings[1], first, true));
        helper.runAfterDelay(660, () -> {
            var timeout = endings[1];
            helper.assertTrue(timeout.closed && timeout.round.winner() == Side.EDC && timeout.round.seconds() == 0
                    && timeout.round.tickets() == 10 && timeout.deaths == 0 && timeout.contestedSeconds == 10
                    && BrokenAccord.battle == null && BrokenAccord.lastRound(level).orElseThrow().winner() == BattleMenu.Role.EDC,
                    "Contested clock did not expire cleanly");
            assertClear(helper, first);
            checkControl(helper, neutral, originalId, initialHealth, controlChunk, true);
            neutral.discard();
            level.getChunkSource().removeRegionTicket(CONTROL, controlChunk, 2, controlChunk, true);
            BrokenAccord.LOG.info("BA_DEFENSE PASS scripted=true allyBlocked=2 neutralBlocked=2 enemyHurt=2 finalTicket=1 contestedTimeout=10");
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

    // Structure-relative sector anchors are scoring coordinates. For controlled
    // placements resolve the floor in that exact column, as real spawns do.
    private static BlockPos fixtureFeet(GameTestHelper helper, BlockPos column) {
        var level = helper.getLevel();
        for (int rise = 0; rise <= 3; rise++) {
            var feet = column.above(rise);
            var floor = feet.below();
            if (level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)
                    && level.getBlockState(feet).isAir() && level.getBlockState(feet.above()).isAir()) {
                return feet;
            }
        }
        throw new IllegalStateException("No clear floor for controlled placement at " + column);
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
            var feet = fixtureFeet(helper, point.offset(x, 0, lane * 2 - 2));
            bot.moveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0, 0);
        }
        helper.assertTrue(nato == 3 && edc == 3, "Wrong controlled roster");
    }

    private static void assertClear(GameTestHelper helper, BlockPos center) {
        helper.assertTrue(helper.getLevel().getEntitiesOfClass(Soldier.class, new AABB(center).inflate(40),
                Soldier::isAlive).isEmpty(), "Soldiers leaked across rounds or sectors");
    }
}
