package org.brokenaccord.soak;

import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerPlayer;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord.RoundSummary;
import org.brokenaccord.client.BattleClient;

/** Observer only. Never post work to the other thread or wait for it while holding this lock. */
public final class PlayAudit {
    private long match, tick;
    private Role role;
    private boolean active, cleaned = true, first, observedClient, pressing;
    private int heldTicks, movingTicks;
    private double previousZ, startZ, distance;

    public synchronized void start(long id, View view, Map<String, Long> counters) {
        require(cleaned && !active && !pressing && counters.get("matchId") == id
                && counters.get("battleTick") == 0 && counters.get("liveSoldiers") == 0
                && counters.get("orders") == 0 && counters.get("soldierDeaths") == 0
                && counters.get("pendingReplacements") == 0, "dirty start");
        first = match == 0;
        match = id;
        role = view.role();
        tick = heldTicks = movingTicks = 0;
        distance = 0;
        observedClient = cleaned = false;
        active = true;
        var front = view.objective();
        require(!first || role == Role.NATO && view.route().getFirst().facing().equals("south"),
                "wrong movement course");
        log("start role=" + role + " sectors=" + front.count() + " tickets=" + front.tickets()
                + " seconds=" + front.seconds() + " live=" + counters.get("liveSoldiers"));
    }

    public synchronized void tick(Map<String, Long> counters, View view, ServerPlayer player) {
        require(active && counters.get("matchId") == match && counters.get("battleTick") == ++tick,
                "missed battle tick");
        // The first deployment faces south. Exclude teleport jumps, death and respawn.
        double z = player.getZ();
        if (pressing && player.isAlive() && !player.isSpectator() && !player.isCreative()) {
            double dz = z - previousZ;
            require(Math.abs(dz) < 1, "movement discontinuity");
            if (dz > 0.02) movingTicks++;
            distance = Math.max(distance, z - startZ);
        }
        previousZ = z;
        if (tick % 20 != 0) return;
        require(view != null && view.stage() == Stage.ACTIVE && view.role() == role
                && view.objective() != null && view.objective().sector() == counters.get("sector")
                && view.objective().count() == view.route().size(), "lost live objective");
        var front = view.objective();
        log("play tick=" + tick + " sector=" + front.sector() + " tickets=" + front.tickets()
                + " seconds=" + front.seconds() + " points=" + Math.round(front.progress() * 12)
                + " live=" + counters.get("liveSoldiers") + " orders=" + counters.get("orders")
                + " deaths=" + counters.get("soldierDeaths") + " provider=" + counters.get("providerTargets"));
    }

    public synchronized void finish(RoundSummary row, Map<String, Long> counters) {
        require(active && row.matchId() == match && counters.isEmpty()
                && row.remainingSoldiers() == 0 && row.remainingArrows() == 0, "dirty result");
        active = false;
        // One measured post tick, the result itself, has no active counter snapshot.
        log("result ticks=" + (tick + 1) + " winner=" + row.winner() + " shots=" + row.rifleShots()
                + " arrows=" + row.arrowsFired() + " combat=" + row.playerCombatDeaths()
                + " roster=" + counters.size());
    }

    public synchronized void input(Minecraft mc) {
        if (!active) return; // Server may have finished after the client read its phase.
        if (!observedClient) {
            require(idle(mc), "stale client input");
            observedClient = true;
        }
        if (!first || heldTicks >= 16) return;
        var p = mc.player;
        if (mc.screen != null || mc.getOverlay() != null || p == null || !p.isAlive()
                || p.isSpectator() || p.isCreative() || mc.isPaused()) {
            release(mc);
            return;
        }
        if (!pressing) {
            if (heldTicks != 0 || tick < 2 || !p.onGround() || Math.abs(p.getZ() - previousZ) > 0.5) return;
            startZ = previousZ;
            pressing = true;
            mc.options.keyUp.setDown(true);
        }
        require(mc.options.keyUp.isDown(), "lost forward input");
        if (++heldTicks == 16) release(mc);
    }

    public synchronized void release(Minecraft mc) {
        if (pressing) {
            mc.options.keyUp.setDown(false);
            pressing = false;
        }
    }

    public synchronized void clean(Minecraft mc) {
        require(!active && !cleaned && observedClient && !pressing && idle(mc), "client cleanup");
        int cm = (int) Math.round(distance * 100);
        log("clean held=" + heldTicks + " moving=" + movingTicks + " cm=" + cm + " pending=0 keys=0");
        require(!first || heldTicks == 16 && movingTicks >= 2 && cm >= 40, "unobserved forward walk");
        cleaned = true;
    }

    private static boolean idle(Minecraft mc) {
        var keys = mc.options;
        return !keys.keyUp.isDown() && !keys.keyDown.isDown() && !keys.keyLeft.isDown()
                && !keys.keyRight.isDown() && !keys.keyJump.isDown() && !keys.keyShift.isDown()
                && !keys.keySprint.isDown() && !keys.keyAttack.isDown() && !keys.keyUse.isDown()
                && !BattleClient.pending();
    }

    private void log(String data) {
        System.out.println("BA_SOAK_LIVE audit=" + data + " match=" + match);
    }

    private void require(boolean ok, String reason) {
        if (!ok) {
            log("failure reason=" + reason.replace(' ', '_'));
            throw new IllegalStateException(reason);
        }
    }
}
