"""Check additive live fallback work against the measured spectator battle."""
import sys

PROVIDER = ("searches", "rosterEntries", "distances", "predicates", "blockedNearest", "selected",
            "resizes", "boundPasses", "boundSearches", "warmupBindings", "warmupSetupNanos", "bindings")
DIRECT = ("localDistances", "localPredicates")
TIMING = ("localSetupNanos", "localSearchNanos")


def check_local(row, mode, *, roster_limit=16):
    if mode == "off":
        if "localSearch" in row:
            sys.exit("Unexpected local search evidence")
        return
    data = row.get("localSearch")
    if (mode not in ("control", "nearest") or row["variant"] != "targeting" or "activity" not in row
            or not isinstance(data, dict) or data.get("mode") != mode):
        sys.exit("Local search requires matched targeting activity")
    required = set(PROVIDER + DIRECT + TIMING)
    if "serverAllocatedBytes" in data:
        required.add("serverAllocatedBytes")
    count = row["battle"]["fallbackScans"]
    found = row["battle"]["localTargets"]
    if (set(data) != required | {"mode"} or any(type(data[k]) is not int or data[k] < 0 for k in required)
            or not 0 < found <= count or data.get("localSearchNanos") == 0
            or (mode == "nearest" and data.get("localSetupNanos") == 0)):
        sys.exit("Invalid local search counters")
    if mode == "control":
        if (any(data[k] for k in PROVIDER)
                or not found <= data["localPredicates"] <= data["localDistances"] <= count * roster_limit
                or data["localDistances"] < count):
            sys.exit("Missing or contaminated original loop")
    elif (any(data[k] for k in DIRECT)
          or data["searches"] != count or data["selected"] != found
          or data["boundSearches"] != count or not 0 < data["boundPasses"] <= row["ticks"]
          or data["warmupBindings"] != 1 or not data["warmupSetupNanos"] or data["bindings"] != 0
          or not found <= data["predicates"] <= data["distances"]
          or not data["distances"] + count <= data["rosterEntries"] <= count * roster_limit
          or data["blockedNearest"] > min(count, data["predicates"])
          or data["resizes"] > 5):
        sys.exit("Incomplete or mixed nearest search coverage")


def workload(row):
    data = row["localSearch"]
    count = row["battle"]["fallbackScans"]
    result = dict(searches=count, selected=row["battle"]["localTargets"],
                  distancesPerSearch=round((data["localDistances"] + data["distances"]) / count, 3),
                  predicatesPerSearch=round((data["localPredicates"] + data["predicates"]) / count, 3),
                  serverAllocatedBytes=data.get("serverAllocatedBytes"))
    if data["mode"] == "nearest":
        # Exact comparison to an exhaustive scan of these same rosters. Unlike
        # the observed timing difference, this is independent of battle variance.
        result["skippedAlliedDistances"] = data["rosterEntries"] - data["distances"]
    result["microsPerSearchIncludingSetup"] = round(sum(data[k] for k in TIMING) / count / 1000, 3)
    return result


def compare_local(control, nearest):
    left, right = workload(control), workload(nearest)
    # Setup is part of the cost even on passes where every bot received a proposal.
    return dict(control=left, nearest=right,
                nearestMinusControl={k: round(right[k] - left[k], 3) for k in left
                                     if left[k] is not None and right[k] is not None})
