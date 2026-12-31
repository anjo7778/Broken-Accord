# Optional targeting API v1

NeoForge 21.1.x mod ID `brokenaccord_performance`. Public static methods on
`dev.brokenaccord.performance.TargetingApi`. Resolve once by reflection if present.
No required compile or runtime dependency for main.

```java
boolean submit(ServerLevel level, UUID match, List<? extends LivingEntity> soldiers,
               int[] teams, double range)
int drain(ServerLevel level, UUID match, BiPredicate<LivingEntity, LivingEntity> stillEnemies,
          BiConsumer<LivingEntity, LivingEntity> apply)
void cancel(ServerLevel level, UUID match)
```

All calls on the **server thread**. Use a fresh UUID per battle and dimension.
Each AI update, drain before submitting. Each list element is both seeker and potential target.
Supply parallel integer team IDs (e.g. 0 NATO and 1 EDC). Different IDs are enemies.
Pass 2–2048 distinct loaded living soldiers in one level and range in (0, 256] blocks.
The mod takes the snapshot during submit. It keeps no entities, collections or callbacks.
One job pending per match. A false return means no new job accepted.

Drain returns the number applied, or zero if unavailable. It re-resolves both live entities,
checks age, identity, life, level and range before each callback. Main must check membership,
current hostility, orders, visibility and any game-specific rules in stillEnemies.
Only set the target in apply. Use vanilla targeting for missing, pending or rejected results.
Call cancel on match end/reset, before reusing a key. Level unload and server stop also clear work.
Keep the predicate pure. If a callback throws, the batch is discarded and the exception reaches
the caller. A callback may cancel the match to stop later applications in that batch.

## Behavior and limits

- Call after ServerStartedEvent. The server-side engine accepts up to eight outstanding matches
  across all dimensions. A completed but undrained batch still occupies a slot.
- The engine assigns up to four worker threads per server, by default one fewer than the visible
  processor count, with a minimum of one. JVM property `-Dbrokenaccord.workers=0` disables the
  engine. Values from 1 through 4 override its size. Mod presence alone does not imply acceptance.
- Each job uses up to one part per worker, capped at ceil(roster size / 64). Queue capacity is
  eight parts per configured worker. Extra submissions return false. No server-thread search
  runs inside the provider when saturated. The owner never waits on an unfinished future.
- Workers compare squared 3D distances and break equal-distance ties by Java UUID order.
  This is a bounded quadratic scan. A small battle can use one background task even with a
  multi-thread pool. No pathfinding, world lookups, visibility checks, damage or rendering run there.
- Results expire after ten server ticks. A five-tick update cadence fits this window.
  A changed entity runtime ID, dead or unloaded entity, spectator, different level, or
  out-of-range pair is discarded before calling main. Main still owns team and sight checks.
  Revalidation cannot guarantee the target remains the nearest after intervening movement.
- `Map<String, Long> stats(ServerLevel)` returns immutable per-server counters or an empty
  map if inactive. `workers` is the configured limit, `queued` counts waiting parts and
  `pending` counts retained matches. `accepted`, `rejected` (capacity or duplicate),
  `expired`, `failed` and `completed` count batches. A completed batch can yield zero
  applicable targets. Rejected malformed input and explicit cancellations have no dedicated counter.
  `applied` counts successful callbacks and `invalidated` counts proposed pairs discarded by
  live checks or the caller predicate. `submittedTasks` counts tasks in fully admitted batches,
  including tasks that may be cancelled later. `splitBatches` counts accepted batches split into
  multiple tasks. Neither value proves simultaneous thread execution. For 2–64 actors the current
  algorithm submits a single task per batch. At 65 actors a pool of at least two workers can split
  it. Counters restart on integrated-server restart. Main must count fallback searches at its
  own search loop. Subtracting applications from submissions mixes different units.

The main module's `org.brokenaccord.Targeting` bridge resolves the v1 signatures above.
Each order update in `Battle` must retain its own local search for actors without an applied decision.

### Live validation counters

The stats map adds five cumulative values. Existing v1 callers can ignore these keys.
Count each attempted pair once, in the order checked. If both actors have disappeared,
only the seeker failure is counted. A missing or invalid seeker ends its group in this
synchronous drain, as does a successful application. Skipped candidates contribute no
attempts. A failed target check, range check or predicate still allows the next proposal,
which revalidates both entities. No seeker state carries over to another drain.

