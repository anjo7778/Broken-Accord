package org.brokenaccord;

import java.util.List;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.brokenaccord.firelane.LaneDecision;

/** Two independent live matches. Only the shooter may attack. No scripted targets or damage. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class HostedLaneTrial {
    @GameTest(template = "arena", batch = "brokenaccord.lanenato", timeoutTicks = 300)
    public static void natoLane(GameTestHelper helper) { new Trial(helper, Side.NATO); }

    @GameTest(template = "arena", batch = "brokenaccord.laneedc", timeoutTicks = 300)
    public static void edcLane(GameTestHelper helper) { new Trial(helper, Side.EDC); }

    private static final class Trial {
        final GameTestHelper helper;
        final Side side;
        final Battle battle;
        final Battle.Lanes lanes = new Battle.Lanes();
        final boolean rifle = Boolean.getBoolean("brokenaccord.expectCompat");
        final long match;
        long last = System.nanoTime();
        Soldier shooter, ally, target, spare;
        ItemStack weapon;
        int held, before, after, tick, opened;
        boolean arrowSeen;
        float damage;

        Trial(GameTestHelper helper, Side side) {
            this.helper = helper;
            this.side = side;
            helper.assertTrue(Boolean.getBoolean("brokenaccord.laneTrial") && BrokenAccord.battle == null
                    && "true".equals(System.getenv("GITHUB_ACTIONS"))
                    && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                    && ModList.get().isLoaded("tacz") == rifle && ModList.get().isLoaded("activeragdoll") == rifle
                    && !ModList.get().isLoaded("brokenaccord_performance"), "Wrong lane environment");
            var sector = new Sector(helper.absolutePos(new BlockPos(23, 1, 9)), Direction.EAST, 6);
            battle = new Battle(helper.getLevel(), List.of(sector), 2, 30, 60);
            battle.lanes = lanes;
            BrokenAccord.battle = battle;
            match = battle.profileCounters().get("matchId");
            helper.runAfterDelay(9, this::arrange);
            helper.runAfterDelay(59, this::clear);
            helper.onEachTick(this::observe);
        }

        void place(Soldier bot, int x, int z) {
            var pos = helper.absolutePos(new BlockPos(side == Side.NATO ? x : 46 - x, 1, z));
            bot.setDeltaMovement(Vec3.ZERO);
            bot.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
        }

        void arrange() {
            for (var bot : helper.getLevel().getEntitiesOfClass(Soldier.class,
                    new AABB(battle.front().center()).inflate(30), s -> s.battle == battle)) {
                bot.setNoAi(true);
                bot.getNavigation().stop();
                bot.cooldown = Integer.MAX_VALUE;
                if (bot.side == side) {
                    if (shooter == null) shooter = bot;
                    else ally = bot;
                } else if (target == null) target = bot;
                else spare = bot;
            }
            helper.assertTrue(shooter != null && ally != null && target != null && spare != null
                    && battle.spawns == 4, "Missing lane roster");
            place(shooter, 19, 9);
            place(ally, 23, 9);
            place(target, 27, 9);
            place(spare, 32, 16);
            target.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
            target.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
            target.setHealth(1000);
            shooter.cooldown = 15; // Let the poses stabilize before the first attempted shot.
            weapon = shooter.getMainHandItem();
            before = ammo();
            helper.assertTrue(shooter.hasLineOfSight(target) && shooter.rifle == rifle
                    && (rifle ? before == 30 : weapon.is(Items.BOW)), "Invalid opening lane");
            BrokenAccord.LOG.info("BA_LANE START side={} match={} rifle={} shooter={} ally={} enemy={} ammo={}",
                    side, match, rifle, shooter.getId(), ally.getId(), target.getId(), before);
        }

        // The bow has no magazine. Its ammunition evidence is the actual spawned arrow and the fire counter.
        int ammo() {
            if (!rifle) return 0;
            try {
                Class<?> api = Class.forName("com.tacz.guns.api.item.IGun");
                int mag = ((Number)api.getMethod("getCurrentAmmoCount", ItemStack.class)
                        .invoke(weapon.getItem(), weapon)).intValue();
                return mag + ((Boolean)api.getMethod("hasBulletInBarrel", ItemStack.class)
                        .invoke(weapon.getItem(), weapon) ? 1 : 0);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot read rifle ammunition", error);
            }
        }

        void blocked() {
            Weapons w = battle.weapons;
            helper.assertTrue(shooter.getTarget() == target && shooter.hasLineOfSight(target)
                    && lanes.last.action() == LaneDecision.Action.WAIT && ally.getUUID().equals(lanes.last.friendly())
                    && lanes.last.reason() == LaneDecision.Reason.FRIENDLY_IN_LANE
                    && lanes.clears == 0 && lanes.rechecks == 0 && w.shots == 0 && w.arrows == 0
                    && w.waits == 0 && w.resupplies == 0 && w.fallbacks == 0 && battle.arrows.isEmpty()
                    && shooter.shotPolicy.faults() == 0 && weapon == shooter.getMainHandItem()
                    && shooter.rifle == rifle && ammo() == before && battle.hits == 0
                    && target.getHealth() == 1000, "A held lane altered combat state or lost the blocker");
        }

        void clear() {
            helper.assertTrue(lanes.waits >= 6 && lanes.last != null, "Too few real held orders");
            blocked();
            held = lanes.waits;
            BrokenAccord.LOG.info("BA_LANE HOLD side={} match={} waits={} ally={} reason={} ammo={} faults={} fallbacks={}",
                    side, match, held, ally.getId(), lanes.last.reason(), ammo(), shooter.shotPolicy.faults(),
                    battle.weapons.fallbacks);
            opened = tick;
            place(ally, 23, 13);
        }

        void observe() {
            tick++;
            if (rifle) {
                // Like controlledVolley, let the real TaCZ draw and operator clocks advance.
                long rest = 50_000_000L - (System.nanoTime() - last);
                if (rest > 0) LockSupport.parkNanos(rest);
                last = System.nanoTime();
            }
            if (battle.closed && damage > 0 && BrokenAccord.battle == null) {
                finish();
                return;
            }
            if (shooter == null) return;
            Weapons w = battle.weapons;
            if (tick == 250 || lanes.rechecks > 0) {
                BrokenAccord.LOG.info("BA_LANE INCOMPLETE side={} match={} waits={} clear={} rechecks={} issue={} shots={} arrows={} hits={}",
                        side, match, lanes.waits, lanes.clears, lanes.rechecks,
                        lanes.refusals.keySet().stream().findFirst().orElse(null), w.shots, w.arrows, battle.hits);
            }
            helper.assertTrue(!battle.closed && battle.deaths == 0 && battle.spawns == 4
                    && ally.getHealth() == ally.getMaxHealth() && weapon == shooter.getMainHandItem()
                    && shooter.rifle == rifle && shooter.shotPolicy.faults() == 0 && w.resupplies == 0
                    && w.fallbacks == 0 && lanes.rechecks == 0 && lanes.refusals.isEmpty()
                    && battle.targeting.failures == 0, "Lane roster, sampling or weapon fault");
            if (opened == 0) {
                if (lanes.last != null) blocked();
                return;
            }
            if (battle.arrows.stream().anyMatch(a -> a.getOwner() == shooter && !a.isRemoved())) arrowSeen = true;
            if (w.shots + w.arrows == 0) return;
            after = ammo();
            helper.assertTrue(shooter.getTarget() == target && lanes.clears > 0 && lanes.last.mayFire()
                    && (rifle ? w.arrows == 0 && after == before - w.shots : w.shots == 0)
                    && (rifle ? lanes.bowChecks : lanes.rifleChecks) == 0
                    && lanes.rifleChecks + lanes.bowChecks == lanes.clears + lanes.waits,
                    "Unexpected weapon, decision or ammunition after clearance");
            if (battle.hits == 0 || target.getHealth() == 1000) return;
            helper.assertTrue(rifle || arrowSeen, "No live arrow belonging to shooter");
            damage = 1000 - target.getHealth();
            battle.close("Lane trial complete");
        }

        void finish() {
            var summary = BrokenAccord.lastRound(helper.getLevel()).orElseThrow();
            Weapons w = battle.weapons;
            helper.assertTrue(summary.matchId() == match && summary.natoDeployed() == 2 && summary.edcDeployed() == 2
                    && summary.remainingArrows() == 0 && summary.remainingSoldiers() == 0
                    && summary.soldierFallbacks() == 0 && summary.targetingFailures() == 0
                    && summary.rifleShots() == w.shots && summary.arrowsFired() == w.arrows
                    && battle.arrows.isEmpty() && BrokenAccord.profileCounters(helper.getLevel()).isEmpty()
                    && List.of(shooter, ally, target, spare).stream().allMatch(Soldier::isRemoved), "Lane cleanup failed");
            BrokenAccord.LOG.info("BA_LANE PASS side={} match={} rifle={} held={} clears={} rechecks={} rifleChecks={} bowChecks={} shots={} arrows={} arrowSeen={} before={} after={} hits={} damage={} fallbacks={} cleaned=true",
                    side, match, rifle, held, lanes.clears, lanes.rechecks, lanes.rifleChecks, lanes.bowChecks,
                    w.shots, w.arrows, arrowSeen, before, after, battle.hits, damage, w.fallbacks);
            helper.succeed();
        }
    }
}
