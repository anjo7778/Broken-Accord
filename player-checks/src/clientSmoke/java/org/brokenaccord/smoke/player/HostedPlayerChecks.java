package org.brokenaccord.smoke.player;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.slf4j.Logger;

/**
 * Driven only by HostedClientSmoke between the active frame and the pause menu.
 * Attribute scripted melee damage to live soldiers. No gun, projectile or AI firing assertions.
 */
public final class HostedPlayerChecks {
    private static final Logger LOG = LogUtils.getLogger();
    private enum Phase { DAMAGE, DEATH_SCREEN, RESPAWN, ATTACHMENT, VERIFY }
    private int completed;
    private Phase phase;
    private LocalPlayer original;
    private Trial trial;
    private CompletableFuture<Boolean> pending;

    public void begin(Minecraft mc, View active) throws IOException {
        require(Boolean.getBoolean("brokenaccord.clientSmoke") && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "Hosted smoke only");
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        var server = mc.getSingleplayerServer();
        require(server != null && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-")
                && home.resolve("saves").equals(server.getWorldPath(LevelResource.ROOT).toRealPath().getParent()),
                "Outside the disposable client");
        require(phase == null && completed < 2 && active.stage() == Stage.ACTIVE
                && active.role() == (completed == 0 ? Role.NATO : Role.EDC)
                && mc.player != null && mc.player.isAlive() && mc.screen == null, "Unexpected deployment");
        original = mc.player;
        trial = new Trial(server, original.getUUID(), active);
        phase = Phase.DAMAGE;
        LOG.info("BA_CLIENT PLAYER begin role={} scripted=true keepInventory={}", active.role(), trial.keep);
        pending = server.submit(trial::damage);
    }

    /** Return true while the driver must leave the screen and inputs to this helper. */
    public boolean tick(Minecraft mc) {
        try {
            require(mc.getSingleplayerServer() == trial.server && System.nanoTime() - trial.deadline < 0,
                    "World changed or 45s timeout in " + phase);
            switch (phase) {
                case DAMAGE -> {
                    if (pending == null) pending = trial.server.submit(trial::damage);
                    if (!pending.isDone()) return true;
                    if (pending.join()) phase = Phase.DEATH_SCREEN;
                    pending = null;
                }
                case DEATH_SCREEN -> {
                    if (!(mc.screen instanceof DeathScreen screen) || mc.getOverlay() != null) return true;
                    // The combat-kill packet can open this screen before the last health update.
                    require(mc.player == original, "Local player changed before respawn");
                    if (!original.isDeadOrDying()) return true;
                    String label = Component.translatable("deathScreen.respawn").getString();
                    for (var child : screen.children()) {
                        if (child instanceof AbstractButton button && button.active && button.visible
                                && label.equals(button.getMessage().getString())) {
                            require(screen.mouseClicked(button.getX() + button.getWidth() / 2.0,
                                    button.getY() + button.getHeight() / 2.0, 0), "Respawn click rejected");
                            phase = Phase.RESPAWN;
                            break;
                        }
                    }
                }
                case RESPAWN -> {
                    if (mc.screen != null || mc.getOverlay() != null || mc.player == null || mc.player == original
                            || !mc.player.isAlive() || mc.isPaused()) return true;
                    require(mc.player.getUUID().equals(trial.owner), "Local player identity changed");
                    phase = Phase.ATTACHMENT;
                }
                case ATTACHMENT -> {
                    if (pending == null) pending = trial.server.submit(trial::ready);
                    if (!pending.isDone()) return true;
                    if (!pending.join()) {
                        pending = null;
                        return true;
                    }
                    pending = trial.server.submit(trial::verify);
                    phase = Phase.VERIFY;
                }
                case VERIFY -> {
                    if (!pending.isDone()) return true;
                    require(pending.join(), "Server verification failed");
                    if (mc.screen != null || mc.getOverlay() != null || mc.isPaused() || mc.player == null
                            || !mc.player.isAlive() || !kitMatches(mc.player, completed + 1)) return true;
                    LOG.info("BA_CLIENT PLAYER respawn role={} clientKits={} supplyRejected=true", trial.role, completed + 1);
                    pending = null;
                    original = null;
                    trial = null;
                    phase = null;
                    if (++completed == 2) {
                        LOG.info("BA_CLIENT PLAYER PASS scripted=true roles=NATO,EDC allyBlocked=2 enemyHurt=2 deaths=2 respawns=2 ticketCosts=1,0 duplicateKits=0");
                    }
                    return false;
                }
            }
            return true;
        } catch (RuntimeException failure) {
            trial.server.execute(trial::restore);
            throw new IllegalStateException("PLAYER role=" + trial.role + " phase=" + phase + " " + failure, failure);
        }
    }

