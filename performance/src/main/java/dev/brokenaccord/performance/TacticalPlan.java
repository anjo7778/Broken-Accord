package dev.brokenaccord.performance;

import java.util.*;
import java.util.concurrent.CancellationException;

/** Advisory planning over a small immutable, versioned navigation graph supplied by Main. */
public final class TacticalPlan {
    private TacticalPlan() {}

    public record Node(int id, double x, double z, int cover, int exposure, List<Integer> links) {
        public Node {
            if (!Double.isFinite(x) || !Double.isFinite(z) || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000
                    || cover < 0 || cover > 100 || exposure < 0 || exposure > 100 || links.size() > 8)
                throw new IllegalArgumentException("Invalid tactical node");
            links = List.copyOf(links);
        }
    }

    // Validate a reused graph only on publication. One submission should copy
    // the member list, not traverse the same 2,048 possible links again.
    private static final class Graph extends AbstractList<Node> implements RandomAccess {
        private final List<Node> nodes;

        Graph(List<Node> source) {
            nodes = List.copyOf(source);
            for (int i = 0; i < nodes.size(); i++) {
                var node = nodes.get(i);
                if (node.id != i) throw new IllegalArgumentException("Expected dense node IDs");
                for (int to : node.links)
                    if (to < 0 || to >= nodes.size()) throw new IllegalArgumentException("Bad link");
            }
        }

        // Cache just one completed field, never a partial computation. This
        // instance owns a single immutable graph, not actor or world state.
        private volatile Field field;
        int[] stepsTo(int objective) {
            Field cached = field;
            if (cached != null && cached.objective == objective) return cached.next;
            int[] next = solve(this, objective);
            field = new Field(objective, next);
            return next;
        }

        Reverse reverse() {
            int n = size();
            int[] offsets = new int[n + 1];
            for (Node node : nodes) for (int to : node.links) offsets[to + 1]++;
            for (int i = 1; i <= n; i++) offsets[i] += offsets[i - 1];
            int[] incoming = new int[offsets[n]];
            double[] weights = new double[incoming.length];
            int[] cursor = offsets.clone();
            for (Node node : nodes) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                for (int to : node.links) {
                    int index = cursor[to]++;
                    incoming[index] = node.id;
                    Node dest = get(to);
                    weights[index] = Math.max(1, distance(node, dest)) + dest.exposure * .1;
                }
            }
            return new Reverse(offsets, incoming, weights);
        }

