"""Summarize a failed hosted client without exporting launcher text or local paths."""
from collections import deque
import os
from pathlib import Path
import re
import sys


def summarize(lines):
    traces = deque(maxlen=6)
    diagnostics = {}
    markers = 0
    last = "none"
    errors = 0
    for line in lines:
        if "BA_CLIENT " in line:
            markers += 1
        if "/ERROR]" in line or "/FATAL]" in line:
            errors += 1
        task = re.match(r"^> Task :(compileJava|compileClientSmoke|downloadAssets|prepareClientRun|runClient)(?=\s|$)", line)
        if task:
            last = task[1]
        # Gradle repeats javac errors in the failure summary. Keep unique project
        # source locations and a fixed category, never the path or diagnostic text.
        if len(diagnostics) < 6 and ".java:" in line and ": error:" in line:
            source = re.match(r"^\s*/[^:\r\n]+/src/(?:main|clientSmoke)/java/org/brokenaccord/"
                              r"(?:[\w$]+/)*([A-Za-z_$][A-Za-z0-9_$]{0,119}\.java):([1-9]\d{0,7}): error: (.*)", line)
            if source:
                kind = "missing_symbol" if source[3].startswith("cannot find symbol") else "other"
                diagnostics.setdefault((source[1], source[2], kind), None)
        # Only Java identifiers and line numbers. Drop messages, arguments and file paths.
        cause = re.match(r"^(?:Caused by: )?([\w.$]+(?:Exception|Error))(?::|\s*$)", line)
        if cause:
            traces.append([cause[1][:140]])
        elif traces and len(traces[-1]) < 9:
            frame = re.match(r"^\s+at (?:[^\s(]+/)?([\w.$<>]+)\([\w$]+\.java:(\d+)\)", line)
            if frame:
                traces[-1].append(f"{frame[1][:150]}:{frame[2][:8]}")
    return [f"BA_LAUNCH_SUMMARY task={last} markers={markers} errors={errors + len(diagnostics)}",
            *(f"BA_LAUNCH_COMPILE source={name}:{number} kind={kind}" for name, number, kind in diagnostics),
            *("BA_LAUNCH_TRACE " + " ".join(trace) for trace in traces)]


def soak_errors(lines):
    """Bound each classification to one severity record. Never emit free text."""
    rules = {
        "narrator": ("narrator", "text2speech", "flite", "speech-dispatcher"),
        "linkage": ("unsatisfiedlinkerror", "noclassdeffounderror", "nosuchmethoderror"),
        "audio": ("openal", "soundengine"),
        "network": ("authlib", "sessionserver", "unknownhostexception", "connectexception"),
        "closed-channel": ("closedchannelexception",),
        "packet": ("failed to send packet", "sending packet", "packetlistener", "packethandler",
                   "network.connection", "connection.send", "packetencoder", "packetdecoder"),
        "transport": ("io.netty.", "localchannel", "channelpipeline", "networkmanager"),
        "disconnect": ("disconnect", "closing connection", "connection closed"),
        "server-stop": ("stopserver", "stop server", "shutting down server", "stopping server"),
        "file-channel": ("filechannel", "regionfile", "chunkstorage", "ioworker", "filedispatcher"),
        "graphics": ("opengl", "glfw", "shader"),
        "resource": ("texture", "resourcepack", "resource reload"),
        "storage": ("saving world", "failed to save", "level.dat"),
        "main": ("brokenaccord", "ba_soak_failed"),
        "compat": ("tacz", "activeragdoll"),
    }
    rows = []
    phase, current, match, server = "startup", None, None, None
    phases = {"TITLE", "LOADING", "READY", "ACTIVE", "RESULT", "QUIT", "REOPEN", "DONE",
              "PAUSE", "RETURN_CLICK", "SAVE_CLOSED", "OPEN_SAVE", "PREFLIGHT"}
    for line in lines:
        # A phase marker describes the last observed callback, not the exact time of disconnect.
        # Plain stdout markers also end an exception block even without a log level.
        if "BA_SOAK_" in line:
            current = None
        marker = re.search(r"\bBA_SOAK_PHASE ([A-Z_]{1,32})(?=\s|$)", line)
        # Server lifecycle reports may arrive between two client observations.
        if marker and marker[1] in ("SERVER_STOPPING", "SERVER_STOPPED"):
            server = marker[1].lower()
        elif marker and marker[1] in phases:
            phase = marker[1].lower()
            if phase in ("loading", "open_save", "ready"):
                server = None
        elif "BA_SOAK_PREFLIGHT rounds=" in line:
            phase = "preflight"
        elif "BA_SOAK_COMPLETE " in line:
            phase = "shutdown"
        elif "BA_SOAK_LOADED " in line:
            phase = "loaded"
        elif "BA_SOAK_START " in line:
            phase = "battle"
            start = re.search(r"\bBA_SOAK_START match=(\d{1,6}) role=(?:NATO|EDC)\s*$", line)
            match = start[1] if start else None
        elif "BA_SOAK_RESULT " in line:
            phase = "result"
        elif "BA_SOAK_LIVE audit=clean " in line:
            phase = "clean"
        if re.search(r"/(?:TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\]", line):
            current = None
            if "/ERROR]" in line or "/FATAL]" in line:
                if len(rows) == 12:
                    break
                current = set()
                # Only report fixed categories. Never echo logger names, paths or messages.
                thread = re.search(r"\[(Render|Server|Netty|Worker)\b[^/\]]{0,64}/(?:ERROR|FATAL)\]", line)
                origin = thread[1].lower() if thread else "other"
                context = f" lastMatch={match} thread={origin}" if match else ""
                if server:
                    context += f" lastServerPhase={server}"
                rows.append((phase, current, context))
        if current is not None:
            lower = line.lower()
            current.update(key for key, terms in rules.items() if any(term in lower for term in terms))
    return [f"BA_SOAK_ERROR phase={stage} hints={','.join(sorted(tags)) or 'other'}{context}"
            for stage, tags, context in rows]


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
