package org.brokenaccord.smoke.gunplay;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/**
 * Fires the local player's issued weapon through ordinary input, then requires server evidence
 * owned by that player. Driven by HostedClientSmoke after the respawn check and before the menu.
 * It never aims, damages, moves, heals or resupplies anyone, and it does not prove hits.
 */
public final class HostedGunplayChecks {
    private static final Logger LOG = LogUtils.getLogger();
    private static final boolean TACZ = Boolean.getBoolean("brokenaccord.expectCompat");
    private static final String SHOOT = "key.tacz.shoot.desc";
    private static final int MAX_PRESSES = 8;
    private enum Phase { READY, SELECT, CONTROL, FIRE, HOLD, EVIDENCE, SETTLE }

    private final WeaponInput input = new WeaponInput();
    private Trial trial;
    private Phase phase;
    private int ticks, slot, presses, seenPresses;
    private KeyMapping trigger;
    private Snapshot before;
    private CompletableFuture<Snapshot> pending;
    private Consumer<InputEvent.MouseButton.Post> clicks;

    /**
     * Separate opt-in. The bow only runs as EDC because a spent NATO arrow would break the exact
     * 32-arrow stacks required by the next deployment. Rifle rounds do not alter those stacks.
     */
    public boolean applies(Role role) {
        return Boolean.getBoolean("brokenaccord.gunplaySmoke")
                && (role == Role.EDC || TACZ && role == Role.NATO);
    }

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
        require(trial == null && applies(active.role()) && active.stage() == Stage.ACTIVE
                && mc.player != null && mc.player.isAlive(), "Unexpected weapon check start");
        try {
            trigger = TACZ ? Arrays.stream(mc.options.keyMappings).filter(key -> SHOOT.equals(key.getName()))
                    .findFirst().orElseThrow(() -> new IllegalStateException("No " + SHOOT + " among "
                            + Arrays.stream(mc.options.keyMappings).map(KeyMapping::getName)
                                    .filter(name -> name.contains("tacz")).toList()))
                    : mc.options.keyUse;
            trial = new Trial(server, mc.player.getUUID(), active.role(), TACZ ? new TaczReader() : null);
            presses = seenPresses = 0;
            before = null;
            int button = trigger.getDefaultKey().getValue();
            clicks = event -> {
                if (event.getButton() == button && event.getAction() == GLFW.GLFW_PRESS) seenPresses++;
            };
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, InputEvent.MouseButton.Post.class, clicks);
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, EntityJoinLevelEvent.class, trial.joins);
            go(Phase.READY);
        } catch (RuntimeException failure) {
            abort(mc);
            throw failure;
        }
        LOG.info("BA_CLIENT GUNPLAY begin weapon={} role={} binding={}", weapon(), active.role(),
                trigger.getDefaultKey().getName());
    }

    /** Return true while the driver must leave the screen and inputs to this helper. */
    public boolean tick(Minecraft mc) {
        require(trial != null, "Weapon check was not started");
        try {
            ticks++;
            require(mc.getSingleplayerServer() == trial.server, "World changed");
            require(System.nanoTime() - trial.deadline < 0, "45s timeout, grabbed=" + mc.mouseHandler.isMouseGrabbed()
                    + " windowActive=" + mc.isWindowActive() + " screen=" + mc.screen);
            require(mc.player != null && mc.player.getUUID().equals(trial.owner) && mc.player.isAlive(),
                    "Player died or changed in live combat, weapon result unknown");
            boolean playable = mc.screen == null && mc.getOverlay() == null && !mc.isPaused()
                    && mc.mouseHandler.isMouseGrabbed() && mc.isWindowActive();
            if (phase == Phase.READY && !playable) return true;
            require(playable, "Lost game input focus, screen=" + mc.screen);
            return advance(mc);
        } catch (RuntimeException | LinkageError failure) {
            String detail = "GUNPLAY weapon=" + weapon() + " role=" + trial.role + " phase=" + phase
                    + " presses=" + presses + " " + failure;
            try {
                abort(mc);
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw new IllegalStateException(detail, failure);
        }
    }

    private boolean advance(Minecraft mc) {
        switch (phase) {
            case READY -> {
                slot = -1;
                for (int i = 0; i < 9 && slot < 0; i++) {
                    if (trial.issued(mc.player.getInventory().getItem(i))) slot = i;
                }
                // Covers a late inventory packet. A kit outside the hotbar ends in the timeout.
                if (slot < 0) return true;
                input.press(mc, mc.options.keyHotbarSlots[slot]);
                go(Phase.SELECT);
            }
            case SELECT -> {
                if (ticks < 2) return true;
                input.release(mc);
                if (mc.player.getInventory().selected != slot) return true;
                Snapshot now = poll();
                if (now == null || now.selected() != slot || !now.armed()) return true;
                require(!TACZ || "SEMI".equals(now.mode()) && now.rounds() > 0, "Unexpected issued rifle " + now);
                require(TACZ || now.arrows() > 0, "No arrows " + now);
                before = now;
                go(Phase.CONTROL);
            }
            case CONTROL -> {
                // Negative control. Bots keep firing here, but the player must not.
                if (ticks < 20) return true;
                Snapshot now = poll();
                if (now == null) return true;
                require(now.armed() && now.owned() == 0 && now.unexpected() == 0 && now.uses() == before.uses()
                        && now.rounds() == before.rounds(), "Player weapon changed without input " + now);
                before = now;
                go(Phase.FIRE);
            }
            case FIRE -> {
                presses++;
                input.press(mc, trigger);
                go(Phase.HOLD);
            }
            case HOLD -> {
                if (TACZ) {
                    if (ticks < 2) return true;
                } else {
                    require(ticks < 200, "Held use input did not fully draw the bow");
                    if (!mc.player.isUsingItem()) return true;
                    Snapshot now = poll();
                    if (now == null || now.drawn() < 20) return true;
                }
                input.release(mc);
                go(Phase.EVIDENCE);
            }
            case EVIDENCE -> {
                Snapshot now = poll();
                if (now == null) return true;
                if (fired(now)) {
                    go(Phase.SETTLE);
                } else if (ticks > 30) {
                    // Drawing can delay the first shot. Partial evidence is never retried.
                    require(TACZ && presses < MAX_PRESSES && now.armed() && now.owned() == 0
                            && now.rounds() == before.rounds(), "No complete shot evidence " + before + " -> " + now);
                    go(Phase.FIRE);
                }
            }
            case SETTLE -> {
                if (ticks < 10) return true;
                Snapshot now = poll();
                if (now == null) return true;
                require(now.armed() && now.owned() > 0 && now.owned() <= presses && now.unexpected() == 0
                        && seenPresses == presses, "Shots do not match input, events=" + seenPresses + " " + now);
                String result = "weapon=" + weapon() + " item=" + now.item() + " role=" + trial.role + " slot=" + slot
                        + " presses=" + presses + " playerProjectiles=" + now.owned() + " rounds=" + before.rounds()
                        + "->" + now.rounds() + " arrows=" + before.arrows() + "->" + now.arrows()
                        + " otherProjectiles=" + now.others();
                abort(mc);
                LOG.info("BA_CLIENT GUNPLAY PASS {} syntheticInput=true hitVerified=false", result);
                return false;
            }
        }
        return true;
    }

    private boolean fired(Snapshot now) {
        if (TACZ) return now.owned() > 0 && now.rounds() < before.rounds();
        return now.owned() == 1 && now.uses() == before.uses() + 1 && now.arrows() == before.arrows() - 1;
    }

    /** Idempotent. Main must also call this from its own failure path. Render thread only. */
    public void abort(Minecraft mc) {
        try {
            input.cleanup(mc);
        } finally {
            if (clicks != null) NeoForge.EVENT_BUS.unregister(clicks);
            if (trial != null) NeoForge.EVENT_BUS.unregister(trial.joins);
            clicks = null;
            trial = null;
            pending = null;
        }
    }

    private void go(Phase following) {
        phase = following;
        ticks = 0;
        // A read queued before an input must not serve as evidence after it.
        pending = null;
    }

    private Snapshot poll() {
        if (pending == null) pending = trial.server.submit(trial::observe);
        if (!pending.isDone()) return null;
        Snapshot now = pending.join();
        pending = null;
        return now;
    }

    private static String weapon() { return TACZ ? "tacz" : "bow"; }

    private record Snapshot(int selected, boolean armed, String item, String mode, int rounds, int arrows,
                            int uses, int drawn, int owned, int unexpected, int others) {}

    // Counters are written and read only on the integrated server thread.
    private static final class Trial {
        final MinecraftServer server;
        final UUID owner;
        final Role role;
        final TaczReader tacz;
        final long deadline = System.nanoTime() + 45_000_000_000L;
        // Keep one reference so the same listener can be unregistered.
        final Consumer<EntityJoinLevelEvent> joins = this::joined;
        private int owned, unexpected, others;

        Trial(MinecraftServer server, UUID owner, Role role, TaczReader tacz) {
            this.server = server;
            this.owner = owner;
            this.role = role;
            this.tacz = tacz;
        }

        /** Called on either thread and only reads the supplied stack. */
        boolean issued(ItemStack stack) {
            if (tacz == null) return stack.is(Items.BOW);
            return (role == Role.NATO ? "tacz:m4a1" : "tacz:ak47").equals(tacz.gunId(stack));
        }

        private void joined(EntityJoinLevelEvent event) {
            if (event.getLevel().isClientSide() || !server.isSameThread() || event.loadedFromDisk()
                    || !(event.getEntity() instanceof Projectile shot)) return;
            boolean expected = tacz == null ? shot.getType() == EntityType.ARROW
                    : "tacz".equals(BuiltInRegistries.ENTITY_TYPE.getKey(shot.getType()).getNamespace());
            if (!(shot.getOwner() instanceof ServerPlayer shooter) || !shooter.getUUID().equals(owner)) others++;
            else if (expected) owned++;
            else unexpected++;
        }

        Snapshot observe() {
            require("Broken Accord Demo".equals(server.getWorldData().getLevelName()), "Expected private demo");
            Reply reply = BattleMenu.handle(server, owner, null, Action.READ, null);
            require(reply.accepted() && reply.view().stage() == Stage.ACTIVE && reply.view().role() == role,
                    "Lost the active faction");
            ServerPlayer player = server.getPlayerList().getPlayer(owner);
            require(player != null && player.isAlive() && !player.isCreative() && !player.isSpectator(),
                    "Player is not alive in Survival");
            ItemStack held = player.getMainHandItem();
            boolean armed = issued(held);
            int arrows = 0;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                ItemStack stack = player.getInventory().getItem(i);
                if (stack.is(Items.ARROW)) arrows += stack.getCount();
            }
            String item = tacz != null && armed ? tacz.gunId(held)
                    : BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
            return new Snapshot(player.getInventory().selected, armed, item,
                    tacz != null && armed ? tacz.fireMode(held) : "", tacz != null && armed ? tacz.rounds(held) : 0,
                    arrows, player.getStats().getValue(Stats.ITEM_USED.get(Items.BOW)),
                    player.isUsingItem() ? player.getTicksUsingItem() : 0, owned, unexpected, others);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