| Key | Meaning |
| --- | --- |
| `invalidSeeker` | The seeker failed the live identity, level, life or spectator checks. Skip the target lookup and remaining alternatives. At most one such failure per seeker group. |
| `invalidTarget` | A valid seeker had a target that failed those same checks. |
| `outsideRange` | Both resolved but their current squared distance failed the range check. |
| `predicateVeto` | Main rejected a resolved in-range pair. This can include membership, faction or sight checks. |
| `alternateApplied` | A successful callback for a seeker after an earlier proposal failed in this drain. Included in `applied`. |

The first four counters sum to `invalidated`. With one candidate per seeker,
`alternateApplied` must be zero. A failed validation occurs before an application.
The metrics alone cannot establish the number of avoided scans or the cause of a predicate veto.

### Optional completed-batch timing

With the game JVM property `-Dbrokenaccord.timing=true`, the server thread may
read `TargetingApi.timings(ServerLevel)`. This returns an immutable per-server
`Map<String, Long>` or an empty map when inactive or disabled. Read once at each
boundary and subtract. The ordinary v1 caller does not need this method.

| Cumulative key | Measurement |
| --- | --- |
| `batches`, `parts` | Delivered batches and the number of worker tasks in those batches |
| `snapshotNanos` | Owner builds the immutable soldier values from live entities |
| `submitNanos` | Engine admission, roster copy, ID checks, partitioning and task submission |
| `dispatchNanos` | Task construction through worker entry, including executor handoff, queueing and wakeup |
| `searchNanos` | Worker search and result construction |
| `applyNanos` | Owner collects ready results and validates proposals, including Main's callbacks |

The owner adds timings when it increments `completed`. A batch admitted before
the window can finish inside it. Uncollected work at the end contributes later.
Each worker writes a separate timing slot. The server reads it after the future
has completed successfully. Worker durations can overlap submission and one another.
Do not add them to estimate wall time. Dispatch includes more than queue wait.
These counters exclude Main's roster preparation, reflection, local fallback scans
and the delay until the next order pass. Timing is off by default.

## Optional V1 extensions

The original submit, drain and cancel signatures remain unchanged. With `brokenaccord.candidates`
set to 2 or 3, the provider evaluates candidates in distance and UUID order and stops at the first
live pair that passes the predicate. Multiple proposals per actor can be invalidated. At most one
callback per actor is applied per batch. Stats now include the active `candidates` and 0/1 flags
`grid` and `adaptive`. See [tuning](TUNING.md) for the opt-in switches.

With `brokenaccord.grid=true`, workers scan the seeker's own cell first. For each
adjacent cell, the minimum horizontal squared distance is a lower bound on every
3D squared distance in it. Before the shortlist fills, the search skips cells
strictly beyond the range. Once full, it skips cells strictly beyond the farthest
retained candidate. A cell at the exact limit remains eligible for UUID ties.
Compact rosters that would occupy only one shared neighborhood still use the
direct scan. Both paths return proposals in the same seeker and candidate order.
No cell contains block, chunk or visibility data.

- `visibilityForPass(ServerLevel)` returns a `BiPredicate<LivingEntity, LivingEntity>`. Main may
  resolve the method reflectively and share the result across worker revalidation and fallback
  within **one uninterrupted order pass**. It memoizes up to 512 negative LOS checks using both
  identities, runtime IDs, positions and eye positions. Positive checks always call live LOS.
  Recreate the memo on any intervening terrain or visibility change. Never reuse it for firing,
  damage, faction, membership, order or range validation. On missing API use ordinary live LOS.
- `plan(ServerLevel, UUID, TacticalPlan.Input)` tries to admit one spare-capacity advisory task.
  `takePlan(ServerLevel, UUID, long revision)` returns an optional one-use result. Poll without
  blocking. Absence means keep existing navigation. Cancel, unload, pressure, expiry or changing
  revision can make an answer unavailable. Share the returned immutable route within the squad
  only while its inputs remain current. This extension needs an optional adapter in Main.
