# Quick demo player pacing

This hosted integrated-client trial measures a rifleman advancing under enemy fire. It does not time a human's reaction, judge frame rate or measure the player's own aim. Review NATO and EDC separately. A failed or missing observation leaves the corresponding interval open.

## Reproduce on the integrated candidate

1. Integration runs two fresh GitHub-hosted Linux clients on the same revision, one per role, with Minecraft 1.21.1, NeoForge 21.1.262, Java 21, TaCZ 1.2.0-hotfix2 and Gore Ragdoll 0.6.1. Retain the existing mod receipts and ordinary regressions. Use no movement add-on, targeting provider, squad override, controlled duel or soak options.
2. Use the custom Quick demo world from Play, via Custom Game when present. Choose side → NATO or EDC rifleman → Deploy. Keep the private flat Survival world, two sectors, 8 bots per side, 30 tickets and 120 seconds per sector. Check the actual initial roster. Keep normal losses and vanilla death screen. Use the demo's own seed and record the observed seed. A pair of new worlds need not share one seed.
3. Walk forward toward the active objective using the deployment heading. Release on arrival, interruption or death. No scripted hurt, aim changes, spawn edits, commands to force casualties, added invulnerability or AI manipulation. Click Respawn at the first observed enabled opportunity. Repeat the same walk on the replacement, using its new front and orientation.
4. Record the end reason, release input, stop cleanly and check the actual round summary against the trace. Keep both partial and complete results, original frames, launcher exit and cleanup evidence. Client reviews the corresponding first-person frames. Main and Lead review the exact integrated commit and jobs.

## What the clocks mean

Use the integrated JVM's monotonic clock across both threads. Keep server ticks alongside observed elapsed time. Never multiply ticks by 50 to claim wall time. A server tick may contain multiple events. Never subtract times from different jobs or join two lives by entity ID alone.

| Boundary | Required evidence |
|---|---|
| Deployment | Successful server placement for this match, owner and generation. Menu navigation and the delay to the first HUD read are outside the start decision. |
| First threat | First confirmed enemy rifle discharge targeting that exact live player in the match. A target assignment, cooldown, held shot, nearby bot fight or aggregate shot count is insufficient. |
| Attributed damage | Positive post-mitigation damage to that player from an opposing soldier's owned TaCZ bullet. Keep unintended hits distinct from directed fire. A bullet's two damage components cannot create two first hits. |
| Death | Final player death with its own source, checked against the round counters. No retroactive credit for an earlier bullet followed by an unrelated kill. |
| Respawn | Record death screen, enabled button click, server replacement event and successful deferred placement separately. Rebind the same owner to the new player object. |
| Control restored | Live, unpaused first-person client with the correct rifle and a real forward impulse, plus movement toward the objective confirmed on the server after placement. Report the confirmation time as an upper bound on control availability. |
| Re-engagement | First new directed enemy discharge after control on the replacement. Incoming fire before control remains an exposure observation. A new shot constitutes renewed incoming combat, without implying a hit, a player-fired shot or visual recognition. |

For each role report initial placement to first threat and to first attributed hit separately. For each death report delay to the button click, server respawn, placement, control confirmation and renewed combat, plus control to renewed combat. Report observed exposure at placement independently. Geometry alone cannot establish a safe return. Flag blocked placement, hostile fire, damage or death before control and any missing transition. Preserve raw intervals even when the safety condition fails. Round end or timeout without the next event is a lower bound on the wait only while observation remained uninterrupted. Never substitute zero or carry a later life back to an earlier death.

## Reading an attempt

Integration sets `BA_PLAYER_PACING` to `NATO` or `EDC` in separate jobs, prepares the pinned jars with `bash ci/mods.sh` and runs `bash main/hosted-player-pacing.sh` from the repository root. These paths require Main's matched four-frame driver, launcher and deployment hook. The client uses the Forward key for up to 100 ticks per walk and stops about a block short of the objective center. The first death and its immediate replacement are the only eligible pair. Another death, natural result, error or the 145-second budget ends the observation. A later successful life cannot repair the first pair.

Read `evidence/player-pacing-<role>/steps.log` and the same job's `frames/<role>-INITIAL.png`, `-DEATH.png`, `-CONTROL.png` and `-GUIDANCE.png`. The BA_CLIENT PACING EVENT rows carry relative microseconds since observer construction. Client events have tick=-1. Use differences between marks. The START row verifies settings, and ROSTER verifies the live armed actors. RESULT records the measurement cutoff. SUMMARY, END, CLOSED, SERVER_STOPPED and the launcher's exit establish cleanup separately. Additional events during shutdown remain visible. Keep results provisional until both jobs and visual review pass.

### Objective panel after respawn

Keep CONTROL at the first observed render after confirmed movement. FRESH_VIEW marks the first matching cached objective observed on the live replacement after the character change. The observer does not ask the server for a new view. A matching view can arrive before control. In that case viewBeforeControl=true and controlViewMs=NA. Use placementViewMs to compare both orders.

