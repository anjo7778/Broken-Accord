# Breakthrough performance trials

The portable settings remain the default. Hosted CI does not establish frame rates on a desktop GPU. A 164 Hz display has about 6.10 ms between refreshes. The simulation's 50 ms tick budget is a separate constraint.

## Configuration

Use Java system properties on the game JVM. Restart between variants. No hardware detection, OS tuning, affinity changes or global memory settings. The optional provider stays absent from the two synchronous baselines.

| Property | Default and effect |
| --- | --- |
| `brokenaccord.profile` | Portable by default. `5800x` starts with two workers and a 164 Hz cosmetic budget. It does not set the game's frame cap, resolution or heap. |
| `brokenaccord.workers` | Portable uses visible processors minus one, clamped to 1–4. Override with 1, 2 or 4 for comparisons. Zero disables the engine. |
| `brokenaccord.grid` | False. True enables a worker-built X/Z grid. Each seeker checks its own and eight adjacent cells using 3D distances. When all occupied cells fit within a two-by-two square, each seeker would visit the whole roster, so the workers skip bucket construction and use a direct scan. |
| `brokenaccord.candidates` | One. Try two or three in cover-heavy scenes. A rejected first choice can be followed by a live-validated alternative. No automatic firing. |
| `brokenaccord.adaptive` | False. True reduces the partition count when pool lanes are occupied or a simulation tick exceeds 45 ms. Restore normal partitioning after 40 consecutive ticks within that threshold. |
| `brokenaccord.frameHz` | 60 portable, 164 for the desktop profile. Affects only the optional visual budget. Range 30–360. |
| `brokenaccord.ragdolls`, `brokenaccord.debris` | Local cosmetic allowances per frame, initially 12 and 96, limited to 128 and 4,096. These values are not written to third-party settings. |

For the first desktop-policy comparison use `-Dbrokenaccord.profile=5800x` on the hosted game process. Keep the same 1920×1080 render settings and record actual pacing and renderer. Compare one variable at a time before trying a combination. Do not infer local FPS from the hosted renderer.

## Scheduling and correctness

The existing pool has one owner per logical server. It handles both target batches and the optional tactical planner. An advisory request needs at least two workers, idle capacity, no waiting targets, no retained advisory job and ten ticks since the last admission. A high-cost tick cancels the advisory request. Targeting can preempt it. Both paths reject excess work and never wait on the server thread. No secondary executor or common pool is used.

The grid is shared within one batch. Stable seeker order, team exclusion, squared range and UUID tie-breaking are preserved. Ranked alternatives can change the target when the nearest candidate is blocked. Re-resolve every attempted live pair, and apply at most once per seeker. Use [API v1](API.md) for the server-thread visibility memo and squad graph contract. Main retains ordinary searches on misses, and must check actual line of sight again when firing.

The full hosted `targetingBenchmark` compares an identical synchronous reference against the requested pool, fixed 1/2/4-worker runs and a grid plus adaptive run. It repeats the latter and a fixed run with dispersed inputs. The isolated harness processes one batch at a time. It does not reproduce live congestion, frame contention, combat or rendering. The unit harness separately exercises pressure recovery, three-ranked ordering, negative coordinates, tactical routing, remote ownership and visual budgets. Reduced scales retain the requested smaller worker count.

For gameplay use [the matched M3 procedure](INTEGRATED.md). Compare Main's whole-round `orders`, `fallbackScans`, `providerTargets` and `localTargets` only over matching windows. An invalidated proposal is a rejection before application. A rejected batch, an expired batch and an actual fallback scan are distinct events. No small-army multithreading claim follows from pool size. With this partition rule 8v8 or 16v16 generally uses one task. At 32v32 a participating player can bring the roster to 65 and make a second partition possible.

### Cover sampling at 8v8

