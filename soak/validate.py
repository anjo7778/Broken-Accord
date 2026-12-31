"""Check one packaged V0.1 client trace against this hosted attempt's build records."""

import argparse
import json
import math
import os
from pathlib import Path
import re
import sys


MAIN = "brokenaccord-0.1.0.jar"
PROVIDER = "brokenaccord-performance-1.0.0.jar"
PINS = {
    "tacz.jar": "b7e1ce718ae38d62fa20d50708038265128350c1f9b363c21ca084613c8d6ce1",
    "gore.jar": "ff2a28746a1a7b3cf465671832a931de8d69ab775cafe37450107d10b4fad05f",
}
# Names match the staged jars in ci/mods.sh and integration/verify.py.
VARIANTS = {
    "standalone": (), "rifle": ("tacz.jar",), "mods": tuple(PINS),
    "rifle-performance": ("tacz.jar", PROVIDER), "combined": (*PINS, PROVIDER),
}
SIZES = {"full": 8, "small": 4, "tiny": 2}
IDENTITY = {"GITHUB_SHA": "[0-9a-f]{40}", "GITHUB_RUN_ID": "[1-9][0-9]*",
            "GITHUB_RUN_ATTEMPT": "[1-9][0-9]*"}
ROLES = {"nato", "edc", "spectator"}
MIN_ACTIVE_MS = 1_800_000
MAX_WINDOW_MS = 15_000
MAX_RESTART_MS = 60_000


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def unique_object(pairs):
    obj = dict(pairs)
    require(len(pairs) == len(obj), "duplicate JSON key")
    return obj


def read_json(path):
    with path.open(encoding="utf-8") as stream:
        return json.load(stream, object_pairs_hook=unique_object)


def fields(obj, names, where):
    require(isinstance(obj, dict), f"{where}: expected object")
    expected = set(names.split())
    missing = expected - obj.keys()
    require(not missing, f"{where}: missing {', '.join(sorted(missing))}")
    require(expected == obj.keys(), f"{where}: unexpected fields")


def integer(obj, key, minimum=0):
    value = obj.get(key)
    require(type(value) is int and value >= minimum, f"invalid {key}")
    return value


def hosted(env):
    require(env.get("GITHUB_ACTIONS") == "true" and env.get("RUNNER_ENVIRONMENT") == "github-hosted"
            and env.get("RUNNER_OS") == "Linux", "GitHub-hosted Linux only")


def check_identity(record, env):
    require(isinstance(record, dict), "expected evidence object")
    for key, pattern in IDENTITY.items():
        value = env.get(key)
        require(isinstance(value, str) and re.fullmatch(pattern, value)
                and record.get(key) == value, f"missing or mismatched {key}")


def expected_jars(directory, env, variant):
    jars = {}
    for name in (MAIN, *VARIANTS[variant]):
        if name in PINS:
            jars[name] = PINS[name]
            continue
        suite = "main" if name == MAIN else "performance"
        record = read_json(directory / f"evidence-{suite}-{env['GITHUB_RUN_ATTEMPT']}"
                           / "integration.json")
        check_identity(record, env)
        require(record.get("suite") == suite and record.get("passed") is True
                and record.get("start_scale") == "full" and integer(record, "suite_exit") == 0,
                f"{suite}: incomplete build")
        package = record.get("packaged")
        require(isinstance(package, dict) and package.keys() == {name}
                and isinstance(package[name], str) and re.fullmatch("[0-9a-f]{64}", package[name]),
                f"{suite}: missing packaged jar digest")
        jars.update(package)
    return jars


def check_round(row, index, bots):
    fields(row, "matchId role natoDeployed edcDeployed playerDeaths winner freshStart "
           "remainingSoldiers remainingArrows reopenedAfter samples", f"round {index}")
    require(row["role"] in ROLES and row["winner"] in ("nato", "edc"),
            "missing role or natural result")
    require(integer(row, "natoDeployed") == integer(row, "edcDeployed") == bots,
            "deployment size mismatch")
    deaths = integer(row, "playerDeaths")
    require(row["role"] != "spectator" or deaths == 0, "spectator death")
    require(row["freshStart"] is True and integer(row, "remainingSoldiers") == 0
            and integer(row, "remainingArrows") == 0, "dirty start or cleanup")
    require(type(row["reopenedAfter"]) is bool, "invalid reopen flag")
    samples = row["samples"]
    require(isinstance(samples, list) and samples, "missing samples")
    return integer(row, "matchId", 1)


