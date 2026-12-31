package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;
import org.brokenaccord.client.BattleClient;
import org.brokenaccord.client.BattleMap;
import org.brokenaccord.client.mapview.MapLayout;
import org.brokenaccord.tacmap.LocalPlayer;

/** Controlled zero-bot scoring trial. Only the existing private demo is eligible. */
final class HostedAdvance {
    private enum Phase { SPAWN, FIRST, HOLD, TRANSFER, SECOND, FINISH }
    private final BattleMap map = new BattleMap();
    private final long started = Util.getMillis();
    private Phase phase = Phase.SPAWN;
    private List<Point> route;
    private View first;
    private CompletableFuture<Reply> pending;
    private long nextRead, controlSince = -1;
    private int firstSteps, secondSteps;
    private double lastZ;
    private boolean staleRejected;

    // The caller has verified the owner, saved marker, idle menu and exact demo folder on this server.
    static boolean begin(ServerPlayer p, Point origin, long expected) {
        var level = p.serverLevel();
        BlockPos lane = lane(level, origin);
        if (lane == null) return false; // Wait for loaded columns, never force terrain or clear any blocks.
        for (int distance : new int[] {0, 32}) {
            p.teleportTo(level, lane.getX() + 0.5, lane.getY(), lane.getZ() + distance + 0.5, 0, 0);
            command(p, "ba sector 6");
        }
        command(p, "ba start 0 31 120");
        command(p, "ba join nato");
        var counts = BrokenAccord.profileCounters(level);
        check(counts.getOrDefault("matchId", -1L) == expected && counts.get("botsPerSide") == 0
                && p.blockPosition().equals(lane.north(13)), "deployment");
        HostedLaneMotion.begin(p, expected);
        LogUtils.getLogger().info("BA_CLIENT WALK begin match={} role=NATO botsPerSide=0 tickets=31 spacing=32", expected);
        return true;
    }