    // Only immutable inputs cross to the integrated server. All mutable trial state stays there.
    public static final class Trial {
        final MinecraftServer server;
        final UUID owner;
        final Role role;
        final boolean keep;
        final View deployment;
        final long deadline = System.nanoTime() + 45_000_000_000L;
        private ServerPlayer dead;
        private ServerPlayer replacement;
        private int attachedTick;
        private boolean ruleChanged, observingPickups;
        private int attempts;

        @SubscribeEvent
        public void pickup(ItemEntityPickupEvent.Post event) {
            if (!server.isSameThread() || !owner.equals(event.getPlayer().getUUID())) return;
            var initial = event.getOriginalStack();
            LOG.info("BA_CLIENT PICKUP role={} tick={} item={} original={} remaining={}", role,
                    server.getTickCount(), BuiltInRegistries.ITEM.getKey(initial.getItem()),
                    initial.getCount(), event.getCurrentStack().getCount());
        }

        // Hosted demo only. Report item IDs and stack sizes, never components or player data.
        private void auditKit(String phase, ServerPlayer player, int expected, View view) {
            boolean compat = Boolean.getBoolean("brokenaccord.expectCompat");
            int weapons = 0, ammo = 0, other = 0;
            var slots = new java.util.StringJoiner(",", "[", "]");
            var stock = player.getInventory();
            for (int i = 0; i < stock.getContainerSize(); i++) {
                var stack = stock.getItem(i);
                if (stack.isEmpty()) continue;
                var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                slots.add(i + "=" + id + "*" + stack.getCount());
                boolean tacz = "tacz".equals(id.getNamespace());
                if ((compat ? tacz : stack.is(Items.BOW)) && stack.getCount() == 1) weapons++;
                else if ((compat ? tacz : stack.is(Items.ARROW)) && stack.getCount() == (compat ? 30 : 32)) ammo++;
                else other++;
            }
            LOG.info("BA_CLIENT KIT phase={} role={} tick={} expectedEach={} weapons={} ammo={} other={} slots={} supply={} reason={}",
                    phase, role, server.getTickCount(), expected, weapons, ammo, other, slots,
                    view.allows(Action.SUPPLY), view.reason(Action.SUPPLY));
        }

        Trial(MinecraftServer server, UUID owner, View deployment) {
            this.server = server;
            this.owner = owner;
            this.deployment = deployment;
            role = deployment.role();
            keep = role == Role.EDC;
        }

        private View read() {
            require(server.isSameThread() && System.nanoTime() - deadline < 0
                    && "Broken Accord Demo".equals(server.getWorldData().getLevelName()), "Expected private demo");
            // The production read also verifies private single-player ownership and a running server.
            Reply reply = BattleMenu.handle(server, owner, null, Action.READ, null);
            View view = reply.view();
            require(reply.accepted() && view.stage() == Stage.ACTIVE && view.role() == role
                    && view.objective() != null && view.objective().sector() == 1
                    && view.route().equals(deployment.route()), "Lost active faction or front");
            return view;
        }

