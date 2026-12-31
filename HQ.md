# Broken Accord HQ

Target Minecraft 1.21.1, Forge 52.x, Java 21. Keep both projects independent. No required third-party gameplay mods. Preserve a synchronous path without the performance jar. Do not load NeoForge jars on Forge.

## First playable build

1. Main worker owns main/. Two factions share one soldier AI. Prove NATO attackers and EDC defenders can finish a round without a player. Provide faction selection, configurable sectors, respawns, reinforcement tickets and a clean stop/reset. Aim for basic rifle fire before expanding classes. Isolate Breakthrough rules for future modes.
2. Performance worker owns performance/. Publish an API contract for main. Submit immutable snapshots only. Bound queues and worker count, discard stale decisions, and apply results on the server thread. Compare equal scenarios with workers off and on, measuring tick times, backlog and correctness.
3. Reporting worker owns reports/. Record verified results, changes, open risks, decisions and next milestones for both projects. Distinguish unit tests, packaged jars, dedicated server startup and observed gameplay.

HQ handles publishing. Keep worlds, build caches, credentials, local configuration and raw logs out of Git. Review licenses before importing any code or assets. No public releases without approval.
