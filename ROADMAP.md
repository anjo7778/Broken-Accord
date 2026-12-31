# Broken Accord • Road to 0.1

**Single-player only for now.** Join either army or spectate AI vs AI. Multiplayer, LAN support and dedicated server distribution are deferred. Headless GameTests remain internal checks. Verify the actual player experience in an integrated single-player world.

**Primary playtest** — join NATO as a rifleman in an ordinary survival session. Allied AI must advance and EDC must defend without the player hiring or directing squads. Check that allies recognize the player after respawn, enemies engage them, sector changes work while fighting on foot and spectators are ignored. Keep EDC selectable. See [infantry and equipment review](INFANTRY.md) before adding dependencies.

## Reuse decisions before expanding AI

Keep TaCZ and Gore Ragdoll as the intended integrations. Retain ownership of sector rules, tickets, army management and match cleanup.

1. Evaluate [Dochi’s Warfare](https://www.curseforge.com/minecraft/mc-mods/dochis-warfare) using supported interfaces only. Require automatic team assignment, objective changes, respawning and cleanup without editing each NPC. Check that only one system controls targeting and that TaCZ damage and ragdoll visuals work. Keep the current soldier path while evaluating.
2. If that fails, compare [SmartBrainLib](https://www.curseforge.com/minecraft/mc-mods/smartbrainlib/files/6101242) with existing goals for a single behavior before changing the AI architecture. [Recruits](https://www.curseforge.com/minecraft/mc-mods/recruits) is a squad command reference. Build missing behaviors independently and respect upstream licenses.
3. Benchmark [Lithium](https://modrinth.com/mod/lithium) separately and together with the targeting module. Record integrated-server tick time and client frame time independently. No new mandatory dependencies until compatibility is demonstrated.

The first release should let someone choose NATO or EDC in an existing Minecraft world, start a battle and see the front move without directing every soldier. The reference scenario is a road checkpoint followed by a village square. NATO must take both in order. EDC can win by exhausting tickets or holding until time expires.

[Milestones](https://github.com/anjo7778/Broken-Accord/milestones) · [Hosted evidence](https://github.com/anjo7778/Broken-Accord/actions/workflows/battle.yml)

These are proposed acceptance targets. Check a box only with evidence tied to a commit. HQ manages scope and integration. Main owns gameplay. Performance owns the optional targeting mod. Reporting records evidence, blockers and next actions every 25 minutes.

## M0 • Hosted test foundation
- [ ] HQ and both developers produce both JARs from a clean Linux checkout with Java 21 and NeoForge 21.1.262. Require rulesTest, targetingCheck and positive GameTest counts.
- [ ] HQ verifies the hashes of TaCZ 1.2.0-hotfix2 and Gore Ragdoll 0.6.1. Keep upstream binaries off Git and out of artifacts.
- [ ] Reporting links each run, commit, actual test counts and failures. Missing or skipped tests stay open.

## M1 • First playable Breakthrough | requires M0
- [ ] Main supplies a reproducible two-sector setup in an existing world, team selection, spectator view and visible tickets, timer, active sector and contest state.
- [ ] Run 8 NATO vs 8 EDC with no player input. Observe movement, enemy targeting, deaths, reinforcements and a terminal result. Verify contested progress pauses, capture moves the front and attackers cannot skip the first point.
- [ ] Force separate capture, ticket exhaustion and timeout cases. Verify entering a running match, respawning, pausing and reopening a save. Stop and restart three rounds without duplicate soldiers, stale objectives or damage to unrelated entities.

## M2 • Armed infantry | requires M1 for end-to-end acceptance
- [ ] Main tests the standalone fallback, then both external mods together, then both with parallel targeting. Check actual loaded mod IDs. A fallback projectile cannot satisfy a TaCZ test.
- [ ] Confirm an AI rifle shot consumes ammunition, damages an enemy and permits reload. Check friendly fire, line of sight, and a death with Gore Ragdoll loaded.
- [ ] Record separate GitHub-hosted client evidence for weapon rendering and ragdolls. Server startup alone cannot verify visuals. Keep visual support unverified if a hosted client cannot run.

## M3 • Scale and stability | synthetic work starts alongside M1
- [ ] Performance compares identical inputs at 1,024 synthetic targets, then 256 and 32 if memory constrained. Report targeting latency separately from world tick time.
- [ ] After M2, run paired 8v8, 16v16 and 32v32 battles with identical terrain, seeds and mod versions, with and without parallel targeting. Increase only after the preceding size passes.
- [ ] Record three five-minute samples per size, p95 server tick time, memory, backlog, stale decisions and crashes. Recommend only sizes sustaining p95 at or below 50 ms with no invalid targets or runaway queue. Keep parallel mode optional if results are inconclusive.

## M4 • 0.1 alpha candidate | requires M1–M3
- [ ] HQ documents install order, exact versions, commands, sample scenario, supported battle size and known limitations. Include only our own JARs.
- [ ] Recheck the packaged builds in a clean GitHub-hosted single-player instance, including a 30-minute repeated-round soak at the recommended size. Record all failures and reduced runs.
- [ ] Reporting produces a release checklist linked to the candidate commit. HQ requests release approval after blockers are resolved.

## M5 • After alpha
Prioritize infantry cover and machine gunners based on playtest evidence. Then add Conquest by sharing teams, spawns and AI while replacing the objective rules. Keep vehicles, artillery and world generation outside the first release.

## Game modes

Only Breakthrough is committed for 0.1. The rest are proposals in suggested development order.

| Mode | How to win |
|---|---|
| Breakthrough | Attackers capture sectors in order. Defenders exhaust tickets or hold until timeout. |
| Conquest | Control a majority of objectives to drain enemy tickets. |
| Frontlines | Fight over one active sector. Each capture pushes the line toward the opposing HQ. |
| Last Stand | Hold a position through the final AI assault with limited resupply. |
| Demolition | Plant and defend charges at military objectives, or defuse them. |
| Extraction | Recover an objective and reach evacuation before the enemy closes in. |
| Persistent War | Win linked battles to cut supply lines and capture the opposing headquarters across sessions. |
| Sandbox | Set up custom armies and watch or join them. Victory rules are optional. |

Spectating, playing either side and AI-only battles are shared options. Reversing the attacker and defender is a Breakthrough variant.

## Test policy
GitHub-hosted Actions only, including builds, heavy benchmarks, client and server tests. No local fallback. Use isolated jobs. Retry memory failures with fewer Gradle workers or smaller scenarios. A reduced pass does not clear the original failure. If a runner dies before retry, schedule a separate smaller hosted run. Investigate ordinary failures at the original scale. Never publish saves, access credentials or third-party binaries.
