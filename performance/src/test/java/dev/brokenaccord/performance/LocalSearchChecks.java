package dev.brokenaccord.performance;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

import static dev.brokenaccord.performance.TargetingChecks.*;
import static dev.brokenaccord.performance.TargetingEngine.*;

/** Compare every choice to the original strict roster scan, including no choice. */
final class LocalSearchChecks {
    private static final class Actor {
        final int side;
        int x, z;
        boolean live = true, visible = true;

        Actor(int side, int x, int z) {
            this.side = side;
            this.x = x;
            this.z = z;
        }

        double distance(Actor other) {
            double dx = x - other.x, dz = z - other.z;
            return dx * dx + dz * dz;
        }

        boolean enemy(Actor other) {
            return live && other.live && side != other.side && distance(other) <= 900 && other.visible;
        }
    }

    private static Actor pick(LocalSearch scratch, long pass, List<Actor> roster, Actor bot) {
        return scratch.find(pass, roster, bot, bot.side, 900, Actor::distance, Actor::enemy);
    }

    private static void stale(Runnable lookup) {
        try {
            lookup.run();
            throw new AssertionError("Accepted expired local search");
        } catch (IllegalStateException expected) {
            // No retained permission to use the old roster.
        }
    }

    private static void edges() throws InterruptedException {
        var local = new LocalSearch();
        Actor a = new Actor(0, 0, 0), b = new Actor(1, 30, 0), c = new Actor(1, -30, 0);
        Actor d = new Actor(1, 2, 0), ally = new Actor(0, 1, 0);
        var actors = List.of(a, b, c, d, ally);
        int[] sides = {0, 1, 1, 1, 0};
        long pass = local.begin(sides);
        Arrays.fill(sides, 0);
        require(pick(local, pass, actors, a) == d, "Nearest opponent");
        require(local.stats().get("distances") == 3 && local.stats().get("predicates") == 1,
                "Allied distance or redundant live checks");
        d.visible = false;
        require(pick(local, pass, actors, a) == b, "Blocked nearest, inclusive boundary and roster tie");
        b.live = false;
        require(pick(local, pass, actors, a) == c, "Death during pass");
        c.x = -31;
        require(pick(local, pass, actors, a) == null, "Movement and all remaining candidates blocked");
        d.visible = true;
        require(pick(local, pass, actors, a) == d, "Stale visibility");
        require(pick(local, pass, actors, d) == ally, "Other partition");
        var refused = new AtomicBoolean();
        Thread t = Thread.ofPlatform().start(() -> {
            stale(() -> pick(local, pass, actors, a));
            refused.set(true);
        });
        t.join();
        require(refused.get(), "Wrong-thread lookup");
        long next = local.begin(new int[]{0});
        stale(() -> pick(local, pass, actors, a));
        require(pick(local, next, List.of(a), a) == null, "Only survivor");
        require(local.begin(new int[]{1, 2}) == 0 && local.begin(new int[0]) == 0
                && local.begin(new int[MAX_SOLDIERS + 1]) == 0, "Unbounded or unsupported roster");
        stale(() -> pick(local, next, List.of(a), a));
        try (var engine = new TargetingEngine(1)) {
            var scratch = engine.localSearch();
            long first = scratch.begin(new int[]{0});
            engine.cancel(key(1));
            stale(() -> pick(scratch, first, List.of(a), a));
            long second = scratch.begin(new int[]{0});
            engine.unload("overworld");
            stale(() -> pick(scratch, second, List.of(a), a));
        }
    }

    static void run() throws InterruptedException {
        edges();
        var rng = new Random(110299);
        var scratch = new LocalSearch();
        int limit = switch (System.getenv().getOrDefault("BA_SCALE", "full")) {
            case "tiny" -> 64;
            case "small" -> 256;
            default -> MAX_SOLDIERS;
        };
        long fullDistances = 0, fullPredicates = 0, lookups = 0;
        for (int size = 16; size <= limit; size *= 2) {
            var roster = new ArrayList<Actor>(size);
            int[] sides = new int[size];
            for (int i = 0; i < size; i++) {
                sides[i] = i % 2;
                roster.add(new Actor(sides[i], rng.nextInt(48), rng.nextInt(48)));
            }
            for (int wave = 0; wave < 5; wave++) {
                // Replace a quarter of the roster, then change live membership between turns.
                for (int i = wave % 4; i < size; i += 4)
                    roster.set(i, new Actor(sides[i], rng.nextInt(48), rng.nextInt(48)));
                long token = scratch.begin(sides);
                for (int i = 0; i < size; i++) {
                    Actor bot = roster.get(i);
                    bot.live = rng.nextInt(8) != 0;
                    bot.visible = rng.nextInt(3) != 0;
                    bot.x = rng.nextInt(48);
                    if (!bot.live) continue;
                    Actor expected = null;
                    double best = Double.MAX_VALUE;
                    for (Actor target : roster) {
                        fullDistances++;
                        double distance = bot.distance(target);
                        if (distance < best) {
                            fullPredicates++;
                            if (bot.enemy(target)) {
                                expected = target;
                                best = distance;
                            }
                        }
                    }
                    require(pick(scratch, token, roster, bot) == expected, "Local fallback changed a target");
                    lookups++;
                }
            }
        }
        var stats = scratch.stats();
        require(stats.get("searches") == lookups && stats.get("rosterEntries") == fullDistances
                && stats.get("distances") * 2 == fullDistances && stats.get("predicates") < fullPredicates
                && stats.get("blockedNearest") > 0 && stats.get("resizes") <= 8, "Unexpected local work " + stats);
        System.out.printf("BA_LOCAL_ORACLE maxRoster=%d mismatches=0 fullDistances=%d fullPredicates=%d local=%s%n",
                limit, fullDistances, fullPredicates, stats);
    }
}
