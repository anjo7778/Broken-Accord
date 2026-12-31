"""Summarize a failed hosted client without exporting launcher text or local paths."""
from collections import deque
import os
from pathlib import Path
import re
import sys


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


def soak_errors(lines):
    """Bound each classification to one severity record. Never emit free text."""
    rules = {
        "narrator": ("narrator", "text2speech", "flite", "speech-dispatcher"),
        "linkage": ("unsatisfiedlinkerror", "noclassdeffounderror", "nosuchmethoderror"),
        "audio": ("openal", "soundengine"),
        "network": ("authlib", "sessionserver", "unknownhostexception", "connectexception"),
        "graphics": ("opengl", "glfw", "shader"),
        "resource": ("texture", "resourcepack", "resource reload"),
        "storage": ("saving world", "failed to save", "level.dat"),
        "main": ("brokenaccord", "ba_soak_failed"),
        "compat": ("tacz", "activeragdoll"),
    }
    rows = []
    phase, current = "startup", None
    for line in lines:
        if "BA_SOAK_COMPLETE " in line:
            phase = "shutdown"
        elif "BA_SOAK_LOADED " in line:
            phase = "loaded"
        elif "BA_SOAK_START " in line:
            phase = "battle"
        if re.search(r"/(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\]", line):
            current = None
            if "/ERROR]" in line or "/FATAL]" in line:
                if len(rows) == 12:
                    break
                current = set()
                rows.append((phase, current))
        if current is not None:
            lower = line.lower()
            current.update(key for key, terms in rules.items() if any(term in lower for term in terms))
    return [f"BA_SOAK_ERROR phase={stage} hints={','.join(sorted(tags)) or 'other'}"
            for stage, tags in rows]


if __name__ == "__main__":
    if (os.environ.get("GITHUB_ACTIONS"), os.environ.get("RUNNER_ENVIRONMENT"),
            os.environ.get("RUNNER_OS")) != ("true", "github-hosted", "Linux"):
        raise SystemExit("Hosted Linux client diagnostics only")
    root = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    packaged = sys.argv[1:] == ["--packaged"]
    logs = list(root.glob("ba-soak-*/launch.log" if packaged else "ba-client-*/launch.log"))
    if len(logs) != 1 or logs[0].resolve() != logs[0] or not logs[0].is_file():
        raise SystemExit("No unique disposable launcher log")
    with logs[0].open(errors="replace") as stream:
        for row in (soak_errors(stream) if packaged else summarize(stream)):
            print(row)
