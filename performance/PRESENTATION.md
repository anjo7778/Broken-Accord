# Trial for battle loading and sound

The performance mod adds an optional single-player session. No session is opened
by default. Main owns the call sites. The original spectator adapter excerpt is in
`trials/Opening.java.hold`. Keep that example out of builds. It assumes a dedicated
test profile, direct linkage and a fixed two-faction roster.

## Main

Resolve `dev.brokenaccord.performance.BattlePresentation` optionally when starting
a supported integrated battle. If missing, preserve the current launch path.
Use this API on the owning server thread.

Use the four-argument overload for a matched trial. The two-argument version
selects the combined mode for the original adapter.

| Arm | loading | audio | Main's start path |
| --- | --- | --- | --- |
| Control | false | false | Ordinary deployment |
| Audio | false | true | Ordinary deployment |
| Loading | true | false | Staged deployment |
| Combined | true | true | Staged deployment |

1. Call static `begin(MinecraftServer, int total, boolean loading, boolean audio)`
   once after confirmation, before
   preparing first-sector terrain. Require one private world with 2–1024 requested
   actors. Keep the handle scoped to the attempt. This range does not change game limits.
   With loading disabled the handle is live immediately. Keep the ordinary start,
   skip the staging calls and still close the handle on reset and every aborted start.
2. On each preparation tick consult `abortRequested()`. Timeout, cancel or an invalid
   session must stop the attempt. Clear partial actors, reservations, tickets and the
   handle, then return to setup. Ensure every setup error also calls `close()`.
3. Call `terrainReady(BlockPos)` with the validated first objective. Stage balanced
   groups on valid loaded ground, updating `deployed(int cumulative)`. The trial
   stages 16 per server tick. Keep the clock, scoring, orders, player actions and
   damage inactive. The client continues rendering and processing packets.
4. After the full deployment call `waitForView(int, UUID, int, UUID)` once with the
   runtime ID and UUID of one tracked actor on each side. The trial checks loaded
   objective terrain, a compiled ground section, two living equipped actors with
   matching IDs, no screen, pause or resource overlay, and three completed frames
   each with a world render after the view request. The loading panel suppresses
   normal HUD rendering only during preparation.
   This does not verify every texture, weapon animation, audio buffer or distant region.
5. Verify that the same world, player, orders, roster and front are still valid.
   Call `release()` once per tick until true or aborted. Never spin or sleep.
   Release requires a fresh client acknowledgement. Begin live ticks only after success.
   Leave the handle active for the audio filters and call `close()` at match end.
   Retain the ordinary redeployment path. End the release tick with the battle
   clock still at zero. Start the first combat tick on the following server tick.

## Audio

The client listens for PlaySoundEvent before a sound can occupy a playback channel.
Per match it keeps fixed-size credit and cooldown tables by sound group, distance
and direction. A nearby sound has capacity independent of distant volleys. The
limiter discards selected repeated requests, leaving actual rifle shots, weapon
cooldowns, damage, targeting and AI untouched. Looping and listener-relative
sounds bypass the filter. Spectator filtering is wider than player filtering.
Set `-Dbrokenaccord.presentationTrace=true` for aggregate requested/admitted and
up to 96 cue identifiers, emitted after teardown. Admission does not prove playback.
Set the same trace flag on all four arms. With audio disabled the trace counts
eligible requests as admitted without spending credits. Unfiltered arms require
zero withheld requests. The counters cover the entire session. Keep timed
sound failures separate from warmup and from this aggregate.

With tracing enabled, require one `BA_GUN_CHANNEL` line after the spectator session
and before client shutdown. The counts apply only to eligible, admitted
`tacz:gun` instances. The 512-slot table holds weak references and matches
the exact sound object in either NeoForge channel-start callback. A new request
can replace an outstanding entry. Treat confirmed as a lower bound. Require
positive tracked and confirmed counts, with confirmed plus overwritten at
most tracked. Leave unconfirmed requests unresolved. A start callback does
not establish volume, direction or perceived quality. Missing handle warnings
alone cannot establish success, especially in a packaged client. Keep the
trace flag identical between arms and measure observer overhead separately.

## Opt-in hosted observer

Use the isolated Linux spectator-8 driver for 60 seconds with the provider and
`-Dbrokenaccord.activity=true` in every arm. Set `BA_PRESENTATION_ARM` to
`control`, `audio`, `loading` or `combined`. Leave it unset for all other runs.
This only checks Main's selection. Main must open the matching session on
`ba start` and close it synchronously on `ba stop`. The default driver needs
neither the provider nor its observer method.

The driver binds once on the server thread to the read-only supplier returned
by `BattlePresentation.observe(MinecraftServer, int, boolean, boolean)`.
It follows that session through teardown. Require one `BA_SPECTATOR_PREP` before
warmup and one matching `BA_SPECTATOR_DRAIN` before DONE. Each preparation tick
checks match, first sector, clock, orders, shots and deaths. Staged arms require
16 live actors at release in both the roster and world. Ordinary starts can
deploy later. Start-to-live time includes command handling and initial observer
setup. Keep that interval separate from the 200 live warmup ticks and the
measured window. This observer does not measure the first ten seconds of combat.

After a matched stop, the client keeps rendering until the old session detaches
and its optional counters print. Missing acknowledgement fails after ten seconds
of client polling. This acknowledges log emission only. Preserve `BA_AUDIO`,
`BA_CUE` and `BA_GUN_CHANNEL` in the dedicated launcher for traced trials.
The existing spectator log filter omits them. A null audio driver permits source
counts only. Review perceived audio separately.

## Lead launcher

With Main’s hosted adapter and the Performance sources in the same candidate,
use one clean GitHub-hosted Linux job per invocation from repository root.
Run `bash performance/ci/presentation.sh control trace` first. Repeat with
`audio`, `loading` and `combined`. Once the traces are reviewed, use
`timing` in place of `trace` for each arm. Match the same AI and display settings.
The wrapper sources the short targeting spectator launcher, which installs
TaCZ, Gore and the provider, requests two workers and uses software rendering.

Retain `evidence/spectator-targeting/` under unique artifact names per job.
Require `BA_PRESENTATION_VERIFIED` with the current SHA, run, attempt and arm.
The ordinary spectator receipt alone cannot satisfy this trial. Check
`presentation.log` for channel starts, cue counts and withheld totals.
Zero withheld requests means no demonstrated demand reduction in that run.
The traced observer captures `opening.png` on the second observed VIEW frame
for staged arms and `live.png` during warmup in all arms. Inspect each original
for panel visibility, overlapping overlays and correct return to the game.
These captures add synchronous readback and PNG work outside the timed sample.
Exclude traced jobs from performance comparisons. Timing jobs reject trace
records and do no image capture.

## Hosted verification requested

Run the standalone BattleSoundChecks fixture with the test classpath. In separate
client arms compare ordinary, loading only, sound only and combined using the
same CPU settings, game seed, fixed camera, display, mods and AI selection.
Keep a first-person test for rifle, reload, hits, footsteps, directions and
cancellation separate from the spectator stress case. Require both factions,
no pre-release activity, no stale readiness on replay or resource reload, correct
cleanup, and visible progress. Record preparation time, first ten seconds and
steady combat independently. Report sound pool errors, activity counts, frame and
tick tails plus memory. No acceptance based solely on diagnostic counters.
