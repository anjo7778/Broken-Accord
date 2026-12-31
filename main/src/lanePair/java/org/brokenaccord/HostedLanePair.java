package org.brokenaccord;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.lanesampling.Sampling;

/** Compare ordinary fire to live lane checks in the same arena with unmodified movement and health. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class HostedLanePair {
    @GameTest(template = "arena", batch = "brokenaccord.lanepair", timeoutTicks = 4680)
    public static void pair(GameTestHelper helper) {
        var level = helper.getLevel();
        boolean rifle = Boolean.getBoolean("brokenaccord.expectCompat");
        helper.assertTrue(Boolean.getBoolean("brokenaccord.laneTrial") && BrokenAccord.battle == null
                && "true".equals(System.getenv("GITHUB_ACTIONS")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && ModList.get().isLoaded("tacz") == rifle && ModList.get().isLoaded("activeragdoll") == rifle
                && !ModList.get().isLoaded("brokenaccord_performance"), "Unexpected lane comparison environment");
        var route = List.of(new Sector(helper.absolutePos(new BlockPos(23, 1, 9)), Direction.EAST, 6),
                new Sector(helper.absolutePos(new BlockPos(23, 1, 26)), Direction.EAST, 6));
        if (rifle) {
            long[] last = {System.nanoTime()};
            helper.onEachTick(() -> {
                if (BrokenAccord.battle == null) return;
                long rest = 50_000_000L - (System.nanoTime() - last[0]);
                if (rest > 0) LockSupport.parkNanos(rest);
                last[0] = System.nanoTime();
            });
        }
        var control = new Trace(helper, route, rifle, false, false);
        Trace[] treatment = new Trace[1];
        helper.runAfterDelay(1500, () -> {
            control.finish();
            var guarded = new Trace(helper, route, rifle, true, false);
            helper.assertTrue(guarded.match > control.match, "Lane trial reused a round");
            treatment[0] = guarded;
        });
        helper.runAfterDelay(3000, () -> {
            treatment[0].finish();
            if (rifle) {
                helper.succeed();
                return;
            }
            var extended = new Trace(helper, route, false, true, true);
            helper.assertTrue(extended.match > treatment[0].match, "First-step comparison reused a round");
            treatment[0] = extended;
        });
        if (!rifle) helper.runAfterDelay(4500, () -> {
            treatment[0].finish();
            helper.succeed();
        });
    }

    private static final class Trace implements Battle.ShotProbe {
        final GameTestHelper helper;
        final Battle battle;
        final boolean rifle, guarded;
        final long match;
        final HostedLanePairAudit audit;
        record Position(Side team, int number) {}
        final HashMap<Position, UUID> slots = new HashMap<>();
        final HashMap<UUID, UUID> returns = new HashMap<>();
        int returnsChecked;
        final Set<UUID> observed = new HashSet<>(), waiting = new HashSet<>();
        final List<Long> checks = new ArrayList<>(), attempts = new ArrayList<>();
        final AABB arena;
        Method magazine, chamber;
        Set<UUID> expected;
        Sampling sample;
        LaneDecision decision;
        long start, measured;
        int ammo, shots, supplies, spent, contacts, failures, resumed, checkedIds, inLane, crossing;
        int postReplacement, postAdvance, peak, seconds, nato, edc;

        Trace(GameTestHelper helper, List<Sector> route, boolean rifle, boolean guarded, boolean extended) {
            this.helper = helper;
            this.rifle = rifle;
            this.guarded = guarded;
            if (rifle) {
                try {
                    var gun = Class.forName("com.tacz.guns.api.item.IGun");
                    magazine = gun.getMethod("getCurrentAmmoCount", ItemStack.class);
                    chamber = gun.getMethod("hasBulletInBarrel", ItemStack.class);
                } catch (ReflectiveOperationException error) {
                    throw new IllegalStateException("Cannot observe TaCZ ammo", error);
                }
            }
            arena = new AABB(route.getFirst().center()).inflate(64);
            battle = new Battle(helper.getLevel(), route, 8, 30, 35);
            match = battle.profileCounters().get("matchId");
            helper.assertTrue(!extended || guarded && !rifle, "Wrong first-step arm");
            if (guarded) {
                battle.lanes = new Battle.Lanes();
                battle.lanes.guardExpandedBow = extended;
            }
            audit = new HostedLanePairAudit(battle, match, guarded);
            battle.shotProbe = this;
            battle.scoreObserver = (tick, sector, a, d, live, pending, due, returns, points) -> {
                peak = Math.max(peak, points);
                seconds++;
            };
            BrokenAccord.battle = battle;
            BrokenAccord.LOG.info("BA_LANE_PAIR START match={} guarded={} rifle={} bots=8 tickets=30 seconds=35 extended={}", match, guarded, rifle, extended);
        }

        int ammo(Soldier shooter) {
            var stack = shooter.getMainHandItem();
            if (!rifle) return stack.is(Items.BOW) ? 0 : -1;
            try {
                return ((Number)magazine.invoke(stack.getItem(), stack)).intValue()
                        + ((Boolean)chamber.invoke(stack.getItem(), stack) ? 1 : 0);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot read rifle", error);
            }
        }

        @Override public void spawned(Soldier soldier, int slot, boolean replacement) {
            UUID id = soldier.getUUID();
            UUID previous = slots.put(new Position(soldier.side, slot), id);
            if (replacement) {
                if (previous == null || id.equals(previous)) failures++;
                else returns.put(id, previous);
            }
        }

        private record Movement(UUID actor, int tick, net.minecraft.world.phys.Vec3 destination,
                                boolean cover, boolean repath, boolean requested, boolean accepted) {}
        private Movement movement;

        @Override public void orderedAttempt(Soldier shooter, net.minecraft.world.phys.Vec3 destination,
                                             boolean cover, boolean repath, boolean requested, boolean accepted) {
            if (movement != null) throw new IllegalStateException("Overlapping lane attempts");
            movement = new Movement(shooter.getUUID(), audit.now(), destination, cover, repath, requested, accepted);
            before(shooter);
        }

        @Override public void before(Soldier shooter) {
            // Independent live query on both arms. Exclude it and ammo reads from shot timing.
            expected = new HashSet<>();
            for (var bot : battle.level.getEntitiesOfClass(Soldier.class, arena,
                    actor -> actor.battle == battle && actor.isAlive() && actor.side == shooter.side)) {
                expected.add(bot.getUUID());
            }
            observed.addAll(expected);
            if (shooter.side == Side.NATO) nato++; else edc++;
            ammo = ammo(shooter);
            shots = battle.weapons.shots + battle.weapons.arrows;
            supplies = battle.weapons.resupplies;
            decision = null;
            sample = null;
            measured = 0;
            audit.begin(shooter);
            start = System.nanoTime();
        }

        @Override public void sampled(Soldier shooter, Sampling result, LaneDecision verdict, long nanos) {
            if (!guarded || sample != null) failures++;
            sample = result;
            decision = verdict;
            measured = nanos;
            audit.sampled(result, verdict);
        }

        @Override public void friendlyContact() { contacts++; }

        @Override public void after(Soldier shooter) {
            attempts.add(System.nanoTime() - start);
            Movement order = movement;
            movement = null;
            var w = battle.weapons;
            int fired = w.shots + w.arrows - shots;
            audit.end(fired == 1);
            int after = ammo(shooter);
            if (!expected.contains(shooter.getUUID()) || shooter.rifle != rifle || ammo < 0 || after < 0
                    || fired < 0 || fired > 1 || w.fallbacks != 0 || shooter.shotPolicy.faults() != 0) failures++;
            if (w.resupplies != supplies) {
                if (!rifle || fired != 0 || after != 30 || w.resupplies != supplies + 1) failures++;
            } else if (rifle) {
                spent += ammo - after;
                if (ammo - after != fired) failures++;
            }
            if (!guarded) {
                if (sample != null || decision != null || battle.lanes != null) failures++;
                return;
            }
            if (sample == null || decision == null || measured <= 0) {
                failures++;
                return;
            }
            checks.add(measured);
            if (!decision.mayFire() && (ammo != after || fired != 0 || supplies != w.resupplies)) failures++;
            if (decision.action() == LaneDecision.Action.RECHECK) {
                if (battle.lanes.rechecks < 4)
                    BrokenAccord.LOG.info("BA_LANE_PAIR RECHECK match={} issue={} reason={} shooter={} tick={}",
                            match, sample.issue(), decision.reason(), shooter.getId(), battle.level.getGameTime());
                return;
            }
            var lane = sample.sample();
            var actual = new HashSet<UUID>();
            for (var body : lane.bodies()) actual.add(body.id());
            if (!expected.equals(actual) || actual.size() != lane.bodies().size()
                    || !shooter.getUUID().equals(lane.shooter()) || lane.tick() != battle.level.getGameTime()) failures++;
            for (var id : expected) {
                UUID prior = returns.remove(id);
                if (prior == null) continue;
                if (actual.contains(prior) || !actual.contains(id)) failures++;
                if (++returnsChecked == 1)
                    BrokenAccord.LOG.info("BA_LANE_PAIR REPLACED match={} prior={} current={} oldAbsent={} newPresent={}",
                            match, prior, id, !actual.contains(prior), actual.contains(id));
            }
            checkedIds += actual.size();
            if (battle.replacements > 0) postReplacement++;
            if (battle.round.index() > 0) postAdvance++;
            if (decision.action() == LaneDecision.Action.WAIT) {
                if (!actual.contains(decision.friendly()) || shooter.getUUID().equals(decision.friendly())) {
                    failures++;
                    return;
                }
                reciprocal(shooter, order);
                boolean predicted = decision.reason() == LaneDecision.Reason.FRIENDLY_CROSSING;
                if (predicted) crossing++; else inLane++;
                if ((predicted ? crossing : inLane) == 1) {
                    BrokenAccord.LOG.info("BA_LANE_PAIR HOLD match={} shooter={} blocker={} reason={} members={} before={} after={} fired={} checkNanos={}",
                            match, shooter.getUUID(), decision.friendly(),
                            decision.reason(), actual.size(), ammo, after, fired, measured);
                }
                waiting.add(shooter.getUUID());
            } else if (fired == 1 && waiting.remove(shooter.getUUID())) resumed++;
        }

        // Logged after the measured attempt. Keep only this order tick and no entity references.
        private final HashMap<UUID, Waiting> peers = new HashMap<>();
        private int peerTick = -1;
        private record Waiting(UUID blocker, String row) {}

        private static String mm(net.minecraft.world.phys.Vec3 v) {
            return Math.round(v.x * 1000) + "," + Math.round(v.y * 1000) + "," + Math.round(v.z * 1000);
        }

        private static String mm(org.brokenaccord.firelane.Point3 v) {
            return Math.round(v.x() * 1000) + "," + Math.round(v.y() * 1000) + "," + Math.round(v.z() * 1000);
        }

        private void reciprocal(Soldier shooter, Movement order) {
            int tick = audit.now();
            if (tick != peerTick) {
                peers.clear();
                peerTick = tick;
            }
            var id = shooter.getUUID();
            var blocker = decision.friendly();
            var target = shooter.getTarget();
            var lane = sample.sample();
            var lanes = battle.lanes;
            var direct = lanes.guardExpandedBow ? lanes.unextended : decision;
            boolean extended = lanes.guardExpandedBow && lanes.checkedFirstStep;
            if (battle.squads != null || target == null || peers.size() >= 16 || peers.containsKey(id)
                    || order == null || order.tick() != tick || !order.actor().equals(id)
                    || direct == null || lane.tick() != battle.level.getGameTime() || !decision.equals(lanes.last))
                throw new IllegalStateException("Missing same-tick lane or movement observation");
            var self = lane.bodies().stream().filter(b -> id.equals(b.id())).findFirst().orElseThrow();
            var body = lane.bodies().stream().filter(b -> blocker.equals(b.id())).findFirst().orElseThrow();
            int slot = slots.entrySet().stream().filter(e -> id.equals(e.getValue()) && e.getKey().team() == shooter.side)
                    .findFirst().orElseThrow().getKey().number();
            var nav = shooter.getNavigation();
            var path = nav.getPath();
            String goal = path == null ? "none" : mm(net.minecraft.world.phys.Vec3.atBottomCenterOf(path.getTarget()));
            String row = "BA_LANE_PAIR RECIPROCAL match=" + match + " sector=" + (battle.round.index() + 1)
                    + " tick=" + tick + " world=" + lane.tick() + " seq=" + attempts.size()
                    + " side=" + shooter.side + " slot=" + slot
                    + " shooter=" + id + " blocker=" + blocker + " target=" + target.getUUID()
                    + " direct=" + direct.action() + " directReason=" + direct.reason()
                    + " firstStep=" + extended + " verdict=" + decision.action() + " reason=" + decision.reason()
                    + " muzzle=" + mm(lane.shot().start()) + " end=" + mm(lane.shot().end())
                    + " aim=" + mm(target.getBoundingBox().getCenter())
                    + " lower=" + mm(body.min()) + " upper=" + mm(body.max()) + " blockerMotion=" + mm(body.velocity())
                    + " feet=" + mm(shooter.position()) + " velocity=" + mm(self.velocity())
                    + " destination=" + mm(order.destination()) + " cover=" + order.cover() + " repath=" + order.repath()
                    + " requested=" + order.requested() + " accepted=" + order.accepted()
                    + " navDone=" + nav.isDone() + " navGoal=" + goal
                    + " node=" + (path == null ? -1 : path.getNextNodeIndex());
            var other = peers.get(blocker);
            peers.put(id, new Waiting(blocker, row));
            if (other != null && id.equals(other.blocker())) {
                BrokenAccord.LOG.info(other.row());
                BrokenAccord.LOG.info(row);
            }
        }

        long p95(List<Long> values) {
            if (values.isEmpty()) return 0;
            values.sort(Long::compare);
            return values.get((values.size() * 95 - 1) / 100);
        }

        void finish() {
            peers.clear();
            if (movement != null) failures++;
            var w = battle.weapons;
            var lanes = battle.lanes;
            int rechecks = guarded ? lanes.rechecks : 0;
            if (!audit.finish(attempts.size(), w.shots + w.arrows, contacts, inLane + crossing)) failures++;
            long total = checks.stream().mapToLong(Long::longValue).sum();
            long maximum = checks.stream().mapToLong(Long::longValue).max().orElse(0);
            BrokenAccord.LOG.info("BA_LANE_PAIR RESULT match={} guarded={} rifle={} attempts={} nato={} edc={} attemptP95Ns={} checks={} totalNs={} p95Ns={} maxNs={} identities={} checkedIds={} returnsChecked={} postReplacement={} postAdvance={} inLane={} crossing={} resumed={} rechecks={} contacts={} shots={} arrows={} ammoSpent={} resupplies={} hits={} deaths={} replacements={} natoReached={} edcReached={} peak={} sectorsTaken={} winner={} seconds={} weaponFallbacks={} failures={}",
                    match, guarded, rifle, attempts.size(), nato, edc, p95(attempts), checks.size(), total,
                    p95(checks), maximum, observed.size(), checkedIds, returnsChecked, postReplacement, postAdvance, inLane,
                    crossing, resumed, rechecks, contacts, w.shots, w.arrows, spent, w.resupplies, battle.hits,
                    battle.deaths, battle.replacements, battle.natoOnPoint, battle.edcOnPoint, peak,
                    battle.round.winner() == Side.NATO ? 2 : battle.round.index(), battle.round.winner(), seconds,
                    w.fallbacks, failures);
            helper.assertTrue(battle.closed && battle.round.winner() != null && BrokenAccord.battle == null
                    && battle.shotProbe == null && battle.scoreObserver == null && battle.squads == null
                    && battle.arrows.isEmpty() && BrokenAccord.profileCounters(battle.level).isEmpty()
                    && battle.level.getEntitiesOfClass(Soldier.class, arena, s -> s.battle == battle && s.isAlive()).isEmpty(),
                    "Lane comparison incomplete");
            var row = BrokenAccord.lastRound(battle.level).orElseThrow();
            helper.assertTrue(row.matchId() == match && row.natoDeployed() == 8 && row.edcDeployed() == 8
                    && row.winner().name().equals(battle.round.winner().name()) && row.remainingSoldiers() == 0
                    && row.remainingArrows() == 0 && row.soldierFallbacks() == 0 && row.targetingFailures() == 0
                    && row.rifleShots() == spent && row.arrowsFired() == w.arrows && row.playerDeaths() == 0
                    && (rifle ? w.shots > 0 && w.arrows == 0 : w.shots == 0 && w.arrows > 0)
                    && battle.natoOnPoint > 0 && battle.edcOnPoint > 0 && battle.replacements > 0
                    && battle.hits > 0 && battle.deaths > 0 && seconds > 0 && failures == 0
                    && nato > 0 && edc > 0 && observed.size() > 16, "Combat, ammo or roster audit failed");
            if (guarded) {
                helper.assertTrue(checks.size() == attempts.size() && lanes.waits == inLane + crossing
                        && lanes.clears + lanes.waits + rechecks == checks.size() && rechecks == 0
                        && lanes.waits > 0 && resumed > 0 && postReplacement > 0 && returnsChecked > 0 && checkedIds >= checks.size()
                        && (battle.round.index() == 0 || postAdvance > 0)
                        && (rifle ? lanes.rifleChecks : lanes.bowChecks) == checks.size()
                        && total >= maximum && maximum > 0, "Guard or movement evidence missing");
            }
            BrokenAccord.LOG.info("BA_LANE_PAIR CLEAN match={} guarded={} released=true", match, guarded);
        }
    }
}
