package org.brokenaccord;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Hosted opt-in. The GameTest and the integrated client observe the same production server ticks. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class SectorDeadlineGameTest {
    private static void require(boolean ok, String why) {
        if (!ok) throw new IllegalStateException("Sector deadline: " + why);
    }

    private static void hosted(ServerLevel level, boolean client) {
        var server = level.getServer();
        require(Boolean.getBoolean("brokenaccord.sectorDeadline")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && server.isSameThread() && server.isSingleplayer() == client
                && (!client || Boolean.getBoolean("brokenaccord.clientSmoke") && !server.isPublished()),
                "expected isolated hosted " + (client ? "client" : "GameTest"));
        var mods = ModList.get();
        require(mods.isLoaded("tacz") == client && mods.isLoaded("activeragdoll") == client
                && !mods.isLoaded("brokenaccord_performance"), "wrong hosted mod combination");
    }

    @GameTest(template = "arena", batch = "brokenaccord.deadline", timeoutTicks = 880)
    public static void lastSecondCapture(GameTestHelper helper) {
        var level = helper.getLevel();
        hosted(level, false);
        var route = List.of(new Sector(helper.absolutePos(new BlockPos(23, 1, 9)), Direction.EAST, 6),
                            new Sector(helper.absolutePos(new BlockPos(23, 1, 26)), Direction.EAST, 6));
        helper.onEachTick(new Runnable() {
            Trial current;
            long capturedId;

            @Override public void run() {
                if (current == null) {
                    require(BrokenAccord.battle == null, "overlapping match");
                    if (capturedId != 0) {
                        var previous = BrokenAccord.lastRound(level).orElseThrow();
                        require(previous.matchId() == capturedId && previous.winner() == BattleMenu.Role.NATO,
                                "missing first result before replay");
                    }
                    BrokenAccord.battle = new Battle(level, route, 3, 30, 10);
                    current = new Trial(level, capturedId != 0, false);
                    require(current.id != capturedId, "reused match ID");
                } else if (current.getAsBoolean()) {
                    if (capturedId == 0) {
                        capturedId = current.id;
                        current = null;
                    } else {
                        BrokenAccord.LOG.info("BA_DEADLINE PASS capture={} miss={}", capturedId, current.id);
                        helper.succeed();
                    }
                }
            }
        });
    }

    /** Main starts the private demo with a viewer and calls this at tick zero, before the first order. */
    public static BooleanSupplier watch(ServerLevel level, boolean nearMiss) {
        hosted(level, true);
        return new Trial(level, nearMiss, true);
    }

    private record Score(int tick, int sector, int nato, int edc, int points, int seconds, int tickets) {}

    private static final class Trial implements BooleanSupplier, AutoCloseable, Battle.ScoreObserver {
        final ServerLevel level;
        final Battle battle;
        final Round round;
        final Sector first;
        final long id;
        final boolean miss, client;
        final String arm;
        final List<Soldier> squad = new ArrayList<>();
        final HashSet<UUID> deployed = new HashSet<>();
        int tick, samples;
        Score score;

        Trial(ServerLevel level, boolean miss, boolean client) {
            this.level = level;
            this.miss = miss;
            this.client = client;
            arm = miss ? "miss" : "capture";
            battle = BrokenAccord.battle;
            require(battle != null && battle.level == level && !battle.closed && battle.scoreObserver == null
                    && battle.players.isEmpty() && battle.watchers.size() == (client ? 1 : 0), "wrong match or viewer");
            round = battle.round;
            first = battle.front();
            var start = BrokenAccord.profileCounters(level);
            id = start.get("matchId");
            check(id > 0 && start.get("botsPerSide") == 3 && start.get("battleTick") == 0
                    && start.get("liveSoldiers") == 0 && start.get("lastAdvanceTick") == 0
                    && start.get("redeployDueTick") == 0 && start.get("rosterRestoredTick") == 0
                    && battle.weapons.available() == client && battle.weapons.ragdoll == client
                    && round.sectors == 2 && first.radius() == 6 && round.index() == 0
                    && round.progress() == 0 && round.seconds() == 10 && round.tickets() == 30
                    && round.winner() == null && round.state().equals("Deploy") && Round.HOLD == 12
                    && BrokenAccord.lastRound(level).isEmpty() && nearby().isEmpty(), "dirty opening");
            battle.scoreObserver = this;
            BrokenAccord.LOG.info("Deadline fixture match={} client={} controlled positions, AI and fire suppressed after spawn", id, client);
            BrokenAccord.LOG.info("BA_DEADLINE START arm={} match={} bots=3 tickets=30 seconds=10 sectors=2", arm, id);
        }

        void check(boolean ok, String what) {
            if (!ok) throw new IllegalStateException("Deadline " + arm + " match=" + id + " tick=" + tick
                    + " " + what + " score=" + score + " " + battle.status());
        }

        // Passive sample after Round.advance, before Battle releases either roster. Evaluate after the tick.
        @Override public void sample(int at, int sector, int nato, int edc, int alive, int pending,
                                     int due, int returns, int points) {
            samples++;
            score = new Score(at, sector, nato, edc, points, round.seconds(), round.tickets());
        }

        @Override public boolean getAsBoolean() {
            require(level.getServer().isSameThread(), "poll off server thread");
            var counts = battle.profileCounters(); // Retains tick 400 even after the public match disappears.
            tick++;
            check(tick <= 400 && counts.get("battleTick") == tick && samples == tick / 20,
                    "observed tick=" + counts.get("battleTick") + " samples=" + samples);
            boolean transferred = tick >= 200;
            int second = (tick / 20) % 10;
            int expected = tick == 400 ? (miss ? 11 : 12) : Math.max(0, second - 6) * 3;
            check(round.index() == (transferred ? 1 : 0) && round.progress() == expected
                    && round.seconds() == (tick == 400 ? 0 : 10 - second)
                    && round.tickets() == (transferred ? 35 : 30), "unexpected clock, tickets or front");
            if (tick % 20 == 0) {
                int nato = second >= 1 && second <= 6 ? 0 : 3;
                if (tick == 400 && miss) nato--;
                check(score != null && score.tick == tick && score.sector == (tick <= 200 ? 1 : 2)
                        && score.nato == nato && score.edc == 0 && score.points == (tick == 200 ? 12 : expected)
                        && score.seconds == round.seconds() && score.tickets == round.tickets(), "wrong scoring interval");
                BrokenAccord.LOG.info("BA_DEADLINE SCORE arm={} match={} tick={} sector={} nato={} edc={} points={} seconds={} tickets={}",
                        arm, id, tick, score.sector, score.nato, score.edc, score.points, score.seconds, score.tickets);
            }
            if (tick == 400) {
                finish();
                return true;
            }
            check(BrokenAccord.battle == battle && !battle.closed && round.winner() == null
                    && battle.scoreObserver == this && battle.players.isEmpty(), "ended early or changed match");
            boolean fielded = tick >= 5 && (tick < 200 || tick >= 220);
            check(counts.get("liveSoldiers") == (fielded ? 6 : 0)
                    && counts.get("lastAdvanceTick") == (transferred ? 200 : 0)
                    && counts.get("redeployDueTick") == (transferred ? 220 : 0)
                    && counts.get("rosterRestoredTick") == (tick >= 220 ? 220 : 0), "unexpected roster timing");

            if (tick == 200) {
                check(round.state().equals("Advance") && battle.front().radius() == 6
                        && !battle.front().center().equals(first.center()), "front did not change");
                released();
                BrokenAccord.LOG.info("BA_DEADLINE TRANSFER arm={} match={} tick={} sector={} points={} seconds={} tickets={} live={} due={}",
                        arm, id, tick, counts.get("sector"), round.progress(), round.seconds(), round.tickets(),
                        counts.get("liveSoldiers"), counts.get("redeployDueTick"));
            }
            if (tick == 5 || tick == 220) deploy();
            // Start scoring at seconds 7..10. Change only the final interval of the second front in replay.
            if (tick == 120 || tick == 320) {
                int lane = -2;
                for (Soldier bot : squad) if (bot.side == Side.NATO) {
                    place(bot, -2, lane);
                    lane += 2;
                }
            }
            if (miss && tick == 380) {
                var attacker = squad.stream().filter(s -> s.side == Side.NATO).findFirst().orElseThrow();
                place(attacker, -9, -2);
            }
            return false;
        }

        List<Soldier> nearby() {
            return level.getEntitiesOfClass(Soldier.class, new AABB(first.center()).inflate(28)
                    .minmax(new AABB(battle.front().center()).inflate(28)), Soldier::isAlive);
        }

        void deploy() {
            squad.addAll(nearby());
            check(squad.size() == 6 && battle.spawns == (tick == 5 ? 6 : 12), "missing or duplicate soldiers");
            int nato = 0, edc = 0;
            for (Soldier bot : squad) {
                check(bot.battle == battle && bot.rifle == client && deployed.add(bot.getUUID()),
                        "foreign, incorrectly equipped or reused soldier");
                bot.setNoAi(true);
                bot.cooldown = Integer.MAX_VALUE;
                boolean attacker = bot.side == Side.NATO;
                place(bot, attacker ? -9 : 9, 2 * (attacker ? nato++ : edc++) - 2);
            }
            check(nato == 3 && edc == 3, "wrong teams");
            if (tick == 220)
                BrokenAccord.LOG.info("BA_DEADLINE RESTORED arm={} match={} tick={} live={} spawns={}",
                        arm, id, tick, squad.size(), battle.spawns);
        }

        void place(Soldier bot, int forward, int lateral) {
            var front = battle.front();
            BlockPos column = front.center().relative(front.forward(), forward)
                    .relative(front.forward().getClockWise(), lateral);
            for (int rise = 0; rise <= 3; rise++) {
                var feet = column.above(rise);
                var floor = feet.below();
                if (level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)
                        && level.isEmptyBlock(feet) && level.isEmptyBlock(feet.above())) {
                    bot.setDeltaMovement(Vec3.ZERO);
                    bot.moveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0, 0);
                    check(bot.isAlive() && front.contains(bot) == (forward == -2), "invalid placement");
                    return;
                }
            }
            check(false, "no clear floor at " + column);
        }

        void released() {
            check(squad.size() == 6 && squad.stream().allMatch(Soldier::isRemoved)
                    && nearby().isEmpty() && battle.arrows.isEmpty(), "leaked roster or arrow");
            squad.clear();
        }

        void finish() {
            Side winner = miss ? Side.EDC : Side.NATO;
            check(battle.closed && battle.scoreObserver == null && BrokenAccord.battle == null
                    && BrokenAccord.profileCounters(level).isEmpty() && round.winner() == winner
                    && round.state().equals(miss ? "Time expired" : "All sectors taken")
                    && battle.elapsedSeconds() == 20 && battle.spawns == 12 && battle.replacements == 0
                    && battle.deaths == 0 && battle.hits == 0 && battle.contestedSeconds == 0
                    && battle.players.isEmpty() && battle.watchers.isEmpty(), "invalid natural ending");
            released();
            var result = BrokenAccord.lastRound(level).orElseThrow();
            check(result.matchId() == id && result.winner().name().equals(winner.name())
                    && result.natoDeployed() == 3 && result.edcDeployed() == 3
                    && result.remainingSoldiers() == 0 && result.remainingArrows() == 0
                    && result.arrowsFired() == 0 && result.rifleShots() == 0
                    && result.soldierFallbacks() == 0 && result.targetingFailures() == 0
                    && result.playerDeaths() == 0 && result.natoPlayerSeconds() == 0 && result.edcPlayerSeconds() == 0
                    && result.spectatorSeconds() + result.watcherSeconds() == (client ? 20 : 0), "summary " + result);
            BrokenAccord.LOG.info("BA_DEADLINE END arm={} match={} tick=400 winner={} reason={} points={} seconds={} tickets={} soldiers={} arrows={}",
                    arm, id, winner, miss ? "timeout" : "captured", round.progress(), round.seconds(), round.tickets(),
                    result.remainingSoldiers(), result.remainingArrows());
        }

        /** Abort only. Main tears down the disposable match normally. Never set a result here. */
        @Override public void close() {
            require(level.getServer().isSameThread(), "close off server thread");
            if (battle.scoreObserver == this) battle.scoreObserver = null;
            for (Soldier bot : squad) if (bot.battle == battle && bot.isAlive()) {
                bot.setNoAi(false);
                bot.cooldown = 20;
            }
            squad.clear();
        }
    }
}
