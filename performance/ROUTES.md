# Optional squad routes

Proposed extension of [API v1](API.md#optional-v1-extensions) for a hosted comparison.
Main still owns all navigation. The provider has no automatic gameplay hook.
Resolve `dev.brokenaccord.performance.SquadRoutes` once when available, using
only the following public signatures. Missing provider or methods leave ordinary play unchanged.

```java
SquadRoutes(long revision, int objective, double[] x, double[] z, int[] exposure, int[][] links)
boolean submit(ServerLevel level, UUID routeKey, Map<UUID, Integer> starts)
Optional<Map<UUID, Integer>> poll(ServerLevel level, UUID routeKey, Map<UUID, Integer> current)
Map<UUID, Integer> reference(Map<UUID, Integer> starts)
```

## Server integration

1. Use one unique route key per match, side and squad generation, distinct from the
   targeting key. Build one instance per stable revision from already known, loaded
   waypoints on the server thread. Supply 1–256 dense node IDs indexed from zero,
   finite world X and Z, exposure in 0–100 and at most eight directed exits per node.
   Preserve Y, clearance and traversability in Main. Do not load chunks to build a graph.
   The constructor copies the graph. Reuse the instance while its inputs are valid.
2. Poll a pending submission once per tick before consuming orders. Pass only living
   members whose runtime ID, UUID, team, ownership and current order still match the
   submitted snapshot. Map UUID to current waypoint. A result is consumed once.
   An absent result gives no advice this tick. An empty map means no applicable steps.
   The provider filters changed origins and missing UUIDs. It omits unreachable members
   and those already at the objective.
3. Offer the next 1–16 starts after draining targeting and before the next targeting
   submission. Rotate squads fairly. The shared engine accepts at most one advisory
   globally per ten ticks, only when idle, healthy and configured with two or more
   workers. Targeting can interrupt it. Stop polling after ten ticks. Never block,
   delay orders, retry in a loop or run the reference calculation on a miss.
4. Before any movement, recheck the active revision, actor identity, order, side,
   origin, current directed edge, loaded terrain, occupancy, collision and standing
   clearance with Main's existing safety and path checks. Preserve ordinary navigation
   on any miss or veto. Issue only one movement command. Keep combat and visibility live.
5. On terrain, links, exposure, objective, roster, ownership or order changes, invalidate
   the revision and call `TargetingApi.cancel(level, routeKey)` on the server thread.
   Release the instance on reset or end. Never poll the previous generation.

One reverse shortest-path traversal computes the next node toward an objective for
all origins. Edge cost is max(1, horizontal distance) plus 0.1 times destination
exposure. Equal costs choose the lower next ID. Only one complete table of next
IDs is cached per graph. The prior single-start position planner remains available.

## GitHub-hosted verification for Integration

Use the existing performance job and Java 21 in the performance directory.
Run `targetingCheck` for the independent all-pairs comparison, ties, disconnected
nodes, replacement, input mutation, replay and concurrent urgent targeting.
For the optional API GameTest set `BA_ROUTE_CHECK=true` in the runner environment
with `BA_SCALE=full` and run `bash gradlew --no-daemon --max-workers=2 -PbaGameTests -PbaWorkers=2 runGameTestServer`.
Require the normal result and `BA_SQUAD_ROUTE PASS actors=2 steps=2 replay=false`.
With zero or one worker require the matching fallback message. The two stationary
actors and four synthetic nodes are fixed across full, small and tiny. The surrounding
targeting fixture uses 160, 32 or 8 actors respectively. This checks API behavior only.

For the first integrated 8v8 trial, record suggestions without changing orders.
Compare ordinary navigation, a separate synchronous reference arm and the worker
arm at the same revision, seed, route requests and cadence. Give each arm its own
graph instance and warmup. Record graph creation and refresh cost, admission,
expiry, vetoes, route agreement for identical inputs, actual navigation calls,
fallback, stuck actors, deaths, replacements and cleanup. Match elapsed sampling
windows and report server allocations, CPU, tick p50/p95/p99, ticks over 50 ms,
frame times and 1% lows. Retain the ordinary controller until gameplay and measured
benefits are established. A shadow run alone cannot demonstrate saved navigation work.
