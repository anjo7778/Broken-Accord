package org.brokenaccord.smoke.reload;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/**
 * Presses TaCZ's reload key once after the gunplay check has spent a round, then requires the
 * integrated server to move ammunition from the player's reserve into the same rifle.
 * Main calls watch before the gunplay check and begin after it passes. This helper never fires,
 * edits a stack, damages, moves or resupplies anyone.
 */
public final class HostedReloadChecks {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String RELOAD = "key.tacz.reload.desc";
    // The issued EDC kit in Weapons.kit.
    private static final String RIFLE = "tacz:ak47";
    private static final String AMMO = "tacz:762x39";
    private enum Phase { WATCHING, READY, CONTROL, PRESS, HOLD, RELOADING, SETTLE }

    private final ReloadInput input = new ReloadInput();
    private Trial trial;
    private Phase phase;
    private int ticks, seenPresses, spent;
    private boolean sawReload;
    private long deadline;
    private KeyMapping reload;
    private Snapshot before;
    private CompletableFuture<Snapshot> baseline, pending;
    private Consumer<InputEvent.Key> keys;

    /**
     * Separate opt-in, modded client only. EDC is the last armed deployment. A NATO reload would
     * break the exact 30-round stacks that the driver and player checks require from the EDC one.
     */
    public boolean applies(Role role) {
        return Boolean.getBoolean("brokenaccord.reloadSmoke") && Boolean.getBoolean("brokenaccord.expectCompat")
                && role == Role.EDC;
    }

