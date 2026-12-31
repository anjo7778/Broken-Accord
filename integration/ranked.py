"""Check the optional three-candidate trial separately from the six acceptance suites."""
import json
import os
from pathlib import Path

from verify import game_count, hosted, require, targeting_trial


def main():
    hosted()
    log = (Path(os.environ["RUNNER_TEMP"]) / "ranked.log").read_text(errors="replace")
    marker = Path("performance/build/reports/brokenaccord/targeting.txt").read_text().strip()
    require(log.count("BUILD SUCCESSFUL") == 1 and "BUILD FAILED" not in log,
            "Ranked GameTest build did not complete")
    require(len(marker.splitlines()) == 1 and marker in log.splitlines(),
            "Missing matching ranked completion marker")
    record = {k: os.environ[k] for k in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")}
    record.update(scope="ranked diagnostic only", game_tests=game_count(log),
                  metrics=targeting_trial(log, marker, ranked=True))
    with Path("ranked.json").open("x", encoding="utf-8") as stream:
        json.dump(record, stream, sort_keys=True)
    print("BA_RANKED_DIAGNOSTIC verified", marker)


if __name__ == "__main__":
    main()