        private Pillager soldier(ServerPlayer player, Role side) {
            return player.serverLevel().getEntitiesOfClass(Pillager.class, player.getBoundingBox().inflate(64),
                    bot -> bot.isAlive() && bot.getClass().getName().equals("org.brokenaccord.Soldier")
                            && bot.getCustomName() != null && side.name().equals(bot.getCustomName().getString()))
                    .stream().findFirst().orElse(null);
        }

        // One server task brackets both hits and death. No battle tick can debit a bot in between.
        boolean damage() {
            View before = read();
            ServerPlayer player = server.getPlayerList().getPlayer(owner);
            require(player != null, "Missing deployed owner");
            Pillager ally = soldier(player, role);
            Pillager enemy = soldier(player, keep ? Role.NATO : Role.EDC);
            boolean waiting = player.tickCount < 65 || player.invulnerableTime > 0 || ally == null || enemy == null;
            LOG.info("BA_CLIENT PLAYER_ATTEMPT role={} attempt={} tick={} age={} hp={} cooldown={} ally={} enemy={} living={} deferred={}",
                    role, ++attempts, server.getTickCount(), player.tickCount, player.getHealth(), player.invulnerableTime,
                    ally != null, enemy != null, player.isAlive(), waiting && player.isAlive());
            require(before.revision().equals(deployment.revision()) && player.isAlive()
                    && before.allows(Action.REDEPLOY) && !player.isCreative() && !player.isSpectator(),
                    "Expected living deployed player");
            // Let ordinary spawn protection and hurt cooldown expire without editing either.
            if (waiting) return false;
            require(ally.isAlliedTo(player) && !enemy.isAlliedTo(player), "Incorrect faction recognition");
            auditKit("before", player, keep ? 2 : 1, before);
            require(kitMatches(player, keep ? 2 : 1), "Unexpected pre-death inventory");
            NeoForge.EVENT_BUS.register(this);
            observingPickups = true;
            var rule = player.serverLevel().getGameRules().getRule(GameRules.RULE_KEEPINVENTORY);
            require(!rule.get(), "Demo must start with normal inventory loss");
            float health = player.getHealth();
            require(health > 2 && !player.hurt(player.damageSources().mobAttack(ally), 2)
                    && player.getHealth() == health, "Friendly hit was not blocked");
            var attack = player.damageSources().mobAttack(enemy);
            require(player.hurt(attack, 2) && player.isAlive() && player.getHealth() < health,
                    "Enemy hit did not reduce health");
            float hurt = player.getHealth();
            int tickets = before.objective().tickets();
            require(tickets > 1 && read().objective().tickets() == tickets, "Invalid tickets before lethal hit");

            if (keep) {
                ruleChanged = true;
                rule.set(true, server);
            } else {
                // Keep genuine death drops well away from both deployment areas and the next kit.
                Point front = before.route().getFirst();
                Direction lateral = Direction.byName(front.facing()).getClockWise();
                player.teleportTo(player.serverLevel(), front.x() + 0.5 + 18 * lateral.getStepX(), front.y(),
                        front.z() + 0.5 + 18 * lateral.getStepZ(), player.getYRot(), 0);
            }
            // A larger hit clears the remaining health even with vanilla's same-tick hurt cooldown.
            require(player.hurt(attack, 1000) && player.isDeadOrDying(), "Enemy lethal hit failed");
            dead = player;
            View deathView = read();
            auditKit("death", player, keep ? 2 : 0, deathView);
            int remaining = deathView.objective().tickets();
            require(tickets - remaining == (keep ? 0 : 1), "Ticket mismatch " + tickets + " -> " + remaining);
            require(kitMatches(player, keep ? 2 : 0), "Incorrect inventory at death");
            LOG.info("BA_CLIENT PLAYER death role={} source=mobAttack allyBlocked=true health={}->{} tickets={}->{} keepInventory={}",
                    role, health, hurt, tickets, remaining, keep);
            return true;
        }

