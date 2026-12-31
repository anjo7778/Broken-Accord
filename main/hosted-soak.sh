#!/usr/bin/env bash
# From the repository root, on a fresh GitHub-hosted runner with inspected first-party jars.
# Arguments: variant scale jar-directory suite-record-directory compile|run
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted && ${RUNNER_OS:-} == Linux ]]
variant=${1:?variant required}
scale=${2:?scale required}
jars=${3:?inspected jars required}
records=${4:?reconciled suite records required}
mode=${5:?compile or run required}
case "$variant" in standalone|rifle|mods|rifle-performance|combined) ;; *) exit 2 ;; esac
case "$scale" in full|small|tiny) ;; *) exit 2 ;; esac
case "$mode" in compile|run) ;; *) exit 2 ;; esac
case "${BA_SOAK_PREFLIGHT:-0}" in
  0) ;;
  1) [[ "$mode" == run && "$variant" == combined && "$scale" == full ]] ;;
  *) exit 2 ;;
esac
export BA_SOAK_HOME BA_SCALE="$scale" BA_SOAK_VARIANT="$variant"
export LIBGL_ALWAYS_SOFTWARE=1 ALSOFT_DRIVERS=null
BA_SOAK_HOME=$(mktemp -d "${RUNNER_TEMP:?}/ba-soak-XXXXXXXX")
mkdir "$BA_SOAK_HOME/stage"
if [[ "$mode" == compile ]]; then
  # The Main suite already has its own inspected jar and record. No cross-job upload needed.
  [[ "$variant" == standalone && "$scale" == full ]]
  local_record="$BA_SOAK_HOME/records/evidence-main-${GITHUB_RUN_ATTEMPT:?}"
  mkdir -p "$local_record"
  cp "$records/integration.json" "$local_record/integration.json"
  records="$BA_SOAK_HOME/records"
fi
if [[ $variant != standalone ]]; then bash ci/mods.sh; fi
python3 -B - "$jars" "$records" <<'PY'
import hashlib, os, shutil, sys
from pathlib import Path
from soak.validate import PINS, expected_jars, hosted

hosted(os.environ)
jars, records = map(Path, sys.argv[1:])
stage = Path(os.environ["BA_SOAK_HOME"]) / "stage"
files = expected_jars(records, os.environ, os.environ["BA_SOAK_VARIANT"])
for name, digest in files.items():
    original = (Path(os.environ["RUNNER_TEMP"]) / "compat" if name in PINS else jars) / name
    if original.is_symlink() or not original.is_file():
        raise SystemExit("Missing staged file: " + name)
    shutil.copyfile(original, stage / name)
    with (stage / name).open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
            raise SystemExit("Wrong staged file: " + name)
print("BA_SOAK_STAGED", sorted(files))
PY
if [[ "$mode" == compile ]]; then
  bash main/gradlew -p main/packaged --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3G classes
  exit 0
fi
out="$PWD/evidence/soak-$variant-$scale"
mkdir -p "$PWD/evidence"
mkdir "$out"
cat > "$BA_SOAK_HOME/options.txt" <<'OPTIONS'
version:3955
onboardAccessibility:false
pauseOnLostFocus:false
renderDistance:5
simulationDistance:5
guiScale:2
maxFps:30
enableVsync:false
tutorialStep:none
OPTIONS
log="$BA_SOAK_HOME/launch.log"
rc=0
timeout -k 30s 55m xvfb-run -a -s '-screen 0 1280x720x24' bash main/gradlew -p main/packaged \
    --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx3G runClient 2>&1 | tee "$log" | \
    awk 'match($0, /BA_SOAK_(PHASE|LOADED|START|LIVE|RESULT|REOPEN|FAILED|SITE|PREFLIGHT|COMPLETE) /) {
      print substr($0, RSTART); fflush()
    }' | tee "$out/steps.log" || rc=$?
# Only sanitized observer data leaves the runner. Include shutdown errors and launcher status.
python3 -B - "$out" "$rc" <<'PY'
from pathlib import Path
import json, os, re, sys
from soak.validate import read_json

out, rc = Path(sys.argv[1]), int(sys.argv[2])
home = Path(os.environ["BA_SOAK_HOME"])
preflight = os.environ.get("BA_SOAK_PREFLIGHT") == "1"
errors, completed, short, oom = int(rc != 0), 0, 0, False
categories = {}
exceptions = []
with (home / "launch.log").open(errors="replace") as stream:
    for line in stream:
        completed += "BA_SOAK_COMPLETE " in line
        if "BA_SOAK_PREFLIGHT " in line:
            short += 1
            errors += int(not re.search(r"BA_SOAK_PREFLIGHT rounds=2 activeMs=[1-9][0-9]* combatDeaths=[0-9]+\s*$", line))
        memory = any(text in line for text in ("OutOfMemoryError", "Cannot allocate memory", "GC overhead limit"))
        oom |= memory
        severity = re.search(r"/(ERROR|FATAL)\](?: \[([A-Za-z0-9_.$-]{1,100})/\])?", line)
        if severity:
            name = severity[2] or "other"
            if len(categories) >= 12 and name not in categories:
                name = "other"
            categories[name] = categories.get(name, 0) + 1
        if len(exceptions) < 8:
            problem = re.search(r"\b([A-Za-z_$][A-Za-z0-9_.$]{0,150}(?:Exception|Error))(?=:|$)", line)
            if problem and problem[1] not in exceptions:
                exceptions.append(problem[1])
        errors += int(memory or bool(severity) or "BA_SOAK_FAILED " in line)
errors += int((completed, short) != ((0, 1) if preflight else (1, 0)))
errors += int(preflight and (home / "trace.json").exists())
print(f"BA_SOAK_EXIT status={rc} errors={errors} completed={completed} oom={oom}")
if errors:
    print("BA_SOAK_DIAGNOSTICS", json.dumps({"errorLoggers": categories, "exceptionTypesSeen": exceptions}))
source = home / "trace.json"
if not source.is_file():
    source = home / "partial.json"
if not source.is_file():
    raise SystemExit("No packaged client checkpoint")
row = read_json(source)
row["errors"] = errors
name = "trace.json" if not preflight and errors == 0 and row["end"] == "complete" else "partial.json"
(out / name).write_text(json.dumps(row, allow_nan=False), encoding="utf-8")
if preflight:
    if errors or row["end"] != "partial" or len(row["rounds"]) != 2:
        raise SystemExit("Incomplete packaged preflight")
elif name != "trace.json":
    raise SystemExit("Incomplete packaged session")
PY
if [[ ${BA_SOAK_PREFLIGHT:-0} == 1 ]]; then
  # Integration independently checks the two results and audit. Never certify endurance here.
  exit 0
fi
python3 -B soak/validate.py "$out/trace.json" "$records" --variant "$variant" --scale "$scale" \
    --client-exit "$rc" | tee "$out/validation.log"
