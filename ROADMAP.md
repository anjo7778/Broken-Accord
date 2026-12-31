# Broken Accord • Single-player roadmap

**Single-player only for now.** Join either army or spectate AI vs AI. Multiplayer, LAN support and dedicated server distribution are deferred. Headless GameTests remain internal checks. Verify the actual player experience in an integrated single-player world.

**Primary playtest** — join NATO as a rifleman in an ordinary survival session. Allied AI must advance and EDC must defend without the player hiring or directing squads. Check that allies recognize the player after respawn, enemies engage them, sector changes work while fighting on foot and spectators are ignored. Keep EDC selectable. See [infantry and equipment review](INFANTRY.md) before adding dependencies.

## One new mode per major version

**Current work is V1 Breakthrough.** The 0.1 alpha is its first playable build. V1.0 is the polished release. V1.x can add features or fix balance without changing the mode. V2 adds Conquest and keeps Breakthrough playable. Later modes and their order are proposals.

| Version | Mode | What this mode needs for the first time |
|---|---|---|
| V1 | Breakthrough | One moving objective, attack and defense, forward spawns, tickets, combat and a playable solo interface. |
| V2 | Conquest | Several simultaneous objectives, squad assignments, a tactical map and two-sided ticket drain. |
| V3 | Frontlines | Reversible sector ownership, counterattacks, fallback positions and moving spawn protection. |
| V4 | Last Stand | Timed waves, limited supplies and reinforcement pacing. |
| V5 | Demolition | Interactive targets, timed charges, defusal and authored destruction. |
| V6 | Extraction | Carried objectives, recovery after a casualty, evacuation zones and time windows. |
| V7 | Convoy Escort | Moving objectives, cargo, alternate routes and supply deliveries. |
| V8 | Recon Patrol | Uncertain enemy positions, observation, intelligence reports and detection. |
| V9 | Encirclement | Supply corridors, isolated forces, relief columns and coordinated breakouts. |
| V10 | Sandbox | Army editor, scenario presets, live controls and optional victory rules. |
| V11 | Operations | A short branching series of battles with persistent losses and reinforcements. |
| V12 | Persistent War | A continuous theater of war with multiple fronts, autonomous armies, logistics and lasting consequences across play sessions. |

**Scope rule.** Give each mode the smallest feature set needed to finish a satisfying match. Expand shared systems where they improve play. A medic rescue matters in Breakthrough, while a full evacuation system can wait for Extraction. Keep a feature optional if the match works without it. See [field systems](FIELD-SYSTEMS.md) for the alternatives and test plan.

## V1 • Breakthrough

[Breakthrough version-by-version plan and verified progress](BREAKTHROUGH.md) covers the 0.1 alpha, previews through 0.9, V1.0 release requirements and optional V1.x additions.

**Ready for V1.0 when** a player can deploy from the menu as a NATO rifleman, advance with autonomous allies, win or lose two sectors, then replay without leaving stray soldiers or damaging unrelated builds. Verify EDC, spectator and AI-only runs too. Reversing attackers and defenders is a variant.

### Reuse decisions before expanding AI

Keep TaCZ and Gore Ragdoll as the intended integrations. Retain ownership of sector rules, tickets, army management and match cleanup.

