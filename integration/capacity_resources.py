"""Run the hosted deployment and preserve launcher resource totals even on failure."""

import os
from pathlib import Path
import resource
import subprocess
import sys
import time


def main():
    if (os.environ.get("GITHUB_ACTIONS"), os.environ.get("RUNNER_ENVIRONMENT"),
            os.environ.get("RUNNER_OS")) != ("true", "github-hosted", "Linux"):
        sys.exit("Hosted Linux capacity checks only")
    if len(sys.argv) != 2 or sys.argv[1] not in ("standalone", "mods"):
        sys.exit("Expected standalone or mods")
    variant = sys.argv[1]
    arm = os.environ.get("BA_CAPACITY_SEARCH")
    if arm is not None and (variant != "mods" or arm not in ("control", "nearest")):
        sys.exit("Unknown capacity comparison arm or variant")
    folder = Path("evidence") / (f"capacity-search-{arm}" if arm else f"capacity-{variant}")

    start = time.monotonic()
    result = subprocess.run(["bash", "main/hosted-capacity.sh", variant])
    # Includes setup and build work. Linux reports the largest single child RSS,
    # not concurrent memory or the client heap. Gameplay windows are read separately.
    usage = resource.getrusage(resource.RUSAGE_CHILDREN)
    summary = (f"BA_CAPACITY_RESOURCE exit={result.returncode} wallSec={time.monotonic()-start:.3f} "
               f"userSec={usage.ru_utime:.3f} systemSec={usage.ru_stime:.3f} "
               f"maxChildRssKiB={usage.ru_maxrss}")
    print(summary)
    if folder.is_dir():
        (folder / "resources.log").write_text(summary + "\n", encoding="utf-8")
    return result.returncode if result.returncode >= 0 else 128 - result.returncode


if __name__ == "__main__":
    sys.exit(main())
