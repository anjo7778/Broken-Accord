# Broken Accord • Breakthrough

**Single-player only.** Minecraft Java 1.21.1, NeoForge 21.1.262 and Java 21. The main project has no required gameplay dependencies. Use a private single-player world. The rifleman start works without cheats. Custom sector setup, the `/ba demo` command and repeatable kit commands require cheats. Commands are limited to the world owner in a private world. Opening to LAN stops the battle. See the [optional file pins and checksums](../ci/mods.sh) and [Battle CI matrix](../.github/workflows/battle.yml).

## Start from the menu

1. Select **Play Broken Accord** and choose **Quick demo world** for a new flat Survival save with commands enabled. You can also select or create a Minecraft world. Back up existing saves before playing. Deployment moves your character and combat can change your inventory and world.
2. Confirm the battle settings with **Choose side**. Keep **NATO rifleman** for the first match and press **Deploy**. Before deployment you can back out, move to clearer terrain and reopen setup with **B**.
3. Follow the objective in the upper left. Use **B** or **Broken Accord** in Minecraft’s pause menu for battle controls. You can remap B in Minecraft’s controls. End the battle through the confirmation screen or let it finish to see the result and replay.

For AI vs AI, choose **Watch with HUD** in Survival. You remain vulnerable. For free flight, enter Spectator mode near ground level before opening setup, then choose **Spectate**. Broken Accord leaves your game mode unchanged.

### Large battles

**Bots per side** accepts 1–256. Type 256 for 512 NPC slots plus your own player. The default stays at 8 per side. The setup does not increase NATO tickets for you. At high casualty rates, 30 tickets can end the round quickly.