def check_window(sample, where):
    fields(sample, "fromMs toMs ticks frames sampledHeapBytes tickP95Ms frameIntervalP95Ms", where)
    start, end = integer(sample, "fromMs"), integer(sample, "toMs")
    require(0 < end - start <= MAX_WINDOW_MS, "invalid sample duration")
    for key in ("ticks", "frames", "sampledHeapBytes"):
        integer(sample, key, 1)
    for key in ("tickP95Ms", "frameIntervalP95Ms"):
        value = sample[key]
        require(type(value) in (int, float) and math.isfinite(value) and value > 0,
                f"invalid {key}")
    return start, end


def measure(rounds, bots):
    require(isinstance(rounds, list) and len(rounds) >= 4, "need at least four rounds")
    roles = set()
    active = previous = deaths = reopens = windows = 0
    prior_id = None
    peak_heap = worst_tick = worst_frame = 0
    for index, row in enumerate(rounds, 1):
        ident = check_round(row, index, bots)
        require(prior_id is None or ident == prior_id + 1, f"round {index}: nonconsecutive matchId")
        prior_id = ident
        roles.add(row["role"])
        deaths += row["playerDeaths"]
        reopens += row["reopenedAfter"]
        for offset, sample in enumerate(row["samples"]):
            where = f"round {index}, sample {offset + 1}"
            start, end = check_window(sample, where)
            # Deliberate transitions are bounded and earn no active time.
            allowance = MAX_RESTART_MS if index > 1 and offset == 0 else 0
            require(0 <= start - previous <= allowance, f"{where}: gap or overlap")
            previous = end
            active += end - start
            windows += 1
            peak_heap = max(peak_heap, sample["sampledHeapBytes"])
            worst_tick = max(worst_tick, sample["tickP95Ms"])
            worst_frame = max(worst_frame, sample["frameIntervalP95Ms"])
    require(roles == ROLES and deaths > 0 and reopens > 0, "missing role, player death or reopen")
    require(active >= MIN_ACTIVE_MS, f"only {active} ms of measured active play")
    return dict(activeMs=active, samples=windows, rounds=len(rounds), cleanRestarts=len(rounds) - 1,
                playerDeaths=deaths, reopens=reopens, peakSampledHeapBytes=peak_heap,
                maxWindowTickP95Ms=worst_tick, maxWindowFrameIntervalP95Ms=worst_frame)


def validate(trace, directory, variant, scale, client_exit, env):
    hosted(env)
    require(type(client_exit) is int and client_exit == 0, "client failed")
    check_identity(trace, env)
    fields(trace, "GITHUB_SHA GITHUB_RUN_ID GITHUB_RUN_ATTEMPT packaged launch minecraft neoforge "
           "java variant scale botsPerSide tickets secondsPerSector rounds end errors "
           "soldierFallbacks targetingFailures", "trace")
    require(trace["launch"] == "packaged-singleplayer" and trace["minecraft"] == "1.21.1"
            and trace["neoforge"] == "21.1.262" and integer(trace, "java") == 21,
            "wrong client or runtime")
    require(trace["variant"] == variant and trace["scale"] == scale, "unexpected variant or scale")
    bots = integer(trace, "botsPerSide", 1)
    require(bots == SIZES[scale], "wrong botsPerSide")
    require(integer(trace, "tickets", 1) <= 1000 and 10 <= integer(trace, "secondsPerSector") <= 3600,
            "invalid battle settings")
    require(trace["packaged"] == expected_jars(directory, env, variant), "loaded jar mismatch")
    require(trace["end"] == "complete" and all(integer(trace, k) == 0 for k in
            ("errors", "soldierFallbacks", "targetingFailures")), "failed or incomplete client trace")
    metrics = measure(trace["rounds"], bots)
    full = scale == "full" and env.get("START_SCALE", "full") == env.get("BA_SCALE", "full") == "full"
    return {**{key: trace[key] for key in IDENTITY}, "variant": variant, "scale": scale,
            "botsPerSide": bots, "packaged": trace["packaged"], **metrics,
            "classification": "full" if full else "reduced", "passed": full}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace", type=Path)
    parser.add_argument("evidence", type=Path, help="root containing evidence-SUITE-ATTEMPT folders")
    parser.add_argument("--variant", choices=VARIANTS, required=True)
    parser.add_argument("--scale", choices=SIZES, required=True)
    parser.add_argument("--client-exit", type=int, required=True)
    args = parser.parse_args()
    try:
        result = validate(read_json(args.trace), args.evidence, args.variant, args.scale,
                          args.client_exit, os.environ)
    except (OSError, ValueError, TypeError, OverflowError, RecursionError) as error:
        print(f"BA_SOAK_INVALID {error}", file=sys.stderr)
        return 1
    print(json.dumps(result, sort_keys=True))
    return 0 if result["passed"] else 2


if __name__ == "__main__":
    sys.exit(main())