    private static BlockPos lane(ServerLevel level, Point origin) {
        lanes: for (int offset : new int[] {48, -48, 40, -40, 32, -32, 24, -24}) {
            var anchor = new BlockPos(origin.x() + offset, origin.y(), origin.z());
            for (int i = -13; i <= 34; i++) {
                var feet = anchor.south(i);
                if (level.getChunkSource().getChunkNow(feet.getX() >> 4, feet.getZ() >> 4) == null
                        || !level.getBlockState(feet).isAir() || !level.getBlockState(feet.above()).isAir()
                        || !level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP))
                    continue lanes;
            }
            return anchor;
        }
        return null;
    }

    private static void command(ServerPlayer p, String command) {
        var source = p.createCommandSourceStack().withSuppressedOutput();
        try {
            check(source.getServer().getCommands().getDispatcher().execute(command, source) == 1, command);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException error) {
            throw new IllegalStateException("Failed route command " + command, error);
        }
    }

    // Client tick. Only the forward key moves the player after deployment.
    boolean tick(Minecraft mc) throws IOException {
        var p = mc.player;
        check(p != null && p.isAlive() && !p.isSpectator() && !p.isCreative(), "player");
        check(mc.screen == null || phase == Phase.FINISH
                && mc.screen.getClass().getSimpleName().equals("BattleResultScreen"), "screen");
        long now = Util.getMillis();
        if (now - started > 75_000)
            throw new IllegalStateException("Walk stalled in " + phase + " after " + firstSteps + "/" + secondSteps + " moving ticks");
        if (phase == Phase.FIRST || phase == Phase.SECOND) {
            boolean second = phase == Phase.SECOND;
            Point target = route.get(second ? 1 : 0);
            double dz = p.getZ() - lastZ;
            check(Math.abs(p.getX() - target.x() - 0.5) < 1 && Math.abs(p.getY() - target.y()) < 0.5
                    && dz > -0.5 && dz < 1, "unexpected_motion");
            if (dz > 0.02) {
                if (second) secondSteps++;
                else firstSteps++;
            }
            lastZ = p.getZ();
            mc.options.keyUp.setDown(target.z() + 0.5 - p.getZ() > 2);
        }
        if (pending == null) {
            if (now < nextRead) return false;
            pending = BattleClient.read();
            nextRead = now + 250;
        }
        var reply = pending.getNow(null);
        if (reply == null) return false;
        pending = null;
        View view = reply.view();
        if (phase == Phase.TRANSFER && !staleRejected) {
            check(!reply.accepted() && reply.message().contains("Review the updated preview"), "old_redeploy");
            staleRejected = true;
        } else check(reply.accepted(), "read");
        map.observe(view, now);
        var pose = new LocalPlayer(p.getX(), p.getY(), p.getZ(), p.getYRot());
        var frame = map.frame(p.level().dimension().location().toString(),
                MapLayout.topRight(320, 240).orElseThrow().map(), pose, now, false);
        if (view.stage() == Stage.RESULT) {
            var result = view.result();
            check(phase == Phase.FINISH && frame.isEmpty() && !mc.options.keyUp.isDown()
                    && view.role() == Role.NONE && view.objective() == null && view.route().equals(route)
                    && result != null && result.winner() == Role.NATO && result.sectorsTaken() == 2
                    && result.sectors() == 2 && result.botDeaths() == 0 && result.replacements() == 0
                    && result.elapsedSeconds() >= 24, "result");
            LogUtils.getLogger().info("BA_CLIENT WALK captured firstMovingTicks={} secondMovingTicks={} elapsedSeconds={}",
                    firstSteps, secondSteps, result.elapsedSeconds());
            return true;
        }

        var objective = view.objective();
        var state = frame.orElseThrow().state();
        check(view.role() == Role.NATO && view.stage() == Stage.ACTIVE && view.route().size() == 2
                && view.settings().equals(new Settings(0, 31, 120)) && objective != null
                && objective.count() == 2 && state.currentSector() == objective.sector()
                && state.inside() == objective.inside() && state.regroup().isPresent()
                && objective.tickets() == (objective.sector() == 1 ? 31 : 36), "active");
        if (route == null) route = view.route();
        check(route.equals(view.route()), "changed_route");
        switch (phase) {
            case SPAWN -> {
                var start = route.getFirst();
                check(objective.sector() == 1 && !objective.inside() && objective.progress() == 0
                        && route.getLast().z() == start.z() + 32 && start.facing().equals("south"), "initial");
                if (Math.abs(p.getZ() - start.z() - 0.5 + 13) > 0.1
                        || Math.abs(p.getX() - start.x() - 0.5) > 0.1 || !p.onGround()) return false;
                lastZ = p.getZ();
                phase = Phase.FIRST;
            }
            case FIRST, SECOND -> {
                boolean second = phase == Phase.SECOND;
                check(objective.sector() == (second ? 2 : 1), "missed_sector");
                if (mc.options.keyUp.isDown() || !objective.inside() || objective.progress() < 0.25) return false;
                check(objective.progress() < 1 && !state.regrouping() && state.cue().isEmpty()
                        && (second ? secondSteps >= 60 : firstSteps >= 20), "capture");
                LogUtils.getLogger().info("BA_CLIENT WALK inside sector={} tickets={} progress={} movingTicks={}",
                        objective.sector(), objective.tickets(), objective.progress(), second ? secondSteps : firstSteps);
                HostedClientSmoke.capture(mc, second ? "WALK_SECOND" : "WALK_FIRST");
                if (!second) first = view;
                phase = second ? Phase.FINISH : Phase.HOLD;
            }
            case HOLD -> {
                if (objective.sector() == 1) return false;
                var cue = state.cue().orElseThrow().cue();
                check(cue.from() == 1 && cue.to() == 2 && state.regrouping() && !objective.inside()
                        && !view.revision().equals(first.revision()) && objective.progress() == 0
                        && objective.distance() >= 26 && objective.direction().equals("S"), "advance");
                phase = Phase.TRANSFER;
                pending = BattleClient.submit(first, Action.REDEPLOY, first.settings());
            }
            case TRANSFER -> {
                check(staleRejected && state.regrouping() && objective.sector() == 2
                        && state.regroup().orElseThrow().distanceToZone() >= 20
                        && Math.abs(p.getZ() - route.getFirst().z() - 0.5) <= 6, "regroup");
                if (objective.seconds() == 120) return false; // First scoring pass on the new front is still due.
                check(objective.state().equals("EDC control") && objective.progress() == 0, "empty_sector");
                if (controlSince < 0) controlSince = now;
                if (now - controlSince < 600) return false; // Allow the independent HUD to draw the ownership label.
                LogUtils.getLogger().info("BA_CLIENT WALK advance sector=2 tickets=36 regroup=true distance={} oldRedeploy=denied",
                        objective.distance());
                HostedClientSmoke.capture(mc, "WALK_ADVANCE");
                lastZ = p.getZ();
                phase = Phase.SECOND;
            }
            case FINISH -> check(objective.inside() && objective.sector() == 2 && !state.regrouping(), "hold_second");
        }
        return false;
    }

    static boolean finished(ServerLevel level, long expected) {
        var result = BrokenAccord.lastRound(level).orElseThrow();
        check(result.matchId() == expected && result.winner() == Role.NATO && result.natoPlayerSeconds() >= 24
                && result.playerDeaths() == 0 && result.natoDeployed() == 0 && result.edcDeployed() == 0
                && result.remainingSoldiers() == 0 && result.remainingArrows() == 0
                && BrokenAccord.profileCounters(level).isEmpty(), "summary");
        HostedLaneMotion.finish(expected);
        return true;
    }

    private static void check(boolean ok, String step) {
        if (!ok) throw new IllegalStateException("On-foot trial failed at " + step);
    }
}