1. Evaluate [Dochi’s Warfare](https://www.curseforge.com/minecraft/mc-mods/dochis-warfare) using supported interfaces only. Require automatic team assignment, objective changes, respawning and cleanup without editing each NPC. Check that only one system controls targeting and that TaCZ damage and ragdoll visuals work. Keep the current soldier path while evaluating.
2. If that fails, compare [SmartBrainLib](https://www.curseforge.com/minecraft/mc-mods/smartbrainlib/files/6101242) with existing goals for a single behavior before changing the AI architecture. [Recruits](https://www.curseforge.com/minecraft/mc-mods/recruits) is a squad command reference. Build missing behaviors independently and respect upstream licenses.
3. Benchmark [Lithium](https://modrinth.com/mod/lithium) separately and together with the targeting module. Record integrated-server tick time and client frame time independently. No new mandatory dependencies until compatibility is demonstrated.

The first release should let someone choose NATO or EDC in an existing Minecraft world, start a battle and see the front move without directing every soldier. The reference scenario is a road checkpoint followed by a village square. NATO must take both in order. EDC can win by exhausting tickets or holding until time expires.

[Milestones](https://github.com/anjo7778/Broken-Accord/milestones) · [Hosted evidence](https://github.com/anjo7778/Broken-Accord/actions/workflows/battle.yml)

These are proposed acceptance targets. Check a box only with evidence tied to a commit. HQ manages scope and integration. Main owns gameplay. Performance owns the optional targeting mod. Reporting records evidence, blockers and next actions every 25 minutes.

### M0 • Hosted test foundation
- [ ] HQ and both developers produce both JARs from a clean Linux checkout with Java 21 and NeoForge 21.1.262. Require rulesTest, targetingCheck and positive GameTest counts.
- [ ] HQ verifies the hashes of TaCZ 1.2.0-hotfix2 and Gore Ragdoll 0.6.1. Keep upstream binaries off Git and out of artifacts.
- [ ] Reporting links each run, commit, actual test counts and failures. Missing or skipped tests stay open.

### M1 • First playable Breakthrough | requires M0
- [ ] Parallel client design track. Build a branded title screen, world selection handoff, battle setup, deployment and end-of-round screens against sample data. See the [Claude UI assignment](UI-BRIEF.md). Preserve access to normal Minecraft worlds, settings and the Mods screen.
- [ ] Main supplies a reproducible two-sector setup in an existing world, team selection, spectator view and visible tickets, timer, active sector and contest state.
- [ ] Run 8 NATO vs 8 EDC with no player input. Observe movement, enemy targeting, deaths, reinforcements and a terminal result. Verify contested progress pauses, capture moves the front and attackers cannot skip the first point.
- [ ] Force separate capture, ticket exhaustion and timeout cases. Verify entering a running match, respawning, pausing and reopening a save. Stop and restart three rounds without duplicate soldiers, stale objectives or damage to unrelated entities.

### M2 • Armed infantry | requires M1 for end-to-end acceptance
- [ ] Optional early experiment only. Test TaCZ Movement with the player rifle and Gore Ragdoll. Record standing, walking, sprinting, crouching, leaning, going prone and crawling. No new mod is required for 0.1.
- [ ] Main tests the standalone fallback, then both external mods together, then both with parallel targeting. Check actual loaded mod IDs. A fallback projectile cannot satisfy a TaCZ test.
- [ ] Confirm an AI rifle shot consumes ammunition, damages an enemy and permits reload. Check friendly fire, line of sight, and a death with Gore Ragdoll loaded.
- [ ] Record separate GitHub-hosted client evidence for weapon rendering and ragdolls. Server startup alone cannot verify visuals. Keep visual support unverified if a hosted client cannot run.

### M3 • Scale and stability | synthetic work starts alongside M1
- [ ] Compare identical integrated-world runs with neither optimizer, Lithium only, targeting only and both. Record frame times separately from ticks and note when an NPC provider bypasses our targeting code.
- [ ] Performance compares identical inputs at 1,024 synthetic targets, then 256 and 32 if memory constrained. Report targeting latency separately from world tick time.
- [ ] After M2, run paired 8v8, 16v16 and 32v32 battles with identical terrain, seeds and mod versions, with and without parallel targeting. Increase only after the preceding size passes. Larger exploratory sizes do not block an alpha at a proven smaller size.
- [ ] Record three five-minute samples per size, p95 server tick time, memory, backlog, stale decisions and crashes. Recommend only sizes sustaining p95 at or below 50 ms with no invalid targets or runaway queue. Keep parallel mode optional if results are inconclusive.

### M4 • Breakthrough 0.1 alpha | requires M1–M3 at the supported size
- [ ] Complete the menu-to-battle flow without typed commands for the provided demo. Check pause, settings, death, replay, back navigation and returning to the title. Verify keyboard access and multiple GUI scales on the hosted client.
- [ ] HQ documents install order, exact versions, commands, sample scenario, supported battle size and known limitations. Include only our own JARs.
- [ ] Recheck the packaged builds in a clean GitHub-hosted single-player instance, including a 30-minute repeated-round soak at the recommended size. Record all failures and reduced runs.
- [ ] Reporting produces a release checklist linked to the candidate commit. HQ requests release approval after blockers are resolved.

### V1.0 essentials and V1.x improvements

For V1.0 require distinct rifleman kits, readable movement and reliable respawns. In the following work packages, finish one usable example before expanding the catalog. The equipment editor, advanced medicine and structural collapse can ship in V1.x or later. They do not block V2. Keep the basic experience playable without them.

### M5 • V1 infantry equipment and animation
- [ ] Expand the deployment screen into an equipment editor with rotating character preview, editable presets, capacity, weight and clear incompatibility messages.
- [ ] Create original NATO and fictional EDC rifleman kits first. Review helmet profile, fabric folds, vest fit, scale and pouch placement from the front, side and back. Keep equipment catalogs configurable. Prototype interchangeable parts before producing additional variants.
- [ ] Validate one player and one AI from each side with rifle carry, aim, reload, walk, sprint, lean, crouch, prone, crawl and death. Verify muzzle, camera, collision and hit locations agree at corners. Check armor on ragdolls. Treat player and NPC animation as separate work.
- [ ] Expand to machine gunner and medic. Check carried ammunition, weight, armor coverage, and that changing kit or dying cannot duplicate items. Offer cosmetic variations independently of protection.

### M6 • V1 casualty and medic trials
- [ ] Add a readable body diagram, injury history, available supplies, rescue status and redeployment controls. Keep an accessible text alternative.
- [ ] Select one damage model after the two medical trials. Establish which component controls wounds, armor mitigation, incapacitation, death and revival. Confirm one hit is counted once.
- [ ] Demonstrate a wounded player calling an AI medic, an interrupted rescue, successful recovery, and an unreachable casualty with a bounded wait and redeploy option. Incapacitation alone never consumes a ticket. A final death consumes at most one under the current mode.
- [ ] Offer simple and detailed settings. Test a downed soldier during a sector change and on save/reload. Avoid simultaneous full-detail simulation on every distant NPC.

### M7 • V1 breach and cover trials
- [ ] Show arena boundaries, reset behavior and terrain damage settings before deployment. Leave persistent world damage off by default.
- [ ] Start in a disposable arena with visual debris. Compare a controlled breach and a limited collapse. Keep destructive changes opt-in and restricted to the arena. Preserve containers, unrelated builds, spawn safety and objective access.
- [ ] Verify a destroyed wall changes visibility, projectiles and navigation. Replan paths for both sides. Test repeated damage, interrupted matches and reset. If a dependency cannot respect boundaries, use it only in isolated test maps.
- [ ] Compare performance with debris and ragdolls together. Lower cosmetic budgets before changing simulation rules. Retain a no-destruction preset.

## V2 • Conquest

### M8 • Control multiple points
- [ ] Start with three capturable points. Show ownership, contested state, safe spawn choices and both ticket pools on one map. Drain the losing side’s tickets while the other side holds a majority. Define draws and simultaneous losses.
- [ ] Assign squads to attack, defend and reinforce different points. Test that counterattacks do not pull every soldier off defense. Check unseen objectives while the player fights elsewhere.
- [ ] Prove a side can lose a majority, recapture a point and reverse the drain. Verify a full autonomous result and replay Breakthrough on the same build.

### M9 • Optional combined arms for larger Conquest maps
- [ ] Trial one scripted reinforcement and one vehicle. Confirm faction recognition, safe passenger cleanup, cancellation on match end, and a viable infantry-only fallback before adding aircraft or artillery. Skip if travel distances do not justify vehicles.

## Proposed modes after Conquest

Each version retains earlier modes. Reuse existing combat, equipment, UI, AI and performance work. Require a hosted regression run of earlier modes before release.

| Version | First complete scenario |
|---|---|
| V3 Frontlines | Lose the center, fall back, retake it and push to the enemy HQ without spawning inside enemy lines. |
| V4 Last Stand | Survive a final wave with limited resupply. Confirm the battle ends on a breach or after the last attacker falls. |
| V5 Demolition | Plant, interrupt and defuse a charge. Verify a detonation changes only the intended objective and the next round resets it. |
| V6 Extraction | Recover an item dropped by a downed carrier, reach evacuation in time and verify a missed window ends the mission. |
| V7 Convoy Escort | Escort three supply vehicles past a blocked crossing. Deliver at least two to win. Switch sides and try to stop the delivery. |
| V8 Recon Patrol | Identify two hidden enemy positions and return with a report. A false contact should stay unconfirmed. Winning requires no kills. |
| V9 Encirclement | Hold a pocket until friendly forces open a corridor, then evacuate the trapped squad before supplies run out. Play the opposing side to close the gap. |
| V10 Sandbox | Save, reload and replay a custom AI battle. Change army sizes and stop cleanly even with scoring disabled. Export a scenario for Operations. |
| V11 Operations | Play a three-battle operation. A successful convoy supplies an assault, while a failed convoy forces a defense. Verify both branches and resume between battles. |
| V12 Persistent War | Fight on one front while another changes under AI control. Redeploy, save, reload and verify that losses, territory, supply routes and damage still affect the war. |

## V12 • Persistent War

**The largest mode comes last.** Operations follows an authored sequence. In Persistent War, the state of the map determines which missions appear and where the next battle happens. Both armies can win without the player issuing orders. The player can serve as a NATO rifleman for the entire campaign, join EDC or spectate.

### What a campaign could feel like

NATO needs a river crossing. Your Recon Patrol locates a usable bridge. A successful Convoy Escort brings reinforcements to the next Breakthrough assault. Meanwhile, EDC captures a road on another front. Your newly captured town is cut off. You can stay for Last Stand or join the force trying to break the encirclement. If the town falls, the campaign continues from the new front.

### What has to work

- **Living map.** Track towns, depots, airfields, headquarters and the roads between them. Generate missions from territory, intelligence, reserves and supply access. Let the player choose an available deployment.
- **Scale.** Aim for the largest supported local battles in the mod. Simulate nearby soldiers in detail and distant fronts as formations with strength, supplies and travel time. Transfer a formation between those representations without duplicating units or undoing losses. Set limits from hosted measurements.
- **Consequences.** Casualties cost reserves, deliveries replenish them and destroyed crossings stay unavailable until repaired. Keep persistent terrain changes inside a dedicated campaign world. Pause the war when the world is closed.
- **Victory.** A proposed win requires isolating and capturing the enemy headquarters. Losing a battle or dying as a rifleman allows redeployment while reserves remain. Test that either faction can recover from a setback or win the campaign.

First proof: two active fronts, one contested supply route and a headquarters per faction. Verify that a distant battle changes the player's next mission, that saving and reloading preserves that result, and that an AI-only campaign reaches a conclusion. Expand the map only after this works.

## Test policy
GitHub-hosted Actions remain the default for builds, heavy benchmarks, client and server tests. HQ may also run one scheduled PC benchmark every four hours or test locally on explicit request. Record local measurements separately from hosted release evidence. Use isolated jobs. Retry memory failures with fewer Gradle workers or smaller scenarios. A reduced pass does not clear the original failure. If a runner dies before retry, schedule a separate smaller hosted run. Investigate ordinary failures at the original scale. Never publish saves, private PC measurements, access credentials or third-party binaries.
