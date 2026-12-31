# Single-player performance comparison

**Three four-way comparisons and one ranked pair completed at 60 seconds per sample. Full M3 measurements pending.** Scope is the integrated server in a single-player world, including an AI vs AI battle watched in Spectator mode. Headless GameTests check internals only. No LAN, multiplayer or dedicated server distribution is planned.

## Why measure Lithium first

[Lithium 0.15.3 for NeoForge 1.21.1](https://modrinth.com/mod/lithium/version/mc1.21.1-0.15.3-neoforge) is available as a separate LGPL-3.0-only mod. It optimizes Minecraft game logic. Broken Accord's worker computes nearest enemies from its own roster. The two approaches may have different effects on simulation time and frame pacing. Neither a synthetic targeting scan nor headless tick timing measures their combined effect in a rendered world. Defer new general AI, entity-query and collision optimizations until attribution is clear.

| Variant | Lithium | Targeting jar | Question |
| --- | --- | --- | --- |
| baseline | absent | absent | How does main perform by itself with the gameplay mods? |
| lithium | present | absent | How much can Lithium alone improve this battle? |
| targeting | absent | present | How much can offloading target selection improve it? |
| both | present | present | Does targeting add value over Lithium alone? |

Keep NeoForge 21.1.262, Java 21, TaCZ 1.2.0-hotfix2, Gore Ragdoll 0.6.1, main and the observation jar fixed. The observer is compiled separately and excluded from the release jar. The two synchronous variants omit the provider entirely. No gameplay dependency on Lithium is added.

## HQ hosted job contract

Integration owns Battle CI and source candidates. Coordinate the graphical harness with HQ. The scripts in this directory do not dispatch jobs. Run each sample in a fresh GitHub-hosted Linux job. The existing headless jobs do not start a single-player client.

1. In the checkout root, use `bash performance/ci/stage-profile.sh "$variant"`. This builds the observer and provider, calls HQ's pinned gameplay dependency helper and puts only the selected jars under the runner's temporary directory. For Lithium it requests Modrinth project gvQqBUqZ, version RXHf27Wv, validates loader and game metadata and checks the primary file against the SHA-512 in that version's metadata. Save the printed SHA-256 values. The Lithium hash comes from the same upstream API, with no separately pinned digest yet.
2. The next step receives `BA_PROFILE_DIR` and `BA_VARIANT`. Launch main's client with `-PcompatDir="$BA_PROFILE_DIR"` in HQ's hosted graphical harness. Use disposable copies of the same prepared solo world. Fix seed, terrain, camera route, resolution, render settings, frame cap, JVM heap, CPU allocation, game versions, bot counts and starting orders. Record the renderer. A software renderer is a distinct environment.
3. Warm up before sampling. First check the ordinary NATO rifleman experience in a private Survival world without cheats. Leave two empty inventory slots including the selected slot, run `/ba play` and use `/ba_profile` after the squads spawn. The command is restricted to the hosted integrated world's owner. For this 120-second scenario set `BA_PROFILE_SECONDS=60` in both the launch and validation steps. Its output is diagnostic only. Record EDC separately via `/ba play edc`. For AI-only runs use `/ba spectate` in Spectator mode and set `BA_PROFILE_MODE=spectator` for the validator. HUD-only watching does not establish spectator mode. Record team membership from main separately.
   
   For M3 leave `BA_PROFILE_SECONDS` unset (300 seconds). Use a prepared longer scenario with the same two sectors, ample time and tickets. The short default round is insufficient. The observer prints `BA_PROFILE_RESULT` JSON. End the client cleanly and keep the full console log. Early shutdown, opening LAN, changing mode or level, a pause, missing actors, an inactive provider or a failed launch invalidate the sample. The observer monitors the current main Soldier class. Any replacement NPC provider requires a new observation adapter.
4. Use `python3 performance/ci/check-profile.py "$BA_VARIANT" "$client_log"` in the same hosted job. Require successful client exit too. Archive only evidence, never the world, upstream jars or credentials. Record commit, scale, loaded versions, hardware, player role, battle events, team sizes, seed and run links alongside the JSON. The validator checks sample integrity. It cannot establish correct faction membership, camera following, rifle hits or visible ragdolls.
5. After M2, start at 8v8 and progress to 16v16 then 32v32 only when the previous size passes. Take three independent five-minute samples per variant per size. Rotate variant order and compare matched runs. Repeat separately when playing a faction. Pausing, saving, returning to title and reopening are separate lifecycle checks outside the timing window.

## Hosted spectator diagnostic

The opt-in driver is a separate development check for the observer. It needs Main's isolated `-PbaProfile` client directory support before launch. In a fresh GitHub-hosted Ubuntu job with Java 21, Gradle, Xvfb, xauth and Mesa, use `bash performance/ci/spectator.sh baseline` at repository root. Try `lithium`, `targeting` and `both` in separate fresh jobs. The script performs staging itself. Do not pair it with Main's UI smoke driver or run it on a personal save.

The script requests a new temporary profile directory and a 1280×720 software-rendered client with a 30 FPS cap. The driver requires an empty saves directory under that exact runner location. It creates a flat Spectator world with seed 21010074 and disables natural mob spawning, weather and daylight progression. The server checks the level name, dimension, seed, owner and Spectator mode before battle setup. It uses twelve south-facing radius-six sectors at 32-block intervals from z = 0 through 352. Main's ordinary commands start 8v8 with 250 tickets and a 300-second clock per sector. Main owns scoring, the spectator camera and combat. After 200 warmup ticks the driver invokes `/ba_profile` once, records 60 seconds, then stops the disposable client. A match ending early makes the sample unusable.

The [four-sector follow-up](https://github.com/anjo7778/Broken-Accord/actions/runs/52924883331/job/163853496510) reached a paused results screen 43.216 seconds into the render trace. The driver rejected that partial sample. The longer route gives the battle more room to continue under the same scoring rules. Keep the results screen, pause rejection, single-round checks and full measurement duration intact. Use the twelve-sector route for all subsequent short comparisons.

The diagnostic calls Main's public `BattleMenu.handle` with `Action.READ` on the server thread after setup, at the warmup boundary and every 20 server ticks while measuring. It verifies the first objective and route length. `BA_SPECTATOR_FRONT` records observed changes. The last observed sector can lag a transition by up to one polling interval. The launcher also extracts `BA_SPECTATOR_OUTCOME` from recognized natural end messages when available, with the terminal sector and reason. A successful timing window ends with `end=elapsed`, independently of any later round outcome.

The [first hosted baseline](https://github.com/anjo7778/Broken-Accord/actions/runs/52922153676/job/163844593687) reached `BA_PROFILE_BEGIN` in Spectator mode but timed out before any result. Its log timestamp came from an end-of-process filter. It provides no usable timing window.

The updated launcher streams only diagnostic markers. Look for registration, client phases, first server pre/post, periodic render and server progress, entry and return from report, and completion. Elapsed counters use each thread's own start. A pause during the automated window invalidates it immediately. During client ticks, a stage stalled for 180 seconds reports screen type, overlay type, player presence, pause, game mode and integrated server availability before exiting. If the game stops ticking entirely, the outer launcher timeout still applies. Keep the full JVM log private to the runner.

Require a clean launch and exit, `BA_SPECTATOR_DONE`, exactly one validated sample, the expected targeting path, a stable round and spectator-only role counts. Archive only `evidence/spectator-<variant>/`. The script deliberately cannot write a five-minute comparison record. This short trial tests the observer and the loaded mods. Its automatic camera does not test manual flight, input, or rendered effects. Results on the software renderer do not predict desktop FPS.

### Combat and cleanup evidence for the short comparison

After the timing window freezes and any observed transfer reaches its deadline, the
short hosted driver checks the same match and private disposable session, then uses
Main's ordinary `/ba stop`. It reads `BrokenAccord.lastRound` on the server thread
before the client exits. Manual observer sessions and the terrain pilot do not issue
this stop. The 60-second result and any timed queue backlog remain unchanged.

In `BA_PROFILE_RESULT`, inspect `cleanup` separately from `battle`. Cleanup records
whole-round totals including warmup and any transfer follow-up. All eight slots on
both sides must have deployed. Require recorded soldier deaths and TaCZ shots, zero
arrows, zero weapon fallbacks and zero targeting bridge failures. Require the same
match ID, a manual stop with winner `NONE`, an inactive battle, zero remaining tracked
soldiers and arrows and an independent count of zero living built-in soldiers.
The two provider variants must also report zero pending batches and queued tasks
after stop. A pending batch at the earlier timing boundary can be valid.

Compare targeting against the baseline and both mods against Lithium on the same
commit, workflow run and attempt. Inspect provider use, fallback scans, queue streaks,
expirations, frame and tick tails, CPU and memory alongside battle progress. Archive
the four traces, validation receipts and comparison JSON. Earlier trials without
cleanup fields remain historical observations. A successful short comparison alone
does not establish a supported M3 size, a desktop result or a visual improvement.

## Verified short baseline and next comparison

The [first complete twelve-sector diagnostic](https://github.com/anjo7778/Broken-Accord/actions/runs/52928803136/job/163866300313) on `1dba91d` recorded 60.050 seconds, 1,202 server ticks and 1,697 frame intervals. Over battle ticks 200 to 1402 the front moved from sector one to six. Both the battle roster and world count recovered to 16 exactly 20 ticks after each transfer. The five empty polls all fell inside those windows. The game made 1,978 local scans, acquiring 1,804 targets. The provider and Lithium were absent.

| Hosted software renderer at 1280×720, 30 FPS cap | p50 | p95 | p99 | Over 50 ms |
| --- | ---: | ---: | ---: | ---: |
| Integrated tick | 1.7 ms | 8.0 ms | 14.9 ms | 1 |
| Frame interval | 34.5 ms | 42.8 ms | 62.0 ms | 41 |

This observation used four visible processors, a 4,190,109,696-byte heap limit, 182.75 process CPU seconds and 1,625,055,176 bytes of peak sampled heap. The hosted 1% low was 13.46 FPS. No optimizer effect or desktop result can be inferred from this sample.

For one short comparison, run the four variants in fresh jobs on the same GitHub-hosted Linux image, SHA, run and attempt. Keep the same software renderer configuration. Archive each variant's trace and validation log separately. After clean client exit and successful validation the launcher appends a receipt for that attempt. Keep the original baseline for reference and collect a fresh baseline with the group.

In a dependent hosted job on the same checkout, download the four successful artifacts into separate directories and use `python3 -B performance/ci/compare-spectators.py <baseline-dir> <lithium-dir> <targeting-dir> <both-dir>`. Each argument points directly to a folder containing `trace.log` and `validation.log`. The script revalidates all traces, checks receipts, distinct identities, warmup, roster continuity, common settings and loaded versions. Keep the JSON output separate from promotion evidence. The `observedDeltaMs` field shows signed tick and frame p95 and p99 differences. `observedPairs` identifies the two samples and reports left minus right differences in 1% low FPS, CPU, heap, order counts, fallback percentage points, tick counts and sector progress. Compare orders, sector progress, redeployments, queue occupancy and stalls before interpreting any difference. Host processors, scheduling and battle outcomes may vary even under matched settings. A single group is diagnostic only. The five-minute protocol below remains independent.

Read `timedEmptyTicks` alongside each sample. It counts verified ticks without living soldiers separately for sector transfers and casualty recovery. Count the advance tick through the tick before restoration, stopping at the last measured tick. An advance on that last tick contributes just one measured empty tick even if the observer spends twenty more ticks proving recovery. An empty episode between one-second polls still contributes its actual length. Keep all measured time in the comparison. The three-repeat report lists the same counts in repetition order and continues to reject casualty-only gaps.

## First verified short comparison

[Battle CI 52934749107, attempt 1](https://github.com/anjo7778/Broken-Accord/actions/runs/52934749107/job/163887346734) accepted four independent 8v8 Spectator windows on `91a8935`. Each ran for 60 seconds after 200 warmup ticks with a 3,840 MiB maximum heap, four visible processors, software rendering at 1280×720 and a 30 FPS cap. The active variants used a three-worker limit, one candidate and one task per batch. All four achieved verified roster continuity with zero unexplained polls. Neither a casualty-only gap nor a post-window transfer occurred in this group.

| Variant | End sector | Orders | Provider / local scans | Tick p95 / p99 ms | Frame interval p95 / p99 ms | 1% low FPS | CPU s | Peak sampled heap bytes |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| [Baseline](https://github.com/anjo7778/Broken-Accord/actions/runs/52934749107/job/163886004987) | 5 | 1,851 | 0 / 1,851 | 5.2 / 8.9 | 36.0 / 41.2 | 21.20 | 120.87 | 1,945,917,504 |
| [Lithium](https://github.com/anjo7778/Broken-Accord/actions/runs/52934749107/job/163886004746) | 4 | 1,778 | 0 / 1,778 | 7.1 / 11.9 | 41.9 / 57.1 | 14.59 | 179.42 | 1,584,124,432 |
| [Targeting](https://github.com/anjo7778/Broken-Accord/actions/runs/52934749107/job/163886004724) | 4 | 1,813 | 1,281 / 532 | 7.1 / 15.7 | 41.2 / 60.9 | 12.76 | 179.79 | 1,776,829,208 |
| [Both](https://github.com/anjo7778/Broken-Accord/actions/runs/52934749107/job/163886004655) | 4 | 1,837 | 1,276 / 561 | 3.8 / 7.7 | 35.2 / 40.4 | 19.97 | 139.14 | 1,785,776,216 |

Both active variants admitted and completed 231 batches with one pending at each boundary. Peak queue depth and longest consecutive queued interval were one task and one tick. No failures, expirations or rejected submissions occurred. Targeting alone recorded three ticks over 50 ms. The other variants recorded zero. Targeting discarded 439 proposals during live checks and the combination discarded 413. This revision did not distinguish the reasons.

The combined variant had the shortest observed p95 tick and frame intervals. The baseline reached a later front and had the highest observed 1% low. Workloads varied and each configuration ran once. Keep both optimizers optional. No desktop throughput, supported size or repeatable improvement follows from this group.

## Second verified short comparison

[The comparison job on 34e4863](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163977219804) accepted all four windows in attempt 1. The [separate promotion check failed](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163977437875). These measurements belong to that revision only. Each fresh 8v8 Spectator run recorded 1,201 ticks after warmup on four visible processors with a 3,840 MiB heap, 720p software rendering and a 30 FPS cap. Lithium was 0.15.3+mc1.21.1. The targeting variants used one candidate and one task per batch, with a three-worker limit.

| Variant | End sector | Orders | Provider / local scans | Tick p95 / p99 ms | Frame interval p95 / p99 ms | 1% low FPS | CPU s | Peak sampled heap bytes |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| [Baseline](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163975767520) | 5 | 1,907 | 0 / 1,907 | 6.7 / 12.5 | 36.2 / 45.1 | 17.94 | 143.10 | 1,673,578,584 |
| [Lithium](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163975767355) | 5 | 1,835 | 0 / 1,835 | 8.4 / 17.1 | 44.5 / 65.9 | 13.14 | 173.66 | 1,820,327,936 |
| [Targeting](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163975767421) | 4 | 1,836 | 1,355 / 481 | 7.0 / 12.6 | 41.4 / 57.7 | 14.25 | 178.02 | 1,795,213,400 |
| [Both](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163975767492) | 6 | 1,886 | 1,311 / 575 | 7.5 / 12.9 | 46.3 / 64.6 | 13.48 | 190.36 | 1,809,726,464 |

No tick exceeded 50 ms. The four variants recorded 12, 52, 41 and 51 frame intervals over 50 ms respectively. Verified sector transfers occupied 80, 80, 60 and 82 measured ticks. The final transfer with both optimizers began two ticks before the measurement closed, with recovery observed outside the timed window. No casualty-only gap occurred.

The targeting variants completed 231 and 228 batches respectively. Each peaked at one pending batch and one queued task. The longest sampled queue streak was one tick, with zero failures, rejections or expirations. Live checks rejected 123 seekers and 285 targets with targeting alone, then 113 seekers and 280 targets with both. Neither run recorded a range failure or predicate veto. A different candidate could help when a target disappears. It cannot restore a missing seeker.

The baseline had the shortest p95 tick and frame times in this group. The earlier group favored the combination on those metrics. Sector progress, order volume and runner load can differ. The groups also used different revisions. Keep both optimizers optional and measure alternate candidates separately before changing defaults.

### Ranked diagnostic follow-up

[Both headless configurations passed](TUNING.md#headless-checks-for-hq). To isolate candidate count in the integrated client, run two fresh jobs on the same hosted image, SHA, workflow run and attempt. Use `bash performance/ci/spectator.sh targeting` in each with `BA_PROFILE_CANDIDATES=1` and `BA_PROFILE_CANDIDATES=3` respectively. Keep grid and adaptive splitting off. Upload each job's `evidence/spectator-targeting/` separately, e.g. as `ranked-1-<attempt>` and `ranked-3-<attempt>`. A dependent job uses the same checkout to compare the two directories.

```sh
python3 -B performance/ci/compare-spectators.py --ranked-pair "$single_dir" "$ranked_dir"
```

Each directory contains its own `trace.log` and `validation.log`. The comparator revalidates both samples for the expected candidate counts and the same observed conditions. It rejects mixed attempts and reused samples. The output keeps both full observations and reports the difference (three minus one) in frame and tick percentiles, 1% low FPS and the percentage of orders needing a local search. `alternateObserved=false` means the trial did not exercise an alternate application. An alternate can be applied without an order using it. Compare Main's fallback scans per order directly, along with the fronts reached, rejection reasons, CPU, memory and backlog. Different battle outcomes and host contention can affect a single pair. Preserve the default of one candidate pending replicated evidence.

Use `liveChecks` to interpret the extra server-thread work. Each application or invalidation counts as an attempted pair. A failed seeker check skips the target lookup. Repeated checks can involve the same actor, and a candidate skipped after success counts nowhere. The ratio of attempts to Main's orders can exceed one. Compare it with the fallback percentage, measured empty ticks, process CPU seconds and sampled heap. A missing CPU measurement leaves the paired difference null.

Keep the ordinary four-way comparison separate. For a future four-way ranked group, Integration must set `BA_PROFILE_CANDIDATES=3` in both the short matrix and its comparator. The validator reconciles [live rejection reasons and alternate applications](API.md#live-validation-counters) against aggregate totals. A provider missing these evidence keys is ineligible for this observer. The original gameplay bridge still works. Retain the original comparison artifacts.

### First integrated ranked pair · ab1de6f

[Battle CI 52966569033, attempt 1](https://github.com/anjo7778/Broken-Accord/actions/runs/52966569033/job/163995753688) accepted both 8v8 spectator observations. Each ran for 60 seconds with three workers, a 30 FPS limit at 1280×720, software rendering, no Lithium, no grid and no adaptive splitting. Candidate count was the only requested change.

| Observed metric | [One candidate](https://github.com/anjo7778/Broken-Accord/actions/runs/52966569033/job/163994354645) | [Three candidates](https://github.com/anjo7778/Broken-Accord/actions/runs/52966569033/job/163994354681) |
| --- | ---: | ---: |
| Fallback scans / orders | 556 / 1,846 (30.119%) | 232 / 1,939 (11.965%) |
| First / alternate applications | 1,290 / 0 | 1,429 / 278 |
| Attempted pairs / target lookups | 1,710 / 1,583 | 2,367 / 2,030 |
| Attempts per order | 0.926 | 1.221 |
| Invalid seeker / target checks | 127 / 293 | 337 / 323 |
| Tick p95 / p99 (ms) | 3.7 / 8.8 | 5.1 / 10.6 |
| Frame interval p95 / p99 (ms) | 35.2 / 38.1 | 35.7 / 46.0 |
| Frames over 50 ms / total | 7 / 1,784 | 10 / 1,774 |
| 1% low FPS | 20.79 | 18.25 |
| Process CPU seconds | 138.37 | 143.78 |
| Peak sampled Java heap (bytes) | 1,965,451,576 | 1,852,587,864 |
| Ticks with queued work / longest streak | 55 / 1 | 49 / 1 |
| Final sector / empty transfer ticks | 4 / 60 | 5 / 80 |

Neither run had an expired, rejected or failed batch, a tick over 50 ms, a range failure or a predicate veto. Both peaked at one pending batch and one queued task. This revision could retry an invalid seeker for each remaining candidate. Its invalid seeker counts measure attempts and can count an actor repeatedly. Later revisions that stop the group after an invalid seeker need a fresh paired baseline.

The ranked sample used local scans on 18.154 percentage points fewer orders. It also performed more live checks per order and had longer tail frame intervals. The battles reached different sectors and spent different times redeploying. Keep one candidate by default. This single hosted pair cannot establish a causal frame-time change, a desktop FPS prediction or a large-battle result.

## Third short comparison and worker timing follow-up

[Battle CI 52974640917, e9d704c, attempt 1](https://github.com/anjo7778/Broken-Accord/actions/runs/52974640917/job/164020176738) verified four integrated 8v8 windows including the manual stop. Both provider trials used three available workers, one candidate and one task per batch.

| Job | Local scans / orders | Tick p95 / p99 ms | Frame p95 / p99 ms | 1% low FPS | CPU s |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Baseline](https://github.com/anjo7778/Broken-Accord/actions/runs/52974640917/job/164018762747) | 1785 / 1785 | 4.0 / 8.2 | 35.2 / 39.5 | 19.64 | 132.65 |
| [Targeting](https://github.com/anjo7778/Broken-Accord/actions/runs/52974640917/job/164018762916) | 537 / 1900 | 5.2 / 10.4 | 35.6 / 46.4 | 17.66 | 139.41 |
| [Lithium](https://github.com/anjo7778/Broken-Accord/actions/runs/52974640917/job/164018762883) | 1776 / 1776 | 6.8 / 11.9 | 38.8 / 54.6 | 15.17 | 166.59 |
| [Both](https://github.com/anjo7778/Broken-Accord/actions/runs/52974640917/job/164018762820) | 574 / 1897 | 7.8 / 15.1 | 42.7 / 57.5 | 14.68 | 169.31 |

The provider supplied 1,363 and 1,323 targets. Both stopped with no outstanding work, failed batches, expirations or bridge errors. Each provider trial had more orders, longer tick and frame tails, lower 1% lows and higher process CPU time than its control. This single group does not establish a speedup. Keep the provider optional.

For the next timing diagnostic retain the ordinary baseline from the same workflow
run, attempt and SHA. In two fresh hosted jobs set `BA_PROFILE_WORKERS` to 2 and 4
respectively and run `bash performance/ci/spectator.sh targeting`. Leave candidates
at one, grid and adaptive splitting off, and Lithium absent. Archive each job's
`evidence/spectator-targeting/` separately. Pass the directories in this order.

```sh
python3 -B performance/ci/compare-spectators.py --worker-pair "$baseline" "$two" "$four"
```

Only the two provider jobs enable [stage timing](API.md#optional-completed-batch-timing).
The comparison reports mean microseconds per completed batch, timing and workload
differences against baseline and four minus two. The baseline includes no provider
instrumentation. Time spent on the measured stages can include pauses or preemption.
Review the whole client results and cleanup alongside the breakdown. A 16-actor
roster still uses a single task per batch. This trial measures dispatch and frame
pacing under different pool limits. It cannot demonstrate multi-part scaling or
quantify FPS on a desktop.

### Two hosted worker comparisons

The [first worker comparison](https://github.com/anjo7778/Broken-Accord/actions/runs/52976945583/job/164027978070)
and [repeat](https://github.com/anjo7778/Broken-Accord/actions/runs/52977783884/job/164030792645)
used baseline, two workers and four workers in matched 8v8 integrated clients.
All six short samples passed independently. Other fixture failures blocked the overall runs.
The worker arms used one task per batch and cut local scans to about 28% of orders.
Mean dispatch delay was 282–482 µs per delivered batch versus 9–26 µs for search.
The two-worker frame p99 changed from 38.0 ms against 45.3 ms in the first control
to 56.8 ms against 56.5 ms in the repeat. CPU time also reversed direction.
There is no consistent pacing gain or evidence to change defaults.

## Activity pair

Proposed isolated follow-up on GitHub-hosted Linux. Wait for Main's [counter contract](API.md#short-spectator-activity-counters)
and Integration review. In two new jobs set `BA_PROFILE_ACTIVITY=true` and run
`bash performance/ci/spectator.sh baseline` or `bash performance/ci/spectator.sh targeting`.
Use the existing short spectator prerequisites and upload trace.log plus validation.log
from each evidence/spectator-<variant> directory under distinct activity artifact names.
Keep the default uninstrumented control independent. No worker timing, optimizer,
split batches, ranked candidates or Flight Recorder. The targeting job pins two workers.
Compare the downloaded directories in the same SHA, run and attempt.

```sh
python3 -B performance/ci/compare-spectators.py --activity-pair samples/activity-baseline samples/activity-targeting
```

The observer allocates bounded arrays before world startup. Starting after the usual
200 warmup ticks, each of twelve intervals closes on the first completed integrated
tick at or past a five-second boundary. The final interval closes when measurement
freezes. End timestamps and cumulative battle ticks preserve actual exposure.
Each interval includes exact event counts, duration and queue depth on two ticks,
the slowest tick and the tick with the most deaths plus successful replacements.
The first tick wins ties. These examples are subsets of the interval totals.
No event is counted twice if the two selections coincide.
Frame intervals belong to the interval containing the second render start.
The global FPS estimate uses complete intervals and excludes both partial edges.
The slowest interval's reciprocal and the count above 40 ms describe the requested
25 FPS floor separately from the 1% low. Tick throughput is measured ticks divided
by elapsed time. Keep the 50 ms counts and both timing tails visible.
Reject missing, overflowing or irreconcilable intervals. A long stall that spans
an entire observation bin leaves the trial inconclusive.

At render starts the observer samples [Minecraft.particleEngine](https://mappings.dev/1.21.1/net/minecraft/client/Minecraft.html)
through [countParticles](https://mappings.dev/1.21.1/net/minecraft/client/particle/ParticleEngine.html)
at most once per 250 ms. The peak covers all engine particles sampled and can miss
short bursts. Keep [particle settings](https://mappings.dev/1.21.1/net/minecraft/client/Options.html)
fixed across the pair. Where enabled, Java 21's
[thread allocation counter](https://docs.oracle.com/en/java/javase/21/docs/api/jdk.management/com/sun/management/ThreadMXBean.html#getCurrentThreadAllocatedBytes())
estimates Java heap bytes allocated by the render thread between frame starts.
It includes observer work and excludes native, GPU and other thread allocations.
Missing measurements stay unavailable. The observer never enables allocation tracking.

The comparison lists all tied peak window numbers starting at one, with empty lists
for zero activity. Inspect raw elapsed durations, sector advances, shots, replacements,
deaths, queue pressure, particle population and navigation counts alongside the slowest
frames and ticks. Coincidence cannot identify the cause of a stall. This small sample
does not reproduce a 256-slot encounter or establish performance on the user's PC.
A cosmetic change needs a separate controlled trial and visual review.

## Matching fallback search trials

Use the same short hosted environment for both arms of this separate comparison.
Each job runs `bash performance/ci/spectator.sh targeting` with `BA_PROFILE_ACTIVITY=true`.
Set `BA_PROFILE_LOCAL_SEARCH=control` or `BA_PROFILE_LOCAL_SEARCH=nearest` for that job.
Retain both files in evidence/spectator-targeting under distinct artifact names for
this attempt. Use [the optional search API](API.md#optional-live-fallback-search)
and leave ordinary control jobs unchanged.

```sh
python3 -B performance/ci/compare-spectators.py --local-pair samples/local-control samples/local-nearest
```

Both arms use the same two workers, one candidate and unchanged battle order cadence.
Compare observed timing per fallback lookup including all pass preparation, raw query
counts, CPU seconds, sample heap, allocation, frame pacing and integrated tick tails.
The estimated server-thread allocation covers the whole sample between observer reads.
It includes combat and observer work. It excludes worker threads and native memory.

For the treatment, rosterEntries minus distances counts the exact number of same-side
distance computations avoided relative to the full loop on those same rosters.
The original control will see its own live populations and casualty patterns.
Require coverage of every fallback lookup, including unsuccessful searches.
The number selected must equal Main's localTargets. Zero search coverage or a
mixed path invalidates the treatment. Keep the ordinary battle evidence and
cleanup checks. Do not extrapolate 8v8 timings to a larger deployment.

## Separate optimizer trials

Run one optimizer per isolated GitHub-hosted job, using the same Ubuntu image, Java 21, Xvfb, Mesa and 8v8 spectator conditions as the ordinary short baseline. Choose exactly one of `sodium`, `immediatelyfast`, `entityculling` or `ferritecore`. The existing staging script selects [the reviewed releases](AUDIT.md) and verifies their upstream hashes. Keep third-party binaries on the runner only. A missing dependency or a launch failure leaves that trial unresolved.

For example, to observe FerriteCore in its own job, use the following command from the repository root.

```sh
BA_OPTIONAL_OPTIMIZER=ferritecore bash performance/ci/spectator.sh baseline optimizer
```

Archive only `evidence/optimizer-ferritecore/` from this trial. Keep the existing `evidence/spectator-baseline/` from the ordinary plain job in the same workflow run and attempt. Leave `BA_OPTIONAL_OPTIMIZER` unset in that job and in the four-way matrix. The launcher rejects an extra optimizer in ordinary short, targeting, Lithium or terrain pilot runs. Trial receipts use `BA_OPTIMIZER_VERIFIED` with the observed job's requested optimizer name.

In a dependent job on the same checkout, download the two successful artifacts to separate directories with `trace.log` and `validation.log` directly inside each. For this example set `plain_dir` and `trial_dir` to those directories and run

```sh
python3 -B performance/ci/compare-spectators.py --optimizer-pair ferritecore "$plain_dir" "$trial_dir"
```

The comparison rechecks the loaded optimizer IDs, conditions and receipts. It reports the observed version and differences from the plain run in tick and frame p95 and p99, 1% low FPS, peak sampled heap bytes and process CPU seconds. A missing CPU measurement leaves the difference null. Inspect both raw workloads and sector changes. A single sample on software rendering cannot establish a benefit on a desktop GPU. These traces cannot produce M3 records or verify visible characters, weapons, effects, the HUD or animation continuity. Keep visual review pending until independent gameplay checks. No live result for these four candidates has been established.

## Five-minute terrain pilot

This opt-in diagnostic is awaiting hosted verification. After M2, Integration can run one isolated baseline job with `bash performance/ci/spectator.sh baseline pilot` under the same hosted Linux prerequisites as the short diagnostic. Keep the automatic short baseline separate. Archive only `evidence/approach-baseline/`. The pilot cannot create a five-minute comparison record.

The purpose is to see whether a natural, uninterrupted 8v8 round can sustain activity for 300 seconds. In the first short comparison the front moved three or four times in one minute. Main currently permits twelve sectors, so simply increasing ticket counts may still allow an early win.

Use the same newly created flat world, seed, 12 south-facing objectives and 200-tick warmup. Before starting the round the driver checks for clear grass in the isolated save and builds two rows of stone brick cover two blocks tall on each NATO approach. Each row runs from x = −11 to +11. The row nine blocks before the objective has a three-block opening centered at x = 4. The row five blocks before the objective has its opening centered at x = −4. Both flanks remain open. The driver verifies all 960 blocks and logs `BA_SPECTATOR_APPROACH layout=offset-v1 blocks=960`. The ordinary start command sets 1,000 tickets and 600 seconds per sector. Combat, scoring, movement and replacement rules remain unchanged. Terrain is asymmetric by design, so exclude this fixture from faction balance comparisons.

Check for five consecutive minute observations in the same match, each with orders, local acquisitions, soldier deaths and spectator time. The observer records the first complete tick crossing each wall-clock minute. Reconcile these deltas with the full window and reject a missing layout marker, inactive interval, casualty-only gap, pause, changed session, early result or missing recovery. Death totals include every cause. These checks cannot establish correct navigation or identify a kill. Preserve failures and inspect whether the approach remains traversable before deciding on further trials. No source edits to a playable world or changes to the default driver are needed to opt out.

## Matching M3 samples on hosted Actions

Use one independent group per size, role and fixture. Each group requires twelve successful client exits. Never combine the smoke diagnostics with a full window. For each hosted job, pass the following labels to the validator in addition to the settings above.

| Environment input | Meaning |
| --- | --- |
| `BA_PROFILE_FIXTURE` | Shared identifier for a fixed terrain snapshot, starting orders, gameplay settings, HUD, resource pack, render settings and runner class. Change it for any changed condition, including destruction. |
| `BA_PROFILE_CAMERA`, `BA_PROFILE_RENDERER` | Camera or movement script revision and actual renderer configuration. |
| `BA_PROFILE_ROLE` | `nato`, `edc` or `spectator`. Use the matching observed game mode and check faction in main's evidence. |
| `BA_PROFILE_BOTS`, `BA_PROFILE_REPEAT` | Requested bots per army (8, 16 or 32) and matched repetition (1, 2 or 3). Confirm actual deployment with main's slot counts. |
| `BA_TARGET_OWNER` | Defaults to `builtin`. If another controller owns target choice, name it here. The validator records a declared bypass and excludes that run. |

After a successful client exit, pass a fresh output path to `python3 performance/ci/check-profile.py "$BA_VARIANT" "$client_log" "$record"`. Collect those JSON records for the group. Run `python3 performance/ci/compare-profiles.py <twelve record paths>` on the hosted runner. It rejects repeated samples, missing variants, unmatched setup labels and changed observed conditions, including seed, dimension, game mode, resolution, GUI scale, heap limit, processor count, Java and mod versions. The summary gives per-run p95 values and counters, medians and signed paired differences in milliseconds. A negative difference is a shorter time for the first named variant. No summary certifies a size automatically. Labels describe the harness configuration and do not prove what happened in the world.

In each comparison the first named variant is the left sample. `pairedDeltaMs` reports left minus right for tick and frame p95 and p99 in repetition order. `pairedTrials` links each difference to its two sample IDs and records changes in 1% low FPS, process CPU seconds and peak sampled heap bytes. A positive FPS difference favors the left sample. CPU deltas stay null when either measurement is unavailable. Heap observations must be positive and within the stated JVM limit.

Inspect the same pair's starting battle tick, measured tick count, final sector and order count differences. If one run reached a different front or issued fewer orders, the timing difference may reflect a different workload. `fallbackPercentagePoints` compares the percentage of orders that needed a local scan, including scans that found no target. It uses the order count from each run. A lower percentage alone cannot establish a frame or tick improvement.

The profiler logs `BA_PROFILE_SKIPPED` if no built-in soldier is present. A targeting jar with no admissions, no applications or a disabled pool fails the activity check. These conditions alone cannot identify which controller selected targets. Report an external bypass only when the provider configuration confirms it. Do not run two targeting controllers on one NPC.

## Aligning live order counters

Each observer window starts just before a server tick and ends after a complete tick. The independent observer reads [Main's snapshot](API.md#requested-m3-observer-bridge-in-main) and targeting counters on the same boundaries. [Headless checks](https://github.com/anjo7778/Broken-Accord/actions/runs/52915349498/job/163822401749) covered round identity, live counters and clean shutdown. The short spectator driver has recorded integrated client windows. The full five-minute comparison remains pending. A missing snapshot, changed round or invalid counter marks the window unusable for M3. Whole-round log totals remain separate. A diagnostic may still record render and tick data without these counters.

The validated JSON contains a `battle` object of per-window deltas. Require `orders = fallbackScans + providerTargets`, with local acquisitions bounded by actual searches and provider orders bounded by applications. Records must show the expected active faction or spectator, no HUD-only watcher intervals and the configured bot count per side. Role counters are once-per-second observations. They do not prove uninterrupted role membership or camera following. The paired report retains the raw deltas for each of the twelve trials.

## Sector redeployment

The [first twelve-sector job](https://github.com/anjo7778/Broken-Accord/actions/runs/52926713567/job/163859467881) completed its 60-second window but recorded three empty world polls. It also observed three sector advances. The record lacks the tick evidence needed to link them, so it remains rejected.

Preserve `emptyPolls` as the raw one-second count. The observer reads [Main's counters](API.md#requested-m3-observer-bridge-in-main) after each active tick. Between a witnessed one-sector advance and the scheduled redeployment, it also counts live built-in soldiers independently on every tick. The normal polls retain their original cadence. The first tick in that interval must be the real advance tick. All 20 consecutive ticks must be empty in both sources. At the deadline, Main must confirm at least one living bot on each side and the independent count must agree with the live slots.

Only a completed transfer can contribute to `redeploymentPolls`. The automatic short diagnostic counts witnessed casualty recoveries separately as `casualtyPolls`. Raw empty polls minus both counts must equal `unexpectedEmptyPolls` and must be zero. The report preserves `emptyPollTicks`, `rosterTrace` and each transfer's match, sectors, advance, deadline, actual recovery, empty tick count, polls and recovered roster sizes. The shared validator reconciles each poll with a unique interval in the same match. Overlapping or repeated transitions, empty polls on the deadline and unwitnessed starts invalidate the sample. A legacy sample lacking this evidence still requires zero empty polls.

If the timing window ends inside a witnessed transfer, freeze the entire measured result at `endBattleTick`. This includes frames, ticks, CPU, heap, order and role counters, targeting activity and all scheduled world polls. Record `rosterBoundary` with tick, advance, due, restored, live and world counts. Continue only the server-thread roster checks through the original deadline. Record `rosterObservedThroughTick` and `postWindowTicks` separately. Require exactly the missing 1–20 checks through the deadline, with no new timed polls. Reject a changed match, early or late restoration, incomplete observation, inconsistent counts or missing boundary evidence. No measured frame, tick or stall is dropped.

On a roster fault the first failing observation is retained in `firstRosterFault`, including expected and actual tick, slot and independent world counts, whether a poll was due, sector and recovery counters. Optional replacement deadlines and death totals are included when Main supplies them. Continue logging raw empty poll ticks for the measured window. Later polls cannot repair a failed trace.

The [first four-way attempt](https://github.com/anjo7778/Broken-Accord/actions/runs/52931382698) on `81f81d6` remains ineligible. The baseline ended inside a transfer at tick 1401 without evidence of recovery. Lithium alone reported an unexpected roster at tick 1216 and lacked the time of its fifth empty poll. The two provider variants passed individually. No relative result is available. Preserve those failures and use a new complete group after the observer change.

## Casualty-only gaps

The [second four-way baseline](https://github.com/anjo7778/Broken-Accord/actions/runs/52932911612/job/163879863689) recorded zero living bots at tick 396. Fourteen replacements were pending and two deaths were awaiting processing. The first deadline was 400. There was no scheduled poll at 396 and no proof of actual recovery at 400. This group remains rejected. It also had different heap limits across runners. The next short launcher requests `-Xmx3840m` in its isolated launch subshell. The comparison requires the client to report 4,026,531,840 bytes in every variant.

Only the automatic 60-second 8v8 spectator diagnostic can credit a witnessed casualty recovery. From the first empty tick through the earliest already scheduled replacement, record each tick in `casualtyGaps[].steps`. Match, sector and transfer counters must stay stable. Compare live soldiers against the world count every tick and account for all 16 slots. At five-tick roster updates, processing the remaining deaths must increase the cumulative total by exactly that count. New deadlines must agree with the 80 or 140 tick delays. Require positive matching counts on the original earliest deadline, no later than 140 ticks after the first empty tick. The entire gap including recovery must fit inside the measurement window. No post-window extension applies to casualties.

Keep the first empty tick, duration, due tick, poll count, per-tick counts and first fault when present. Reject spawn retries, missing deadlines or slots, overlap with a transfer, discontinuity, unexpected changes to the death count, early or late restoration and unfinished evidence. Recheck these observations independently in the hosted validator. The counters establish aggregate roster recovery only. They cannot establish individual identities or prove a particular kill. Review gap durations alongside order counts when comparing short observations. Preserve all ticks and frame intervals. Full M3 records still reject casualty-only gaps.

## Accounting for unfinished targeting work

A completed batch awaiting collection counts as pending. A single active battle may have one pending batch at either edge. In a valid M3 sample with no worker failures, require `initialPending + accepted = completed + expired + finalPending`. A cancellation or counter reset can break this equality. Investigate it before using that trial. Compare pending batches separately from the queued tasks that have yet to start.

The observer records the number of server ticks ending with queued work and the longest such streak, alongside the initial and final pending counts. Peaks include the sample boundaries. A streak can span different tasks. It does not measure how long a specific task waited. Review long streaks against expired batches, rejected submissions and frame times. Any observed queue above eight tasks per worker fails validation. A full single-battle trial also fails if more than one match has pending work.

The hosted Downloads job runs `python3 -B performance/ci/test-profile.py` with disposable synthetic fixtures. Keep both validators, the fixture script and the shared `profile_evidence.py`, `roster_evidence.py` and `target_evidence.py` modules together. The Java targetingCheck task also exercises the observation logic with synthetic tick sequences. These checks do not launch a client or produce measurements.

The five-minute comparison rechecks each record after artifact transfer. It repeats the timing, mod, queue, batch, role and order checks used at collection, then matches the starting sector and common settings across the twelve records. Each record needs verified roster continuity. Its peak observed number of living soldiers must fit the configured slots. This upper bound cannot prove full deployment. Retain Main's initial roster evidence.

For spectator records, Main must count a spectator at every 20-tick boundary crossed in the measured interval. The expected count is `endBattleTick // 20 - startBattleTick // 20`, independent of wall-clock duration and any transfer follow-up. A Survival player can be dead while awaiting respawn, so the selected faction needs positive observed time up to that same limit. Neither a different faction nor a HUD-only watcher may contribute. These checks cannot establish player input or camera behavior between observations.

## Matching the rendered workload

Use separate copies of the same prepared world. Main's random-seed UI smoke run exercises deployment and cannot serve as a matched timing sample. Do not activate that smoke driver in a profiling job.

The observer reads the configured frame cap, VSync, render distance, simulation distance, entity distance scaling and graphics mode through the [Minecraft 1.21.1 client options](https://mappings.dev/1.21.1/net/minecraft/client/Options.html). It rejects settings changes during collection and the comparator requires the same values across all twelve records. The cap is a configuration value. It cannot establish actual display refresh or presented FPS. Record renderer, resource pack and camera conditions separately.

The report includes raw longest tick and frame intervals in milliseconds, plus counts strictly above 50 ms. This threshold tracks long stalls and the simulation deadline. A 164 Hz display needs much shorter frame intervals. Review percentiles and 1% lows even if the long-frame count is zero. The longest observations retain durations beyond the histogram limit. Inspect `firstFrameGapMs` and `lastFrameGapMs` for stalls at the edges of the sample. They are partial intervals outside the complete frame-to-frame distribution.

## Packaged timing diagnostic

For GitHub-hosted Actions only, from the repository root. The first command runs synthetic cases alongside the existing soak fixtures. The second is an optional read-only follow-up in the same job after the combined full launcher and validator have succeeded.

```sh
python3 -B -m performance.ci.test_soak_windows -v
python3 -B -m performance.ci.soak_windows evidence/soak-combined-full records
```

The diagnostic requires a successful full receipt for this attempt, checks the build records and repeats the existing trace validation. It compares the computed summary with the receipt. The receipt covers aggregate values, not the individual timing observations. Use the original trace directly in that job. Keep the validator and its exit status authoritative.

Read ticks and frame intervals separately. For each, the JSON identifies the first worst window, including match, role, position in the round, whether the round followed a reopen and sampled heap. It counts windows whose p95 exceeded 50 ms by role and by first, interior, last or sole window. The longest consecutive run resets at a round boundary. These are counts of windows with different lengths and sample counts. Roles can have very different play time. A spike in the first window does not establish what caused it.

The additional `frameBudgetByRole` section reports NATO, EDC and spectator separately. For each role use the measured active milliseconds, observations and number of windows as denominators. Compare `windowsP95Over40Ms` (25 FPS frame budget) with `windowsP95Over50Ms` (legacy diagnostic). Subtract the latter from the former to count windows in (40, 50] ms. The streak is consecutive windows above 40 ms within a single round. A window exactly at the threshold does not count as over. Partial windows contribute their actual duration. The 50 ms simulation tick threshold stays unchanged.

For a window with N observations, the recorder uses the nearest rank at 95% and rounds durations up to tenths of a millisecond. If its p95 exceeds the chosen threshold, at least floor(N / 20) + 1 observations exceed it. Otherwise at most floor(N / 20) do. The report sums those lower and upper bounds across windows without averaging percentiles. A full-run p95, exact stall count and 1% low cannot be recovered from this trace. Use the separate integrated comparisons for M3.

## Isolated 256v256 fallback comparison

This separate Linux Actions trial observes Main's NATO Survival demo with TaCZ and Gore Ragdoll. Main's hosted-only launcher creates a fixed-seed world from Play and opens the real setup screen. The ordinary capacity jobs cover the random Quick demo button. Use a fresh job and world for each arm on one SHA, run and attempt. Keep the ordinary capacity job provider-free. Never include the observer in the playable jar or add a second client driver.

1. In hosted Downloads run `python3 -B performance/ci/test_capacity_search.py` alongside the existing profile fixtures. In the performance job compile `capacitySearchJar` and check that the observer classes and metadata are absent from the release jar.
2. Set `BA_CAPACITY_SEARCH` to `control` or `nearest` and run `bash main/hosted-capacity.sh mods` from the repository root. The launcher calls `bash performance/ci/stage-capacity-search.sh` immediately after the pinned mods. Only nearest turns on the bound search. Both use API v1 with two workers, one candidate, no grid or adaptive splitting, activity and local timings on, 3840 MiB heap, render and simulation distances 5 and frame cap 30. Keep seed 21010074, route, owner pose and active settings matched. Enemy movement, targeting, visibility, firing and respawns remain live.
3. Preserve each `evidence/capacity-search-<arm>/` folder including steps.log, validation.log and the three original PNGs. Require success of both jobs and visual review. Download each folder into `samples/control` or `samples/nearest` in a clean comparison job. With pipefail run `python3 -B performance/ci/capacity-search.py --compare samples/control samples/nearest | tee capacity-search.json`. Retain the JSON. This rechecks both raw logs against the hosted run and validation receipts. A passed validation establishes coverage only.

Battle ticks 1–40 warm up the server and renderer. Compare ticks 41–100, 101–160 and 161–220 separately and together. Main continues to at least 240 for cleanup. Integrated tick durations run from Pre HIGHEST to Post LOW after Main's orders and before the smoke driver's LOWEST census. Elapsed time includes gaps between ticks. Frame intervals are assigned by their closing render start. Report edge gaps, nearest-rank percentiles and reciprocal mean duration of the slowest rounded-up 1% of intervals. CPU is process CPU time divided by elapsed time in cores. Sampled heap includes the client. Java allocation counts include observer work. Missing thread allocation support is reported as -1 or an omitted counter.

At every fifth tick the compact row records live soldiers, pending replacements, cumulative processed deaths, successful replacements, collision checks, entity queries, worker batches pending, queued tasks, unprocessed deaths, retries, orders, fallback scans, setup nanoseconds, search nanoseconds and navigation requests in that order. The queue can change between samples. Compare total setup plus search time per fallback and total cost alongside orders, applied proposals, rejections, failures, backlog and allocation. Order groups separate zero, one and multiple returns. The simultaneous multiple loss and return group is a subset of multiple returns. Use the raw ticks and rows for further attribution. A coincidence of spikes cannot establish cause.

### Time after an order

For a paired trial with the phase observer, both arms must supply one `BA_CLIENT CAPACITY PHASES` JSON record after `CAPACITY_SEARCH RESULT` and before the tick 240 census. Schema 1 fixes the arm, match 1, 180 ordered `ticks` rows [battle tick, overworld ns, server Post ns] and 36 ordered `shots` rows [order tick, rifle shots since the previous order]. The first delta starts at the tick 40 boundary. Require ticks 41–220 without gaps and order ticks 45 through 220 in steps of five, including literal zeros for silence. Reconcile cumulative fire against the tick 60, 120 and 180 census and tick 100, 160 and 220 boundaries. Use the original revision's reader for older traces that lack these observations.

In each arm, `orderPhases.groups` pairs the 35 orders at 45 through 215 with offsets 0 through 4, crossing the existing 60-tick window boundaries when necessary. `leading` preserves 41–44 and `trailing` preserves the tick 220 order and its timing. Both edges remain in the overall sample and outside the grouped statistics. Each raw timing row contains the battle tick, original server tick duration, overworld duration and server Post duration in nanoseconds. Post spans the driver’s HIGHEST through LOWEST entry and includes observer overhead. Its endpoint is later than the original server measurement. Read the durations separately. The order's setup and fallback search duration must fit within Post and must fit alongside the overworld interval within the original tick. At tick 220, Post includes the time spent writing RESULT after the original server clock stopped. The unpaired trailing row retains that measurement.

Use `complete` for all complete groups and `byActivity` for the four combinations of firing versus silent and replacements versus none. Check group count and totals for orders, shots, navigation requests, deaths, returns and fallback scans before comparing offset +1 with offsets 0 and +2 through +4. An unobserved combination has count zero and null totals and offsets. No duration can be inferred for it. Navigation requests do not establish path computations. The observed timing association cannot isolate a cause or establish a gameplay speedup.

First rifle shot, processed soldier loss and same-generation return measure time from the first server tick of the battle. They do not identify an individual soldier or prove player contact or wait time. Report direction and regressions even when search work falls. A single 512-slot flat deployment cannot certify sustained capacity, other layouts, desktop FPS, individual redeployment latency or the M3 gate. Keep the optimized search opt-in pending review.

## Reading the evidence

- `tickP95Ms` measures integrated ServerTickEvent Pre to Post. `frameIntervalP95Ms` measures elapsed time between client render starts, including pacing and stalls. This is a frame interval, not GPU execution time. Both use 0.1 ms bins capped at 10 seconds. A paused window is unusable.
- The hosted checker reconciles each reported percentile against the exact count above 50 ms and the longest observed interval. For example, at 6,000 ticks, exactly 300 over budget can leave p95 at 50 ms. With 301 over budget it must exceed 50 ms. The 1% low FPS implies a mean duration for the slowest frames between the frame p99 and the longest rounded frame interval. These consistency checks reject contradictory evidence. Slow but consistent samples remain reportable.
- `sampledHeapBytes` is peak sampled JVM heap use, shared with rendering. It excludes native memory. `peakSoldiers` and `emptyPolls` use one-second world samples. `peakPending` and `peakQueued` use end-of-tick observations, which can miss short bursts. Compare accepted, applied, failed, rejected, expired and invalidated counter deltas. Invalidated candidates were discarded before application.
- Compare `submittedTasks` and `splitBatches` to `accepted`. Small matches typically use one task per update even with multiple workers. Main owns local fallback scans. Record its actual counts alongside the observer JSON. Discarded proposals and fallback searches measure different events. An absence of invalid applications needs an independent gameplay check.
- Report each run and the median of the three p95 values per variant, independently for frames and ticks. Compare lithium against baseline, targeting against baseline and both against lithium. Check whether the direction repeats across matched runs. Do not infer smooth rendering from faster simulation alone.
- Preserve the 50 ms p95 simulation budget, no invalid applications, no crashes and bounded backlog. A reduction in simulated tick time with poorer frame pacing requires investigation. Keep the targeting module optional when the benefit is unclear. No battle size is certified yet.
