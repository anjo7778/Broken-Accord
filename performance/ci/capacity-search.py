"""Run after Main's image checks or compare two fresh artifacts in one hosted workflow."""
import json
import os
import sys

from capacity_evidence import ARMS, compare, read, require

try:
    require(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("RUNNER_OS") == "Linux"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted", "hosted Linux required")
    if len(sys.argv) == 4 and sys.argv[1] == "--compare":
        print(json.dumps(compare(*sys.argv[2:]), sort_keys=True, indent=2, allow_nan=False))
    elif len(sys.argv) == 3 and sys.argv[1] in ARMS:
        require(os.environ.get("BA_CAPACITY_SEARCH") == sys.argv[1], "launcher arm")
        print(read(sys.argv[2], sys.argv[1])[2])
    else:
        sys.exit("Expected control|nearest steps.log or --compare control-folder nearest-folder")
except (ValueError, KeyError, TypeError, IndexError, OSError) as error:
    sys.exit(f"Invalid capacity search evidence: {error}")