Main's order loop runs every five ticks. Comparing a slot directly with the battle
tick modulo ten would visit only two of ten phases. The [optional scheduling
helpers](API.md#scheduling-optional-observations) use the pass interval so every
slot gets one opportunity per period. With a ten-tick refresh and eight slots on
each side, the following are calculated ceilings under CoverSampler's standard
limits. Each scheduled soldier can request at most 768 probes and three path checks.

| Caller | Refresh opportunities per busy pass | Probe ceiling | Path check ceiling |
| --- | ---: | ---: | ---: |
| Every tick | 2 | 1,536 | 6 |
| Every five ticks | 8 | 6,144 | 24 |

These ceilings assume a staggered schedule. The separate SquadController prototype
samples immediately on first eligibility and waits ten ticks after a survey. All
16 eligible soldiers can therefore sample together, for up to 12,288 probes and
48 path checks at 8v8 before any recovery work. The controller has no live adapter
yet. Measure actual probes, path calls and worst server tick before increasing size.

If testing staggered surveys, make the scheduling decision inside the controller
before starting each optional survey. Preserve the full squad on every orders pass.
Returning unknown terrain to simulate a skipped survey would consume a turn and
could drop a claim. Keep each soldier's budget independent of other soldiers'
work. Use only current, loaded terrain and never postpone a safety check.

## First hosted comparison

[Full synthetic job, 488848e](https://github.com/anjo7778/Broken-Accord/actions/runs/52915349498/job/163822401961) ran 30 warmups and 200 measured batches per configuration, each with 1,024 soldiers and range 32. Values below are p95 in milliseconds, rounded to three decimals. The synchronous reference runs on each input before submission. Owner time includes submission and drain calls. End-to-end time includes polling delays.

| Roster | Workers | Grid and adaptive | Synchronous | Owner | End to end |
| --- | ---: | --- | ---: | ---: | ---: |
| Dense | 2 | Off | 5.487 | 0.205 | 5.359 |
| Dense | 1 | Off | 5.504 | 0.112 | 6.175 |
| Dense | 4 | Off | 5.557 | 0.071 | 4.742 |
| Dense | 2 | On | 9.024 | 0.107 | 6.268 |
| Dispersed | 2 | On | 5.115 | 0.048 | 0.802 |
| Dispersed | 2 | Off | 5.085 | 0.049 | 4.257 |

All six configurations matched the reference, including 204,800 decisions per dense configuration and 183,345 per dispersed one. Each two-worker configuration split all 230 batches. The combined settings had lower observed end-to-end p95 on the dispersed input, while the dense comparison had substantial variation even in the reference. Keep both settings opt-in. This single run cannot isolate the two options or show how rendering competes with worker threads.

The [headless test](https://github.com/anjo7778/Broken-Accord/actions/runs/52915349498/job/163822401915) recorded 20 synchronous ticks and 46 worker-mode ticks for 20 rounds each. Their p95 tick durations were 6.560 and 2.249 ms respectively. Different tick counts include time waiting for results across ticks. These are internal checks on stationary actors. Compare integrated frame and server timing separately before recommending settings.

### Dense roster follow-up

[The second hosted comparison, 538abb3](https://github.com/anjo7778/Broken-Accord/actions/runs/52915705819/job/163823581870) again recorded higher two-worker end-to-end p95 on the dense input with grid and adaptive enabled (5.143 ms versus 4.046 ms). On the dispersed input the same comparison was 0.474 ms versus 2.085 ms. These are separate observations from one additional run.

Both runs predate the compact-roster shortcut. The dense benchmark places all soldiers in four adjacent cells at range 32. The new worker-side check skips indexing in that exact geometry. The dispersed fixture continues to exercise the index. The `grid` flag records the configuration, including when the shortcut applies.

[The first synthetic job with the shortcut, 136245f](https://github.com/anjo7778/Broken-Accord/actions/runs/52918423750/job/163832467469) passed all six comparisons. At two workers the grid plus adaptive and fixed dense p95 values both rounded to 3.560 ms. Dispersed p95 values were 0.611 ms and 2.934 ms respectively. Runner performance varied across revisions. This observation cannot quantify the speedup due to the shortcut alone. Keep the experimental options disabled by default.

## Headless checks for HQ

Keep the ordinary hosted performance job unchanged for the default-policy check. In a separate
hosted diagnostic, use `-PbaGameTests -PbaCandidates=3 runGameTestServer` with the
same roster and worker limit. Leave grid and adaptive splitting off for this comparison.
This variant deliberately vetoes the nearest target for one seeker per round and checks the
next eligible candidate against an independent sort. The test rejects duplicate applications.
At full scale expect 20 deliberate vetoes in the ranked fixture, zero in the default fixture
and 3,202 total applied decisions in either case. The initial four completed batches
must account for one invalid seeker, one invalid target, two out-of-range pairs and
two caller vetoes. At full scale the ranked run must end with 22 predicate vetoes,
20 alternate applications and 26 invalidations. Keep the diagnostic out of the
release jar and separate from the integrated matrix.

On `437c250`, [one candidate](https://github.com/anjo7778/Broken-Accord/actions/runs/52940200327/job/163904221774)
and [three candidates](https://github.com/anjo7778/Broken-Accord/actions/runs/52940200327/job/163904221560)
each passed one required GameTest and the full 160-actor, 20-round check. Each reported
3,202 applications, zero mismatches, zero expirations and no failed batches.
The three-candidate trial applied 20 alternates following 20 deliberate vetoes.
Total invalidations were six and 26 respectively, including the same six initial
validation failures in each case. This demonstrates fallback to a valid alternate
on the server thread. The trials used different rejection workloads and runners.
Use the [integrated comparison](INTEGRATED.md#ranked-diagnostic-follow-up) to
measure the fraction of orders requiring a local scan.

On `b760b28`, the [ordinary](https://github.com/anjo7778/Broken-Accord/actions/runs/52968134222/job/163997206131)
and [ranked](https://github.com/anjo7778/Broken-Accord/actions/runs/52968134222/job/163997205941)
checks passed with an empty shortlist and a removed seeker that had two ranked
options. Each recorded one invalid seeker, 3,202 applications and zero mismatches.
The ranked trial still used 20 alternates. The earlier integrated pair predates
this change and cannot measure its effect on frame times.

## Client contract

`CosmeticBudget.configured()` is an optional [render-thread helper](API.md#optional-render-thread-helpers). Call `beginFrame(System.nanoTime(), frameLimit)` once per rendered frame. The lower of the configured target and a known positive frame limit sets the timing budget. For example, a 30 FPS cap gives a 33.33 ms budget even with a 164 Hz profile. This keeps intentional frame pacing from exhausting cosmetic allowances. A change of effective limit or a gap of 500 ms or more interrupts both timing streaks. Eight consecutive intervals over 110% of budget reduce detail by one step. Recovery takes 120 healthy intervals per step.

Visit nearest optional effects first and call `admit` with distance and an existing frustum result. Use `animationDue` to spread secondary layer work across frames. Sixteen consecutive IDs at an eight-frame interval give two updates per frame. Sparse IDs can cluster. Preserve the player, immediate threats, aim cues and relevant animations. Keep the base locomotion update on its own per-frame clock and reuse its pose for extra render passes. No cosmetic choice may affect gameplay.

This helper does not change Gore Ragdoll or any other renderer by itself. Main needs an explicitly supported visual hook before enabling it. The observer is an independent development jar. It captures tick and frame-interval p50/p95/p99, an approximate 1% low FPS (1,000 divided by the mean of the slowest 1% of frame intervals in ms), sampled heap and process CPU seconds when the JVM exposes that value. The 0.1 ms histogram rounds up and clips at ten seconds. CPU seconds include all JVM threads. The two clocks describe different phenomena and cannot establish a GPU bottleneck on their own.

## V12 Persistent War prototype

`RegionalFront` owns at most 4,096 squads, 64 unique member IDs each, and visits at most 32 squad records in one round-robin slice. Region keys are logical long coordinates. No world or chunk is requested. Calling `advance` updates only remote formations. Progress is expressed in **formation visits**, not real seconds. A limited budget spreads work across calls. The scenario supplies the supply cost. With insufficient stock travel pauses. The prototype does not invent battles, combat losses or deliveries.

- Evaluate distance from the current player or spectator focus. Relevant threats and objectives override distance. At 96 blocks promote to local, retain local through 112. Enter remote beyond 512 and promote back at 448. Distances are trial values. Stagger optional advice using a stable squad UUID phase. Full local, reduced squad and regional periods are 5, 20 and 200 ticks. Urgent work bypasses this delay.
- Register a squad exactly once. `change` requires the exact previous state and rejects repeated casualties, overspending and out-of-date changes. Preserve member IDs, objective, survivors, cumulative losses and supplies. A new route or objective invalidates prior travel. A pure change of detail pauses the existing march while local or reduced. Remote steps never enumerate members.
- For adoption, Main must quiesce orders, cancel pending jobs, reconcile deaths, retire the losing representation and publish the new owner only after validating a versioned transition. Retry or roll back failed spawns without double admission. Persist the owner, version, ordered survivor IDs, casualty tombstones, travel, objective and supplies as one transaction. Do not advance offline. HQ owns campaign persistence and failure semantics.

The ledger is an in-memory prototype only. It has no automatic tick hook, spawn or despawn adapter, live save integration, territory model or claim of planetary capacity. Its limits bound a trial and do not establish supported scale. V1 does not depend on it.