        @Override public Node get(int index) { return nodes.get(index); }
        @Override public int size() { return nodes.size(); }
    }

    private record Field(int objective, int[] next) {}
    private record Reverse(int[] offsets, int[] incoming, double[] weights) {}

    static List<Node> freeze(List<Node> nodes) {
        if (nodes.isEmpty() || nodes.size() > 256) throw new IllegalArgumentException("Graph bounds");
        return nodes instanceof Graph ? nodes : new Graph(nodes);
    }

    public record Input(long revision, int start, int objective, List<Node> nodes, List<UUID> squad,
                        List<Integer> origins) {
        /** Original single-origin positioning API. */
        public Input(long revision, int start, int objective, List<Node> nodes, List<UUID> squad) {
            this(revision, start, objective, nodes, squad, List.of());
        }

        public Input {
            if (nodes.isEmpty() || nodes.size() > 256 || squad.isEmpty() || squad.size() > 16)
                throw new IllegalArgumentException("Planning bounds");
            nodes = freeze(nodes);
            squad = List.copyOf(squad);
            origins = List.copyOf(origins);
            if (!origins.isEmpty()) {
                if (origins.size() != squad.size() || origins.getFirst() != start)
                    throw new IllegalArgumentException("One origin per member in squad order");
                for (int origin : origins)
                    if (origin < 0 || origin >= nodes.size()) throw new IllegalArgumentException("Unknown origin");
            }
            if (new HashSet<>(squad).size() != squad.size()) throw new IllegalArgumentException("Duplicate member");
            if (start < 0 || objective < 0 || start >= nodes.size() || objective >= nodes.size())
                throw new IllegalArgumentException("Missing endpoints");
        }
    }

    public record Step(int from, int to) {}

    public record Advice(long revision, List<Integer> route, Map<UUID,Integer> positions,
                         Map<UUID,Step> steps) {
        public Advice(long revision, List<Integer> route, Map<UUID,Integer> positions) {
            this(revision, route, positions, Map.of());
        }

        public Advice {
            route = List.copyOf(route);
            positions = Map.copyOf(positions);
            steps = Map.copyOf(steps);
        }
    }

    private record Visit(int id, double cost) {}
    private static double distance(Node a, Node b) { return Math.hypot(a.x-b.x, a.z-b.z); }

    static Advice compute(Input input) {
        if (!input.origins.isEmpty()) return nextSteps(input);
        var nodes = input.nodes;
        // A shared shortest-path tree serves the entire squad. No chunk, entity or LOS access.
        var open = new PriorityQueue<>(Comparator.comparingDouble(Visit::cost).thenComparingInt(Visit::id));
        var costs = new double[nodes.size()];
        var previous = new int[nodes.size()];
        Arrays.fill(costs, Double.POSITIVE_INFINITY);
        Arrays.fill(previous, -1);
        costs[input.start] = 0;
        open.add(new Visit(input.start, 0));
        while (!open.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            var visit = open.remove();
            if (visit.cost != costs[visit.id]) continue;
            Node here = nodes.get(visit.id);
            for (int next : here.links) {
                Node node = nodes.get(next);
                double cost = visit.cost + Math.max(1, distance(here, node)) + node.exposure * .1;
                if (cost < costs[next]) {
                    costs[next] = cost;
                    previous[next] = visit.id;
                    open.add(new Visit(next, cost));
                }
            }
        }
        if (!Double.isFinite(costs[input.objective])) return new Advice(input.revision, List.of(), Map.of());
        var route = new ArrayList<Integer>();
        for (int at = input.objective; at >= 0; at = previous[at]) route.add(at);
        Collections.reverse(route);
        return new Advice(input.revision, route, positions(input, costs));
    }

    // One reverse traversal answers all starts. Edges are directed. A soldier
    // entering 'to' pays that node's exposure, including entry into the goal.
    private static int[] solve(Graph nodes, int objective) {
        int n = nodes.size();
        Reverse edges = nodes.reverse();
        int[] next = new int[n];
        Arrays.fill(next, -1);
        double[] cost = new double[n];
        Arrays.fill(cost, Double.POSITIVE_INFINITY);
        cost[objective] = 0;
        var open = new PriorityQueue<>(Comparator.comparingDouble(Visit::cost).thenComparingInt(Visit::id));
        open.add(new Visit(objective, 0));
        while (!open.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            Visit visit = open.remove();
            int to = visit.id;
            if (visit.cost != cost[to]) continue;
            for (int i = edges.offsets[to]; i < edges.offsets[to + 1]; i++) {
                int from = edges.incoming[i];
                double candidate = visit.cost + edges.weights[i];
                if (candidate < cost[from]) {
                    cost[from] = candidate;
                    next[from] = to;
                    open.add(new Visit(from, candidate));
                } else if (candidate == cost[from] && to < next[from]) {
                    next[from] = to;
                }
            }
        }
        return next;
    }

    private static Advice nextSteps(Input input) {
        int[] next = ((Graph) input.nodes).stepsTo(input.objective);
        var steps = new HashMap<UUID, Step>();
        for (int i = 0; i < input.squad.size(); i++) {
            int from = input.origins.get(i);
            if (next[from] >= 0) steps.put(input.squad.get(i), new Step(from, next[from]));
        }
        return new Advice(input.revision, List.of(), Map.of(), steps);
    }

    /** Match current starts, never reassign a vanished member's route to a replacement. */
    static Map<UUID, Integer> currentSteps(Advice advice, Map<UUID, Integer> current) {
        var result = new HashMap<UUID, Integer>();
        advice.steps.forEach((id, step) -> {
            Integer start = current.get(id);
            if (start != null && start == step.from) result.put(id, step.to);
        });
        return Map.copyOf(result);
    }

    private static Map<UUID,Integer> positions(Input input, double[] costs) {
        Node goal = input.nodes.get(input.objective);
        // Keep only one slot per member (at most 16). Input validates ascending
        // node IDs, so inserting after equal scores preserves the ID tie break.
        int limit = input.squad.size();
        int[] ids = new int[limit];
        double[] scores = new double[limit];
        int size = 0;
        for (Node node : input.nodes) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            if (!Double.isFinite(costs[node.id])) continue;
            double score = distance(node, goal) + costs[node.id] * .25
                    + node.exposure * .2 - node.cover * .15;
            if (size == limit && Double.compare(score, scores[limit - 1]) >= 0) continue;
            int at = Math.min(size, limit - 1);
            while (at > 0 && Double.compare(score, scores[at - 1]) < 0) {
                scores[at] = scores[at - 1];
                ids[at] = ids[at - 1];
                at--;
            }
            scores[at] = score;
            ids[at] = node.id;
            if (size < limit) size++;
        }
        var positions = new HashMap<UUID,Integer>();
        for (int i = 0; i < size; i++) positions.put(input.squad.get(i), ids[i]);
        return positions;
    }
}