- Main supplies at most 256 indexed nodes with up to eight validated outgoing edges each, a
  start and objective node, 0–100 cover/exposure scores, and up to 16 distinct member UUIDs.
  The revision must change for roster, terrain, objective and control changes. Use one squad
  revision namespace per match. An empty path means unreachable. Main must independently
  verify every next step, cover position and assignment against the current world and orders.
  Never send an NPC controller the same order from two planners.
- For a reachable objective the planner scores each reachable node once, retaining at
  most one distinct position per member. Lower scores rank first, then lower node IDs.
  Members receive positions in input list order. Keep that list stable. If there are
  fewer reachable nodes than members, the remaining UUIDs have no entry. Look up
  positions by UUID because the returned map has no iteration order guarantee.

## Infantry and battlefield boundary

Main is the only gameplay adapter. Its current target selection, visibility, navigation,
damage, ownership and fallback remain authoritative. Infantry may consume one verified
position after target selection. The planner returns **node IDs**, never world positions.
Main must retain the exact graph and its node-to-foot-position mapping for the supplied
revision. Resolve only the entry for the live member's UUID. Check membership, active
sector, dimension, current bounds, loaded terrain, traversability and orders again.
A sector, roster, terrain or plan edit invalidates outstanding advice. Polling the current
revision discards mismatched completed advice. Cancel the match on reset or unload.

Use the full approved battlefield plan for future edited layouts. Menu preview centers
alone do not describe bounds or deployment grids. Never generate advisory nodes from
unloaded areas. Use the existing slot destination when advice or validation is absent.
No dependency on a specialist package or new controller is required for V0.1.

### Scheduling optional observations

`dev.brokenaccord.performance.RegionalFront` exposes two pure helpers for experiments.
Neither is a required part of the targeting bridge. Main owns the cadence and fallback.
Use the same schedule with and without the performance jar when comparing targeting.

```java
static boolean dueOnPass(UUID squad, long tick, int step, RegionalFront.Detail detail, boolean urgent)
static boolean slotDue(int side, int slot, long tick, int step, int period)
```

Call once per regularly spaced pass. Supply a monotonically increasing battle tick,
the positive number of ticks between calls and a refresh period divisible by that step.
For squads the period is 5, 20 or 200 ticks for LOCAL, SQUAD or REGION. Urgent squad
advice is due immediately. The existing `due` method assumes a call every tick.
When the caller only runs every fifth tick, use `dueOnPass` with step 5 instead.

For individual observations use permanent side 0 or 1 and the nonnegative slot on
that side. Never renumber survivors. Given `phases = period / step`, compare the
pass number modulo phases with `(slot + side * (phases / 2)) % phases`. This
permits an equivalent schedule in Main without any cross-mod dependency. Keep the
actual sample turn counter separate and advance it only when taking a sample.
Reset cached observations and the turn on redeployment or a change of scope.
Never refresh an old timestamp when a pass is skipped. Validate movement, targets,
the fire lane and damage on the simulation thread whenever the action occurs.

## Optional render-thread helpers

The client can construct one `dev.brokenaccord.performance.CosmeticBudget.configured()`
per renderer. Resolve independently of targeting. If absent, keep the ordinary renderer.

```java
void beginFrame(long nowNanos, int frameLimit)
boolean animationDue(int entityId, double distance, boolean inFrustum, boolean important)
```

Call `beginFrame` once at the start of each rendered frame with a monotonic clock.
Supply the current effective FPS limit, or zero if unknown or uncapped. The original
one-argument method is equivalent to zero. This hint only affects optional work.

For secondary layers, use the stable runtime entity ID and camera distance in blocks.
The same inputs give the same decision in extra passes during the frame. Compute each
due update once and reuse its result. At a fixed interval of 2, 4 or 8 frames, the ID
selects one frame in each period. Important layers are always due. The caller owns
any cached visual result and clears it on removal or identity change.

Keep locomotion, equipment alignment, TaCZ poses and death transitions independent
of this schedule. It never controls entity visibility, base pose timing, hitboxes,
server ticks or authoritative effects. No renderer or third-party hook is installed.

### Optional live fallback search

The follow-up nearest trial uses this factory once per match. It avoids resolving
a reflective call with boxed arguments on each new order pass.

```java
BiFunction<List<? extends LivingEntity>, int[], BiFunction<LivingEntity, Integer, LivingEntity>>
    bindLocalSearch(ServerLevel level, double range, BiPredicate<LivingEntity, LivingEntity> enemy)
```

