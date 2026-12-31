# Broken Accord HQ

Target Minecraft 1.21.1, NeoForge 21.1.x, Java 21. This supersedes earlier Forge instructions for all workers. Keep both projects independent and preserve a synchronous path without the performance jar.

The intended gameplay setup includes Gore Ragdoll and TaCZ for NeoForge 1.21.1. Keep a standalone fallback for testing. Record exact versions and prerequisites. Test both mods together with soldier gunfire and deaths, then repeat with parallel targeting enabled. Report runtime compatibility only after observing it.

Follow [the roadmap](ROADMAP.md). Routine builds, tests and mod downloads run on GitHub-hosted Actions. The only PC exceptions are HQ's four-hour local benchmark and explicit user requests to test on their PC. Other workers must not start independent PC runs. Reporting may read the private reports/PC-BENCHMARK.md summary. Keep personal data off GitHub. Reserve HQ chat for roadmap and design decisions.

## First playable build

Use major versions for modes and M numbers for work packages. V1 is Breakthrough, starting with the 0.1 alpha. V2 adds Conquest. Keep M0 through M4 as the immediate priority. M5 through M7 are scoped V1 improvements. Their advanced options and M9 vehicles are not required to start Conquest. Report progress by mode and milestone.

1. Main worker owns main/. Two factions share one soldier AI. Prove NATO attackers and EDC defenders can finish a round without a player. Provide faction selection, configurable sectors, respawns, reinforcement tickets and a clean stop/reset. Aim for basic rifle fire before expanding classes. Isolate Breakthrough rules for future modes.
2. Performance worker owns performance/. Publish an API contract for main. Submit immutable snapshots only. Bound queues and worker count, discard stale decisions, and apply results on the server thread. Compare equal scenarios with workers off and on, measuring tick times, backlog and correctness.
3. Reporting worker owns reports/. Record verified results, changes, open risks, decisions and next milestones for both projects. Distinguish unit tests, packaged jars, dedicated server startup and observed gameplay.

HQ handles publishing. Keep worlds, build caches, credentials, local configuration and raw logs out of Git. Review licenses before importing any code or assets. No public releases without approval.
