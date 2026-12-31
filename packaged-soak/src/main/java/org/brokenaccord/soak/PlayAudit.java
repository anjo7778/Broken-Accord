package org.brokenaccord.soak;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord.RoundSummary;
import org.brokenaccord.client.BattleClient;

/** Observer only. Never post work to the other thread or wait for it while holding this lock. */
public final class PlayAudit {
    private long match, tick;
    private Role role;
    private boolean active, cleaned = true, first, observedClient, pressing;
    private int heldTicks, movingTicks, forwardTicks, blockedTicks, serverHeld, afterRelease;
    private long pressTick, releaseTick, readyTick;
    private int clientHeading, serverHeading;
    private boolean grounded, clientStopped, settled;
    // The client and server compare identities only. Neither dereferences the other thread's player.
    private LocalPlayer clientLife;
    private ServerPlayer serverLife;
    private Vec3 serverPos, clientPos;
    private double serverStart, clientStart, distance, clientDistance;
    private record Sample(Vec3 pos, boolean forward) {}
    private record Batch(long tick, Vec3 from, Vec3 to, int observed) {}
    private final List<Sample> path = new ArrayList<>();
    private final List<Batch> batches = new ArrayList<>();
    private final List<String> matchedBatches = new ArrayList<>();
    private int pathCursor;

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
        if (first && !settled) observeWalk(player);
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

    private void interruption(long at, int callbacks, Vec3 before, Vec3 after) {
        Vec3 delta = after.subtract(before);
        log("interruption tick=" + at + " callbacks=" + callbacks
                + " dxMm=" + Math.round(1000 * delta.x) + " dyMm=" + Math.round(1000 * delta.y)
                + " dzMm=" + Math.round(1000 * delta.z));
    }

    private void observeWalk(ServerPlayer player) {
        boolean survival = player.isAlive() && !player.isPassenger()
                && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL;
        Vec3 pos = player.position();
        if (pressTick == 0) {
            serverLife = player;
            grounded = survival && player.onGround();
            serverHeading = (int) Math.round(1000 * player.getLookAngle().z);
        } else {
            if (player != serverLife || !survival) {
                interruption(tick, path.size() - 1, serverPos, pos);
                require(player == serverLife, "server life changed");
                require(survival, "server survival ended");
            }
            // One server tick can process several position packets. Keep it ONE step and
            // require both endpoints on the ordered, continuous client path before acceptance.
            if (pos.distanceToSqr(serverPos) >= 1) {
                batches.add(new Batch(tick, serverPos, pos, path.size() - 1));
            } else if (pos.z - serverPos.z > 0.02) movingTicks++;
            verifyBatches();
            distance = pos.z - serverStart;
            if (pressing) {
                serverHeld++;
                require(serverHeld <= 60, "forward server timeout");
            } else {
                // Position packets can arrive after the client has already released the key.
                afterRelease++;
                settled = clientStopped && matchedBatches.size() == batches.size()
                        && Math.abs(pos.z - serverPos.z) < 0.01
                        && Math.abs(distance - clientDistance) <= 0.15;
                require(settled || afterRelease < 20, "walk did not settle");
            }
        }
        serverPos = pos;
    }