GUIDANCE records a distinct subsequent render on that same body, after CONTROL and FRESH_VIEW, within five seconds of control. The bound limits evidence collection and sets no gameplay target. Match the HUD_RENDER counts and sector to the images. Check both frames visually for the active objective, distance and legibility. If the panel was missing in CONTROL and appears in GUIDANCE, controlGuidanceMs gives an upper bound on restoration. A valid cached view alone cannot prove visibility.

The first renewed shot keeps its original timestamp even if it comes before GUIDANCE. Compare fireBeforeGuidance against RETURN_FIRE. Stop moving at the original contact cutoff while waiting for any outstanding image. If guidance is missing at the bound, preserve the timing trial through its usual contact or termination condition and leave the four-frame check incomplete. Retain all earlier images and flag obscured or missing guidance for review.

The receipt uses **safe return** for unobstructed placement with no directed discharge, positive damage or repeat death before confirmed control, followed by a new directed shot while alive. A failed safety check leaves safeReturnMs=NA even if deathCombatMs can be measured. The separate visibleAtSample count measures opponents within 30 blocks with line of sight at the first server observation, before the next orders. Report any exposure. This timing criterion cannot certify protected terrain or the future exposed-spawn rejection feature. On initial deployment the bots may still be waiting for the first roster tick.

The following arithmetic checks run only on a GitHub-hosted Java 21 runner. They exercise the same trace class as the observer. Preserve the normal build, actual client jobs and visual review.

```sh
classes=$(mktemp -d "$RUNNER_TEMP/pacing-checks-XXXXXXXX")
javac -d "$classes" player-pacing/src/clientSmoke/java/org/brokenaccord/PacingTrace.java player-pacing/checks/PacingTraceChecks.java
java -cp "$classes" org.brokenaccord.PacingTraceChecks
```

## Automatic replacement placement

Leave `BA_PACING_CASE` unset for the original input and timing checks. To check a changed replacement search, Integration runs **four fresh hosted clients on one revision**. Pair each `BA_PLAYER_PACING` role with each of `OPEN` and `COVER` in `BA_PACING_CASE`. Use the same settings above and Main's matched search, deployment stamp and isolated fixture. Keep distinct artifacts per role and case, including failed traces and partial images. Preserve prior results. The added checks apply only to the first automatic replacement after the vanilla Respawn click.

| Case | Required evidence |
|---|---|
| OPEN | Unmodified flat camp. Every valid choice examined, no cap truncation, no unknown ray, every choice visible to at least one enemy within 30 blocks. Require EXPOSED_FALLBACK at the best actual score. Report exposure even when control preceded incoming fire. |
| COVER | Stone wall on one flank at signed sector radius, lateral +1 through +7, height 0 through 4, central route open. An exposed first valid position must give way to CLEAR_ALTERNATIVE with zero risk and a blocked in-range ray. Independently verify placement behind that wall, a ray striking its stone and zero visible enemies at the next sample. A choice beyond all enemy ranges cannot show cover. |

Compare CHOICE to PLACEMENT. The first uses Main's recorded search-time choices in camp order. The observer verifies the score by minimum visible plus unknown, then fewest unknown, then greatest nearest threat distance, retaining the first tie. Check selected position against the actual deployment stamp. The sampleTick count comes from the later server observation. Keep both times and both counts. A blocked placement, missed case, new exposure under cover or early rejection leaves the corresponding case open.

OPEN continues forward. In COVER the player takes a short forward step, releases Forward and confirms movement and objective guidance while sheltered. Compare WALL, SHELTER, CONTROL and GUIDANCE with both original first-person images. STRAFE starts after those captures. Check the lateral impulse and server EXIT_COVER as the player reaches the open center lane. Resume forward movement if needed. The strafe limit is 60 client ticks. Incoming fire during the exit retains its own timestamp. Directed fire or damage before the strafe fails the cover observation.

RETURN_FIRE still means the enemy's first directed discharge at the replacement. REENGAGED retains the original post-control incoming clock. For both new cases, after that incoming shot and the guidance image, aim at a live visible opponent with a clear lane and press the issued TaCZ trigger once through the existing hosted input path. Allow 60 client ticks for a clear target and 40 after pressing for evidence. TRIGGER records the input attempt. PLAYER_SHOT requires a new server kinetic bullet owned by this replacement. ROUND_SPENT confirms a single lost round including the chamber. Read REPLY for incoming-to-player-shot and death-to-player-shot times. Never infer a hit or human reaction speed. No reply, incomplete input release, unexpected projectile, additional death before confirmation or missing ammunition evidence leaves the exchange unverified. Preserve the earlier timings independently.

## Review controls

- Match the trace to the hosted role, actual config, owner, deployment generations and summary. Reject spectator play, missing bots, fallback arrows, wrong profile, failed targeting, stale probe, dirty cleanup or an incomplete client shutdown.
- An early lethal hit must survive the trace even if the HUD never appears. Death while waiting for control ends that attempt. A no-contact finish cannot pass as fast pacing. A new sector, replacement or second death cannot complete an earlier attempt.
- Preserve setup, results and unsuccessful samples with commit, run, attempt, job and artifact links. No speed target or balance conclusion follows from one pair. Acceptance requires the [in-game gate](../IN-GAME-GATE.md).