Resolve by the erased parameters ServerLevel, double and BiPredicate. Bind on the
first request using the same Battle's fixed RANGE and this::enemy. Retain the
factory only in the owning Targeting instance. Clear it on failure or close.
A null binding requests the direct loop. Call `factory.apply(actors, teams)`
for each order pass with the live roster. Do not reuse the returned lookup on
a later pass. An older provider may expose only the per-pass entry point below.
Keep v1 working when either optional method is missing. Only the bound path
qualifies for the follow-up measurement. `boundPasses` counts successful new
passes and `boundSearches` must match all fallback lookups in the measured
window. Include binding in setup timing when it occurs. The nearest trial
requires exactly one binding before the measured window, zero additional bindings
during it and positive measured pass preparation. Report warmup setup separately.

The original per-pass API remains available.

```java
BiFunction<LivingEntity, Integer, LivingEntity> localSearch(
    ServerLevel level, List<? extends LivingEntity> actors, int[] teams, double range,
    BiPredicate<LivingEntity, LivingEntity> enemy)
Map<String, Long> localStats(ServerLevel level)
```

Only the later opt-in comparison uses this extension. Set
`-Dbrokenaccord.activity=true -Dbrokenaccord.localTiming=true` in both client JVMs.
Use `-Dbrokenaccord.localSearch=false` in control and `-Dbrokenaccord.localSearch=true`
in nearest. Keep normal timing and search switches off. Missing optional methods or
a disabled provider leave the existing v1 path and ordinary local loop available.

The older per-pass API uses ServerLevel, List, int[], double and BiPredicate.
Prepare once per Battle.orders pass on the server thread after v1 update
with the same live roster, side ordinals, RANGE and this::enemy. Support a stable
random-access roster of 1–2048 actors and sides 0 and 1. No membership, ordering
or side reassignment during a pass. The engine owns only reusable primitive
arrays. The returned function borrows the current roster and callback. Never
retain it beyond this order pass. Starting another pass, cancellation, unload,
shutdown or advancing a tick invalidates it.

For each missing proposal, increment fallbackScans exactly once. If the factory
returned null or failed, use Main's original loop. Otherwise call
`search.apply(bot, slot.side.ordinal())` at the same point in that bot's turn.
A null **lookup** result means the search ran and no enemy qualified. Discard a
faulted function and repeat that lookup through the ordinary loop. Preserve normal
localTargets, providerTargets, order dispatch, damage and final fire checks.
The predicate must be a read-only live eligibility, range and sight test.
The search computes current opponent distances anew for each seeker. Strict
improvement in original roster order breaks ties. If the nearest fails, it uses
the other distances from that lookup and continues in roster order.

With `brokenaccord.localTiming` and activity enabled, Main exposes four cumulative
per-match longs via profileCounters, including zero. `localDistances` counts
direct-loop distance calls, and `localPredicates` counts direct-loop enemy calls.
Both must remain zero when nearest handles all fallback work. `localSetupNanos`
sums factory preparation time over all passes, including those requiring no lookup.
The control has no factory and may report zero. `localSearchNanos` sums elapsed
time for the selected fallback branch only, measured with System.nanoTime in
both arms. Exclude async work, setup, orders, firing and navigation.

Performance's localStats map counts searches, covered rosterEntries, distances,
predicates, blockedNearest, selected and resizes for the integrated server lifetime.
It is sampled at both measurement boundaries. Predicate counts include rejected
pairs and are distinct from actual visibility ray counts. The observer also
reports approximate whole-window server-thread heap allocations when available.

## Short spectator activity counters

The optional hosted diagnostic adds no methods to TargetingApi. Both the control
and provider game JVMs use `-Dbrokenaccord.activity=true`. The existing server-thread
`BrokenAccord.profileCounters(ServerLevel)` map supplies cumulative, nonnegative
longs from one live match across all sectors.

| Counter | Event counted by Main |
| --- | --- |
| `soldierDeaths` | A soldier death processed by Battle |
| `soldierReplacements` | Successful replacement within one generation, excluding a new deployment |
| `rifleShots` | Successful rifle shots from the existing weapons counter |
| `spawnCollisionChecks` | Actual deployment collision checks |
| `spawnEntityQueries` | Follow-up deployment entity queries |
| `navigationRequests` | Actual navigation moveTo attempts from orders |

