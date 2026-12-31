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

/** Optional hosted experiment. No replacement guns, inventory capability or ammo writes during play. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class HostedBotReload {
    @GameTest(template = "arena", batch = "brokenaccord.native_reload", timeoutTicks = 1550)
    public static void finiteBotReload(GameTestHelper helper) {
        check(Boolean.getBoolean("brokenaccord.botReloadTrial") && BrokenAccord.battle == null
                && ModList.get().isLoaded("tacz") && ModList.get().isLoaded("activeragdoll"), "environment");
        var trial = new Trial(helper);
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
        private Rifle nato, edc;
        private long previous = System.nanoTime();
        private int quiet;
        private boolean stopping;

        Trial(GameTestHelper helper) {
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
                        && summary.rifleShots() == 130 && summary.soldierFallbacks() == 0
                        && summary.targetingFailures() == 0, "summary");
                BrokenAccord.LOG.info("BA_BOT_RELOAD PASS guns=2 shots=130 requests=6 completed=6 resupplies=0 quiet=20");
                helper.succeed();
                return;
            }
            check(helper.getTick() < 1500 && !match.closed && BrokenAccord.battle == match, "lifecycle");
            if (helper.getTick() < 9) return;
            if (nato == null) {
                for (var soldier : helper.getLevel().getEntitiesOfClass(Soldier.class,
                        new AABB(match.front().center()).inflate(25), s -> s.battle == match && s.isAlive())) {
                    var rifle = new Rifle(soldier, match);
                    if (soldier.side == Side.NATO) nato = rifle;
                    else edc = rifle;
                }
                check(nato != null && edc != null && match.weapons.shots == 0, "initial_pair");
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
