package org.brokenaccord;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.lanesampling.Sampling;

/** Hosted only. Both roster slots take their normal orders, including targeting and cooldowns. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class HostedSightlines {
    @GameTest(template = "arena", batch = "brokenaccord.sightlines", timeoutTicks = 600)
    public static void enemyVisibility(GameTestHelper helper) {
        boolean rifle = Boolean.getBoolean("brokenaccord.expectCompat");
        helper.assertTrue(Boolean.getBoolean("brokenaccord.laneTrial") && Boolean.getBoolean("brokenaccord.sightlines")
                && "sightlines".equals(System.getenv("BA_LANE_SCENE"))
                && "true".equals(System.getenv("GITHUB_ACTIONS")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && ModList.get().isLoaded("tacz") == rifle && ModList.get().isLoaded("activeragdoll") == rifle
                && !ModList.get().isLoaded("brokenaccord_performance") && BrokenAccord.battle == null,
                "Wrong sightlines profile or overlapping battle");
        new Trial(helper, rifle);
    }

    private enum Phase {
        INITIAL, OPEN, BLOCKED, REOPEN;
        boolean visible() { return this == OPEN || this == REOPEN; }
    }

    private static final class Window {
        int orders, ready, staleTicks, firstTargetState = -1, firstShot = -1;
        int attempts, shots, hits, lateHits, startAmmo;
        float damage, lateDamage;
    }

    private static final class Fighter {
        final Soldier bot;
        final Vec3 feet;
        final ItemStack weapon;
        Window window = new Window();
        int shots, attempts, hits;
        float health;
        boolean contact;

        Fighter(Soldier bot, Vec3 feet) {
            this.bot = bot;
            this.feet = feet;
            weapon = bot.getMainHandItem();
            bot.moveTo(feet.x, feet.y, feet.z, 0, 0);
            bot.setDeltaMovement(Vec3.ZERO);
            bot.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0);
            bot.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
            bot.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
            bot.setHealth(1000);
            health = bot.getHealth();
        }

        // A bow issues one real arrow per discharge and has no consumable magazine.
        int ammo() {
            if (!bot.rifle) return 0;
            try {
                var api = Class.forName("com.tacz.guns.api.item.IGun");
                int count = ((Number) api.getMethod("getCurrentAmmoCount", ItemStack.class)
                        .invoke(weapon.getItem(), weapon)).intValue();
                boolean chamber = (Boolean) api.getMethod("hasBulletInBarrel", ItemStack.class)
                        .invoke(weapon.getItem(), weapon);
                return count + (chamber ? 1 : 0);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot read sightlines ammunition", error);
            }
        }
    }

    private record Launch(Projectile projectile, Fighter owner, Phase phase, int tick) {}

    public static final class Trial implements Battle.ShotProbe {
        private final GameTestHelper helper;
        private final boolean rifle;
        private final BlockPos site;
        private final Battle battle;
        private final Battle.Lanes lanes = new Battle.Lanes();
        private final long match;
        private final Map<Side, Fighter> team = new EnumMap<>(Side.class);
        private final Map<UUID, Launch> flights = new HashMap<>();
        private final Set<UUID> atWall = new HashSet<>();
        private int unknown, visibleOrders;
        private Phase phase = Phase.INITIAL;
        private int tick, since, armed = -1, carried, callbacks;
        private long last = System.nanoTime();
        private Fighter attempt;
        private int priorShots, priorJoins;
        private boolean sampled, registered, closing;
        private String failure;

        Trial(GameTestHelper helper, boolean rifle) {
            this.helper = helper;
            this.rifle = rifle;
            site = chooseSite();
            var sector = new Sector(helper.absolutePos(site), Direction.EAST, 6);
            battle = new Battle(helper.getLevel(), List.of(sector), 1, 30, 60);
            match = battle.profileCounters().get("matchId");
            battle.lanes = lanes;
            battle.shotProbe = this;
            wall(true);
            NeoForge.EVENT_BUS.register(this);
            registered = true;
            BrokenAccord.battle = battle;
            helper.onEachTick(this::observe);
            BrokenAccord.LOG.info("BA_SIGHTLINES START compat={} match={} x={} y={} z={} range=8 step={} guard=true",
                    rifle, match, site.getX(), site.getY(), site.getZ(), Battle.STEP);
        }

        // Only replace verified air inside the generated arena. Never adapt the site to shot outcomes.
        private BlockPos chooseSite() {
            for (int z : new int[] {9, 18, 22}) {
                height: for (int y = 1; y <= 3; y++) {
                    BlockPos center = new BlockPos(23, y, z);
                    for (int x = -4; x <= 4; x++) for (int dz = -1; dz <= 1; dz++) {
                        var p = helper.absolutePos(center.offset(x, 0, dz));
                        var level = helper.getLevel();
                        if (!level.getBlockState(p.below()).is(Blocks.STONE) || !level.isEmptyBlock(p)
                                || !level.isEmptyBlock(p.above()) || !level.isEmptyBlock(p.above(2))) continue height;
                    }
                    return center;
                }
            }
            throw new IllegalStateException("No clear stone-supported sightlines site");
        }

        private void wall(boolean solid) {
            for (int y = 0; y < 3; y++) for (int z = -1; z <= 1; z++)
                helper.setBlock(site.offset(0, y, z), solid ? Blocks.STONE : Blocks.AIR);
        }

        private boolean wallMatches(boolean solid) {
            for (int y = 0; y < 3; y++) for (int z = -1; z <= 1; z++) {
                var state = battle.level.getBlockState(helper.absolutePos(site.offset(0, y, z)));
                if (solid ? !state.is(Blocks.STONE) : !state.isAir()) return false;
            }
            return true;
        }

        private Fighter enemy(Fighter f) { return team.get(f.bot.side == Side.NATO ? Side.EDC : Side.NATO); }
        private int shots() { return battle.weapons.shots + battle.weapons.arrows; }

        // Never throw a GameTest assertion out through a production event or shot callback.
        private void check(boolean ok, String reason) {
            if (!ok && failure == null) failure = reason;
        }

        @Override public void spawned(Soldier bot, int slot, boolean replacement) {
            check(!replacement && slot == 0 && !team.containsKey(bot.side) && phase == Phase.INITIAL, "ROSTER");
            var pos = helper.absolutePos(site.offset(bot.side == Side.NATO ? -4 : 4, 0, 0));
            var f = new Fighter(bot, Vec3.atBottomCenterOf(pos));
            team.put(bot.side, f);
            BrokenAccord.LOG.info("BA_SIGHTLINES SPAWN match={} side={} id={} uuid={} rifle={} ai={}",
                    match, bot.side, bot.getId(), bot.getUUID(), bot.rifle, !bot.isNoAi());
        }

        @Override public void before(Soldier bot) {
            check(attempt == null && phase.visible() && team.size() == 2, "HIDDEN_OR_NESTED_ATTEMPT");
            attempt = team.get(bot.side);
            if (attempt == null || enemy(attempt) == null) { check(false, "NO_PAIR"); return; }
            var target = enemy(attempt).bot;
            check(attempt.bot == bot && bot.getTarget() == target && bot.hasLineOfSight(target)
                    && wallMatches(false), "INVALID_AIM");
            attempt.window.attempts++;
            attempt.attempts++;
            priorShots = shots();
            priorJoins = flights.size();
            sampled = false;
        }

        @Override public void sampled(Soldier bot, Sampling sample, LaneDecision decision, long nanos) {
            check(!sampled && attempt != null && attempt.bot == bot && sample.issue() == Sampling.Issue.NONE
                    && decision.mayFire() && sample.sample().tick() == battle.level.getGameTime()
                    && sample.sample().shooter().equals(bot.getUUID()), "GUARD");
            sampled = true;
        }

        @Override public void friendlyContact() { check(false, "FRIENDLY"); }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void join(EntityJoinLevelEvent event) {
            if (event.getLevel() != battle.level || !(event.getEntity() instanceof Projectile p)
                    || !(p.getOwner() instanceof Soldier owner) || owner.battle != battle) return;
            if (attempt == null || attempt.bot != owner || !sampled || !phase.visible() || closing) {
                check(false, "UNEXPECTED_PROJECTILE");
                return;
            }
            var type = BuiltInRegistries.ENTITY_TYPE.getKey(p.getType());
            check(rifle ? type.getNamespace().equals("tacz") : p instanceof Arrow, "PROJECTILE_TYPE");
            check(flights.putIfAbsent(p.getUUID(), new Launch(p, attempt, phase, tick + 1)) == null, "DUPLICATE");
            BrokenAccord.LOG.info("BA_SIGHTLINES SHOT match={} phase={} side={} tick={} id={} uuid={} kind={}",
                    match, phase, owner.side, tick + 1, p.getId(), p.getUUID(), type.getPath());
        }

        @Override public void after(Soldier bot) {
            if (attempt == null) { check(false, "UNPAIRED"); return; }
            int fired = shots() - priorShots;
            check(attempt.bot == bot && sampled && fired >= 0 && fired <= 1
                    && flights.size() - priorJoins == fired, "DISCHARGE");
            attempt.shots += fired;
            attempt.window.shots += fired;
            if (fired > 0 && attempt.window.firstShot < 0) attempt.window.firstShot = tick + 1 - since;
            attempt = null;
        }

        // TaCZ can report more than one damage portion for a single bullet. Never count hits as shots.
        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
        public void damage(LivingIncomingDamageEvent event) {
            if (!(event.getEntity() instanceof Soldier victim) || victim.battle != battle) return;
            var direct = event.getSource().getDirectEntity();
            var launch = direct == null ? null : flights.get(direct.getUUID());
            if (launch == null || launch.projectile() != direct || event.isCanceled() || closing
                    || launch.projectile().getOwner() != launch.owner().bot
                    || event.getSource().getEntity() != launch.owner().bot || enemy(launch.owner()).bot != victim) {
                unknown++;
                check(false, "UNACCOUNTED_DAMAGE");
                return;
            }
            var f = launch.owner();
            boolean late = phase == Phase.BLOCKED && launch.phase() == Phase.OPEN && launch.tick() <= since
                    && atWall.contains(direct.getUUID());
            check(late || phase.visible() && phase == launch.phase(), "WRONG_LAUNCH_PHASE");
            f.contact = true;
            f.hits++;
            if (late) f.window.lateHits++;
            else f.window.hits++;
            BrokenAccord.LOG.info("BA_SIGHTLINES HIT match={} side={} phase={} id={} launch={} tick={} late={}",
                    match, f.bot.side, phase, direct.getId(), launch.tick(), tick + 1, late);
        }

        private void sample(Fighter f, boolean ordered) {
            var bot = f.bot;
            var other = enemy(f);
            var w = f.window;
            if (tick == Battle.STEP) w.startAmmo = f.ammo();
            check(bot.isAlive() && !bot.isNoAi() && bot.position().distanceToSqr(f.feet) < 0.0001
                    && bot.rifle == rifle && bot.getMainHandItem() == f.weapon && bot.shotPolicy.faults() == 0
                    && (rifle ? f.ammo() == 30 - f.shots : f.weapon.is(Items.BOW)), "ACTOR_OR_AMMO");
            boolean visible = bot.hasLineOfSight(other.bot);
            check(visible == phase.visible(), "SIGHT");
            boolean target = bot.getTarget() == other.bot;
            check(target || bot.getTarget() == null, "FOREIGN_TARGET");
            int elapsed = tick - since;
            if (target == visible && w.firstTargetState < 0) w.firstTargetState = elapsed;
            if (ordered) {
                w.orders++;
                // In a blocked order the production cooldown decrements but cannot reset to a shot.
                if (!visible && bot.cooldown <= 0) w.ready++;
                check(target == visible, "STALE_ORDER");
                if (!visible) BrokenAccord.LOG.info(
                        "BA_SIGHTLINES ORDER match={} side={} phase={} tick={} cooldown={} target={} ready={}",
                        match, bot.side, phase, tick, bot.cooldown, target, bot.cooldown <= 0);
            }
            if (!visible && target) {
                w.staleTicks++;
                check(phase == Phase.BLOCKED && elapsed < Battle.STEP && w.firstTargetState < 0, "STALE_TARGET");
            }

            // Health loss is credited to the opposing shooter, only with a linked contact this tick.
            float loss = other.health - other.bot.getHealth();
            if (!(loss >= 0 && (loss == 0 || f.contact))) {
                unknown++;
                check(false, "UNACCOUNTED_HEALTH");
            }
            if (phase.visible()) w.damage += loss;
            else w.lateDamage += loss;
            other.health = other.bot.getHealth();
            f.contact = false;
        }

        private void report(Fighter f) {
            var w = f.window;
            BrokenAccord.LOG.info("BA_SIGHTLINES PHASE match={} side={} phase={} start={} end={} visible={} orders={} ready={} staleTicks={} targetDelay={} attempts={} shots={} shotDelay={} hits={} damageMilli={} lateHits={} lateMilli={} before={} after={}",
                    match, f.bot.side, phase, since, tick, phase.visible(), w.orders, w.ready, w.staleTicks,
                    w.firstTargetState, w.attempts, w.shots, w.firstShot, w.hits, Math.round(w.damage * 1000),
                    w.lateHits, Math.round(w.lateDamage * 1000), w.startAmmo, f.ammo());
            check(w.orders > 0 && w.firstTargetState >= 0 && w.firstTargetState <= Battle.STEP
                    && (phase.visible() ? w.shots > 0 && w.hits > 0 && w.damage > 0
                    : w.ready > 0 && w.attempts == 0 && w.shots == 0 && w.hits == 0 && w.startAmmo == f.ammo()),
                    "WINDOW");
        }

        private void advance(Phase next) {
            for (var f : team.values()) {
                report(f);
                f.window = new Window();
                f.window.startAmmo = f.ammo();
            }
            phase = next;
            since = tick;
            wall(!next.visible());
            check(wallMatches(!next.visible()), "WALL");
            for (var f : team.values()) check(f.bot.hasLineOfSight(enemy(f).bot) == next.visible(), "EDGE_SIGHT");
        }

        private void obstruct() {
            // After both orders, before the next entity tick. These launches predate the stone.
            for (var l : flights.values()) {
                var p = l.projectile();
                if (p.isRemoved()) continue;
                atWall.add(p.getUUID());
                boolean fresh = l.tick() == tick && p.tickCount == 0;
                if (fresh) carried++;
                BrokenAccord.LOG.info("BA_SIGHTLINES CARRY match={} side={} id={} launch={} wall={} fresh={} age={}",
                        match, l.owner().bot.side, p.getId(), l.tick(), tick, fresh, p.tickCount);
            }
            check(carried > 0, "NO_IN_FLIGHT_CONTROL");
            advance(Phase.BLOCKED);
        }

        private void step() {
            long now = battle.profileCounters().get("battleTick");
            check(now == ++tick && BrokenAccord.battle == battle && !battle.closed && wallMatches(!phase.visible()),
                    "CLOCK_OR_WALL");
            if (tick < Battle.STEP) return;
            if (team.size() != 2) { check(false, "NO_ROSTER"); return; }
            boolean ordered = tick % Battle.STEP == 0;
            if (ordered && phase.visible()) visibleOrders += 2;
            for (var f : team.values()) sample(f, ordered);
            var w = battle.weapons;
            int total = team.values().stream().mapToInt(f -> f.shots).sum();
            int attempts = team.values().stream().mapToInt(f -> f.attempts).sum();
            int hits = team.values().stream().mapToInt(f -> f.hits).sum();
            check(battle.spawns == 2 && battle.deaths == 0 && battle.replacements == 0
                    && battle.ordersIssued == 2L * (tick / Battle.STEP) && battle.fallbackScans == battle.ordersIssued
                    && battle.localTargets == visibleOrders && battle.providerTargets == 0
                    && battle.targeting.failures == 0, "ORDERS");
            check(attempt == null && battle.lanes == lanes && lanes.clears == attempts && lanes.waits == 0
                    && lanes.rechecks == 0 && lanes.refusals.isEmpty() && (rifle ? lanes.bowChecks : lanes.rifleChecks) == 0
                    && lanes.rifleChecks + lanes.bowChecks == attempts, "GUARD_TOTALS");
            check(shots() == total && flights.size() == total && battle.hits == hits && w.resupplies == 0
                    && w.fallbacks == 0 && w.available() == rifle && w.ragdoll == rifle
                    && (rifle ? w.arrows : w.shots) == 0, "WEAPON_TOTALS");
            if (failure != null) return;

            boolean bothHit = team.values().stream().allMatch(f -> f.window.damage > 0);
            switch (phase) {
                case INITIAL -> {
                    if (tick == 55) advance(Phase.OPEN);
                }
                case OPEN -> {
                    if (bothHit && armed < 0) armed = tick;
                    if (armed >= 0 && tick > armed && flights.values().stream().anyMatch(l -> l.tick() == tick))
                        obstruct();
                }
                case BLOCKED -> {
                    // Battle expires missed arrows after 100 ticks. Don't dislodge them by opening early.
                    if (tick - since == 110) {
                        for (var l : flights.values()) {
                            check(l.projectile().isRemoved(), "OLD_PROJECTILE");
                            BrokenAccord.LOG.info("BA_SIGHTLINES OUTCOME match={} side={} id={} removed={} tick={}",
                                    match, l.owner().bot.side, l.projectile().getId(), l.projectile().isRemoved(), tick);
                        }
                        advance(Phase.REOPEN);
                    }
                }
                case REOPEN -> {
                    if (bothHit && (!rifle || flights.values().stream().allMatch(l -> l.projectile().isRemoved()))) {
                        team.values().forEach(this::report);
                        closing = true;
                        battle.close("Sightlines complete");
                    }
                }
            }
        }

        // Main ticks at NORMAL. Sample at LOWEST so an order, both shot hooks and the wall edge are ordered.
        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void post(ServerTickEvent.Post event) {
            if (closing || failure != null || event.getServer() != battle.level.getServer()) return;
            try {
                step();
            } catch (RuntimeException error) {
                check(false, error.getClass().getSimpleName());
            }
        }

        private void release() {
            if (registered) NeoForge.EVENT_BUS.unregister(this);
            registered = false;
        }

        private void observe() {
            try {
                if (rifle) {
                    long remaining = 50_000_000L - (System.nanoTime() - last);
                    if (remaining > 0) LockSupport.parkNanos(remaining);
                    last = System.nanoTime();
                }
                check(++callbacks < 560, "TIMEOUT");
                helper.assertTrue(failure == null, "Sightlines " + failure);
                if (closing && BrokenAccord.battle == null) finish();
            } catch (RuntimeException | Error error) {
                BrokenAccord.LOG.info("BA_SIGHTLINES FAIL match={} phase={} tick={} reason={} shots={} joins={} hits={} fallbacks={} unknown={}",
                        match, phase, tick, failure == null ? "CLEANUP" : failure, shots(), flights.size(),
                        battle.hits, battle.weapons.fallbacks, unknown);
                release();
                if (!battle.closed) battle.close("Sightlines aborted");
                if (!wallMatches(false)) wall(false);
                throw error;
            }
        }

        private void finish() {
            release();
            var row = BrokenAccord.lastRound(battle.level).orElseThrow();
            var w = battle.weapons;
            helper.assertTrue(!registered && battle.closed && battle.shotProbe == null && row.matchId() == match
                    && row.natoDeployed() == 1 && row.edcDeployed() == 1 && row.remainingArrows() == 0
                    && row.remainingSoldiers() == 0 && row.soldierFallbacks() == 0 && row.targetingFailures() == 0
                    && row.rifleShots() == w.shots && row.arrowsFired() == w.arrows && battle.arrows.isEmpty()
                    && BrokenAccord.profileCounters(battle.level).isEmpty() && wallMatches(false)
                    && team.values().stream().allMatch(f -> f.bot.isRemoved() && battle.level.getEntity(f.bot.getUUID()) == null)
                    && flights.values().stream().allMatch(l -> l.projectile().isRemoved()
                            && battle.level.getEntity(l.projectile().getUUID()) == null), "Dirty sightlines cleanup");
            BrokenAccord.LOG.info("BA_SIGHTLINES PASS compat={} match={} orders={} scans={} localTargets={} shots={} arrows={} joins={} carried={} hits={} waits={} checks={} fallbacks={} unknown={} restored=true released=true cleaned=true",
                    rifle, match, battle.ordersIssued, battle.fallbackScans, battle.localTargets, w.shots, w.arrows,
                    flights.size(), carried, battle.hits, w.waits, lanes.clears, w.fallbacks, unknown);
            helper.succeed();
        }
    }
}
