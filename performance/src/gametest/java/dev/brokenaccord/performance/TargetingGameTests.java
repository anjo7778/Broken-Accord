package dev.brokenaccord.performance;

import java.util.*;
import java.util.function.*;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.*;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.gametest.*;
import static dev.brokenaccord.performance.TargetingEngine.*;

@GameTestHolder("minecraft")
@PrefixGameTestTemplate(false)
public class TargetingGameTests {
    private static void complete(GameTestHelper helper, String summary) {
        String report = System.getProperty("brokenaccord.targetingReport");
        if (report != null) {
            try {
                java.nio.file.Files.writeString(java.nio.file.Path.of(report), "BA_TARGETING PASS " + summary);
            } catch (java.io.IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        }
        helper.succeed();
    }

    // A vanilla template named "empty" need not have open edges. Inspect the
    // old path for diagnostics, then find clear space above the structure for
    // all four stationary actors. Never remove a template block to open the ray.
    private static int openLane(GameTestHelper helper) {
        var level = helper.getLevel();
        System.out.printf("BA_SIGHT_TEMPLATE start=%s midpoint=%s end=%s%n",
                level.getBlockState(helper.absolutePos(new BlockPos(0, 2, 0))),
                level.getBlockState(helper.absolutePos(new BlockPos(1, 2, 0))),
                level.getBlockState(helper.absolutePos(new BlockPos(2, 2, 0))));
        search:
        for (int y = 6; y <= 24; y++) {
            for (int x = 1; x <= 9; x++) {
                for (int z = 2; z <= 4; z++) {
                    var foot = helper.absolutePos(new BlockPos(x, y, z));
                    if (!level.getBlockState(foot).isAir() || !level.getBlockState(foot.above()).isAir())
                        continue search;
                }
            }
            return y;
        }
        throw new IllegalStateException("No clear 9 x 2 x 3 visibility lane above the template");
    }

    private static LivingEntity stationaryPig(GameTestHelper helper, int x, int y) {
        var foot = helper.absolutePos(new BlockPos(x, y, 3));
        var pig = helper.spawn(EntityType.PIG, x, y, 3);
        pig.setNoAi(true);
        pig.setNoGravity(true);
        // Use exact block centers even for a test origin millions of blocks from spawn.
        pig.setPos(foot.getX() + 0.5, foot.getY(), foot.getZ() + 0.5);
        return pig;
    }

    /** Exercise live ray tests outside both timed phases. The caller owns terrain invalidation. */
    private static Runnable checkSight(GameTestHelper helper, LivingEntity source, LivingEntity target) {
        var level = helper.getLevel();
        var from = source.position();
        var to = target.position();
        int tick = level.getServer().getTickCount();
        var memo = TargetingApi.visibilityForPass(level);
        var prepare = TargetingApi.bindLocalSearch(level, 3,
                (a, b) -> a.isAlive() && b.isAlive() && a.hasLineOfSight(b));
        helper.assertTrue(prepare != null, "Missing bound search factory");
        var local = prepare.apply(List.of(source, target), new int[]{0, 1});
        helper.assertTrue(local != null && local.apply(source, 0) == target, "Local search missed open lane");
        var reset = new VisibilityMemo(level);
        var wall = BlockPos.containing(source.getEyePosition().lerp(target.getEyePosition(), 0.5));
        var original = level.getBlockState(wall);
        boolean direct = source.hasLineOfSight(target);
        boolean cached = memo.test(source, target);
        System.out.printf("BA_SIGHT_LANE from=%s to=%s midpoint=%s state=%s direct=%s memo=%s%n",
                source.getEyePosition(), target.getEyePosition(), wall, original, direct, cached);
        helper.assertTrue(original.isAir(), "Visibility midpoint occupied by " + original);
        helper.assertTrue(direct, "Direct visibility failed in the open lane");
        helper.assertTrue(cached, "Initial memo disagreed with direct visibility");
        try {
            level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
            helper.assertTrue(level.getBlockState(wall).is(Blocks.STONE), "Control wall placement failed");
            helper.assertTrue(!source.hasLineOfSight(target), "Visibility control wall did not block the ray");
            helper.assertTrue(local.apply(source, 0) == null, "Local search ignored new obstruction");
            helper.assertTrue(!memo.test(source, target) && !reset.test(source, target),
                    "A positive visibility decision was cached");
        } finally {
            level.setBlockAndUpdate(wall, original);
        }
        helper.assertTrue(level.getBlockState(wall).equals(original), "Control wall restoration failed");
        helper.assertTrue(local.apply(source, 0) == target, "Local search reused stale obstruction");
        var counts = TargetingApi.localStats(level);
        helper.assertTrue(counts.get("searches") >= 3 && counts.get("blockedNearest") > 0
                        && counts.get("boundPasses") == 1 && counts.get("boundSearches") == 3,
                "Missing observed local search work");
        System.out.println("BA_LOCAL_SIGHT open=true blocked=true restored=true " + counts);
        // Deliberately keep one old memo across an edit to prove it cached a rejection.
        helper.assertTrue(source.hasLineOfSight(target) && !memo.test(source, target),
                "Missing negative visibility entry");
        helper.assertTrue(memo.test(target, source), "Reverse direction shared a rejection");
        helper.assertTrue(TargetingApi.visibilityForPass(level).test(source, target), "Fresh pass inherited a rejection");
        reset.invalidate();
        helper.assertTrue(reset.test(source, target), "Explicit terrain invalidation failed");
        try {
            target.setPos(to.x, to.y + 0.125, to.z);
            helper.assertTrue(memo.test(source, target), "Moved target reused a rejection");
            target.setPos(to.x, to.y, to.z);
            source.setPos(from.x, from.y + 0.125, from.z);
            helper.assertTrue(memo.test(source, target), "Moved seeker reused a rejection");
        } finally {
            target.setPos(to.x, to.y, to.z);
            source.setPos(from.x, from.y, from.z);
        }
        helper.assertTrue(!memo.test(source, target), "Original pair lost its same-tick rejection");
        return () -> {
            helper.assertTrue(level.getServer().getTickCount() != tick
                    && source.position().equals(from) && target.position().equals(to),
                    "Expected the same stationary pair in a later tick");
            helper.assertTrue(memo.test(source, target), "A negative visibility entry survived its tick");
            System.out.println("BA_VISIBILITY PASS positiveLive=true negativeCached=true directed=true"
                    + " moved=true invalidated=true expired=true");
        };
    }

    @GameTest(template = "bastion/mobs/empty", timeoutTicks = 400)
    public static void targetingApi(GameTestHelper helper) throws ReflectiveOperationException {
        var level = helper.getLevel();
        var api = Class.forName("dev.brokenaccord.performance.TargetingApi");
        api.getMethod("submit", ServerLevel.class, UUID.class, List.class, int[].class, double.class);
        api.getMethod("drain", ServerLevel.class, UUID.class, BiPredicate.class, BiConsumer.class);
        api.getMethod("cancel", ServerLevel.class, UUID.class);
        api.getMethod("visibilityForPass", ServerLevel.class);
        String scale = System.getenv().getOrDefault("BA_SCALE", "small");
        int size = switch (scale) {
            case "tiny" -> 8;
            case "small" -> 32;
            case "full" -> 160;
            default -> throw new IllegalArgumentException("Unknown BA_SCALE");
        };
        int rounds = size == 8 ? 3 : size == 32 ? 8 : 20;
        int workers = Integer.getInteger("brokenaccord.workers", 2);
        System.out.printf("BA_SCALE=%s live_roster=%d rounds_per_mode=%d workers=%d%n",
                scale, size, rounds, workers);
        int laneY = openLane(helper);
        var a = stationaryPig(helper, 2, laneY);
        var b = stationaryPig(helper, 4, laneY);
        var c = stationaryPig(helper, 9, laneY);
        var d = stationaryPig(helper, 7, laneY);
        int[] teams = {0,1};
        int[] groupTeams = {0,1,1,0};
        UUID good = UUID.randomUUID(), moved = UUID.randomUUID(), distant = UUID.randomUUID();
        UUID veto = UUID.randomUUID(), reset = UUID.randomUUID();
        // In ranked mode d has two candidates (c then b). Its removal must count
        // once as a missing seeker, and once as c's only target. b and a still match.
        boolean routeTrial = "true".equals(System.getenv("BA_ROUTE_CHECK"));
        if (routeTrial && workers < 2) {
            var graph = new SquadRoutes(9, 1, new double[]{0, 1}, new double[]{0, 0},
                    new int[2], new int[][]{{1}, {}});
            helper.assertTrue(!graph.submit(level, good, Map.of(a.getUUID(), 0)), "Missing spare lane");
            System.out.println("BA_SQUAD_ROUTE fallback=true workers=" + workers);
        }
        boolean accepted = TargetingApi.submit(level, good, List.of(d,c,b,a), groupTeams, 4);
        if (workers == 0) {
            helper.assertTrue(!accepted && TargetingApi.stats(level).isEmpty(), "Expected fallback");
            helper.assertTrue(TargetingApi.localSearch(level, List.of(a, b), teams, 3,
                    (x, y) -> true) == null && TargetingApi.bindLocalSearch(level, 3, (x, y) -> true) == null
                    && TargetingApi.localStats(level).isEmpty(), "Local branch with no engine");
            for (var pig : List.of(a,b,c,d)) pig.discard();
            complete(helper, "mode=disabled workers=0");
            return;
        }
        helper.assertTrue(accepted, "Pool not started");
        Runnable checkLaterTick = checkSight(helper, a, b);
        helper.assertTrue(TargetingApi.submit(level, moved, List.of(b,c), teams, 6), "Moving pair");
        helper.assertTrue(TargetingApi.submit(level, distant, List.of(a,c), teams, 3), "Empty shortlist");
        helper.assertTrue(TargetingApi.submit(level, veto, List.of(a,b), teams, 3), "Veto pair");
        helper.assertTrue(TargetingApi.submit(level, reset, List.of(a,b), teams, 3), "Reset pair");
        TargetingApi.cancel(level, reset);
        c.setPos(c.getX()+20, c.getY(), c.getZ());
        d.discard();
        Arrays.fill(teams, 0);
        Arrays.fill(groupTeams, 0);
        int[] valid = {0}, vetoed = {0};
        // Register one tick driver. Rescheduling the same Runnable while its delayed
        // entry is being consumed can lose its next invocation.
        helper.onEachTick(new Runnable() {
            private Comparison comparison;
            private int ticks;
            private RouteCheck route;

            @Override public void run() {
                if (++ticks < 3) return;
                if (comparison != null) {
                    comparison.run();
                    return;
                }
                for (UUID id : List.of(good, moved, distant, veto, reset)) {
                    TargetingApi.drain(level, id, (source, target) -> {
                        helper.assertTrue(level.getServer().isSameThread(), "Wrong thread");
                        if (id.equals(veto)) { vetoed[0]++; return false; }
                        return true;
                    }, (source, target) -> {
                        helper.assertTrue(id.equals(good) && ((source == a && target == b)
                                || (source == b && target == a)), "Invalid target applied");
                        valid[0]++;
                    });
                }
                var stats = TargetingApi.stats(level);
                if (stats.get("pending") != 0) return;
                helper.assertTrue(valid[0] == 2 && vetoed[0] == 2 && stats.get("completed") == 4
                                && stats.get("applied") == 2 && stats.get("invalidated") == 6
                                && stats.get("invalidSeeker") == 1 && stats.get("invalidTarget") == 1
                                && stats.get("outsideRange") == 2 && stats.get("predicateVeto") == 2
                                && stats.get("alternateApplied") == 0,
                        "Validation counts incorrect " + stats);
                if (route == null) {
                    checkLaterTick.run();
                    if (routeTrial && workers >= 2) route = new RouteCheck(helper, a, b);
                }
                if (route != null && !route.observe()) return;
                for (var pig : List.of(a,b,c)) pig.discard();
                System.out.println("BA_VALIDATION passed " + stats);
                comparison = new Comparison(helper, size, rounds);
                NeoForge.EVENT_BUS.register(comparison);
            }
        });
    }

    // Internal API check only. Main owns real walking and live clearance.
    private static final class RouteCheck {
        private final GameTestHelper helper;
        private final LivingEntity first, second;
        private final SquadRoutes routes, control;
        private final UUID match = UUID.randomUUID();
        private final Map<UUID, Integer> expected;
        private boolean submitted;
        private int waited;

        RouteCheck(GameTestHelper helper, LivingEntity first, LivingEntity second) {
            this.helper = helper;
            this.first = first;
            this.second = second;
            double x = first.getX(), z = first.getZ();
            double[] xs = {x, x + 1, second.getX(), x + 3};
            double[] zs = {z, z, second.getZ(), z};
            int[][] links = {{1}, {2}, {3}, {}};
            routes = new SquadRoutes(9, 3, xs, zs, new int[4], links);
            control = new SquadRoutes(9, 3, xs, zs, new int[4], links);
            links[0][0] = 3;
            xs[0] = Double.NaN;
            expected = Map.of(first.getUUID(), 1, second.getUUID(), 3);
        }

        boolean observe() {
            var level = helper.getLevel();
            helper.assertTrue(++waited <= 140, "Route trial timed out under load");
            helper.assertTrue(level.getEntity(first.getUUID()) == first && first.isAlive()
                    && level.getEntity(second.getUUID()) == second && second.isAlive(), "Lost route actors");
            var current = new HashMap<>(Map.of(first.getUUID(), 0, second.getUUID(), 2));
            if (!submitted) {
                submitted = routes.submit(level, match, current);
                current.clear();
                return false;
            }
            var result = routes.poll(level, match, current);
            if (result.isEmpty()) return false;
            helper.assertTrue(result.get().equals(expected) && control.reference(current).equals(expected),
                    "Shared route changed or disagrees with control");
            helper.assertTrue(routes.poll(level, match, current).isEmpty(), "Route replay");
            TargetingApi.cancel(level, match);
            System.out.println("BA_SQUAD_ROUTE PASS actors=2 steps=2 replay=false");
            return true;
        }
    }

    /** Record server pre/post time separately from the synthetic benchmark. */
    public static final class Comparison implements Runnable {
        private final GameTestHelper helper;
        private final ServerLevel level;
        private final UUID id = UUID.randomUUID();
        private final List<LivingEntity> roster = new ArrayList<>();
        private final int[] teams;
        private final Map<UUID,UUID> expected = new HashMap<>();
        private final Map<UUID,UUID> actual = new HashMap<>();
        private final int rounds;
        private int sync, async, peakQueued, peakPending;
        private final int candidates;
        private UUID blockedTarget;
        private int vetoes;
        private long start;
        private List<Long> measuring;
        private final List<Long> localTicks = new ArrayList<>(), workerTicks = new ArrayList<>();

        Comparison(GameTestHelper helper, int size, int rounds) {
            this.helper = helper;
            this.level = helper.getLevel();
            this.rounds = rounds;
            this.teams = new int[size];
            var settings = TargetingApi.stats(level);
            this.candidates = settings.get("candidates").intValue();
            helper.assertTrue(candidates == Integer.getInteger("brokenaccord.candidates", 1)
                    && settings.get("grid") == (Boolean.getBoolean("brokenaccord.grid") ? 1L : 0L)
                    && settings.get("adaptive") == (Boolean.getBoolean("brokenaccord.adaptive") ? 1L : 0L),
                    "Requested and active targeting settings differ");
            for (int i = 0; i < size; i++) {
                var entity = helper.spawn(EntityType.ARMOR_STAND, i % 10, 3, i / 10);
                entity.setNoGravity(true);
                roster.add(entity);
                teams[i] = i % 2;
            }
        }

        @SubscribeEvent public void pre(ServerTickEvent.Pre event) {
            if (event.getServer() == level.getServer()) start = System.nanoTime();
        }

        @SubscribeEvent public void post(ServerTickEvent.Post event) {
            if (event.getServer() == level.getServer() && measuring != null && start != 0)
                measuring.add(System.nanoTime() - start);
        }

        private long p95(List<Long> times) {
            times.sort(Long::compare);
            return times.get((int)Math.ceil(times.size() * .95)-1) / 1000;
        }

        @Override public void run() {
            if (sync < rounds) {
                measuring = localTicks;
                var input = new ArrayList<Soldier>();
                for (var e : roster) input.add(new Soldier(e.getUUID(), e.getId(), teams[input.size()],
                        e.getX(), e.getY(), e.getZ()));
                expected.clear();
                for (var d : search(input, 0, input.size(), 900))
                    expected.put(d.seeker().id(), d.target().id());
                helper.assertTrue(expected.size() == roster.size(), "Incomplete synchronous result");
                if (candidates > 1) {
                    // Force one live veto for the first seeker. Rank the replacement independently.
                    var first = input.getFirst();
                    blockedTarget = expected.get(first.id());
                    var second = input.stream().filter(t -> t.team() != first.team())
                            .filter(t -> !t.id().equals(blockedTarget) && first.distanceSquared(t) <= 900)
                            .min(Comparator.comparingDouble(first::distanceSquared).thenComparing(Soldier::id))
                            .orElseThrow();
                    expected.put(first.id(), second.id());
                }
                sync++;
                if (sync == rounds) System.out.println("BA_SYNC rounds=" + sync);
            } else if (async < rounds) {
                measuring = workerTicks;
                if (TargetingApi.stats(level).get("pending") > 0) {
                    TargetingApi.drain(level, id, (s,t) -> {
                        if (s == roster.getFirst() && t.getUUID().equals(blockedTarget)) {
                            vetoes++;
                            return false;
                        }
                        return true;
                    }, (s,t) -> helper.assertTrue(actual.put(s.getUUID(),t.getUUID()) == null,
                            "More than one target applied to the same seeker"));
                    if (TargetingApi.stats(level).get("pending") == 0) {
                        helper.assertTrue(expected.equals(actual), "Live worker mismatch");
                        actual.clear();
                        async++;
                    }
                }
                var stats = TargetingApi.stats(level);
                helper.assertTrue(stats.get("failed") == 0 && stats.get("expired") == 0, "Lost work " + stats);
                if (async < rounds && stats.get("pending") == 0) {
                    helper.assertTrue(TargetingApi.submit(level,id,roster,teams,30), "Admission rejected");
                    var submitted = TargetingApi.stats(level);
                    peakQueued = Math.max(peakQueued, submitted.get("queued").intValue());
                    peakPending = Math.max(peakPending, submitted.get("pending").intValue());
                }
            } else {
                NeoForge.EVENT_BUS.unregister(this);
                for (var e : roster) e.discard();
                System.out.printf("live sync_ticks=%d async_ticks=%d sync_p95_us=%d async_p95_us=%d " +
                        "sampled_max_pending=%d sampled_max_queued=%d mismatches=0 stats=%s%n",
                        localTicks.size(), workerTicks.size(), p95(localTicks), p95(workerTicks),
                        peakPending, peakQueued, TargetingApi.stats(level));
                var stats = TargetingApi.stats(level);
                helper.assertTrue(stats.get("applied") == 2L + (long) rounds * roster.size()
                        && vetoes == (candidates > 1 ? rounds : 0)
                        && stats.get("invalidated") == 6L + vetoes && stats.get("pending") == 0
                        && stats.get("predicateVeto") == 2L + vetoes && stats.get("alternateApplied") == vetoes
                        && stats.get("completed") == 4L + rounds, "Unexpected final counters " + stats);
                complete(helper, "mode=active roster=" + roster.size() + " rounds=" + rounds
                        + " applied=" + stats.get("applied") + " mismatches=0 candidates=" + candidates
                        + " vetoes=" + vetoes + " grid=" + stats.get("grid") + " adaptive=" + stats.get("adaptive"));
            }
        }
    }
}