    /**
     * Call immediately before the gunplay check begins. Only queues a read of the unfired rifle.
     * That read runs on the server before any later shot packet.
     */
    public void watch(Minecraft mc, View active) throws IOException {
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
                && mc.player != null && mc.player.isAlive(), "Unexpected reload watch start");
        reload = Arrays.stream(mc.options.keyMappings).filter(key -> RELOAD.equals(key.getName()))
                .findFirst().orElseThrow(() -> new IllegalStateException("No " + RELOAD + " among "
                        + Arrays.stream(mc.options.keyMappings).map(KeyMapping::getName)
                                .filter(name -> name.contains("tacz")).toList()));
        Trial watched = new Trial(server, mc.player.getUUID(), new ReloadReader());
        baseline = server.submit(watched::observe);
        trial = watched;
        go(Phase.WATCHING);
    }

    /** Call after the gunplay check passed, with its rifle still held and no screen opened since. */
    public void begin(Minecraft mc) {
        require(trial != null && phase == Phase.WATCHING, "Call watch before the gunplay check");
        spent = seenPresses = 0;
        sawReload = false;
        before = null;
        deadline = System.nanoTime() + 30_000_000_000L;
        int code = reload.getDefaultKey().getValue();
        keys = event -> {
            if (event.getKey() == code && event.getAction() == GLFW.GLFW_PRESS) seenPresses++;
        };
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, InputEvent.Key.class, keys);
        go(Phase.READY);
        LOG.info("BA_CLIENT RELOAD begin item={} role=EDC binding={}", RIFLE, reload.getDefaultKey().getName());
    }

    /** Return true while the driver must leave the screen and inputs to this helper. */
    public boolean tick(Minecraft mc) {
        require(trial != null && phase != Phase.WATCHING, "Reload check was not started");
        try {
            ticks++;
            require(mc.getSingleplayerServer() == trial.server, "World changed");
            require(System.nanoTime() - deadline < 0, "30s timeout, grabbed=" + mc.mouseHandler.isMouseGrabbed()
                    + " windowActive=" + mc.isWindowActive() + " screen=" + mc.screen);
            require(mc.player != null && mc.player.getUUID().equals(trial.owner) && mc.player.isAlive(),
                    "Player died or changed in live combat, reload result unknown");
            boolean playable = mc.screen == null && mc.getOverlay() == null && !mc.isPaused()
                    && mc.mouseHandler.isMouseGrabbed() && mc.isWindowActive();
            if (phase == Phase.READY && !playable) return true;
            require(playable, "Lost game input focus, screen=" + mc.screen);
            return advance(mc);
        } catch (RuntimeException | LinkageError failure) {
            String detail = "RELOAD item=" + RIFLE + " phase=" + phase + " ticks=" + ticks + " keyEvents="
                    + seenPresses + " nativeState=" + sawReload + " before=" + before + " " + failure;
            try {
                abort(mc);
            } catch (RuntimeException | LinkageError cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw new IllegalStateException(detail, failure);
        }
    }

    private boolean advance(Minecraft mc) {
        switch (phase) {
            case READY -> {
                if (!baseline.isDone()) return true;
                Snapshot now = poll();
                if (now == null) return true;
                Snapshot unfired = baseline.join();
                spent = unfired.rounds() - now.rounds();
                require(now.held() && now.slot() == unfired.slot() && !now.reloading(),
                        "Expected the fired rifle in hand " + unfired + " -> " + now);
                require(spent > 0 && now.reserve() == unfired.reserve() && now.otherAmmo() == unfired.otherAmmo(),
                        "No spent round observed with an untouched reserve " + unfired + " -> " + now);
                require(now.reserve() > 0, "No reserve ammunition to reload from " + now);
                before = now;
                go(Phase.CONTROL);
            }
            case CONTROL -> {
                // Negative control. The rifle and reserve must not change without the reload key.
                if (ticks < 20) return true;
                Snapshot now = poll();
                if (now == null) return true;
                require(now.equals(before) && seenPresses == 0, "Rifle changed without reload input " + now);
                go(Phase.PRESS);
            }
            case PRESS -> {
                input.press(mc, reload);
                go(Phase.HOLD);
            }
            case HOLD -> {
                if (ticks < 2) return true;
                input.release(mc);
                require(seenPresses == 1, "Reload key event did not reach the game bus exactly once");
                go(Phase.RELOADING);
            }
            case RELOADING -> {
                Snapshot now = poll();
                if (now == null) return true;
                sawReload |= now.reloading();
                require(now.held() && now.slot() == before.slot() && now.rounds() >= before.rounds(),
                        "Rifle changed or lost rounds while reloading " + now);
                // One press only. A refused or unsupported reload is a failure, not a retry.
                require(sawReload || ticks < 100, "Reload input did not start a TaCZ reload " + now);
                if (sawReload && !now.reloading() && now.rounds() > before.rounds()) go(Phase.SETTLE);
                else require(ticks < 240, "TaCZ reload did not finish with more rounds " + now);
            }
            case SETTLE -> {
                if (ticks < 10) return true;
                Snapshot now = poll();
                if (now == null) return true;
                int gained = now.rounds() - before.rounds();
                require(now.held() && now.slot() == before.slot() && !now.reloading() && gained > 0
                        && before.reserve() - now.reserve() == gained && now.otherAmmo() == before.otherAmmo()
                        && seenPresses == 1, "Rifle gain does not match the reserve " + now);
                String result = "item=" + RIFLE + " role=EDC slot=" + now.slot() + " spent=" + spent
                        + " magazine=" + before.magazine() + "->" + now.magazine()
                        + " chamber=" + before.chamber() + "->" + now.chamber()
                        + " rounds=" + before.rounds() + "->" + now.rounds()
                        + " reserve=" + before.reserve() + "->" + now.reserve() + " gained=" + gained;
                abort(mc);
                LOG.info("BA_CLIENT RELOAD PASS {} presses=1 nativeState=true syntheticInput=true", result);
                return false;
            }
            default -> throw new IllegalStateException("Unexpected phase " + phase);
        }
        return true;
    }

    /** Idempotent. Main must also call this from its own failure path. Render thread only. */
    public void abort(Minecraft mc) {
        try {
            // Without a trial there is nothing to undo, and other helpers may own the inputs.
            if (trial != null) input.cleanup(mc);
        } finally {
            if (keys != null) NeoForge.EVENT_BUS.unregister(keys);
            keys = null;
            trial = null;
            baseline = null;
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

    private record Snapshot(int slot, boolean held, int magazine, int chamber, int reserve, int otherAmmo,
                            boolean reloading) {
        int rounds() { return magazine + chamber; }
    }

    // The player and stack references are used only on the integrated server thread.
    private static final class Trial {
        final MinecraftServer server;
        final UUID owner;
        private final ReloadReader tacz;
        private ServerPlayer original;
        private ItemStack rifle;

        Trial(MinecraftServer server, UUID owner, ReloadReader tacz) {
            this.server = server;
            this.owner = owner;
            this.tacz = tacz;
        }

        Snapshot observe() {
            require("Broken Accord Demo".equals(server.getWorldData().getLevelName()), "Expected private demo");
            Reply reply = BattleMenu.handle(server, owner, null, Action.READ, null);
            require(reply.accepted() && reply.view().stage() == Stage.ACTIVE && reply.view().role() == Role.EDC,
                    "Lost the active faction");
            ServerPlayer player = server.getPlayerList().getPlayer(owner);
            require(player != null && player.isAlive() && !player.isCreative() && !player.isSpectator(),
                    "Player is not alive in Survival");
            var inventory = player.getInventory();
            int slot = -1, reserve = 0, otherAmmo = 0;
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                ItemStack stack = inventory.getItem(i);
                if (RIFLE.equals(tacz.gunId(stack))) {
                    require(slot < 0, "More than one " + RIFLE + ", weapon identity is ambiguous");
                    slot = i;
                }
                String ammo = tacz.ammoId(stack);
                if (AMMO.equals(ammo)) reserve += stack.getCount();
                else if (!ammo.isEmpty()) otherAmmo += stack.getCount();
            }
            require(slot >= 0, "No " + RIFLE + " in the inventory");
            ItemStack current = inventory.getItem(slot);
            if (original == null) {
                original = player;
                rifle = current;
            }
            require(player == original, "Server player was replaced");
            require(current == rifle, "Rifle stack was replaced, not the weapon that fired");
            return new Snapshot(slot, player.getMainHandItem() == rifle, tacz.magazine(rifle), tacz.chamber(rifle),
                    reserve, otherAmmo, tacz.reloading(player));
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
