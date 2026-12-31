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

    public record Input(long revision, int start, int objective, List<Node> nodes, List<UUID> squad) {
        public Input {
            if (nodes.isEmpty() || nodes.size() > 256 || squad.isEmpty() || squad.size() > 16)
                throw new IllegalArgumentException("Planning bounds");
            nodes = List.copyOf(nodes);
            squad = List.copyOf(squad);
            if (new HashSet<>(squad).size() != squad.size()) throw new IllegalArgumentException("Duplicate member");
            if (start < 0 || objective < 0 || start >= nodes.size() || objective >= nodes.size())
                throw new IllegalArgumentException("Missing endpoints");
            for (int i = 0; i < nodes.size(); i++) {
                var node = nodes.get(i);
                if (node.id != i) throw new IllegalArgumentException("Expected dense node IDs");
                for (int to : node.links)
                    if (to < 0 || to >= nodes.size()) throw new IllegalArgumentException("Bad link");
            }
        }
    }

    public record Advice(long revision, List<Integer> route, Map<UUID,Integer> positions) {
        public Advice {
            route = List.copyOf(route);
            positions = Map.copyOf(positions);
        }
    }

    private record Visit(int id, double cost) {}
    private static double distance(Node a, Node b) { return Math.hypot(a.x-b.x, a.z-b.z); }

    static Advice compute(Input input) {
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
