# V1 • Breakthrough release plan

**[Pinned V1 feature checklist](V1-CHECKLIST.md)** · Keep the original scope available here as this plan evolves.

[All modes](ROADMAP.md) · [Milestones](https://github.com/anjo7778/Broken-Accord/milestones) · [Battle CI](https://github.com/anjo7778/Broken-Accord/actions/workflows/battle.yml)

**Target experience.** Open Broken Accord in single-player, choose NATO rifleman, fight alongside autonomous allies through a checkpoint and a village, then replay as EDC or spectate. The armies must be able to finish without the player directing them.

**Reading the versions.** 0.x identifies proposed preview builds leading to V1.0. V1.x is for improvements after that release. V2 adds Conquest. M0–M9 are work packages, not playable version numbers. Version labels here describe intended deliveries, not published builds.

## Evidence snapshot • 31 December 2026

[Last full hosted run reviewed](https://github.com/anjo7778/Broken-Accord/actions/runs/52910343814) at [542d3f8](https://github.com/anjo7778/Broken-Accord/commit/542d3f8a5e5553f4c36a0b2a2f0300f3341b20d4). Two of six jobs passed. Later local changes await a new source push and hosted verification.

| Area | What has been demonstrated | What remains open |
|---|---|---|
| Dependencies | [TaCZ and Gore Ragdoll files passed hash checks](https://github.com/anjo7778/Broken-Accord/actions/runs/52910343814/job/163806023282). | Verify both in a rendered solo session, including player damage, death and respawn. |
| Rules | [13 rules checks passed](https://github.com/anjo7778/Broken-Accord/actions/runs/52910343814/job/163806023105). | Main build failed at ordinary test discovery. Verify the new JUnit cases and standalone game test. |
| AI combat | [EDC defended until timeout](https://github.com/anjo7778/Broken-Accord/actions/runs/52910343814/job/163806023231). [NATO took one point](https://github.com/anjo7778/Broken-Accord/actions/runs/52910343814/job/163806022685) with 2 tickets and 3 seconds left. | Both tests failed. The first logged 30 rifle shots and 105 arrows, the second 37 rifle shots and 94 arrows. Prove sustained gunfire and both sectors. |
| Parallel targeting | [204,800 synthetic choices matched the reference](https://github.com/anjo7778/Broken-Accord/actions/runs/52910343814/job/163806023086). The combined battle applied 666 decisions. | [Separate live test timed out](https://github.com/anjo7778/Broken-Accord/actions/runs/52910343814/job/163806022882). No verified FPS gain or recommended army size. |
| Player experience | Local source includes rifleman commands, faction choice, objective guidance, kit and respawn logic, and a menu interface. | Claude Code reported denied writes and no delivered screens. No hosted menu-to-match run. |
| Equipment and effects | [Candidate files inspected](https://github.com/anjo7778/Broken-Accord/actions/runs/52910645982). | Original models, animations, advanced medicine, destruction and alternative NPC integrations remain proposals. |

## Preview builds • M0–M4

### 0.1 • First playable battle

- [ ] HQ and development workers verify both corrected projects on one revision. Require both jars, discovered tests, positive GameTest counts, fresh battle and targeting pass markers, and successful job exits. Fix unexpected bow use with TaCZ installed. Keep an intentional standalone fallback.
- [ ] Main proves a complete two-sector battle. Start with 8 bots per side as a target, then reduce if needed. Capture must freeze when contested, decay when abandoned and move the front only after success. Verify ticket exhaustion, timeout and last-second capture.
- [ ] Deploy in Survival as NATO, then EDC. Check ammunition, damage, ally recognition, friendly-fire behavior, player respawn and spectator exclusion. Keep AI-only play.
- [ ] UI and Main deliver title → world → quick setup → deployment → HUD → result → replay without typing commands. A demo on existing terrain must explain save changes. Keep normal Minecraft screens reachable.
- [ ] Test three clean restarts and a 30-minute packaged run at a measured size. Keep larger benchmarks separate. Publish install steps, known limitations and a candidate checklist for approval.

**Current local defaults** are two points 32 blocks apart, 30 attacker tickets, 120 seconds per point and five extra tickets on the first capture. Progress requires 12 points with up to three per second. NATO bot replacements are due after four seconds and EDC after seven, subject to spawn availability. These are tuning values. The current code marks existing terrain and does not construct a village.

### 0.2 • Battlefield setup and flow

- [ ] Add an in-game sector editor with order, radius, orientation, deployment areas, safe-spawn preview and validation. Save and reload a reusable plan separately from a live match.
- [ ] Provide one curated checkpoint-to-village scenario in an isolated world. Check alternate approaches, obstruction recovery, spawn camping and objective visibility. Warn before modifying any existing world.
- [ ] Make the front change legible through a map, new objective marker and regroup cue. Test an attacker still walking from the last sector.

### 0.3 • Autonomous infantry

- [ ] Improve cover seeking, sight checks, target memory, squad spacing, blocked routes and return to the objective. Give EDC local counterattacks and NATO regrouping. Avoid giving bots perfect knowledge.
- [ ] Compare the built-in controller with one optional provider at a time in 2v2. Require autonomous enemies, exact roster ownership, reliable retasking and cleanup. Expand only after a successful trial.
- [ ] Validate actual magazine depletion and reload behavior. The current bot replacement gun and cooldown are provisional. Check incoming damage after armor and ensure no accidental kit duplication.

### 0.4 • Soldier identity and movement

- [ ] Replace temporary pillager appearances with distinct original NATO and fictional EDC rifleman kits. Preview the M4A1 and current AK-47 fallback choice with each kit. Check recognizability beyond uniform color.
- [ ] Test walk, sprint, crouch, lean, prone, crawl, aim and reload in first and third person. Check AI poses separately. Verify camera, muzzle, collision, shot origin, equipment clipping and ragdoll transitions.
- [ ] Support remapping, reduced motion and a basic animation fallback. No dependency becomes mandatory solely for a visual effect.

### 0.5 • Complete player experience

- [ ] Add custom match settings, equipment preview, readable objective and ticket displays, death and redeploy flow, results and restart. Preserve keyboard navigation, scaling and ordinary world access.
- [ ] Handle full inventory, existing gear, keep-inventory rules, changing sides, pausing, quitting mid-round and reopening the save. Explain what persists and confirm no stale battle entities remain.

### 0.9 • Release candidate

- [ ] Repeat the same scenarios with four configurations: baseline, Lithium, targeting, both. Compare 8v8, 16v16 and 32v32 in ascending order only after each smaller size passes. Use three five-minute samples and report client frame times separately from simulation ticks.
- [ ] Recommend only verified presets with p95 simulation ticks at or below 50 ms, bounded queues, valid targeting and no crashes. Flag reduced runs separately. Recheck final packaged jars, exact versions, fresh install and a repeated-round soak.
- [ ] Use GitHub-hosted release evidence and keep authorized local benchmarks separate. A synthetic CPU result cannot certify menus, visual effects or in-game frame rates.

### V1.0 • Breakthrough release

Accept when the menu-to-results journey works for NATO and EDC, the AI-only demo concludes, both sectors are playable, deaths and restarts are clean, and users have a supported configuration and documented limitations. Require approval before publishing a release.

## Optional V1.x additions • M5–M7

| Version | First feature | Acceptance scenario |
|---|---|---|
| 1.1 | Modular gear and specialist roles | Equip a machine gunner or medic. Swap helmets, vests, plates, pouches, packs and ammunition without changing inventory totals incorrectly. |
| 1.2 | Medical gameplay | Call an AI medic, survive a rescue or redeploy when unreachable. A downed player cannot capture or lose a ticket twice. Trial a detailed injury model alongside a simpler preset. |
| 1.3 | Destructible cover | Open a wall, verify sight and AI routes update, then reset the arena. Keep unrelated builds, storage and spawn points safe. |

These additions can overlap V2 development. Keep structural collapse, complex evacuation and vehicles optional. See [field systems](FIELD-SYSTEMS.md) and the [UI brief](UI-BRIEF.md) for detailed integration decisions.
