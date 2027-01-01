package dev.brokenaccord.performance;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import net.minecraft.server.level.ServerLevel;

/**
 * Optional bridge for Main. Build once per immutable terrain/objective revision.
 * Only plain coordinates, costs and directed edges are kept. No world reference.
 */
public final class SquadRoutes {
    private final List<TacticalPlan.Node> nodes;
    private final long revision;
    private final int objective;

    public SquadRoutes(long revision, int objective, double[] x, double[] z,
                       int[] exposure, int[][] links) {
        if (x.length == 0 || x.length > 256 || x.length != z.length || x.length != exposure.length
                || x.length != links.length || objective < 0 || objective >= x.length)
            throw new IllegalArgumentException("Invalid graph dimensions or objective");
        var graph = new ArrayList<TacticalPlan.Node>(x.length);
        for (int i = 0; i < x.length; i++) {
            if (links[i].length > 8) throw new IllegalArgumentException("Too many outgoing edges");
            var edges = new ArrayList<Integer>(links[i].length);
            for (int to : links[i]) {
                if (to < 0 || to >= x.length) throw new IllegalArgumentException("Unknown destination");
                edges.add(to);
            }
            graph.add(new TacticalPlan.Node(i, x[i], z[i], 0, exposure[i], edges));
        }
        nodes = TacticalPlan.freeze(graph);
        this.revision = revision;
        this.objective = objective;
    }

    private TacticalPlan.Input snapshot(Map<UUID, Integer> starts) {
        if (starts.isEmpty() || starts.size() > 16)
            throw new IllegalArgumentException("Expected 1 to 16 squad starts");
        var ids = new ArrayList<UUID>(starts.size());
        var origins = new ArrayList<Integer>(starts.size());
        for (var entry : starts.entrySet()) {
            ids.add(entry.getKey());
            origins.add(entry.getValue());
        }
        return new TacticalPlan.Input(revision, origins.getFirst(), objective, nodes, ids, origins);
    }

    /** Submit after drain, before the next targeting batch. A false result means ordinary navigation. */
    public boolean submit(ServerLevel level, UUID match, Map<UUID, Integer> starts) {
        checkOwner(level);
        return TargetingApi.plan(level, match, snapshot(starts));
    }

    /** A completed empty map means no applicable step. Never wait for a missing result. */
    public Optional<Map<UUID, Integer>> poll(ServerLevel level, UUID match, Map<UUID, Integer> current) {
        checkOwner(level);
        return TargetingApi.takePlan(level, match, revision)
                .map(answer -> TacticalPlan.currentSteps(answer, current));
    }

    /** Explicit comparison arm only. Never compute a synchronous retry after a missed worker deadline. */
    public Map<UUID, Integer> reference(Map<UUID, Integer> starts) {
        return TacticalPlan.currentSteps(TacticalPlan.compute(snapshot(starts)), starts);
    }

    private static void checkOwner(ServerLevel level) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Server thread required");
    }
}
