package dev.brokenaccord.performance;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import static dev.brokenaccord.performance.TargetingEngine.*;
import static dev.brokenaccord.performance.TargetingChecks.*;

final class ScaleChecks {
    static void run() {
        denseNeighborhood();
        prunedNeighborhoods();
        indexed();
        planning();
        sharedRoutes();
        positionRanking();
        passCadence();
        regions();
        visuals();
        visualCadence();
        System.out.println("PASS indexed ranking, pressure, tactical paths, regional ownership and cosmetic budgets");
    }

    private static void denseNeighborhood() {
        // Radius 32 uses cells of width 64. Touch all four cells across the origin.
        var compact = List.of(soldier(0, 0, 0, 0, 0), soldier(1, 1, 32, 0, 0),
                soldier(2, 1, -32, 0, 0), soldier(3, 1, 0, 0, -32),
                soldier(4, 1, -1, 33, -1), soldier(5, 0, -64, 0, -64));
        var single = new TargetSearch(compact, 32, true, 1);
        require(single.singleNeighborhood(), "Adjacent negative cells should bypass the index");
        require(single.slice(0, compact.size()).equals(search(compact, 0, compact.size(), 1024)),
                "Compact roster nearest mismatch");
        var ranked = new TargetSearch(compact, 32, true, 3);
        var nearest = ranked.slice(0, 1).stream().map(Decision::target).toList();
        require(nearest.equals(compact.subList(1, 4)), "Boundary tie or height mismatch");
        for (var outside : List.of(soldier(6, 0, 64, 0, 0), soldier(6, 0, 0, 0, 64))) {
            var expanded = new ArrayList<>(compact);
            expanded.add(outside);
            var roster = List.copyOf(expanded);
            var indexed = new TargetSearch(roster, 32, true, 1);
            require(!indexed.singleNeighborhood(), "Third occupied axis cell must retain pruning");
            require(indexed.slice(0, roster.size()).equals(search(roster, 0, roster.size(), 1024)),
                    "Expanded roster nearest mismatch");
        }
    }

    private static List<Decision> oracle(List<Soldier> input, double radius, int count) {
        double limit = radius * radius;
        var expected = new ArrayList<Decision>();
        for (var source : input) {
            input.stream().filter(s -> s.team() != source.team() && source.distanceSquared(s) <= limit)
                    .sorted(Comparator.comparingDouble(source::distanceSquared).thenComparing(Soldier::id))
                    .limit(count).forEach(s -> expected.add(new Decision(source, s, limit)));
        }
        return expected;
    }

