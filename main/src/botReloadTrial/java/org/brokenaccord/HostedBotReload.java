package org.brokenaccord;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.util.AttachmentDataUtils;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.brokenaccord.botreload.BotReloadController;
import org.brokenaccord.botreload.ReloadAdapter;

/** Optional hosted experiments. The only reserve grants happen before observations begin. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class HostedBotReload {
    @GameTest(template = "arena", batch = "brokenaccord.native_reload", timeoutTicks = 1550)
    public static void finiteBotReload(GameTestHelper helper) {
        begin(helper, null);
    }

    @GameTest(template = "arena", batch = "brokenaccord.reload_loss", timeoutTicks = 270)
    public static void interruptedBotReload(GameTestHelper helper) {
        begin(helper, new ReloadLoss());
    }

    private static void begin(GameTestHelper helper, ReloadLoss loss) {
        check(Boolean.getBoolean("brokenaccord.botReloadTrial") && BrokenAccord.battle == null
                && ModList.get().isLoaded("tacz") && ModList.get().isLoaded("activeragdoll"), "environment");
        var trial = new Trial(helper, loss);
        BrokenAccord.battle = trial.match;
        helper.onEachTick(trial::tick);
    }

    private static void check(boolean ok, String label) {
        if (!ok) {
            BrokenAccord.LOG.error("BA_BOT_FAIL check={}", label);
            throw new IllegalStateException("Bot reload trial failed at " + label);
        }
    }

    private static final class Trial {
        final GameTestHelper helper;
        final Battle match;
        final ReloadLoss loss;
        private Rifle nato, edc;
        private long previous = System.nanoTime();
        private int quiet;
        private boolean stopping;

        Trial(GameTestHelper helper, ReloadLoss loss) {
            this.loss = loss;
            this.helper = helper;
            var center = helper.absolutePos(new BlockPos(23, 1, 9));
            match = new Battle(helper.getLevel(), List.of(new Sector(center, Direction.EAST, 6)), 1, 30, 90);
        }

        void tick() {
            // TaCZ uses real-time action delays. Keep the accelerated test server paced here only.
            long delay;
            while ((delay = 50_000_000L - (System.nanoTime() - previous)) > 0) {
                LockSupport.parkNanos(delay);
                check(!Thread.currentThread().isInterrupted(), "interrupted");
            }
            previous = System.nanoTime();
            if (stopping) {
                if (BrokenAccord.battle != null) return;
                var summary = BrokenAccord.lastRound(helper.getLevel()).orElseThrow();
                check(summary.remainingSoldiers() == 0 && summary.remainingArrows() == 0
                        && summary.rifleShots() == (loss == null ? 130 : 0) && summary.soldierFallbacks() == 0
                        && summary.targetingFailures() == 0, "summary");
                if (loss == null) {
                    BrokenAccord.LOG.info("BA_BOT_RELOAD PASS guns=2 shots=130 requests=6 completed=6 resupplies=0 quiet=20");
                } else {
                    BrokenAccord.LOG.info("BA_BOT_LOSS PASS scripted=true drawInterrupted=1 deaths=1 ticketsSpent=1 replacements=1 delay=80 quiet=20 shots=0");
                }
                helper.succeed();
                return;
            }
            check(helper.getTick() < 1500 && !match.closed && BrokenAccord.battle == match, "lifecycle");
            if (helper.getTick() < 9) return;
            if (edc == null) {
                for (var soldier : helper.getLevel().getEntitiesOfClass(Soldier.class,
                        new AABB(match.front().center()).inflate(25), s -> s.battle == match && s.isAlive())) {
                    var rifle = new Rifle(soldier, match);
                    if (soldier.side == Side.NATO) nato = rifle;
                    else edc = rifle;
                }
                check(nato != null && edc != null && match.weapons.shots == 0, "initial_pair");
            }
            if (loss != null) {
                if (loss.step(this)) {
                    stopping = true;
                    match.close("Interrupted bot reload trial");
                }
                return;
            }
            boolean a = nato.step(edc.bot);
            boolean b = edc.step(nato.bot);
            check(match.spawns == 2 && match.deaths == 0 && match.weapons.resupplies == 0
                    && match.weapons.fallbacks == 0 && match.weapons.arrows == 0
                    && match.weapons.shots == nato.shots + edc.shots, "unexpected_combat");
            if (a && b && ++quiet == 20) {
                stopping = true;
                match.close("Finite bot reload trial");
            }
        }
    }

    /** Two native top-ups. Redraw the same AK-47 and force a NATO casualty before feeding. */
    private static final class ReloadLoss {
        private long lastTick = -1, casualtyTick, due;
        private java.util.UUID casualty;
        private ItemStack original;
        private Soldier replacement;
        private int quiet;

        private static boolean loading(Rifle rifle) {
            var phase = rifle.controller.update(true);
            check(phase == BotReloadController.Phase.WAITING || phase == BotReloadController.Phase.RELOADING,
                    "loss_start_" + rifle.controller.failure());
            check(!rifle.controller.canShoot() && rifle.row.magazine() == 29 && rifle.row.chamber() == 1
                    && rifle.row.reserve() == 35 && rifle.controller.completed() == 0, "loss_early_transfer");
            return rifle.row.reloading() && rifle.controller.requests() == 1;
        }

        boolean step(Trial trial) {
            var match = trial.match;
            var row = match.profileCounters();
            long tick = row.get("battleTick");
            check(lastTick == -1 || tick == lastTick + 1, "loss_gap");
            lastTick = tick;
            check(match.weapons.shots == 0 && match.weapons.arrows == 0 && match.weapons.fallbacks == 0
                    && match.weapons.resupplies == 0 && match.round.winner() == null, "loss_combat");
            Rifle edc = trial.edc;
            check(edc.bot.isAlive() && edc.bot.rifle, "loss_survivor");
            if (casualty == null) {
                Rifle nato = trial.nato;
                boolean a = loading(nato);
                boolean b = loading(edc);
                if (!a || !b) return false;
                casualtyTick = tick;
                due = (tick / Battle.STEP + 1) * Battle.STEP + 80;
                casualty = nato.bot.getUUID();
                original = nato.original;
                edc.operator.draw(edc.bot::getMainHandItem);
                check(nato.bot.hurt(match.level.damageSources().mobAttack(edc.bot), 4096)
                        && !nato.bot.isAlive() && match.edcKills == 1, "loss_death");
                trial.nato = null; // A dead controller must never be ticked or attached to the replacement.
                BrokenAccord.LOG.info("BA_BOT_LOSS start={} due={} native=2 mag=29 chamber=1 reserve=35", tick, due);
                return false;
            }

            var control = edc.controller;
            if (control.phase() == BotReloadController.Phase.FAILED) edc.observe();
            var phase = control.update(true);
            check(control.requests() == 1 && control.completed() == 0 && !control.canShoot()
                    && edc.row.magazine() == 29 && edc.row.chamber() == 1 && edc.row.reserve() == 35,
                    "loss_unexpected_transfer");
            if (phase == BotReloadController.Phase.FAILED) {
                check(control.failure() == BotReloadController.Failure.INTERRUPTED && !edc.row.reloading(),
                        "loss_draw_" + control.failure());
            } else {
                check(phase == BotReloadController.Phase.RELOADING && tick - casualtyTick <= 10, "loss_draw_stuck");
            }

            boolean processed = tick >= due - 80;
            boolean arrived = tick >= due;
            check(match.edcKills == 1 && match.natoKills == 0 && row.get("unprocessedDeaths") == (processed ? 0 : 1)
                    && match.deaths == (processed ? 1 : 0) && match.round.tickets() == (processed ? 29 : 30)
                    && match.spawns == (arrived ? 3 : 2) && match.replacements == (arrived ? 1 : 0)
                    && row.get("spawnRetries") == 0 && row.get("liveSoldiers") == (arrived ? 2 : 1)
                    && row.get("pendingReplacements") == (processed && !arrived ? 1 : 0)
                    && row.get("nextReplacementTick") == (processed && !arrived ? due : 0), "loss_ledger");
            var recruits = match.level.getEntitiesOfClass(Soldier.class, new AABB(match.front().center()).inflate(25),
                    s -> s.battle == match && s.side == Side.NATO && s.isAlive());
            check(recruits.size() == (arrived ? 1 : 0), "loss_roster");
            if (!arrived) return false;
            check(match.level.getEntity(casualty) == null, "loss_removal");
            var bot = recruits.getFirst();
            if (replacement == null) {
                check(tick == due && !bot.getUUID().equals(casualty), "loss_identity");
                replacement = bot;
                bot.cooldown = Integer.MAX_VALUE;
                bot.setNoAi(true);
                bot.getNavigation().stop();
                BrokenAccord.LOG.info("BA_BOT_LOSS wave={} draw={} replacements=1", tick, control.failure());
            }
            ItemStack held = bot.getMainHandItem();
            var gun = IGun.getIGunOrNull(held);
            check(bot == replacement && bot.rifle && held != original && gun != null
                    && gun.getGunId(held).toString().equals("tacz:m4a1") && !gun.useDummyAmmo(held)
                    && gun.getCurrentAmmoCount(held) == 29 && gun.hasBulletInBarrel(held)
                    && !IGunOperator.fromLivingEntity(bot).getSynReloadState().getStateType().isReloading(),
                    "loss_stale_kit");
            return ++quiet == 20;
        }
    }

    private static final class Rifle implements ReloadAdapter {
        final Soldier bot;
        final Battle match;
        final ItemStack original;
        final IGun gun;
        final IGunOperator operator;
        final BotReloadController controller;
        final String name;
        Observation row;
        int shots, verified;
        long nextShot;

        Rifle(Soldier bot, Battle match) {
            this.bot = bot;
            this.match = match;
            name = bot.side == Side.NATO ? "tacz:m4a1" : "tacz:ak47";
            bot.setNoAi(true);
            bot.getNavigation().stop();
            bot.setDeltaMovement(Vec3.ZERO);
            bot.cooldown = Integer.MAX_VALUE; // Disable autonomous shots in this fixture only.
            bot.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
            bot.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
            bot.setHealth(1000);
            var point = match.front().center().offset(bot.side == Side.NATO ? -4 : 4, 1, 0);
            bot.moveTo(point.getX() + 0.5, point.getY(), point.getZ() + 0.5, 0, 0);
            check(!bot.isInWall() && match.level.noCollision(bot.getBoundingBox()), "stance");
            original = bot.getMainHandItem();
            gun = IGun.getIGunOrNull(original);
            operator = IGunOperator.fromLivingEntity(bot);
            check(bot.rifle && gun != null && gun.getGunId(original).toString().equals(name)
                    && operator.needCheckAmmo() && operator.consumesAmmoOrNot()
                    && !gun.useInventoryAmmo(original) && !gun.useDummyAmmo(original), "kit");
            // One fixture grant. The gun's native finite store is consumed by TaCZ itself.
            gun.setDummyAmmoAmount(original, 35);
            var first = observe();
            check(first.capacity() == 30 && first.magazine() == 29 && first.chamber() == 1
                    && first.reserve() == 35 && !first.reloading(), "initial_counts");
            row = null;
            controller = new BotReloadController(this);
        }

        @Override public Observation observe() {
            ItemStack held = bot.getMainHandItem();
            check(held == original && gun.useDummyAmmo(held), "stack_or_store_changed");
            var id = gun.getGunId(held);
            var data = TimelessAPI.getCommonGunIndex(id).orElseThrow().getGunData();
            int capacity = AttachmentDataUtils.getAmmoCountWithAttachment(held, data);
            boolean busy = operator.getSynReloadState().getStateType().isReloading();
            boolean ready = !busy && !operator.getSynIsBolting()
                    && operator.getSynDrawCoolDown() == 0 && operator.getSynShootCoolDown() == 0;
            return row = new Observation(match.level.getGameTime(), held, id.toString(), capacity,
                    gun.getCurrentAmmoCount(held), gun.hasBulletInBarrel(held) ? 1 : 0,
                    gun.getDummyAmmoAmount(held), busy, ready);
        }

        @Override public void requestReload() { operator.reload(); }

        boolean step(Soldier target) {
            check(bot.isAlive() && bot.rifle && target.isAlive(), "lost_pair");
            long previousTick = row == null ? -1 : row.tick();
            // The controller stops reading once depleted. Keep watching for any later gain.
            if (controller.phase() == BotReloadController.Phase.DEPLETED) observe();
            var phase = controller.update(shots == 1 && verified == 0);
            check(phase != BotReloadController.Phase.FAILED, "controller_" + controller.failure());
            check(previousTick < 0 || row.tick() == previousTick + 1, "observation_gap");
            check(row.total() + shots == 65 && row.gunId().equals(name), "conservation");
            System.out.println("BA_BOT_ROW " + name + " " + row.tick() + " " + row.magazine() + " "
                    + row.chamber() + " " + row.reserve() + " " + row.reloading() + " " + phase
                    + " " + shots + " " + controller.requests() + " " + controller.completed());
            if (controller.completed() != verified) {
                var cycle = controller.lastReload().orElseThrow();
                int index = verified++;
                check(index < 3 && verified == controller.requests() && cycle.ticks() > 0
                        && shots == (index == 0 ? 1 : index == 1 ? 32 : 62)
                        && cycle.rounds() == (index == 0 ? 2 : index == 1 ? 30 : 3)
                        && cycle.before().chamber() == (index == 0 ? 1 : 0)
                        && row.chamber() == 1 && row.magazine() == (index == 0 ? 30 : index == 1 ? 29 : 2),
                        "cycle");
                BrokenAccord.LOG.info("BA_BOT_CYCLE gun={} cycle={} rounds={} ticks={} shots={}",
                        name, verified, cycle.rounds(), cycle.ticks(), shots);
            }
            if (phase == BotReloadController.Phase.DEPLETED) {
                check(shots == 65 && verified == 3 && !row.reloading() && !controller.canShoot(), "depletion");
                return true;
            }
            if (controller.canShoot() && row.tick() >= nextShot) {
                check(row.loaded() > 0 && !row.reloading(), "blocked_shot");
                int before = match.weapons.shots;
                bot.cooldown = 0;
                bot.order(bot.position(), target, match.weapons);
                bot.cooldown = Integer.MAX_VALUE;
                shots += match.weapons.shots - before;
                nextShot = row.tick() + 10;
            }
            return false;
        }
    }
}