        // Client replacement can precede the queued server deployment. Cross a server tick
        // after attachment without using position or kit contents as readiness signals.
        boolean ready() {
            View live = read();
            ServerPlayer player = server.getPlayerList().getPlayer(owner);
            if (replacement == null) {
                if (player == dead || !player.isAlive() || player.isRemoved()
                        || player.connection == null || player.connection.player != player) return false;
                replacement = player;
                attachedTick = server.getTickCount();
                auditKit("attached", player, keep ? 2 : 1, live);
                LOG.info("BA_CLIENT PLAYER attached role={} tick={}", role, attachedTick);
                return false;
            }
            require(player == replacement && player.connection.player == player, "Lost attached replacement");
            if (server.getTickCount() == attachedTick) return false;
            if (BattleMenu.RESPAWN_PENDING.equals(live.reason(Action.REDEPLOY))) {
                require(!live.allows(Action.SUPPLY), "Supply enabled during pending deployment");
                return false;
            }
            return true;
        }

        boolean verify() {
            try {
                View live = read();
                ServerPlayer player = server.getPlayerList().getPlayer(owner);
                require(player == replacement && player.connection.player == player
                        && player != dead && player.isAlive() && !player.isRemoved()
                        && live.allows(Action.REDEPLOY) && !live.revision().equals(deployment.revision()),
                        "No live replacement on the same side");
                require(player.serverLevel().getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY) == keep,
                        "Inventory rule changed during respawn");
                Point front = live.route().getFirst();
                Direction forward = Direction.byName(front.facing());
                double distance = (player.getX() - front.x() - 0.5) * forward.getStepX()
                        + (player.getZ() - front.z() - 0.5) * forward.getStepZ();
                int expected = (role == Role.NATO ? -1 : 1) * (front.radius() + 7);
                String placement = "role=" + role + " facing=" + front.facing() + " projected=" + distance
                        + " expected=" + expected + " tolerance=4.5 tick=" + server.getTickCount();
                LOG.info("BA_CLIENT PLAYER placement {}", placement);
                require(Math.abs(distance - expected) <= 4.5, "Wrong deployment side after respawn " + placement);
                Pillager ally = soldier(player, role);
                require(ally != null && ally.isAlliedTo(player), "Ally lost the respawned player");
                int kits = keep ? 2 : 1;
                auditKit("verify", player, kits, live);
                require(kitMatches(player, kits), "Wrong replacement inventory");
                require(!live.allows(Action.SUPPLY), "Replacement supply still available");
                Reply retry = BattleMenu.handle(server, owner, live, Action.SUPPLY, live.settings());
                auditKit("retry", player, kits, retry.view());
                require(!retry.accepted() && live.revision().equals(retry.view().revision())
                        && retry.message().equals(live.reason(Action.SUPPLY)) && kitMatches(player, kits),
                        "Duplicate supply was not refused cleanly");
                return true;
            } finally {
                restore();
            }
        }

        void restore() {
            if (observingPickups) {
                NeoForge.EVENT_BUS.unregister(this);
                observingPickups = false;
            }
            if (ruleChanged) {
                server.overworld().getGameRules().getRule(GameRules.RULE_KEEPINVENTORY).set(false, server);
                ruleChanged = false;
            }
        }
    }

    // The second deployment already carries the first round's kit. Include all slots and
    // enforce exact stack sizes so a merged ammo grant cannot hide behind a free-slot count.
    private static boolean kitMatches(Player player, int expected) {
        boolean compat = Boolean.getBoolean("brokenaccord.expectCompat");
        int weapons = 0, supplies = 0;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            boolean tacz = "tacz".equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace());
            if ((compat ? tacz : stack.is(Items.BOW)) && stack.getCount() == 1) weapons++;
            else if ((compat ? tacz : stack.is(Items.ARROW)) && stack.getCount() == (compat ? 30 : 32)) supplies++;
            else return false;
        }
        return weapons == expected && supplies == expected;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
