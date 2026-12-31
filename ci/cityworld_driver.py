"""Apply Main's approved CityWorld hooks only in this job's disposable checkout."""

import os
from pathlib import Path

ROOT = Path("main/src/clientSmoke/java/org/brokenaccord")
SOURCES = ("HostedCityWorld", "HostedCitySurvey", "HostedCityCamera", "HostedCityDiscovery")
DECLARATION = '''    private static final org.brokenaccord.HostedCityDiscovery CITY =
            "true".equals(System.getenv("BA_CITYWORLD")) ? new org.brokenaccord.HostedCityDiscovery() : null;
'''
BRANCH = '''            if (CITY != null) {
                require(!ISOLATED_MODE && System.getenv("BA_ISOLATED_SCENE") == null && MODS, "mixed CityWorld profile");
                if (CITY.tick(mc)) {
                    step = Step.DONE;
                    mc.stop();
                }
                return;
            }
'''


FAIL_LOG = '            LOG.error("BA_CLIENT FAIL step={} run={} screen={} reason={}", step, run, mc.screen, e.toString(), e);\n'
FAIL_CAPTURE = '''            try {
                capture(mc);
            } catch (Exception frameError) {'''
GUARDED_CAPTURE = 'if (CITY == null || (mc.screen == null && mc.getOverlay() == null)) capture(mc);'


def insert(source):
    anchor = '    private static final boolean ISOLATED_MODE = "true".equals(System.getenv("BA_ISOLATED_SCENE"));'
    timeout = '            if (Util.getMillis() - started > 180_000L) {'
    menu = timeout.replace("if (", "if (step != Step.QUICK && ")
    if source.count(anchor) != 1 or "HostedCityDiscovery" in source or source.count(timeout) + source.count(menu) != 1:
        raise ValueError("Unexpected hosted client revision")
    branch = BRANCH
    if menu in source:
        timeout = menu
        branch = branch.replace("require(!ISOLATED_MODE", "require(!MOVEMENT_MODE && !ISOLATED_MODE")
    if source.count("        try {\n" + timeout) != 1:
        raise ValueError("Expected the client tick timeout")
    if source.count(FAIL_CAPTURE) != 1 or source.count(FAIL_LOG) != 1 or FAIL_LOG + FAIL_CAPTURE not in source:
        raise ValueError("Expected the hosted failure capture immediately after BA_CLIENT FAIL")
    updated = source.replace(anchor, DECLARATION + anchor).replace(timeout, branch + timeout)
    return updated.replace(FAIL_CAPTURE, FAIL_CAPTURE.replace("capture(mc);", GUARDED_CAPTURE))


if __name__ == "__main__":
    for key, expected in (("BA_CITYWORLD", "true"), ("GITHUB_ACTIONS", "true"), ("GITHUB_JOB", "cityworld"),
                          ("RUNNER_ENVIRONMENT", "github-hosted"), ("RUNNER_OS", "Linux"),
                          ("GITHUB_REF", "refs/heads/integration/next"), ("GITHUB_EVENT_NAME", "push"),
                          ("GITHUB_REPOSITORY", "anjo7778/Broken-Accord")):
        if os.environ.get(key) != expected:
            raise SystemExit("Dedicated hosted discovery only")
    if any(k in os.environ for k in ("BA_PLAYER_MOVEMENT", "BA_ISOLATED_SCENE", "BA_QUICK_TRIAL",
                                     "BA_PLAYER_PACING", "BA_CAPACITY_SEARCH")):
        raise SystemExit("Mixed discovery profile")
    driver = ROOT / "smoke/HostedClientSmoke.java"
    if Path.cwd() != Path(os.environ["GITHUB_WORKSPACE"]).resolve() or driver.resolve() != driver.absolute():
        raise SystemExit("Unexpected driver checkout")
    updated = insert(driver.read_text(encoding="utf-8"))
    for name in SOURCES:
        source = Path("integration/cityworld-src") / (name + ".java")
        if not source.is_file() or source.resolve() != source.absolute():
            raise SystemExit("Missing discovery input")
        with (ROOT / source.name).open("xb") as target:
            target.write(source.read_bytes())
    driver.write_text(updated, encoding="utf-8")
    print("BA_CITYWORLD_DRIVER classes=4 insertions=2 guardedCaptures=1")
