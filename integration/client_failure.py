"""Summarize a failed hosted client without exporting launcher text or local paths."""
from collections import deque
import os
from pathlib import Path
import re


def summarize(lines):
    traces = deque(maxlen=6)
    markers = 0
    last = "none"
    errors = 0
    for line in lines:
        if "BA_CLIENT " in line:
            markers += 1
        if "/ERROR]" in line or "/FATAL]" in line:
            errors += 1
        for step in ("compileJava", "downloadAssets", "prepareClientRun", "runClient"):
            if line.startswith("> Task :" + step):
                last = step
        # Only Java identifiers and line numbers. Drop messages, arguments and file paths.
        cause = re.match(r"^(?:Caused by: )?([\w.$]+(?:Exception|Error))(?::|\s*$)", line)
        if cause:
            traces.append([cause[1][:140]])
        elif traces and len(traces[-1]) < 9:
            frame = re.match(r"^\s+at (?:[^\s(]+/)?([\w.$<>]+)\([\w$]+\.java:(\d+)\)", line)
            if frame:
                traces[-1].append(f"{frame[1][:150]}:{frame[2][:8]}")
    return [f"BA_LAUNCH_SUMMARY task={last} markers={markers} errors={errors}",
            *("BA_LAUNCH_TRACE " + " ".join(trace) for trace in traces)]


if __name__ == "__main__":
    if (os.environ.get("GITHUB_ACTIONS"), os.environ.get("RUNNER_ENVIRONMENT"),
            os.environ.get("RUNNER_OS")) != ("true", "github-hosted", "Linux"):
        raise SystemExit("Hosted Linux client diagnostics only")
    root = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    logs = list(root.glob("ba-client-*/launch.log"))
    if len(logs) != 1 or logs[0].resolve() != logs[0] or not logs[0].is_file():
        raise SystemExit("No unique disposable launcher log")
    with logs[0].open(errors="replace") as stream:
        for row in summarize(stream):
            print(row)