For a first large battle, use the flat Quick demo. Through 32 bots the camps keep their existing five columns. Larger formations use up to 29 columns and nine rows, two blocks apart, with the player position reserved in front. For the standard two sectors, allow at least 28 blocks on each side of the axis, 29 behind the first point and 29 beyond the second. The game tries nearby loaded ground when blocked and retries failed placements after 40 game ticks. Terrain, deaths and replacement delays can keep live counts below the selected capacity. No terrain edits are required. The [hosted capacity trial](TRIALS.md#capacity) records the first wave separately from later losses.

On [e87ce62](https://github.com/anjo7778/Broken-Accord/actions/runs/52987771891), the [bow client](https://github.com/anjo7778/Broken-Accord/actions/runs/52987771891/job/164062439869) and [TaCZ with Gore Ragdoll](https://github.com/anjo7778/Broken-Accord/actions/runs/52987771891/job/164062440132) both deployed 256 live soldiers per side on flat ground alongside a NATO player. Both recorded movement, casualties, ticket loss, reinforcements and a clean reset. These were short checks with 1,000 tickets. Twelve game seconds with rifles took about 49 seconds on the hosted runner. Start small and raise the count gradually. Full rounds and uneven terrain at this size still need verification.

## Start from a command

Use a disposable single-player world on Easy, Normal or Hard. Start on flat, clear ground in an area with at least 25 blocks of clear space behind you and 55 ahead. Stand at the first objective and face the direction of attack. Leave two inventory slots empty and select an empty hotbar slot if convenient.

1. Run `/ba play` in Survival. With no existing battle or plan, this creates two sectors 32 blocks apart with 8 bots on each side, 30 NATO tickets and 120 seconds per sector. It deploys you beside your NATO squad facing the first objective. The squad advances on its own.
2. With TaCZ and its default pack, take the M4A1 and 30 spare rounds. Without them, use the bow and 32 arrows. Your items stay in their slots. If you were holding something, look for the newly issued weapon in the slot named in chat and select it. If your inventory was full, free two slots and use `/ba supply`.
3. Follow the HUD bearing and distance to the white ring. Hold it with your allies until NATO takes the sector. At the sector change, advance on foot or choose **Redeploy** in the battle menu to teleport to your new spawn. The command `/ba deploy` also works. EDC fights on its own.
4. After death, respawn normally. The mod remembers your side for this battle and redeploys you in the same dimension if space is clear. Riflemen receive a fresh kit when vanilla death drops are enabled. With `keepInventory` enabled you keep the original kit. Existing drops remain subject to world rules.

Use `/ba play edc` to defend with the fictional EDC and its AK-47 or bow. Either play command can join a round already in progress. When a plan exists without a running battle, play reuses its positions and starts with the default 8 bots per side, 30 tickets and 120-second timer. Use `/ba reset` to start somewhere else.

**Spawn checks.** For a battle with bots, the menu and commands look for at least one clear position on each side of the first sector before starting. A failed automatic start leaves you free to move and try again. With a custom plan, clear the blocked spawn or use `/ba reset` to replace the plan. Later sectors, room for a full wave and the path to the objective still depend on terrain.

**Inventory effects.** One standard issue per life in a battle. To switch sides, leave first. You keep your current gear when you switch or rejoin. Neither action grants a second kit. Starting a new battle can grant another kit. Issued weapons and supplies remain ordinary items when the round ends, so this changes survival progression. No additional armor or equipment mod is required.

### Other ways to play

**Watch AI vs AI.** With cheats enabled and an empty plan, enter `/gamemode spectator` before `/ba demo` for an overhead view. The camera moves to the next active sector when NATO advances. Fly freely, use `/ba spectate` to recenter, or use `/ba leave` to end tracking. After the round you remain in spectator mode at your current location. Move to a safe spot before switching back. You can also start from another game mode to see only the HUD.

**Bring your own gear.** Use `/ba join nato` or `/ba join edc` in an active round in Survival or Adventure to enlist without automatic kits. The mod never changes game mode, clears inventories or restores lost items. Ordinary damage, hunger, equipment loss and world rules still apply. Soldiers use pillager models, with silver helmets and aqua names for NATO and gold helmets and red names for the fictional EDC. The active capture circle is marked with white particles.

### A custom checkpoint and village

1. Run `/ba reset`. Stand at the road checkpoint, face toward the village, and use `/ba sector 6`.
2. Stand in the village square, face the same direction, and use `/ba sector 8`. Place both centers at foot height. Keep lines of approach navigable and avoid water, cliffs and obstructions.
3. Run `/ba start 8 30 120`. Only the checkpoint scores. When it falls, the bots redeploy at the square and you can advance on foot. You can join after the start.
4. Use `/ba status` to see the current objective, tickets, progress, clock, deployment and combat counters, and optional targeting activity. After the round, use the same start command to replay the plan.

| Command | Effect |
| --- | --- |
| `/ba play`, `/ba play nato`, `/ba play edc` | Start or join as a rifleman. NATO is the default. |
| `/ba supply` | Collect an outstanding rifleman kit after freeing two slots. Both supply commands report failure if no kit is issued. |
| `/ba demo` | Start a two-sector AI-only demonstration. Requires cheats and an empty plan. |
| `/ba watch` | Follow the HUD only, without camera movement. |
| `/ba spectate` | While in Spectator mode, leave your faction and follow the active sector from above. |
| `/ba join nato`, `/ba join edc` | Enlist and deploy. Joined players in Survival or Adventure count for captures. |
| `/ba deploy` | Teleport to the current faction spawn. Respawning there is automatic in the battle dimension when space is clear. |
| `/ba leave` | Remove membership or observer HUD. Logout also removes membership. |
| `/ba sector <radius>` | Append a sector of radius 3–10 at your position and facing. Up to 12 in one dimension. |
| `/ba start <bots> <tickets> <seconds>` | Start a defined plan in its dimension. 0–256 bots per side, 1–1000 tickets and 10–3600 seconds per sector. Large battles depend on terrain and hardware. |
| `/ba kit` | Issue an extra kit to two free slots. Requires cheats. Repeatable, with no inventory rollback. |
| `/ba stop` | End the battle, remove live soldiers and tracked arrows, release the active chunk ticket and retain the plan. |
| `/ba reset` | Stop and forget all sectors. |

### Scoring

NATO must capture every sector in order. Each second, up to three uncontested NATO occupants add one point each toward 12. Opposing occupants freeze progress. Without NATO, one point decays per second. **EDC control** means the sector still belongs to EDC. The same label appears when the circle is empty, so it does not reveal whether defenders are nearby. Occupants must be within four vertical blocks of the center. Each nonfinal capture restores five tickets and resets the sector timer. The announcement gives everyone following the battle the new objective coordinates. It tells NATO to advance and EDC to fall back. Observers receive no redeployment prompt. A capture on the last second counts. Each NATO soldier or enlisted NATO player death costs one ticket. EDC wins at zero tickets or when time expires. Bot replacements are due after four seconds for NATO and seven for EDC, subject to free space.

### Optional mods

The [infantry review](../INFANTRY.md) covers a potential NPC provider. The current build uses its own soldiers. No Dochi mod is required or wired into the round.

* With the official TaCZ default pack, the adapter requests an M4A1 and 5.56×45 ammunition for NATO, an AK-47 and 7.62×39 for EDC. Soldiers use the TaCZ operator API. A soldier gets a replacement weapon after emptying the magazine, then waits 50 ticks to fire. Native soldier reload and finite bot reserves remain unverified. Drawing, cooldown and reload states wait for the operator. A soldier with repeated unrecognized firing failures switches to a bow. Missing or incompatible API methods trigger a logged battle-wide bow fallback. A third-party mod failing during loader startup can still prevent a launch.
* Soldiers use Minecraft’s pillager entity type. In a [hosted close-range TaCZ trial](https://github.com/anjo7778/Broken-Accord/actions/runs/52986677686/job/164058804447) with Gore Ragdoll 0.6.1, an EDC roster soldier fired its AK-47 and died from the NATO player’s M4A1. At eight blocks, the legs and torso folded separately and the body settled on the ground after the original entity disappeared. The test fixed the camera, held additional enemy fire and kept the ally off camera. Earlier [crowded combat footage](https://github.com/anjo7778/Broken-Accord/actions/runs/52985771570/job/164055789534) was inconclusive. Visibility in a large fight or at greater distances may differ. Without Gore Ragdoll, standard Minecraft deaths remain available.
* The optional performance mod uses [API v1](../performance/API.md). Each battle has its own UUID. Every five ticks, main drains and validates current actors, teams, range and sight on the server thread, then submits the next roster. Missing decisions use a nearest visible enemy scan. Shutdown cancels the job. No performance benefit is assumed.

### Scope

One in-memory battle and sector plan in the current single-player world. No terrain building, saved matches, loadout rollback or automatic return to the original location. At a sector change the old roster is removed without charging tickets. The first replacement wave is due 20 server ticks later, subject to free space. Friendly damage is canceled for attacks attributed to participants. Environmental damage, unrelated mobs, delayed projectiles, loot and other mods may still affect the world. Use an isolated arena. Opening to LAN and dedicated-server play are outside this release.

## Hosted evidence

[77c855f](https://github.com/anjo7778/Broken-Accord/actions/runs/52947320707/job/163929670171) advanced to main after both graphical development clients and the [six core suites](https://github.com/anjo7778/Broken-Accord/actions/runs/52947320707/job/163929079325) passed. The [combined packaged run](packaged/README.md) on that revision completed 17 battles in just over 31 minutes of active play. Performance comparisons remain open.

* [Standalone](https://github.com/anjo7778/Broken-Accord/actions/runs/52947320707/job/163928016362) and [modded](https://github.com/anjo7778/Broken-Accord/actions/runs/52947320707/job/163928016733) clients exercised deployment, scripted deaths and respawns on both sides, settings, HUD-only watching, spectator flight, two short AI results, replay and Save and Quit. Simulated controls covered six window and GUI scale combinations. Each weapon produced a player-owned projectile that damaged a stationary opponent four blocks away. One native player AK-47 reload moved two reserve rounds into the magazine with a round already chambered. This checks neither moving targets nor reload animation. See the [menu checks](MENU.md) for the exact observation limits.
* All three 8v8 AI matches ended without a player. [Standalone](https://github.com/anjo7778/Broken-Accord/actions/runs/52947320707/job/163928016901) ran out of time on the first point. The [modded](https://github.com/anjo7778/Broken-Accord/actions/runs/52947320707/job/163928016931) and [parallel](https://github.com/anjo7778/Broken-Accord/actions/runs/52947320707/job/163928016801) matches exhausted NATO tickets on the second point. In a [previous modded run](https://github.com/anjo7778/Broken-Accord/actions/runs/52945781968/job/163922897769), NATO captured both objectives with six tickets left.
* A scripted lifecycle test kept the same bystander at full health from tick 9 through tick 660, including three stop cycles. Both armies' attacks on allies and the bystander were blocked while attacks on opponents landed.

The hosted GameTests include two more controlled checks. One removes both soldiers, then checks the living world roster and slot accounting every tick through the 80-tick NATO and 140-tick EDC replacements. Both delays start at the next roster update. Early or late recovery, missing observations, a sector change or a spawn retry fails that fixture. The other puts one NATO soldier and one stationary, high-health EDC target on either side of a solid wall in the disposable arena. It requires no shots before the wall clears and real damage afterward. With TaCZ it reads the magazine plus chamber across a full 30-round cycle and requires a fresh gun, a 50-tick wait and another shot. This checks the mod's replacement mechanic. Native TaCZ reload animation remains unverified.

[857fef8](https://github.com/anjo7778/Broken-Accord/actions/runs/52955539276/job/163957140586) subsequently advanced to main with 224 Jupiter cases and both ordinary clients passing. [Standalone](https://github.com/anjo7778/Broken-Accord/actions/runs/52955539276/job/163955492097) and [modded](https://github.com/anjo7778/Broken-Accord/actions/runs/52955539276/job/163955492233) clients checked map geometry from actual menu replies without drawing a live map. A [separate renderer check](https://github.com/anjo7778/Broken-Accord/actions/runs/52953515149/job/163948675353) used synthetic positions.

On [7d32468](https://github.com/anjo7778/Broken-Accord/actions/runs/52957677542), the [standalone](https://github.com/anjo7778/Broken-Accord/actions/runs/52957677542/job/163962563633) and [modded](https://github.com/anjo7778/Broken-Accord/actions/runs/52957677542/job/163962563554) development clients quit during an active NATO round with four soldiers per side. Both reopened the same disposable save with idle setup and found no surviving battle actors in the sampled area across at least 40 ticks.

On [67af2ed](https://github.com/anjo7778/Broken-Accord/actions/runs/52959695524), both [standalone](https://github.com/anjo7778/Broken-Accord/actions/runs/52959695524/job/163969243492) and [modded](https://github.com/anjo7778/Broken-Accord/actions/runs/52959695524/job/163969243514) clients passed the [deployment and supply checks](MENU.md#save-and-quit-during-an-active-nato-round). A blocked menu start left setup intact. A full inventory deferred the kit until two slots were available, and rejoining NATO left the inventory unchanged. Both clients then repeated the active Save and Quit check.

The [standalone](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163975767545) and [modded](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163975767060) clients on 34e4863 then verified command rejection for blocked starts, a missing plan, denied supply and direct team switching. Leaving before changing sides preserved the single kit. The [promotion job](https://github.com/anjo7778/Broken-Accord/actions/runs/52961678273/job/163977437875) failed its final check even though main advanced to the tested revision.

The [controlled on-foot trial](MENU.md#controlled-on-foot-advance) passed on [standalone](https://github.com/anjo7778/Broken-Accord/actions/runs/52964699880/job/163985837791) and [modded](https://github.com/anjo7778/Broken-Accord/actions/runs/52964699880/job/163985837785) clients at e53fed4. The scripted NATO player captured both sectors without bots, earned five tickets and finished in 32 and 34 seconds respectively. The [overall run](https://github.com/anjo7778/Broken-Accord/actions/runs/52964699880) failed an evidence check. The newer EDC control label awaits hosted review.

### Optional native soldier reload experiment

The [separate hosted launcher](hosted-bot-reload.sh) adds two internal GameTests only in a disposable GitHub-hosted Linux job with both pinned mods. The experiment uses two stationary high-health soldiers, one issued gun each and a finite TaCZ reserve attached to each weapon. Each starts with 29 rounds in the magazine, one chambered and 35 in reserve. It requests a two-round top-up after the first shot, then a 30-round reload and a three-round partial reload after successive empty magazines. Each gun must fire exactly 65 times and remain empty for 20 observed ticks. The driver checks native reload state, stack identity, ammunition conservation, no shots during reload and no replacement guns. A separate reader checks both traces.

[The first fixture passed on 25bcceb](https://github.com/anjo7778/Broken-Accord/actions/runs/52953515149/job/163948675411). The M4A1 needed 39, 45 and 45 ticks for those transfers. The AK-47 needed 41, 53 and 53 ticks. Both guns conserved 65 rounds across 797 observations each, with six native requests and six completions in total. The [overall candidate](https://github.com/anjo7778/Broken-Accord/actions/runs/52953515149) failed a separate performance check.

The second fixture starts two native top-ups with 29 rounds in each magazine, one chambered and 35 in reserve. During reload it draws the EDC soldier’s same gun again and applies a scripted lethal hit to the NATO soldier. It requires the interrupted EDC controller to stop without transferring ammunition, an exact one-ticket loss, a new NATO soldier after the normal 80-tick delay from casualty processing and 20 observations with a fresh kit. [Both fixtures passed on 857fef8](https://github.com/anjo7778/Broken-Accord/actions/runs/52955539276/job/163955491725). The interruption occurred on tick 13, casualty processing on tick 15 and replacement on tick 95. The redraw does not exercise the player cancel key. Normal gameplay still uses the replacement gun. Animation and autonomous resupply decisions remain open.

All verification belongs on GitHub Actions. See the [integration policy](../INTEGRATION.md) for evidence requirements and the [menu checklist](MENU.md) for player checks.
