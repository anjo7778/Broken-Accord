package dev.brokenaccord.performance;

import java.util.*;
import java.util.function.*;
import net.minecraft.gametest.framework.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.*;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.gametest.*;
import static dev.brokenaccord.performance.TargetingEngine.*;

@GameTestHolder("minecraft")
@PrefixGameTestTemplate(false)
public class TargetingGameTests {
    @GameTest(template = "bastion/mobs/empty", timeoutTicks = 400)
    public static void targetingApi(GameTestHelper helper) throws ReflectiveOperationException {
        var level = helper.getLevel();
        var api = Class.forName("dev.brokenaccord.performance.TargetingApi");
        api.getMethod("submit", ServerLevel.class, UUID.class, List.class, int[].class, double.class);
        api.getMethod("drain", ServerLevel.class, UUID.class, BiPredicate.class, BiConsumer.class);
        api.getMethod("cancel", ServerLevel.class, UUID.class);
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
        var a = helper.spawn(EntityType.PIG, 0, 2, 0);
        var b = helper.spawn(EntityType.PIG, 2, 2, 0);
        var c = helper.spawn(EntityType.PIG, 4, 2, 0);
        var d = helper.spawn(EntityType.PIG, 6, 2, 0);
        for (var pig : List.of(a,b,c,d)) {
            pig.setNoAi(true);
            pig.setNoGravity(true);
        }
        int[] teams = {0,1};
        UUID good = UUID.randomUUID(), moved = UUID.randomUUID(), gone = UUID.randomUUID();
        UUID veto = UUID.randomUUID(), reset = UUID.randomUUID();
        boolean accepted = TargetingApi.submit(level, good, List.of(a,b), teams, 3);
        if (workers == 0) {
            helper.assertTrue(!accepted && TargetingApi.stats(level).isEmpty(), "Expected fallback");
            for (var pig : List.of(a,b,c,d)) pig.discard();
            helper.succeed();
            return;
        }
        helper.assertTrue(accepted, "Pool not started");
        helper.assertTrue(TargetingApi.submit(level, moved, List.of(b,c), teams, 3), "Moving pair");
        helper.assertTrue(TargetingApi.submit(level, gone, List.of(a,d), teams, 10), "Removed pair");
        helper.assertTrue(TargetingApi.submit(level, veto, List.of(a,b), teams, 3), "Veto pair");
        helper.assertTrue(TargetingApi.submit(level, reset, List.of(a,b), teams, 3), "Reset pair");
        TargetingApi.cancel(level, reset);
        c.setPos(c.getX()+20, c.getY(), c.getZ());
        d.discard();
        Arrays.fill(teams, 0);
        int[] valid = {0}, vetoed = {0};
        helper.runAfterDelay(2, new Runnable() {
            @Override public void run() {
                for (UUID id : List.of(good, moved, gone, veto, reset)) {
                    TargetingApi.drain(level, id, (source, target) -> {
                        helper.assertTrue(level.getServer().isSameThread(), "Wrong thread");
                        if (id.equals(veto)) { vetoed[0]++; return false; }
                        return true;
                    }, (source, target) -> {
                        helper.assertTrue(id.equals(good) && source != target, "Invalid target applied");
                        valid[0]++;
                    });
                }
                var stats = TargetingApi.stats(level);
                if (stats.get("pending") != 0) {
                    helper.runAfterDelay(1, this);
                    return;
                }
                helper.assertTrue(valid[0] == 2 && vetoed[0] == 2 && stats.get("completed") == 4,
                        "Validation counts incorrect " + stats);
                for (var pig : List.of(a,b,c)) pig.discard();
                var comparison = new Comparison(helper, size, rounds);
                NeoForge.EVENT_BUS.register(comparison);
                helper.runAfterDelay(1, comparison);
            }
        });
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
        private long start;
        private List<Long> measuring;
        private final List<Long> localTicks = new ArrayList<>(), workerTicks = new ArrayList<>();

        Comparison(GameTestHelper helper, int size, int rounds) {
            this.helper = helper;
            this.level = helper.getLevel();
            this.rounds = rounds;
            this.teams = new int[size];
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
                sync++;
            } else if (async < rounds) {
                measuring = workerTicks;
                if (TargetingApi.stats(level).get("pending") > 0) {
                    TargetingApi.drain(level, id, (s,t) -> true,
                            (s,t) -> actual.put(s.getUUID(),t.getUUID()));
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
                helper.succeed();
                return;
            }
            helper.runAfterDelay(1, this);
        }
    }
}