    private static void prunedNeighborhoods() {
        // Three home candidates at distance five. A fourth on the diagonal boundary
        // wins all UUID ties. A strict-less-than filter would lose it for every k.
        for (int origin : new int[] {-29_999_936, 0, 64, 29_999_936}) {
            int distant = origin < 0 ? origin + 192 : origin - 192;
            var input = List.of(soldier(0, 0, origin - 3, 0, origin - 4),
                    soldier(5, 1, origin - 8, 0, origin - 4),
                    soldier(4, 1, origin - 3, 0, origin - 9),
                    soldier(3, 2, origin - 3, 5, origin - 4),
                    soldier(1, 1, origin, 0, origin),
                    soldier(2, 0, distant, 0, distant));
            compareGrid(input, 32);
        }
        // Exercise exact boundaries and both adjacent floating-point values on each
        // side of zero. Include incomplete shortlists, height and friendly exclusions.
        for (double radius : new double[] {0.5, 1, 7.75, 16, Math.nextDown(32.0), 32, 52, 256}) {
            var input = new ArrayList<Soldier>();
            for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
                double a = x * radius, b = z * radius;
                input.add(soldier(input.size(), 0, a, 0, b));
                input.add(soldier(input.size(), 1, Math.nextDown(a), 0, Math.nextUp(b)));
                input.add(soldier(input.size(), 2, Math.nextUp(a), radius * .5, Math.nextDown(b)));
            }
            input.add(soldier(input.size(), 0, -4096, 0, 4096));
            Collections.shuffle(input, new Random(125));
            compareGrid(List.copyOf(input), radius);
        }
        System.out.println("PASS grid pruning against sorted oracle, 12 layouts and 1/2/3 candidates");
    }

    private static void compareGrid(List<Soldier> input, double radius) {
        for (int count = 1; count <= 3; count++) {
            var index = new TargetSearch(input, radius, true, count);
            require(!index.singleNeighborhood(), "Pruning fixture bypassed the grid");
            require(index.slice(0, input.size()).equals(oracle(input, radius, count)),
                    "Grid pruning mismatch at radius " + radius + " count " + count);
        }
    }

    private static void indexed() {
        var policy = new PerformancePolicy(4, true, true, 3, 164);
        require(policy.parts(300, 3, false) == 1 && policy.parts(300, 0, false) == 4
                && policy.parts(300, 0, true) == 1, "Adaptive split");
        try (var engine = new TargetingEngine(policy)) {
            for (int seed = 0; seed < 6; seed++) {
                var input = roster(257, seed);
                input.replaceAll(s -> new Soldier(s.id(), s.entityId(), s.team(),
                        (s.x() - 50) * 3, s.y(), (s.z() - 50) * 3));
                input.set(0, soldier(0, 0, -32, 0, 0));
                input.set(1, soldier(1, 1, -64, 0, 0));
                input.set(3, soldier(3, 1, 0, 0, 0));
                var expected = oracle(input, 32, 3);
                if (seed == 0) engine.observeTick(50_000_000);
                for (int i = 0; i < (seed == 1 ? 40 : 0); i++) engine.observeTick(20_000_000);
                long tasks = engine.stats().submittedTasks();
                require(engine.submit(key(0), seed, input, 32), "Grid submit");
                require(await(engine, key(0), seed).equals(expected), "Ranked spatial mismatch");
                // A completed Future can precede the executor releasing its lane. Do not
                // rely on a particular active-thread count for subsequent admissions.
                long submitted = engine.stats().submittedTasks() - tasks;
                require(submitted >= 1 && submitted <= (seed == 0 ? 1 : 4), "Pressure bound");
            }
        }
    }

    private static void sharedRoutes() {
        // Independent all-pairs oracle on directed graphs. Integer lengths and
        // integer exposure penalties keep the equality checks exact.
        var random = new Random(19783);
        for (int run = 0; run < 12; run++) {
            int n = 16;
            var actors = new ArrayList<UUID>();
            var origins = new ArrayList<Integer>();
            var nodes = new ArrayList<TacticalPlan.Node>();
            for (int i = 0; i < n; i++) {
                actors.add(key(i).match());
                origins.add(i);
                var links = new ArrayList<Integer>();
                for (int j = 0; j < n && links.size() < 8; j++)
                    if (i != j && random.nextInt(5) == 0) links.add(j);
                nodes.add(new TacticalPlan.Node(i, i, 0, 0, random.nextInt(11) * 10, links));
                links.clear();
            }
            var distance = new double[n][n];
            for (int i = 0; i < n; i++) {
                Arrays.fill(distance[i], Double.POSITIVE_INFINITY);
                distance[i][i] = 0;
                for (int j : nodes.get(i).links())
                    distance[i][j] = Math.abs(i - j) + nodes.get(j).exposure() / 10;
            }
            for (int via = 0; via < n; via++) for (int i = 0; i < n; i++) for (int j = 0; j < n; j++)
                distance[i][j] = Math.min(distance[i][j], distance[i][via] + distance[via][j]);
            var graph = TacticalPlan.freeze(nodes);
            nodes.clear();
            for (int goal : new int[]{0, 15, 15, 6, 0}) {
                var expected = new HashMap<UUID,TacticalPlan.Step>();
                for (int i = 0; i < n; i++) {
                    if (i == goal || !Double.isFinite(distance[i][goal])) continue;
                    int best = n;
                    for (int j : graph.get(i).links()) {
                        double cost = Math.abs(i - j) + graph.get(j).exposure() / 10 + distance[j][goal];
                        if (cost == distance[i][goal]) best = Math.min(best, j);
                    }
                    require(best < n, "No shortest edge in reference");
                    expected.put(actors.get(i), new TacticalPlan.Step(i, best));
                }
                var input = new TacticalPlan.Input(77, 0, goal, graph, actors, origins);
                var result = TacticalPlan.compute(input);
                require(input.nodes() == graph && result.steps().equals(expected), "Directed field mismatch");
            }
        }

        var graph = List.of(new TacticalPlan.Node(0, 0, 0, 0, 0, List.of(2, 1)),
                new TacticalPlan.Node(1, 1, 1, 0, 0, List.of(3)),
                new TacticalPlan.Node(2, 1, -1, 0, 0, List.of(3)),
                new TacticalPlan.Node(3, 2, 0, 0, 0, List.of()),
                new TacticalPlan.Node(4, 4, 0, 0, 0, List.of()));
        var a = key(101).match();
        var b = key(102).match();
        var c = key(103).match();
        var starts = new ArrayList<>(List.of(0, 1, 4));
        var input = new TacticalPlan.Input(15, 0, 3, graph, List.of(a, b, c), starts);
        starts.clear();
        try (var engine = new TargetingEngine(2)) {
            require(engine.plan(key(1), 1, input), "No route admission");
            require(engine.submit(key(1), 1, roster(16, 5), 32), "Urgent targeting admission");
            require(await(engine, key(1), 2).equals(search(roster(16, 5), 0, 16, 1024)), "Lost targeting");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!engine.planReady(key(1))) {
                require(System.nanoTime() < deadline, "No route completion");
                LockSupport.parkNanos(50_000);
            }
            var advice = engine.takePlan(key(1), 2, 15).orElseThrow();
            require(TacticalPlan.currentSteps(advice, Map.of(a, 0, b, 1, c, 4)).equals(Map.of(a, 1, b, 3)),
                    "Tie order, member step or unreachable cell");
            require(TacticalPlan.currentSteps(advice, Map.of(a, 2, key(104).match(), 1)).isEmpty(),
                    "Stale position or replacement accepted");
            require(engine.takePlan(key(1), 2, 15).isEmpty(), "Route replay");
        }
        System.out.println("PASS shared route fields, directed oracle, movement, replacement and targeting");
    }

    private static void planning() {
        var nodes = List.of(
                new TacticalPlan.Node(0,0,0,0,0,List.of(1,2)),
                new TacticalPlan.Node(1,1,0,0,100,List.of(3)),
                new TacticalPlan.Node(2,1,1,90,0,List.of(3)),
                new TacticalPlan.Node(3,2,0,0,0,List.of()));
        var squad = List.of(key(1).match(),key(2).match());
        var input = new TacticalPlan.Input(7,0,3,nodes,squad);
        var advice = TacticalPlan.compute(input);
        require(advice.route().equals(List.of(0,2,3)) && new HashSet<>(advice.positions().values()).size() == 2,
                "Route and distinct positions");
        require(TacticalPlan.compute(new TacticalPlan.Input(7,3,0,nodes,squad)).route().isEmpty(),
                "Unreachable route");
        try (var engine = new TargetingEngine(1)) {
            require(!engine.plan(key(1),0,input), "Advice must leave a lane for targeting");
        }
        try (var engine = new TargetingEngine(2)) {
            engine.observeTick(46_000_000);
            for (int i = 0; i < 39; i++) engine.observeTick(10_000_000);
            require(!engine.plan(key(1),0,input), "Pressure cleared early");
            engine.observeTick(10_000_000);
            require(engine.plan(key(1),0,input), "Idle planner after recovery");
            require(!engine.plan(key(2),0,input), "Background bound");
            var elsewhere = new Key("other", key(1).match());
            require(engine.takePlan(elsewhere,1,7).isEmpty(), "Cross-level advice");
            engine.unload("other");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            Optional<TacticalPlan.Advice> result;
            while ((result = engine.takePlan(key(1), 1, 7)).isEmpty()) {
                require(System.nanoTime() < deadline, "Planner deadline");
                LockSupport.parkNanos(50_000);
            }
            require(result.get().equals(advice) && !engine.plan(key(1), 1, input), "Plan throttle");
            engine.observeTick(50_000_000);
            require(!engine.plan(key(1), 11, input), "Tick pressure");
        }
        // Wait for the owning pool to finish the request before invalidating. This
        // makes each case cover a retained result, even on heavily contended runners.
        for (String cause : List.of("revision", "expiry", "reset", "level", "pressure")) {
            try (var engine = new TargetingEngine(2)) {
                require(engine.plan(key(1), 5, input), "Submit for " + cause);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!engine.planReady(key(1))) {
                    require(System.nanoTime() < deadline, "Planning deadline " + cause);
                    LockSupport.parkNanos(50_000);
                }
                int tick = 6;
                switch (cause) {
                    case "revision" -> require(engine.takePlan(key(1),tick,8).isEmpty(), "Stale terrain");
                    case "expiry" -> tick = 5 + MAX_AGE + 1;
                    case "reset" -> engine.cancel(key(1));
                    case "level" -> engine.unload("overworld");
                    case "pressure" -> engine.observeTick(50_000_000);
                }
                require(engine.takePlan(key(1),tick,7).isEmpty(), "Advice replay after " + cause);
            }
        }
    }

    private static void positionRanking() {
        var members = new ArrayList<UUID>();
        for (int i = 0; i < 16; i++) members.add(key(16 - i).match());
        // Directed trees give each node exactly one path, so the reference can
        // compute travel costs without using the planner's shortest-path search.
        for (boolean ties : List.of(false, true)) {
            var random = new Random(9713);
            var nodes = new ArrayList<TacticalPlan.Node>();
            var cost = new double[256];
            for (int id = 0; id < cost.length; id++) {
                var links = new ArrayList<Integer>();
                for (int child = 2 * id + 1; child <= 2 * id + 2 && child < cost.length; child++)
                    links.add(child);
                var node = ties ? new TacticalPlan.Node(id, 0, 0, 0, 0, links)
                        : new TacticalPlan.Node(id, random.nextInt(100), random.nextInt(100),
                                random.nextInt(101), random.nextInt(101), links);
                nodes.add(node);
                if (id == 0) continue;
                var parent = nodes.get((id - 1) / 2);
                cost[id] = cost[parent.id()] + Math.max(1, Math.hypot(parent.x() - node.x(),
                        parent.z() - node.z())) + node.exposure() * .1;
            }
            var goal = nodes.get(255);
            var sorted = nodes.stream().sorted(Comparator.comparingDouble((TacticalPlan.Node n) ->
                    Math.hypot(n.x() - goal.x(), n.z() - goal.z()) + cost[n.id()] * .25
                            + n.exposure() * .2 - n.cover() * .15).thenComparingInt(TacticalPlan.Node::id)).toList();
            for (int count = 1; count <= members.size(); count++) {
                var input = new TacticalPlan.Input(1, 0, goal.id(), nodes, members.subList(0, count));
                var positions = TacticalPlan.compute(input).positions();
                require(positions.size() == count, "Missing ranked position");
                for (int i = 0; i < count; i++)
                    require(Objects.equals(positions.get(members.get(i)), sorted.get(i).id()),
                            "Position differs from full sort at rank " + i + " for " + count + " members");
            }
        }
        var sparse = List.of(new TacticalPlan.Node(0, 0, 0, 0, 0, List.of(2)),
                new TacticalPlan.Node(1, 1, 0, 100, 0, List.of()),
                new TacticalPlan.Node(2, 1, 0, 0, 0, List.of()));
        var few = TacticalPlan.compute(new TacticalPlan.Input(2, 0, 2, sparse, members));
        require(few.positions().equals(Map.of(members.get(0), 2, members.get(1), 0)),
                "Unreachable cover or duplicate slot assigned to a partial squad");
        System.out.println("PASS tactical positions against full sort for 1-16 members and 256 nodes");
    }

    private static void passCadence() {
        // Use both a regular battle clock and a nonzero phase crossing the int range.
        for (long origin : new long[] {0L, Integer.MAX_VALUE - 2L}) {
            for (int step : new int[] {1, 5}) {
                for (int period : new int[] {5, 20, 200}) {
                    var detail = period == 5 ? RegionalFront.Detail.LOCAL
                            : period == 20 ? RegionalFront.Detail.SQUAD : RegionalFront.Detail.REGION;
                    // Include negative UUID hashes and phases skipped by tick % period on a five-tick pass.
                    for (int id = -201; id <= 201; id++) {
                        UUID squad = new UUID(0, Integer.toUnsignedLong(id));
                        int count = 0;
                        for (long tick = origin; tick < origin + period; tick += step) {
                            if (RegionalFront.dueOnPass(squad, tick, step, detail, false)) count++;
                            if (origin == 0 && step == 1)
                                require(RegionalFront.due(squad, (int) tick, detail, false)
                                        == (tick == Math.floorMod(squad.hashCode(), period)), "Legacy phase");
                        }
                        require(count == 1, "Squad phase skipped or repeated");
                        require(RegionalFront.dueOnPass(squad, origin, step, detail, true), "Urgent advice");
                    }
                }
                for (int size : new int[] {8, 16, 32}) {
                    int[] visits = new int[2 * size];
                    for (long tick = origin; tick < origin + 10; tick += step) {
                        int work = 0;
                        for (int side = 0; side < 2; side++) {
                            for (int slot = 0; slot < size; slot++) {
                                if (!RegionalFront.slotDue(side, slot, tick, step, 10)) continue;
                                visits[side * size + slot]++;
                                work++;
                            }
                        }
                        require(work <= (2 * size * step + 9) / 10, "Refreshes bunched on one pass");
                    }
                    for (int count : visits) require(count == 1, "Slot phase skipped or repeated");
                }
            }
        }
        try {
            RegionalFront.slotDue(0, 0, 5, 3, 10);
            throw new AssertionError("Accepted an unreachable refresh period");
        } catch (IllegalArgumentException expected) {
            // A caller must choose an exact period instead of silently stretching it.
        }
        System.out.println("PASS staggered squad and slot advice on one- and five-tick passes");
    }

    private static void regions() {
        var ledger = new RegionalFront();
        var region = new RegionalFront.Region(1_000_000_000L,-1_000_000_000L);
        UUID squad = key(77).match(), objective = key(99).match();
        var members = List.of(key(1).match(), key(2).match(), key(3).match());
        var start = ledger.register(squad, region, objective, members, 10);
        var next = new RegionalFront.Region(-1_000_000_000L, 40);
        require(ledger.march(start, next, 2).isPresent(), "March");
        require(ledger.advance(1, 2) == 1 && ledger.localMembers(squad).isEmpty(), "Remote tick");
        require(ledger.change(start, RegionalFront.Detail.LOCAL, region, objective, Set.of(), 0).isEmpty(),
                "Replay accepted");
        var local = ledger.change(ledger.state(squad), RegionalFront.Detail.LOCAL,
                region, objective, Set.of(), 0).orElseThrow();
        require(ledger.advance(1,2) == 0 && ledger.localMembers(squad).equals(members), "Double simulation");
        var far = ledger.change(local, RegionalFront.Detail.SQUAD, region, objective, Set.of(members.get(0)), 3)
                .orElseThrow();
        require(ledger.change(far, RegionalFront.Detail.REGION, region, objective, Set.of(members.get(0)), 1)
                .isEmpty(), "Double loss");
        var restored = ledger.change(far, RegionalFront.Detail.LOCAL, region, objective, Set.of(),0).orElseThrow();
        require(restored.losses() == 1 && restored.surviving() == 2 && restored.supplies() == 5
                && restored.objective().equals(objective) && ledger.localMembers(squad).equals(members.subList(1,3)),
                "Force conservation");
        require(restored.travelSteps() == 1, "Travel changed while local");
        ledger.change(restored, RegionalFront.Detail.REGION, region, objective, Set.of(), 0).orElseThrow();
        ledger.advance(1,6);
        require(ledger.state(squad).travelSteps() == 1 && ledger.state(squad).supplies() == 5, "No supply");
        ledger.advance(1,1);
        require(ledger.state(squad).region().equals(next) && ledger.state(squad).supplies() == 4, "Arrival");
        require(RegionalFront.detail(900, true, RegionalFront.Detail.REGION) == RegionalFront.Detail.LOCAL,
                "Relevance override");
        for (int i = 100; i < 200; i++)
            ledger.register(key(i).match(), region, objective, List.of(key(i + 500).match()), 10);
        require(ledger.advance(32,1) <= 32, "Bounded regional work");
    }

    private static void visuals() {
        var budget = new CosmeticBudget(164, 8, 32);
        for (int i = 1; i <= 9; i++) budget.beginFrame(i * 12_000_000L);
        require(budget.animationInterval(100,false,true) == 1 && budget.animationInterval(100,false,false) == 0,
                "Preserve important layers");
        require(!budget.admit(CosmeticBudget.Effect.DEBRIS, 1, false), "Frustum");
        for (int i = 0; i < 4; i++) require(budget.admit(CosmeticBudget.Effect.RAGDOLL, 10, true), "Budget");
        require(!budget.admit(CosmeticBudget.Effect.RAGDOLL, 10, true), "Pressure cap");
    }

    private static void visualCadence() {
        for (int hz : new int[] {60, 164}) {
            var budget = new CosmeticBudget(hz, 8, 32);
            long now = 0;
            for (int i = 0; i < 16; i++) {
                budget.beginFrame(now, 30);
                now += 33_333_333L;
            }
            require(budget.animationInterval(60, true, false) == 2, "Cap mistaken for frame pressure");
            // Start a new timing streak. The interval across the change must not
            // contribute, even though it is too slow for the uncapped target.
            budget.beginFrame(now, 0);
            for (int i = 0; i < 7; i++) budget.beginFrame(now += 25_000_000L);
            require(budget.animationInterval(60, true, false) == 2, "Counted cap transition");
            budget.beginFrame(now += 500_000_000L);
            for (int i = 0; i < 7; i++) budget.beginFrame(now += 25_000_000L);
            require(budget.animationInterval(60, true, false) == 2, "Pause joined two slow streaks");
            budget.beginFrame(now += 25_000_000L);
            require(budget.animationInterval(60, true, false) == 4, "Missing pressure after eight slow frames");
            int[] visits = new int[16];
            for (int i = 1; i <= 119; i++) {
                budget.beginFrame(now += 1_000_000_000L / hz, 360);
                if (i > 8) continue;
                int work = 0;
                for (int id = -8; id < 8; id++) {
                    boolean due = budget.animationDue(id, 100, true, false);
                    require(due == budget.animationDue(id, 100, true, false), "Changed within one frame");
                    require(budget.animationDue(id, 150, false, true), "Important layer skipped");
                    require(!budget.animationDue(id, 10, false, false)
                            && !budget.animationDue(id, -1, true, false), "Invalid decorative update");
                    if (due) { visits[id + 8]++; work++; }
                }
                require(work == 2, "Secondary updates bunched together");
            }
            for (int count : visits) require(count == 1, "Skipped or repeated animation phase");
            require(budget.animationInterval(60, true, false) == 4, "Recovered early");
            budget.beginFrame(now + 1_000_000_000L / hz);
            require(budget.animationInterval(60, true, false) == 2, "Missing recovery at 120 healthy frames");
        }
        System.out.println("PASS capped cosmetic pacing and staggered secondary layers at 60 and 164 Hz");
    }
}
