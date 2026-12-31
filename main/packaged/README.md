# Packaged single-player observation

This GitHub Actions harness launches a separate NeoForge development client with the inspected gameplay jar. The only mod built from source by this Gradle project is the observer. It shares the time windows and session ledger from `main/src/soak/java` with the hosted Jupiter fixtures. It excludes all gameplay source sets and the development smoke driver. Results describe this hosted client only.

## Compile gate

From the repository root, after the same job passes `python3 -B integration/verify.py main`, run the following step in that Main job.

```bash
bash main/hosted-soak.sh standalone full main/build/libs evidence compile
```

The script checks the inspected jar against the current attempt's record before compilation. Compile mode uses the existing Main evidence directory, makes no game launch and needs no artifact transfer. Check the launcher syntax in Downloads. Do not publish the observer or include it in the playable jar.

## Endurance job

Use a fresh GitHub-hosted Linux runner with Java 21, Python 3.11+, Gradle setup, Xvfb, xauth and software OpenGL as in the client jobs. Allow more than the 55-minute game timeout. Stage inspected project jars in one private directory and the matching same-attempt suite artifacts under the record root. The first-party filenames are `brokenaccord-0.1.0.jar` and, for provider variants, `brokenaccord-performance-1.0.0.jar`. The record root must contain `evidence-main-$GITHUB_RUN_ATTEMPT/integration.json` and the corresponding Performance record where applicable. Pass the original workload in START_SCALE. Keep jars separate from uploaded evidence.

```bash
bash main/hosted-soak.sh "$variant" "$scale" "$jars" "$records" run
```

Supported variants are standalone, rifle, mods, rifle-performance and combined. The launcher gets pinned compatibility mods from the existing CI script for variants that need them. It stages only the required jars and checks hashes before launch. The observer reads actual loaded file paths from NeoForge, measures each SHA-256 and compares first-party class resources with the packaged entries. The [validator](../../soak/validate.py) independently checks the loaded map, workload, job identity and trace after exit. Full uses 8 bots on each side. Small and tiny use 4 and 2, remain diagnostic and never replace a failed full workload.

## Scenario and evidence

The observer creates one disposable flat save with seed 21010074, commands, normal difficulty, immediate respawn, keepInventory, fixed daylight and weather, and no ambient mob spawning. It uses six objectives 32 blocks apart, 100 tickets and 90 seconds per sector. It deploys with the real BattleMenu actions and leaves combat to the simulation. NATO and EDC each get a Survival round, followed by a Spectator round. After the third result it quits, waits for server shutdown, reopens the same save, then checks the saved player marker, owner, absence of old actors and clean battle state on a different server. Subsequent rounds use NATO until an opposing soldier has killed the player, then Spectator. A scripted damage test cannot satisfy this observer. The player stands at deployment and does not aim or shoot.

Only natural results count. The observer requires at least four rounds, three observed roles, an opposing soldier kill of the player, a verified reopen and 30 minutes of measured active time. Each window pairs complete server ticks with render intervals and sampled heap. Inter-round time earns no credit. No movement, save or performance claims follow from synthetic fixtures.

Retain `evidence/soak-$variant-$scale/` even on failure. Keep the last completed checkpoint as partial evidence if the game fails, along with sanitized steps and the process status. Any client failure, error-level log entry or missing completion rejects the run. Review the logs independently for repeated errors and hangs. Never upload the save, raw launcher output, private file paths or third-party jars.
