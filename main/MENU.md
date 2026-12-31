# Single-player menu adapter

The public UI contract is [BattleMenu](src/main/java/org/brokenaccord/BattleMenu.java). [BattleClient](src/main/java/org/brokenaccord/client/BattleClient.java) is the only client bridge. [MenuController](src/main/java/org/brokenaccord/MenuController.java) runs on the integrated server. [BrokenAccordClient](src/main/java/org/brokenaccord/client/BrokenAccordClient.java) is the physical client entry point. It calls Claude's [BattleUi.install](src/main/java/org/brokenaccord/client/ui/BattleUi.java) once. BattleGateway.LIVE delegates to BattleClient. The client HUD owns objective presentation so Minecraft's action bar stays free. Commands and GameTests require no client classes. [Hosted compilation and headless launch passed](https://github.com/anjo7778/Broken-Accord/actions/runs/52916485570/job/163826120689). [Standalone](https://github.com/anjo7778/Broken-Accord/actions/runs/52920127493/job/163837947473) and [modded](https://github.com/anjo7778/Broken-Accord/actions/runs/52920127493/job/163837948091) development clients passed the first three-role scenario. The full acceptance checklist remains open.

## Reading and submitting

Call on the render thread. Read on entry, after world selection and after a character change. In battle, allow one read at a time and refresh at most four times a second. Never wait synchronously. Completion is delivered on the render thread. Ignore completions from screens that have closed. A missing world returns an unavailable view with no route or fake battle.

```java
BattleClient.read().thenAccept(reply -> {
    // Check screen identity before painting the returned immutable view.
    renderState(reply.view(), reply.message());
});
```

The player chooses settings and a side locally. READ never starts a round, creates a plan, loads a spawn column or grants equipment. The selected faction defaults to NATO. Only an explicit confirmation may submit a deployment. In an existing save, disclose ordinary damage, teleportation, persistent equipment, loose drops and the absence of automatic terrain construction or restoration. The first objective is the current block. The second is 32 blocks ahead unless the player has a sector plan. The checkpoint and village labels describe the scenario, not generated structures.

```java
if (!BattleClient.pending() && preview.allows(selectedAction)) {
    BattleClient.submit(preview, selectedAction, selectedSettings).thenAccept(reply -> {
        renderState(reply.view(), reply.message());
        if (reply.accepted()) finishConfirmedAction();
    });
}
```

The example callbacks are presentation responsibilities. Use the actual Reply returned by the server. Keep deployment open on rejection, show the reason and refresh the preview before retrying. A changed location, plan, character, spectator mode, kit capacity threshold or revision requires a new preview. The client rejects concurrent writes. The server rejects queued stale submissions and recalculates action permissions. The menu does not run arbitrary chat or commands.

## View and intent mapping

| View | Behavior |
| --- | --- |
| UNAVAILABLE | Preserve Minecraft world selection, settings and Back. No deployment, resume or fabricated preview. |
| SETUP | Use settings 8 / 30 / 120 by default. Bound bots to 1–32 per side, tickets to 1–1000 and seconds to 10–3600. Show the actual route and facing. A loaded gun mod is a capability hint. It can still fall back when creating a kit. |
| ACTIVE | Settings are locked. Read the actual role and objective. Progress is 0–1. If the objective is absent, show the disabled reason and leave or stop options. |
| RESULT | Display the natural winner, reason, sectors taken, elapsed simulation seconds, bot deaths and replacements. Replay and change setup lead back through a fresh confirmation. No persistent resume. Manual stop returns to setup. |

| Intent | Server behavior |
| --- | --- |
| NATO / EDC | Start a fresh round with the requested settings or join an active round. First-sector spawn clearance is checked after confirmation. Full inventory defers the kit. Changing teams requires leaving first. |
| SPECTATE | Start or watch an AI battle. Free-flight and recentering require existing Spectator mode. Otherwise show “Watch with HUD” and explain that Survival risks remain. No automatic mode switch. |
| REDEPLOY / SUPPLY | Move to the current faction spawn or retry a deferred kit. Respect the reason attached to each disabled action. |
| LEAVE | Unenlist or stop watching. The battle continues. |
| END | Require explicit end confirmation in the UI. Stop the battle, retain the plan, and return to the world. Minecraft Save and Quit stays available. |

## Tactical map adapter for 0.2

[BattleMap](src/main/java/org/brokenaccord/client/BattleMap.java) prepares a projection and a [MapState](src/main/java/org/brokenaccord/client/mapview/MapState.java) from an accepted menu view. Only the hosted client driver exercises it so far. The 0.1 HUD remains unchanged.

On the render thread call `observe(view, nowMillis)` once per accepted, ordered view. A front change starts the five-second cue. Regrouping continues until the server first reports arrival. A spectator sees the new front without a regroup order. A brief unavailable view hides the previous position until a fresh one arrives. Setup, results, leaving the battle and replacing the route reset the cue. Call `clear()` on world exit even when the new world has the same dimension ID. A replay of the very same route could otherwise look like an advance if all intervening result and setup snapshots were missed.

For each visible frame supply the current dimension, `MapLayout.map()`, the local player’s feet and yaw, the same millisecond clock and the reduced-motion setting to `frame`. Suppress the panel if the frame is absent, the HUD is off or the debug screen is open. Rebuild the panel on projection or layout changes. Do not add another polling loop. The derived bounds use the outermost route anchors and the demo’s 32-block horizontal margin. These bounds only control map scale. The adapter receives no soldier list, targeting data or deployment grids.

The HUD shows the server’s rounded-up 3D distance to the sector center. The map reports a horizontal distance to the **edge**. At the first anchor on flat terrain the second anchor is 32 blocks away and its six-block zone begins 26 blocks away. A player directly above it can still be outside because capture permits a vertical difference of at most four blocks. Only the server’s `inside` flag establishes arrival.

The hosted driver requires `BA_CLIENT MAP PASS deployments=3 respawns=2 stops=3 rendered=false` after exercising three roles, both player respawns and all three manual stops. These checks use actual menu replies and local poses with a 320×240 layout. The separate synthetic renderer job uses controlled snapshots. The [on-foot trial](#controlled-on-foot-advance) checks the adapter at a real front change. The live map overlay remains disabled.

## GitHub-hosted graphical check

The [driver](src/clientSmoke/java/org/brokenaccord/smoke/HostedClientSmoke.java) uses a physical-client [NeoForge event subscriber](https://docs.neoforged.net/docs/1.21.1/concepts/events/). Normal builds type-check it with the game classpath in a separate `compileClientSmoke` task under `check`. Its output is excluded from the gameplay jar and the Jupiter runtime. The [ModDevGradle client run](https://github.com/neoforged/ModDevGradle#runs) uses a fresh game directory only when explicitly enabled in Actions.

Integration can run the [launcher](hosted-client.sh) from the repository root in separate GitHub-hosted Ubuntu jobs with Java 21, Gradle setup, Xvfb, xauth, Mesa software rendering and a 25-minute job timeout. Use `bash main/hosted-client.sh standalone` in one job and `bash main/hosted-client.sh mods` in the other. The latter calls the pinned dependency helper. Never run this harness on a personal computer or reuse a world. Keep any client failures visible alongside the existing six suites.

The driver uses Tab and Enter to select Play, create a Quick demo, choose a side and confirm the default NATO deployment. It awaits a paused integrated server and reads the actual plan. EDC, HUD-only watching and the stop confirmations use mouse clicks. It inspects the server role and inventory space, waits for the client weapon and supply stacks, posts the default menu key and uses End battle and its confirmation. It checks for an idle server view, then repeats as EDC and as a HUD-only observer in Survival. The observer retains prior equipment without receiving more. The trace lists any key conflicts. Synthetic clicks and key events exercise in-game handlers without testing physical keyboard input. The initial kit check counts TaCZ stacks by namespace and quantity. A separate shot check reads the gun components after the player respawns.

Keep `evidence/client-standalone/` and `evidence/client-mods/` as separate workflow artifacts, including on failure. Each successful job requires a clean process exit, its own `BA_CLIENT PASS` trace and the full set of frames listed below. The first group comprises 19 readable 1280×720 PNG files from [Minecraft's framebuffer](https://mappings.dev/1.21.1/net/minecraft/client/Screenshot.html). [FrameReview](src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java) rejects blank images and unchanged adjacent screens. The collapsed Actions log group contains a 640×360 base64 JPEG preview for each frame from the disposable demo. The original PNGs remain in the workflow artifact. Inspect the screenshots before reporting visual results. Missing or obscured widgets, bad scaling, blank frames and input conflicts need manual review. Do not upload world folders, raw launcher logs or dependency jars. The new demo uses random terrain seed settings. This check cannot establish comparable frame times.

### Hosted editor screen check for 0.2

Before the first accessibility check, the [editor helper](../editor-checks/src/clientSmoke/java/org/brokenaccord/smoke/editor/HostedEditorChecks.java) opens the real editor against an in-memory gateway. It starts and returns at the original title screen without opening a world. Both ordinary clients require six `BA_CLIENT EDITOR page=` entries and exactly one `BA_CLIENT EDITOR PASS` before accessibility begins. The separate isolated casualty run skips this interaction.

At 320×240 GUI units the helper inspects widget bounds, overlap and keyboard focus on Plan, Sector, Bounds, NATO, EDC and Review. It exercises cancellation, duplicate callbacks, preview rejection, stale and late load responses and a current load. Resizing to 640×360 must preserve an incomplete coordinate until reset. Save and Apply stay disabled. These observations cover synthetic input and read-only requests. They do not verify text rendering, physical input, preset storage, server authority or live deployment.

### Accessibility and performance runs

The [accessibility checks](../accessibility/src/clientSmoke/java/org/brokenaccord/smoke/accessibility/HostedMenuChecks.java) share the first deployment. The window stays inside a 2048×1152 virtual desktop. Title, world choice, setup and deployment each get a separate frame at six settings. The test checks focus order, widget bounds, Back, Escape and exactly one confirmed NATO write. Each variant needs its own ACCESS pass and all 24 additional screenshots alongside the 19 standard frames. FrameReview reads these mixed sizes separately and prints `BA_LAYOUT` previews. This exercise does not establish narrator output.

| Window | GUI scales |
| --- | --- |
| 1280×720 | 2 and 3 |
| 1920×1080 | 4 |
| 1280×960 | 2, 3 and 4 |

Minecraft limits 1280×720 to scale 3 to keep 240 scaled pixels of height. The 1280×960 run at scale 4 checks the 320×240 layout.

For the [spectator diagnostic](../performance/INTEGRATED.md), `-PbaProfile` sets up a separate 1280×720 client in the fresh `BA_PROFILE_HOME` directory. Only a GitHub-hosted runner can activate this switch. It cannot be combined with `-PbaClientSmoke`. The performance observer supplies its own driver and selected runtime jars through `-PcompatDir`.

### Combat checks and final observations

The [player helper](../player-checks/src/clientSmoke/java/org/brokenaccord/smoke/player/HostedPlayerChecks.java) runs in the disposable client between each fighter's deployment frame and the pause menu. It attributes controlled damage to actual AI soldiers, tests allied damage cancellation and opposing damage, checks the immediate ticket change and clicks Respawn. NATO loses the first inventory and receives one replacement kit. EDC temporarily uses keepInventory and must retain both prior kits. The replacement connection must attach before its queued deployment. During that transition the menu blocks both redeployment and supply. The helper observes attachment, crosses a server tick and waits for the pending reason to clear before checking placement once. It checks side recognition, redeployment and rejection of extra supply. This checks damage handling independently of projectile accuracy or real weapon input.

The [gunplay helper](../gunplay/src/clientSmoke/java/org/brokenaccord/smoke/gunplay/HostedGunplayChecks.java) runs after the replacement character and exact inventory checks. It uses synthetic hotbar and mouse input, starts with 20 client ticks of no firing, and counts new server projectiles by player UUID. The standalone EDC leg must fire one arrow, increase the bow use statistic and consume one arrow. The standalone NATO leg preserves its full stack for EDC's inventory check. With TaCZ, both sides must fire their own issued rifle in SEMI mode, produce a player-owned TaCZ projectile and spend ammunition. The launcher requires exactly one matching pass and a post-shot frame per tested role. If a later step fails, the launcher still attempts to preview each available post-shot image and fails the job. Review the BA_WEAPON previews because the deployment screen can still show a weapon retained from an earlier round. The gunplay marker only reports firing and ammunition.

The [projectile observer](../projectile-checks/src/clientSmoke/java/org/brokenaccord/smoke/projectile/HostedProjectileChecks.java) checks the same shot against an isolated opposing soldier. After the respawn and placement checks, the hosted [shot scene](src/clientSmoke/java/org/brokenaccord/HostedShotScene.java) moves the player sideways about 48 blocks in the disposable flat world while keeping the current view direction. It creates one full-health soldier from the same battle, outside the scored roster, on a temporary half-block stand four blocks ahead. The stand aligns the torso with a level shot. The soldier receives no orders, scripted damage or health changes. The two regular squads keep fighting.

A separate PROJECTILE pass requires the trigger, player, projectile and target to match a real collision and measured health loss. The launcher also requires a LANE restoration for each shot. The fixture retires its target and stand after the hit. Errors also request cleanup. This controlled shot cannot establish combat accuracy, physical input or kills.

### Native player reload

In the modded EDC leg, the [reload observer](../reload/src/clientSmoke/java/org/brokenaccord/smoke/reload/HostedReloadChecks.java) records the issued AK-47 before Gunplay fires. Once Projectile has verified the hit, the launcher removes the target and stand. The player stays away from the squads for the reload. A 20-tick control checks for uncommanded changes. One synthetic reload press must start and finish a native server-side reload. The same player and rifle must gain exactly as many rounds as the 7.62×39 reserve loses. The chamber counts separately from the magazine. Other ammunition must stay unchanged. The launcher checks marker order and compares the post-shot and post-reload frames before the player returns to the battle.

NATO retains its full reserve through the EDC inventory check. This test covers one partially loaded AK-47. Empty reloads, animations, physical controls and soldier reloads remain separate questions. The standalone run rejects reload output.

### Settings, world exit and title navigation

The [modded MENU failure](https://github.com/anjo7778/Broken-Accord/actions/runs/52962380863/job/163978122590) ended on a death screen after a three-minute wait. That trace did not establish when the player died or whether the key was consumed. The revised driver keeps the player in the isolated lane through shot verification and any reload. With the same living player, clear screen and no pending action, it sends a single Battle menu binding click before the normal UI listener in the same client tick. Both the client and the integrated server must pause on the battle menu. Only then does the server restore the player. The driver requires the same living character back within 0.1 blocks of the original position before continuing. It never grants immunity or retries the key.

The two lane transitions have separate ten-second limits. The driver records screen changes, pending actions, server and client health, return offset and death ticks. Each regular client must have exactly two player deaths across the entire run and one ordered pause and return for each verified shot. The menu step also fails on an unexpected death or a wait over fifteen seconds.

The NATO menu trial toggles reduced motion and the battle HUD, reads the four writes from the disposable config directory and restores the defaults. It opens Minecraft settings, clicks Done and Back and compares the paused battle with its original role, objective, deployment revision, inventory space, settings and route. After the spectator replay the driver opens Minecraft's pause menu, clicks Save and Quit and requires a stopped integrated server, a detached client and a saved level.dat. It switches from the Broken Accord title to the standard title and back. Twelve BA_NAV frames cover these steps. The [packaged observer](packaged/README.md) separately checks a between-round reopen.

### Save and Quit during an active NATO round

The [mid-round check](src/clientSmoke/java/org/brokenaccord/smoke/HostedMidRoundQuit.java) starts after the title-screen checks in both regular development clients. It reopens only the disposable Quick demo save, checks for a new integrated server and an idle menu, and moves the prior spectator to the first anchor in Survival. It uses the server menu action to deploy NATO with four bots per side and 31 tickets. The nondefault settings make it possible to detect a stale setup. This extra match is deliberately interrupted and earns no result, replay or endurance credit.

The [deployment check](src/clientSmoke/java/org/brokenaccord/smoke/HostedDeployment.java) submits server menu actions in one task before the first active tick. It tries to start above the flat field, returns to the ground and resubmits the old preview. Both attempts must fail. It fills only empty main inventory slots with temporary stone, rejects the outdated preview, then deploys NATO with a full inventory. A repeat deployment must fail. The player can collect the kit only after freeing two slots and refreshing the preview. The check expects one bow and 32 arrows or two TaCZ stacks of 1 and 30 items. It removes its temporary stacks, rejects duplicate supply, leaves and rejoins the same match, and compares the inventory and selected slot. These submissions exercise server validation directly. They do not measure physical double-click handling or network timing.

With both armies present, the driver pauses through the Minecraft menu. It records the soldiers and their arrows by UUID on the server thread. The standalone case needs at least one soldier-owned arrow and the modded case requires none. It clicks Save and Quit during the battle without first ending or resetting it. After shutdown it opens the same save on another server, checks a persisted private player marker and requires Survival, an idle setup at the player's position, default settings, no role, no objective, no result and no active battle counters. It looks for saved participants by UUID and for named NATO or EDC pillagers. The sampled checks must span at least 40 server ticks with the recorded chunks and their entity data loaded. The driver then saves and quits again.

The same task uses the server command dispatcher with the private demo owner. It requires failed starts for `/ba play`, `/ba play edc` and `/ba demo` before returning to the ground. Setup must stay unchanged. An explicit `/ba start` with no plan must also fail. The dispatcher must return zero for both supply commands with zero or one free slot and for a repeat `/ba supply` after collection. It then rejects an immediate switch to EDC, leaves, deploys EDC, leaves and deploys NATO again. The last two deployments must preserve the original kit in the same round. This exercises command handlers with cheats enabled in the demo, without simulating chat input.

Require one each of `BA_CLIENT COMMANDS PASS`, `BA_CLIENT PREFLIGHT PASS`, `BA_CLIENT MIDROUND paused` and `BA_CLIENT MIDROUND PASS` in each log. There are no extra images or retained save files. This is a sampled check of the active area. Projectiles from other mods, ordinary drops, inventory rollback and terrain restoration are outside its scope.

The hosted launcher requires one player pass and five `BA_CLIENT SUMMARY` entries. On the integrated server thread, `BrokenAccord.lastRound(ServerLevel)` returns an immutable summary scoped to the last finished battle in that level. It is unavailable during play or after reset. Match IDs agree with `profileCounters`. A manual stop has winner NONE. Each report includes distinct slots deployed, eligible player deaths, the subset attributed to opposing soldiers, and counts of tracked live soldiers or arrows that resisted discard across front changes and final cleanup. Rifle fallback and targeting bridge failure counts are separate from normal local scans. Provider-internal errors need the provider's own statistics. These observations alone do not establish a packaged endurance run.

### Controlled on-foot advance

After the active quit test has returned to title, the [on-foot trial](src/clientSmoke/java/org/brokenaccord/smoke/HostedAdvance.java) reopens the same disposable save. It verifies the saved owner and idle setup, finds a clear loaded lane and places the player at two anchors 32 blocks apart for `/ba sector 6`. It starts a zero-bot match with 31 tickets and 120 seconds per sector. The player joins NATO with existing equipment. This separates movement and scoring from combat and random casualties.

From the deployment point 13 blocks behind the first objective, only the simulated Forward key drives movement. The driver requires multiple movement ticks and partial capture progress inside each circle. At the first capture, the player must stay behind while the server advances the front and raises tickets to 36. A redeployment request using the first sector's preview must be rejected. The map adapter must report a new objective and regroup guidance, clear the guidance on arrival and forget the route at results. The test displays the ordinary HUD. It does not enable a tactical map.

Four `BA_WALK` previews cover first capture, the new objective, second capture and the result screen. Check the HUD and ticket counts visually. The trial requires a NATO win, both sectors taken, at least 24 NATO player seconds, no bot deployments or player deaths, a clean summary and a return to title. Require one `BA_CLIENT WALK PASS` between the mid-round and final client pass markers. This is a separate scripted result outside the five main summaries. It does not establish player movement under enemy fire, physical input or combat balance.

### Passive motion checks for 0.3

Both regular clients use [HostedLaneMotion](src/clientSmoke/java/org/brokenaccord/smoke/HostedLaneMotion.java) to read the lane sampler's raw motion inputs on the integrated server. No fire guard is active. No extra worlds, commands or input are involved.

- Count up to 64 newly spawned NATO soldier projectiles during the first NATO deployment and 64 EDC soldier projectiles during the second, EDC deployment. Exclude player shots, loaded projectiles and the wrong weapon type. At projectile creation, count horizontal shooter steps above 0.02 and up to 1 block since the previous position. Report nonfinite or over-5 steps separately. When a living, unmounted allied player is present, read that player's reported horizontal motion by UUID. This can include stale motion after a teleport.
- During the zero-bot southbound walk, compare the server's one-tick change in Z with reported Z movement every fifth battle tick. Compare movement above 0.02 and up to 1 block. After movement, count stops only after 20 consecutive ticks with at most 0.001 block of Z drift per tick. A quiet report has at most 0.001 block of horizontal motion.
- Require one `BA_CLIENT MOTION` entry for each faction with at least one shot and one walk entry with movement and stop observations. Inspect the actual reported counts separately, including any zeros. These checks do not establish simultaneous walking under fire, a safe firing lane, mounted behavior or a performance benefit.

### Spectator flight and replay

After the three manual stops the hosted driver uses the demo world's command permission to switch its own player to Spectator mode. The gameplay menus never change modes. The driver types 10 seconds per sector in standalone setup and 15 seconds with TaCZ and Gore Ragdoll, deploys as a spectator and checks its first camera position against the actual sector center. It holds the Jump binding until the camera rises at least one block. Both battles run to a natural result with the same route and settings. Replay requires another deployment confirmation and a fresh server revision. Returning to the world must leave the spectator mode intact.

The launcher requires the observer pass and nine further frames, including both result screens. Both clients require 68 common UI and gameplay PNGs including the four on-foot frames, plus steps.log. Standalone adds one bow frame for 69 total. The modded client adds two rifle frames, one reload frame and eight casualty frames for 79 total. The observer uses the same Quick demo session and tests gameplay only. The Performance diagnostic uses a separate world, observer and runner.

The regular modded replay begins checking the spectator camera after 150 ms of unobstructed world view. The driver waits for the centered position and 38° pitch. It arms the sampler before reading the opening HUD frame and saves that frame as a PNG after sampling. This keeps compression out of the opening exchange. The initial flight and standalone replay use a one-second dwell. The modded first round and replay share the same 15-second setting. The driver requires camera readiness within two seconds with at least 14 displayed seconds left on the first objective before arming. This protects the existing 12-second sampler budget from a normal sector timeout. A front change, early result, missing subject or partial sequence still fails. Both natural results must retain the chosen settings and fit within two sector clocks. No production clock changes.

The [death sequence helper](../ragdoll-checks/src/clientSmoke/java/org/brokenaccord/smoke/ragdoll/HostedRagdollChecks.java) correlates two adjacent living renders with a confirmed server death and six subsequent frames. Selection must occur within 300 ms of the original server callback. The first post-event read must finish before 350 ms. The last frame targets at least 1,150 ms. The [replay diagnostic](../integration/replay.py) matches the entity ID and death tick to a spectator distance and compares the first post-event offset with the end of readback. `openingReadUs` measures the separate HUD screenshot. The timing trace distinguishes delayed confirmation, a still-living client entity, frame spacing and a late readback.

Inspect the full context and fixed crops for independent movement, fresh stains, duplicate bodies, clipping and settling. The [upstream mod description](https://www.curseforge.com/minecraft/mc-mods/gore-ragdoll) lists pillagers and TaCZ. The smoke driver reads a few typed hints from the runner's generated settings after sampling. A literal pillager entry in the type list and a configured radius cannot establish which entities had physics active. Missing settings stay unknown. No settings are changed for the casualty observation.

### Optional isolated casualty observation

The separate [isolated launcher](hosted-isolated.sh) uses a fresh GitHub-hosted Linux client with both mods. It creates its own Quick demo, enters Spectator before the first deployment and selects one soldier per side, 30 tickets and 30 seconds per sector. The stationary camera watches the first broadside exchange. The [isolated helper](../isolated-scene/src/clientSmoke/java/org/brokenaccord/HostedIsolatedScene.java) and its sampler take the baseline and eight early images. The driver ends the battle through the menu and checks the first round summary for both soldiers, no player deaths, no remaining soldiers or arrows and no fallback.

Keep `evidence/client-isolated/` separate even on failure. A complete capture needs a clean pre-fire frame and eight frames around the same confirmed casualty. Both reviewers check identity, hashes and timing. The launcher validates the appended timing fields against the first post-death frame. Only the archived IsolatedReview receives a temporary copy of the log ending the casualty row at `preHurt`. The uploaded log, RagdollReview and LateReview retain every field. Compare the wide context and close crops for new blood, limb motion, overlap, clipping and settling. A verified sequence still requires visual review. Exit 3 records insufficient evidence after clean teardown. Other failures include missing markers or unsafe conditions. No isolated observation replaces the regular 8v8 replay.

When Integration sets `BA_LATE_OBSERVATION=true` for this job, the [late observer](../late-observation/src/clientSmoke/java/org/brokenaccord/smoke/late/HostedLateObservation.java) continues watching the same death from the same camera before the driver opens the menu. It targets 1.6, 2.0, 2.5 and 3.0 seconds after the server callback. The launcher preserves partial frames in `evidence/client-isolated/late/` even if the client fails. After the two early reviewers pass, [LateReview](../late-observation/src/clientSmoke/java/org/brokenaccord/smoke/late/LateReview.java) must correlate the four late frames with the same casualty. Compare all wide and detail views after the particle burst clears. Record any overlap, staining, clipping, displaced body, independent limb motion and settling. If the view is ambiguous, record an inconclusive result. A missing entity alone cannot establish physics.

## Remaining hosted acceptance

Use a GitHub-hosted graphical client in a disposable world. Retain the paused server checks and B conflict trace alongside TaCZ. Verify that remapping updates the hint. Retain the contested HUD stripes seen in both flight checks. Check that title and Back never start a match, that loading a world preserves choice without joining, and that an invalid spawn leaves the current save intact. Double-click deployment and confirm exactly one round and kit. Move between preview and confirm and require a refreshed preview. Retry after a full inventory. Exercise NATO, EDC, spectator mode, HUD-only watching, death, pause, resume, end, replay and reopening the save. Ensure closing a screen or changing worlds drops outdated replies. Verify the host's 16:9, 4:3, narrow-window, scale, keyboard and narration matrix. Repeat without optional mods. No local launch is permitted.

The headless scenario exercises battle logic and the JUnit contract tests exercise settings, disabled offline actions and immutable preview matching. They cannot establish screen layout, integrated-world operation, visual compatibility or input focus.