Read these alongside the existing order, tick and sector counters. Keep each
returned map immutable. Performance takes differences between observations at
tick 200 and subsequent measured tick boundaries. A missing counter or unobserved
work invalidates the activity comparison. The extension is isolated from normal
gameplay and from the targeting API v1 fallback. See [the protocol](INTEGRATED.md#activity-pair).

## Requested M3 observer bridge in Main

Main supplies this read-only method on `org.brokenaccord.BrokenAccord`. The
[hosted battle checks](https://github.com/anjo7778/Broken-Accord/actions/runs/52915349498/job/163822401749)
exercised its round lifecycle. The release targeting jar has no dependency on it.

```java
public static Map<String, Long> profileCounters(ServerLevel level)
```

Return an immutable snapshot on the integrated server thread. Return an empty map when
there is no active battle in this level. Include the following keys as longs.

- `matchId` is a unique sequence number for this round within the server session.
  Keep it stable through sector changes and respawns. Never reuse it for a replay.
- `botsPerSide` is the configured per-army slot count.
- `orders`, `fallbackScans`, `providerTargets`, `localTargets`, `natoPlayerSeconds`,
  `edcPlayerSeconds`, `spectatorSeconds` and `watcherSeconds` are cumulative round counters.
- `battleTick` starts at zero and increases once per active server tick. `sector` starts at one.
- `lastAdvanceTick` and `redeployDueTick` are zero before the first transfer. An actual
  one-sector advance records the current tick and schedules the first spawn attempt 20 ticks later.
- `rosterRestoredTick` is zero until both factions have live bots after the latest advance.
  It resets on every advance. Record the actual recovery tick even when it misses the deadline.
- `liveSoldiers` counts living AI in the current match's slots. Players do not count.

Main supplies six optional Long values for roster diagnostics. All six are required
to establish a casualty-only gap in the short 8v8 spectator observation.

- `unprocessedDeaths` counts dead bots still in their slots before the next five-tick roster update.
- `pendingReplacements` counts processed soldier deaths awaiting the first spawn attempt.
  Exclude sector transfers, unexplained removals and retries.
- `nextReplacementTick` and `lastReplacementTick` are the earliest and latest pending casualty
  deadlines, zero when none. NATO waits 80 ticks and EDC waits 140 after processing.
- `spawnRetries` counts failed spawns awaiting another attempt.
- `soldierDeaths` counts all bot deaths observed at roster updates, regardless of cause. It gives no kill attribution.

For the automated 60-second spectator diagnostic, record all six fields and independent
world counts every tick from the first empty roster to the existing earliest deadline.
Each tick must account for 16 slots as living soldiers, unprocessed deaths and waiting
casualties. Require zero retries and recovery in the same match and sector at that deadline.
A deadline alone is insufficient. The five-minute M3 checks continue to reject casualty-only
gaps. See [the short diagnostic protocol](INTEGRATED.md#casualty-only-gaps).

The six redeployment fields are an additive observation contract with Main. The observer
reads them at LOWEST priority on ServerTickEvent.Post after Main's update. It requires the
same match ID, consecutive battle ticks and a witnessed one-sector transition. Every tick
in [advance, due) needs zero live slots and an independent empty world count. Recovery on
the due tick needs an observed restoration on both sides and matching positive world and
slot counts. An already witnessed transfer can finish in a separate observation interval,
bounded by its original deadline. Main keeps running normally. The frozen timing window,
orders, role counters and targeting deltas exclude all follow-up ticks. Unwitnessed,
interrupted, repeated or late gaps invalidate the sample. Records without this evidence
still require zero empty polls. See [the evidence checks](INTEGRATED.md#sector-redeployment).

The development observer looks up this method by reflection for all four variants. It reads
both Main and provider counters immediately before the first measured tick and after the last.
A missing bridge is reported as unavailable. Short diagnostics still run. Five-minute M3
records require matching battle IDs, role evidence and consistent deltas. Main does not
need to run the profiler, import the performance mod or change its targeting signatures.

The planning and visibility hooks have no consumer in Main yet. Both stay optional. The
regional prototype and cosmetic budget have no automatic world, save, renderer or third-party
side effects.