    private void verifyBatches() {
        while (matchedBatches.size() < batches.size()) {
            Batch batch = batches.get(matchedBatches.size());
            // The server may receive a packet just before that client's Post callback.
            int last = Math.min(batch.observed() + 1, path.size() - 1);
            int from = pathCursor;
            while (from <= last && path.get(from).pos().distanceTo(batch.from()) > 0.10) from++;
            int to = from, impulses = 0;
            double maxStep = 0;
            while (to < last && path.get(to).pos().distanceTo(batch.to()) > 0.10) {
                Sample next = path.get(to + 1);
                maxStep = Math.max(maxStep, next.pos().distanceTo(path.get(to).pos()));
                if (next.forward()) impulses++;
                to++;
            }
            boolean matched = to <= last && to - from >= 2 && impulses >= 2
                    && batch.to().z - batch.from().z > 0.02
                    && path.get(to).pos().distanceTo(batch.to()) <= 0.10 && maxStep < 1;
            String evidence = "batch tick=" + batch.tick() + " observed=" + batch.observed() + " from=" + from
                    + " to=" + to + " impulses=" + impulses + " maxMm=" + (int) (maxStep * 1000)
                    + " deltaMm=" + Math.round(1000 * batch.from().distanceTo(batch.to()))
                    + " matched=" + (matched ? 1 : 0);
            if (!matched) {
                if (last == batch.observed() && tick - batch.tick() < 20) return;
                interruption(batch.tick(), batch.observed(), batch.from(), batch.to());
                log(evidence);
                require(false, "unmatched server displacement");
            }
            matchedBatches.add(evidence);
            movingTicks++;
            pathCursor = to;
        }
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
        if (!first || settled) return;
        var p = mc.player;
        boolean ready = mc.screen == null && mc.getOverlay() == null && p != null && p.isAlive()
                && !p.isSpectator() && !p.isCreative() && !p.isPassenger() && !mc.isPaused();
        if (pressTick == 0) {
            require(tick < 200, "walk readiness timeout");
            if (!ready || tick < 10 || !grounded || !p.onGround() || serverHeading < 990
                    || p.getLookAngle().z < 0.99 || p.position().distanceToSqr(serverPos) >= 0.01) {
                readyTick = 0;
                return;
            }
            // A burst of client callbacks during loading cannot establish paired readiness.
            if (readyTick == 0) readyTick = tick;
            if (tick == readyTick) return;
            require(idle(mc), "input before walk");
            clientLife = p;
            clientHeading = (int) Math.round(1000 * p.getLookAngle().z);
            clientPos = p.position();
            path.add(new Sample(clientPos, false));
            clientStart = clientPos.z;
            serverStart = serverPos.z;
            pressTick = tick;
            pressing = true;
            mc.options.keyUp.setDown(true);
            return;
        }
        require(p == clientLife, "client life changed");
        require(ready, "client walk interrupted");
        if (p.position().distanceToSqr(clientPos) >= 1) {
            interruption(tick, path.size() - 1, clientPos, p.position());
            require(false, "client discontinuity");
        }
        require(path.size() <= 120, "walk callback timeout");
        double dz = p.getZ() - clientPos.z;
        clientPos = p.position();
        path.add(new Sample(clientPos, pressing && p.input.forwardImpulse > 0));
        clientDistance = clientPos.z - clientStart;
        if (pressing) {
            require(mc.options.keyUp.isDown(), "lost forward input");
            heldTicks++;
            if (p.input.forwardImpulse > 0) forwardTicks++;
            if (p.horizontalCollision) blockedTicks++;
            if (heldTicks >= 60 || clientDistance >= 4
                    || heldTicks >= 16 && clientDistance >= 0.4 && movingTicks >= 2 && distance >= 0.4)
                release(mc);
        } else {
            require(!mc.options.keyUp.isDown(), "forward key reactivated");
            clientStopped = p.input.forwardImpulse == 0 && Math.abs(dz) < 0.01;
        }
    }

    public synchronized void release(Minecraft mc) {
        if (pressing) {
            mc.options.keyUp.setDown(false);
            releaseTick = tick;
            pressing = false;
        }
    }

    public synchronized void clean(Minecraft mc) {
        if (first) walkReport();
        require(!active && !cleaned && observedClient && !pressing && idle(mc), "client cleanup");
        int cm = (int) Math.round(distance * 100);
        log("clean held=" + heldTicks + " moving=" + movingTicks + " cm=" + cm + " pending=0 keys=0");
        require(!first || settled && heldTicks >= 16 && forwardTicks >= 2 && movingTicks >= 2
                && clientDistance >= 0.4 && distance >= 0.4, "unobserved forward walk");
        clientLife = null;
        serverLife = null;
        path.clear();
        batches.clear();
        matchedBatches.clear();
        cleaned = true;
    }

    private void walkReport() {
        log("walk start=" + pressTick + " release=" + releaseTick + " serverHeld=" + serverHeld
                + " tail=" + afterRelease + " clientSouth=" + clientHeading + " serverSouth=" + serverHeading
                + " forward=" + forwardTicks + " blocked=" + blockedTicks + " callbacks=" + heldTicks
                + " clientCm=" + Math.round(clientDistance * 100) + " serverCm=" + Math.round(distance * 100)
                + " steps=" + movingTicks + " settled=" + (settled ? 1 : 0)
                + " samples=" + Math.max(0, path.size() - 1) + " batches=" + batches.size());
        matchedBatches.forEach(this::log);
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
            if (first && !settled) walkReport();
            log("failure reason=" + reason.replace(' ', '_'));
            throw new IllegalStateException(reason);
        }
    }
}
