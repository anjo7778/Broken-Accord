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

## Review controls

- Match the trace to the hosted role, actual config, owner, deployment generations and summary. Reject spectator play, missing bots, fallback arrows, wrong profile, failed targeting, stale probe, dirty cleanup or an incomplete client shutdown.
- An early lethal hit must survive the trace even if the HUD never appears. Death while waiting for control ends that attempt. A no-contact finish cannot pass as fast pacing. A new sector, replacement or second death cannot complete an earlier attempt.
- Preserve setup, results and unsuccessful samples with commit, run, attempt, job and artifact links. No speed target or balance conclusion follows from one pair. Acceptance requires the [in-game gate](../IN-GAME-GATE.md).
