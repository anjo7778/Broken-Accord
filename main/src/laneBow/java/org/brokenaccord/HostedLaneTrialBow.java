package org.brokenaccord;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.lanesampling.Sampling;

/** Short bow flight diagnostic. Keep the live target selector, guard, shot spread and damage handler. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class HostedLaneTrialBow {
    @GameTest(template = "arena", batch = "brokenaccord.lanebow", timeoutTicks = 500)
    public static void shortFlight(GameTestHelper helper) {
        helper.assertTrue(Boolean.getBoolean("brokenaccord.laneTrial") && BrokenAccord.battle == null
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && "bow".equals(System.getenv("BA_LANE_SCENE"))
                && !Boolean.getBoolean("brokenaccord.expectCompat")
                && !ModList.get().isLoaded("tacz") && !ModList.get().isLoaded("activeragdoll")
                && !ModList.get().isLoaded("brokenaccord_performance"), "Wrong bow trial environment");
        new Observer(helper);
    }

    public static final class Observer implements Battle.ShotProbe {
        private static final int ATTEMPTS = 16;
        private final GameTestHelper helper;
        private final Battle battle;
        private final long match;
        private final BlockPos site;
        private final Vec3 origin;
        private int clearRays, holds, movedAside, holdTick;
        private boolean waiting;
        private final Battle.Lanes guard = new Battle.Lanes();
        private Soldier shooter, ally, target, spare;
        private ItemStack bow;
        private Arrow arrow;
        private int sequence, launch, samples, failures, canceled, friendly, enemyEvents, damaging;
        private int priorHits, priorContacts, priorEnemy, selfHits, frames;
        private float health;
        private boolean registered, closing;

        Observer(GameTestHelper helper) {
            this.helper = helper;
            site = chooseSite();
            origin = Vec3.atBottomCenterOf(helper.absolutePos(site));
            var sector = new Sector(helper.absolutePos(new BlockPos(23, 1, 9)), Direction.EAST, 6);
            battle = new Battle(helper.getLevel(), List.of(sector), 2, 30, 60);
            BrokenAccord.battle = battle;
            guard.guardExpandedBow = true;
            battle.lanes = guard;
            battle.shotProbe = this;
            match = battle.profileCounters().get("matchId");
            helper.onEachTick(this::observe);
        }

        // Keep both ranges on one measured stone floor. Do not edit the structure, move
        // cover or condition the choice on the outcome of any shot.
        private BlockPos chooseSite() {
            for (int z : new int[] {18, 22, 14}) {
                for (int y = 1; y <= 3; y++) {
                    BlockPos candidate = new BlockPos(22, y, z);
                    if (clearSite(candidate)) return candidate;
                }
            }
            throw new IllegalStateException("No supported open short-flight site in the arena");
        }

        private boolean clearSite(BlockPos relative) {
            var feet = helper.absolutePos(relative);
            for (int dx = -2; dx <= 2; dx++)
                for (int dz = -4; dz <= 1; dz++)
                    if (!clearColumn(feet.offset(dx, 0, dz))) return false;
            return clearColumn(feet.offset(9, 0, 6)); // Spare soldier.
        }

        private boolean clearColumn(BlockPos feet) {
            var level = helper.getLevel();
            return level.getBlockState(feet.below()).is(Blocks.STONE)
                    && level.isEmptyBlock(feet) && level.isEmptyBlock(feet.above())
                    && level.isEmptyBlock(feet.above(2));
        }

        private void place(Soldier bot, int x, int z) {
            bot.setDeltaMovement(Vec3.ZERO);
            bot.moveTo(origin.x + x / 1000.0, origin.y, origin.z + z / 1000.0, 0, 0);
        }

        private void arrange() {
            for (var bot : battle.level.getEntitiesOfClass(Soldier.class,
                    new AABB(battle.front().center()).inflate(30), s -> s.battle == battle)) {
                bot.setNoAi(true);
                bot.getNavigation().stop();
                bot.cooldown = Integer.MAX_VALUE;
                if (bot.side == Side.NATO) {
                    if (shooter == null) shooter = bot;
                    else ally = bot;
                } else if (target == null) target = bot;
                else spare = bot;
            }
            helper.assertTrue(shooter != null && ally != null && target != null && spare != null
                    && battle.spawns == 4, "Missing bow roster");
            place(shooter, 0, 0);
            place(ally, 77, -1819);
            place(target, 171, -985);
            place(spare, 9000, 6000);
            for (var bot : List.of(shooter, target)) {
                bot.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
                bot.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
                bot.setHealth(1000);
            }
            bow = shooter.getMainHandItem();
            NeoForge.EVENT_BUS.register(this);
            registered = true;
            BrokenAccord.LOG.info("BA_BOW START match={} shooter={} target={} ally={} spare={} attempts=16 window=5 site={},{},{} support=stone clearColumns=31 height=3",
                    match, shooter.getId(), target.getId(), ally.getId(), spare.getId(),
                    site.getX(), site.getY(), site.getZ());
        }

        private void arm() {
            helper.assertTrue(!waiting, "Previous bow wait did not resolve");
            sequence++;
            helper.assertTrue(clearSite(site), "Short bow floor or free space changed");
            // Alternate the two exact positions. The ally always stands beyond the target.
            place(shooter, 0, 0);
            place(target, sequence % 2 == 1 ? 93 : 171, sequence % 2 == 1 ? -535 : -985);
            place(ally, 77, -1819);
            helper.assertTrue(arrow == null && battle.arrows.isEmpty() && target.invulnerableTime == 0
                    && shooter.hasLineOfSight(target), "Bow setup not settled");
            health = target.getHealth();
            priorHits = battle.hits;
            priorContacts = canceled;
            priorEnemy = enemyEvents;
            frames = selfHits = 0;
            shooter.cooldown = 0;
        }

        private void vacate() {
            helper.assertTrue(waiting && shooter.cooldown == Battle.STEP && battle.arrows.isEmpty()
                    && battle.weapons.arrows == samples && clearSite(site), "Hold did not preserve the shot");
            // Keep the overlapping pair at their original offsets. Leave cooldown and selection alone.
            place(shooter, 0, 0);
            place(target, 93, -535);
            place(ally, 1577, -1819);
            movedAside++;
        }

        private static String xyz(Vec3 v) {
            return Math.round(v.x * 1000) + "," + Math.round(v.y * 1000) + "," + Math.round(v.z * 1000);
        }

        private String point(Vec3 v) { return xyz(v.subtract(origin)); }

        private String box(Soldier bot) {
            var b = bot.getBoundingBox();
            return point(new Vec3(b.minX, b.minY, b.minZ)) + "," + point(new Vec3(b.maxX, b.maxY, b.maxZ));
        }

        @Override public void spawned(Soldier bot, int slot, boolean replacement) {
            if (replacement) failures++;
        }
        @Override public void friendlyContact() { friendly++; }
        @Override public void before(Soldier bot) {
            if (bot != shooter || bot.getTarget() != target || sequence != samples + 1) failures++;
        }

        @Override public void sampled(Soldier bot, Sampling sample, LaneDecision decision, long nanos) {
            boolean near = sequence % 2 == 1;
            int now = battle.level.getServer().getTickCount();
            if (bot != shooter || sample.issue() != Sampling.Issue.NONE || sample.sample() == null
                    || sample.sample().expectedBodies() != 2 || !guard.unextended.mayFire()
                    || guard.checkedFirstStep != near) failures++;
            if (near && !waiting) {
                if (decision.action() != LaneDecision.Action.WAIT || !ally.getUUID().equals(decision.friendly()))
                    failures++;
                waiting = true;
                holdTick = now;
                holds++;
                BrokenAccord.LOG.info("BA_BOW HOLD seq={} tick={} original={} firstStep={} action={} reason={} blocker={} shooter={} target={} ally={} arrows={}",
                        sequence, now, guard.unextended.action(), guard.checkedFirstStep, decision.action(),
                        decision.reason(), ally.getId(), point(shooter.position()), point(target.position()),
                        point(ally.position()), battle.weapons.arrows);
                return;
            }
            int delay = waiting ? now - holdTick : 0;
            if (!decision.mayFire() || delay != (near ? Battle.STEP : 0) || movedAside != holds) failures++;
            waiting = false;
            samples++;
            BrokenAccord.LOG.info("BA_BOW DECISION seq={} tick={} delay={} original={} firstStep={} action={} reason={} shooter={} target={} ally={} targetBox={} allyBox={}",
                    sequence, now, delay, guard.unextended.action(), guard.checkedFirstStep,
                    decision.action(), decision.reason(), point(shooter.position()), point(target.position()),
                    point(ally.position()), box(target), box(ally));
        }

        @Override public void after(Soldier bot) {
            if (waiting) {
                if (shooter.cooldown != Battle.STEP || !battle.arrows.isEmpty() || arrow != null
                        || battle.weapons.arrows != samples || guard.waits != holds) failures++;
                return;
            }
            if (arrow != null || battle.arrows.size() != 1 || samples != sequence) {
                failures++;
                return;
            }
            arrow = battle.arrows.iterator().next();
            launch = battle.level.getServer().getTickCount();
            if (arrow.getOwner() != shooter || arrow.isRemoved() || arrow.tickCount != 0) failures++;
            // Independent block-only clip. Do not substitute it for the engine's chosen impact.
            Vec3 from = arrow.position();
            Vec3 to = from.add(arrow.getDeltaMovement());
            var clip = battle.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE, arrow));
            if (clip.getType() == HitResult.Type.MISS) clearRays++;
            var body = target.getBoundingBox();
            BrokenAccord.LOG.info("BA_BOW RAY seq={} id={} end={} shooterBox={} overlap={} inside={} expanded300={} {}",
                    sequence, arrow.getId(), point(to), box(shooter), body.intersects(shooter.getBoundingBox()),
                    body.contains(from), body.inflate(0.3).contains(from), describe(clip));
            frame(0);
        }

        private int age() { return battle.level.getServer().getTickCount() - launch; }

        private String describe(HitResult result) {
            String details = "type=" + result.getType() + " at=" + point(result.getLocation());
            if (result instanceof EntityHitResult entity) return details + " entity=" + entity.getEntity().getId();
            if (result instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
                BlockPos pos = hit.getBlockPos();
                BlockPos delta = pos.subtract(BlockPos.containing(origin));
                var state = battle.level.getBlockState(pos);
                return details + " block=" + delta.getX() + "," + delta.getY() + "," + delta.getZ()
                        + " material=" + BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath()
                        + " face=" + hit.getDirection().name() + " insideBlock=" + hit.isInside();
            }
            return details;
        }

        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
        public void impact(ProjectileImpactEvent event) {
            if (event.getProjectile() != arrow) return;
            BrokenAccord.LOG.info("BA_BOW IMPACT seq={} id={} age={} canceled={} {}",
                    sequence, arrow.getId(), age(), event.isCanceled(), describe(event.getRayTraceResult()));
        }

        @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
        public void contact(LivingIncomingDamageEvent event) {
            if (!(event.getSource().getEntity() instanceof Soldier bot) || bot.battle != battle) return;
            if (bot != shooter || arrow == null || event.getSource().getDirectEntity() != arrow
                    || !(event.getEntity() instanceof Soldier victim) || age() < 1 || age() > 5) {
                failures++;
                return;
            }
            if (victim == ally && event.isCanceled()) canceled++;
            else if (victim == target && !event.isCanceled()) enemyEvents++;
            else if (victim == shooter && !event.isCanceled()) selfHits++;
            else failures++;
            BrokenAccord.LOG.info("BA_BOW CONTACT seq={} id={} age={} victim={} canceled={} pos={} velocity={} box={}",
                    sequence, arrow.getId(), age(), victim.getId(), event.isCanceled(),
                    point(arrow.position()), xyz(arrow.getDeltaMovement()), box(victim));
        }

        private void frame(int age) {
            frames++;
            // A removed arrow retains its last known values. Never interpret those as a live trajectory.
            // inGround is protected in 1.21.1. Observe the save tag without loading it back.
            CompoundTag state = arrow.saveWithoutId(new CompoundTag());
            if (!state.contains("inGround", 1)) failures++;
            BrokenAccord.LOG.info("BA_BOW FRAME seq={} id={} age={} ticks={} removed={} pos={} velocity={} targetBox={} allyBox={} inGround={}",
                    sequence, arrow.getId(), age, arrow.tickCount, arrow.isRemoved(), point(arrow.position()),
                    xyz(arrow.getDeltaMovement()), box(target), box(ally), state.getBoolean("inGround"));
        }

        // Soldier.order fires in the normal-priority server Post listener. Read the next five
        // completed physics ticks here, after their collision events, regardless of GameTest scheduling.
        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void flight(ServerTickEvent.Post event) {
            if (arrow == null || event.getServer() != battle.level.getServer()) return;
            int age = age();
            if (age == 0) return; // Frame zero came directly from the discharge hook.
            if (age != frames || age > 5) {
                failures++;
                return;
            }
            frame(age);
            if (!arrow.isRemoved() && arrow.tickCount != age) failures++;
            if (age < 5) return;
            float damage = health - target.getHealth();
            if (damage > 0) damaging++;
            if ((damage > 0) != (enemyEvents > priorEnemy)
                    || battle.hits - priorHits != enemyEvents - priorEnemy + selfHits
                    || friendly != canceled || samples != sequence || guard.clears != sequence
                    || guard.bowChecks != sequence + holds || guard.rifleChecks != 0
                    || battle.weapons.arrows != sequence) failures++;
            BrokenAccord.LOG.info("BA_BOW SHOT seq={} id={} frames={} enemy={} damageMilli={} contacts={} removed={}",
                    sequence, arrow.getId(), frames, enemyEvents - priorEnemy, Math.round(damage * 1000),
                    canceled - priorContacts, arrow.isRemoved());
            if (!arrow.isRemoved()) arrow.discard();
            arrow = null;
        }

        private void observe() {
            try {
                if (closing) {
                    if (BrokenAccord.battle == null) finish();
                    return;
                }
                long tick = battle.profileCounters().get("battleTick");
                helper.assertTrue(tick < 450 && !battle.closed && battle == BrokenAccord.battle && failures == 0,
                        "Bow timing or attribution failed");
                if (tick == 9) arrange();
                if (shooter == null) return;
                helper.assertTrue(battle.deaths == 0 && battle.spawns == 4 && !shooter.rifle
                        && bow == shooter.getMainHandItem() && bow.is(Items.BOW) && shooter.shotPolicy.faults() == 0
                        && battle.weapons.fallbacks == 0 && battle.weapons.shots == 0 && battle.weapons.resupplies == 0
                        && battle.targeting.failures == 0 && guard.rechecks == 0 && guard.waits == holds
                        && ally.getHealth() == ally.getMaxHealth(), "Invalid bow state");
                if (sequence < ATTEMPTS && tick == 19L + sequence * 25L) arm();
                long armed = 19L + (sequence - 1) * 25L;
                if (waiting && tick == armed + Battle.STEP) vacate();
                helper.assertTrue(samples == sequence || tick == armed || waiting && tick <= armed + Battle.STEP,
                        "Missed bow attempt or retry");
                if (sequence == ATTEMPTS && arrow == null && frames == 6) {
                    release();
                    closing = true;
                    battle.close("Short bow comparison complete");
                }
            } catch (RuntimeException | Error failure) {
                release();
                if (!battle.closed) battle.close("Short bow comparison aborted");
                throw failure;
            }
        }

        private void release() {
            if (registered) NeoForge.EVENT_BUS.unregister(this);
            registered = false;
        }

        private void finish() {
            var row = BrokenAccord.lastRound(helper.getLevel()).orElseThrow();
            helper.assertTrue(!registered && battle.closed && battle.shotProbe == null && row.matchId() == match
                    && row.natoDeployed() == 2 && row.edcDeployed() == 2 && row.remainingArrows() == 0
                    && row.remainingSoldiers() == 0 && row.soldierFallbacks() == 0 && row.targetingFailures() == 0
                    && holds == 8 && movedAside == 8 && guard.waits == holds && guard.bowChecks == 24
                    && guard.clears == ATTEMPTS && !waiting && canceled == 0 && friendly == 0
                    && clearRays == ATTEMPTS && row.arrowsFired() == ATTEMPTS && row.rifleShots() == 0 && battle.arrows.isEmpty()
                    && BrokenAccord.profileCounters(helper.getLevel()).isEmpty() && failures == 0
                    && List.of(shooter, ally, target, spare).stream().allMatch(Soldier::isRemoved), "Bow cleanup failed");
            BrokenAccord.LOG.info("BA_BOW PASS match={} samples={} contacts={} enemy={} damaging={} failures=0 cleaned=true clearRays={} holds={} retried={}",
                    match, samples, canceled, enemyEvents, damaging, clearRays, holds, movedAside);
            helper.succeed();
        }
    }
}
