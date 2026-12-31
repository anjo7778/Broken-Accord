"""Recheck hosted spectator diagnostics. Never produce M3 records."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from profile_evidence import check_resources, extras, paired_trial, timed_empty_ticks

if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("RUNNER_ENVIRONMENT") != "github-hosted":
    sys.exit("Hosted Actions only")

variants = ("baseline", "lithium", "targeting", "both")
worker_pair = sys.argv[1:2] == ["--worker-pair"]
if worker_pair and len(sys.argv) != 5:
    sys.exit("Supply spectator artifacts in order: baseline, two workers, four workers")
pair = sys.argv[1:2] == ["--ranked-pair"]
if pair and len(sys.argv) != 4:
    sys.exit("Supply targeting artifacts in candidate order: 1, 3")
optimizer_pair = sys.argv[1:2] == ["--optimizer-pair"]
if optimizer_pair and (len(sys.argv) != 5 or sys.argv[2] not in extras):
    sys.exit("Supply an isolated optimizer name, a plain baseline and its trial")
activity_pair = sys.argv[1:2] == ["--activity-pair"]
if activity_pair and len(sys.argv) != 4:
    sys.exit("Supply isolated activity artifacts in order: baseline, targeting")
local_pair = sys.argv[1:2] == ["--local-pair"]
if local_pair and len(sys.argv) != 4:
    sys.exit("Supply local search trials in order: control, nearest")
if not pair and not activity_pair and not local_pair and not optimizer_pair and len(sys.argv) != 5:
    sys.exit("Supply four spectator artifact directories from this attempt")
origin = {k: os.environ["GITHUB_" + k] for k in ("SHA", "RUN_ID", "RUN_ATTEMPT")}
validator = Path(__file__).resolve().with_name("check-profile.py")
env = dict(os.environ, BA_PROFILE_MODE="spectator", BA_PROFILE_DRIVE="spectator-8",
           BA_PROFILE_SECONDS="60", BA_TARGET_OWNER="builtin", BA_OPTIONAL_OPTIMIZER="none")


def read_sample(directory, candidates=None, *, trial="none", workers="", local_mode="off"):
    trace = directory / "trace.log"
    text = trace.read_text(encoding="utf-8")
    starts = re.findall(r"BA_PROFILE_BEGIN variant=(\w+) mode=spectator seconds=60\b", text)
    if (len(starts) != 1 or starts[0] not in variants or "BA_SPECTATOR_FAILED" in text
            or text.count("BA_SPECTATOR_FRONT sector=1 sectors=12") != 1
            or len(re.findall(r"BA_SPECTATOR_DONE bots=8 sectors=12 warmup=200 "
                              r"lastSector=(?:[1-9]|1[0-2]) end=elapsed\b", text)) != 1):
        sys.exit("Incomplete spectator launch")
    variant = starts[0]
    if worker_pair and variant != ("targeting" if workers else "baseline"):
        sys.exit("Worker comparison requires baseline then two targeting trials")
    if candidates is not None and variant != "targeting":
        sys.exit("Ranked pair requires targeting alone in both jobs")
    if optimizer_pair and variant != "baseline":
        sys.exit("Optimizer pair requires the baseline gameplay stack")
    if activity_pair and variant != ("baseline" if candidates is None else "targeting"):
        sys.exit("Activity pair requires baseline then targeting")
    expected = dict(env, BA_OPTIONAL_OPTIMIZER=trial, BA_PROFILE_WORKERS=workers,
                    BA_PROFILE_ACTIVITY="true" if activity_pair or local_pair else "false",
                    BA_PROFILE_LOCAL_SEARCH=local_mode)
    if candidates is not None:
        expected["BA_PROFILE_CANDIDATES"] = str(candidates)
    check = subprocess.run([sys.executable, "-B", validator, variant, trace],
                           env=expected, capture_output=True, text=True, timeout=20)
    if check.returncode:
        sys.exit(f"{variant} trace rejected: {check.stderr.strip()}")
    if trial == "none":
        receipt = "BA_SPECTATOR_VERIFIED " + " ".join((*origin.values(), variant)) + "\n"
    else:
        receipt = "BA_OPTIMIZER_VERIFIED " + " ".join((*origin.values(), trial)) + "\n"
    if (directory / "validation.log").read_text(encoding="utf-8") != check.stdout + receipt:
        sys.exit(f"{variant} validation or attempt differs")
    row = json.loads(check.stdout.splitlines()[0])
    # check-profile reconciled the one pre-launch marker with the measured match.
    if (row.get("rosterTrace") != "verified" or row["startBattleTick"] != 200 + row["warmup"]["waitTicks"]
            or row["peakSoldiers"] > 16 or not row["sampleId"]):
        sys.exit(f"{variant} requires a verified 8v8 window after warmup")
    if row["heapLimit"] != 3840 * 1024 * 1024:
        sys.exit(f"{variant} did not use the 3840 MiB diagnostic heap limit")
    check_resources(row)
    return row


common = ("gameMode", "seed", "dimension", "botsPerSide", "startSector", "startBattleTick", "width", "height",
          "guiScale", "frameLimit", "vsync", "renderDistance", "simulationDistance", "entityDistance",
          "graphics", "processors", "heapLimit", "java", "neoforge", "brokenaccord", "tacz", "activeragdoll")


def pair_conditions(left, right, name, settings=(*common, "brokenaccord_performance", "workers", "grid", "adaptive")):
    if left["sampleId"] == right["sampleId"]:
        sys.exit(f"Reused {name} sample")
    for key in settings:
        if left[key] != right[key]:
            sys.exit(f"Cannot match {name} pair: different {key}")
    for row in (left, right):
        if (row["grid"] or row["adaptive"] or row["peakSoldiers"] != 16
                or row["startSector"] != 1 or row["frameLimit"] != 30
                or (row["width"], row["height"]) != (1280, 720)
                or row["splitBatches"] or row["onePercentLowFps"] <= 0):
            sys.exit(f"Unexpected {name} pair settings or workload")
    return {k: left[k] for k in settings}


def pacing_delta(left, right):
    return {k: round(right[k] - left[k], 3) for k in (
        "tickP95Ms", "tickP99Ms", "frameIntervalP95Ms", "frameIntervalP99Ms", "onePercentLowFps")}


def compare_optimizer(baseline, trial, name):
    settings = pair_conditions(baseline, trial, "optimizer")
    differences = pacing_delta(baseline, trial)
    differences["sampledHeapBytes"] = trial["sampledHeapBytes"] - baseline["sampledHeapBytes"]
    # CPU duration is optional on this JVM. Missing measurements are never zero.
    cpu = [row.get("processCpuSeconds") for row in (baseline, trial)]
    differences["processCpuSeconds"] = round(cpu[1] - cpu[0], 3) if None not in cpu else None
    return dict(scope="hosted isolated optimizer diagnostic only", origin=origin, conditions=settings,
                optimizer=name, observedVersion=trial[name], visualReview="pending",
                trialMinusBaseline=differences, baseline=baseline, trial=trial)


def compare_ranked(single, ranked):
    conditions = pair_conditions(single, ranked, "ranked")
    # Applied proposals can include actors without an order. Count fallback searches
    # from Main directly. Neither failed proposals nor alternates measure scans saved.
    def fallback_percent(row):
        return 100 * row["battle"]["fallbackScans"] / row["battle"]["orders"]

    def checks(row):
        # Count attempted pairs, not unique actors. A failed seeker check skips
        # the target lookup. Proposals skipped after success cost neither check.
        attempted = row["applied"] + row["invalidated"]
        return dict(attemptedPairs=attempted,
                    targetLookups=attempted - row["invalidSeeker"],
                    firstApplied=row["applied"] - row["alternateApplied"],
                    alternateApplied=row["alternateApplied"],
                    attemptsPerOrder=round(attempted / row["battle"]["orders"], 3))

    rows = {"single": single, "ranked": ranked}
    differences = pacing_delta(single, ranked)
    differences.update(paired_trial(ranked, single)["delta"])
    return dict(scope="hosted ranked targeting diagnostic only", origin=origin,
                conditions=conditions,
                alternateObserved=ranked["alternateApplied"] > 0,
                fallbackPercent={key: round(fallback_percent(row), 3) for key, row in rows.items()},
                liveChecks={key: checks(row) for key, row in rows.items()},
                timedEmptyTicks={key: timed_empty_ticks(row) for key, row in rows.items()},
                rankedMinusSingle=differences, single=single, ranked=ranked)


if local_pair:
    from activity_evidence import highlights
    from local_evidence import compare_local
    control = read_sample(Path(sys.argv[2]), 1, local_mode="control")
    nearest = read_sample(Path(sys.argv[3]), 1, local_mode="nearest")
    settings = pair_conditions(control, nearest, "local search")
    settings.update(candidates=1, particleSetting=control["activity"]["particleSetting"])
    if nearest["activity"]["particleSetting"] != settings["particleSetting"]:
        sys.exit("Cannot match local search pair: different particles")
    result = dict(scope="hosted 8v8 fallback comparison", origin=origin,
                  conditions=settings, control=control, nearest=nearest,
                  observations=dict(control=highlights(control), nearest=highlights(nearest)),
                  fallbackWork=compare_local(control, nearest),
                  nearestMinusControl=pacing_delta(control, nearest) | paired_trial(nearest, control)["delta"])
    print(json.dumps(result, indent=2, allow_nan=False))
    sys.exit(0)


if activity_pair:
    from activity_evidence import highlights
    baseline = read_sample(Path(sys.argv[2]))
    targeting = read_sample(Path(sys.argv[3]), 1)
    settings = pair_conditions(baseline, targeting, "activity", common)
    settings["particleSetting"] = baseline["activity"]["particleSetting"]
    if targeting["activity"]["particleSetting"] != settings["particleSetting"]:
        sys.exit("Cannot match activity pair: different particles")
    result = dict(scope="hosted 8v8 activity observations only, no causal inference", origin=origin,
                  conditions=settings, baseline=baseline, targeting=targeting,
                  observations=dict(baseline=highlights(baseline), targeting=highlights(targeting)),
                  targetingMinusBaseline=pacing_delta(baseline, targeting) | paired_trial(targeting, baseline)["delta"])
    print(json.dumps(result, indent=2, allow_nan=False))
    sys.exit(0)


if worker_pair:
    baseline = read_sample(Path(sys.argv[2]))
    two = read_sample(Path(sys.argv[3]), 1, workers="2")
    four = read_sample(Path(sys.argv[4]), 1, workers="4")
    for row in (two, four):
        pair_conditions(baseline, row, "worker", common)
    settings = pair_conditions(two, four, "worker", (*common, "brokenaccord_performance", "candidates"))

    def means(row):
        totals = row["providerTiming"]
        # Each completed batch has one part in these short 8v8 trials.
        return {k.removesuffix("Nanos"): round(v / totals["batches"] / 1000, 3)
                for k, v in totals.items() if k.endswith("Nanos")}

    def delta(left, right):
        return pacing_delta(right, left) | paired_trial(left, right)["delta"]

    result = dict(scope="hosted unsplit 8v8 targeting diagnostic only", origin=origin,
                  conditions=settings, meanMicrosPerBatch=dict(two=means(two), four=means(four)),
                  twoMinusBaseline=delta(two, baseline), fourMinusBaseline=delta(four, baseline),
                  fourMinusTwo=delta(four, two), baseline=baseline, two=two, four=four)
    print(json.dumps(result, indent=2, allow_nan=False))
    sys.exit(0)


if pair or optimizer_pair:
    if pair:
        result = compare_ranked(read_sample(Path(sys.argv[2]), 1), read_sample(Path(sys.argv[3]), 3))
    else:
        name = sys.argv[2]
        result = compare_optimizer(read_sample(Path(sys.argv[3])), read_sample(Path(sys.argv[4]), trial=name), name)
    print(json.dumps(result, indent=2, allow_nan=False))
    sys.exit(0)

samples = {}
conditions = {}
identities = set()
for directory in sys.argv[1:]:
    row = read_sample(Path(directory))
    variant = row["variant"]
    if variant in samples or row["sampleId"] in identities:
        sys.exit("Duplicate spectator sample or variant")
    identities.add(row["sampleId"])
    settings = {k: row[k] for k in common}
    if variant in ("targeting", "both"):
        settings.update({k: row[k] for k in ("brokenaccord_performance", "workers", "grid",
                                             "adaptive", "candidates")})
    if variant in ("lithium", "both"):
        settings["lithium"] = row["lithium"]
    for key, value in settings.items():
        if conditions.setdefault(key, value) != value:
            sys.exit(f"Cannot match {variant}: different {key}")
    samples[variant] = row

deltas, pairs = {}, {}
for left, right in (("lithium", "baseline"), ("targeting", "baseline"),
                    ("both", "lithium"), ("both", "targeting")):
    name = left + "_minus_" + right
    deltas[name] = {
        k: round(samples[left][k] - samples[right][k], 3)
        for k in ("tickP95Ms", "frameIntervalP95Ms", "tickP99Ms", "frameIntervalP99Ms")}
    pairs[name] = paired_trial(samples[left], samples[right])
empty = {variant: timed_empty_ticks(row) for variant, row in samples.items()}
print(json.dumps(dict(scope="hosted spectator diagnostic only", origin=origin, conditions=conditions,
                      observedDeltaMs=deltas, observedPairs=pairs, timedEmptyTicks=empty, variants=samples),
                 indent=2, allow_nan=False))
