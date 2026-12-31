# Hosted gameplay trials

Both opt-ins use the existing GitHub Actions candidate workflow. Integration runs them in separate fresh Linux jobs. They do not enable features in ordinary worlds. Keep normal gameplay checks and both single-player client checks on the same commit.

## Squad orders

The [launcher](hosted-squad.sh) uses an isolated GameTest world, Java 21, NeoForge 21.1.262 and the standalone bow loadout. It leaves the four existing GameTests intact. The fifth test enables [SquadRuntime](src/main/java/org/brokenaccord/squadruntime/SquadRuntime.java) on a single [Battle](src/main/java/org/brokenaccord/Battle.java) before the first server tick. In that round the ordinary targeting pass supplies each soldier's opponent once. The controller chooses movement destinations. Main rechecks the target, applies the resulting movement through vanilla navigation and uses the ordinary soldier combat and scoring paths.

Start with 2v2. The 8v8 run waits for successful review of 2v2. The [trial](src/squadTrial/java/org/brokenaccord/HostedSquadTrial.java) uses two sectors, 30 tickets and 35 seconds per sector. Two stone posts beside the first approach give cover queries something to inspect. Only this temporary structure receives those blocks. There is no scripted targeting, movement, score or damage.

Compare `BA_SQUAD OBSERVED` with `BA_SQUAD PASS` in the job's steps.log. Require both sides to receive and follow orders, reach the point, score positive NATO capture progress, exchange fire, suffer casualties, end naturally and release all soldiers, arrows and controller history. The per-side movement counts record at least 0.25 block of horizontal improvement toward the objective on the observation after an accepted move. They count observations, so one soldier can contribute repeatedly. Peak points are the highest sampled progress within a sector. The near-target scan remains the normal fallback when the performance mod is absent. Controller fallbacks are separate and must be zero.

Probes count block reads including rechecks. Paths count terrain walk queries. A positive count alone does not prove successful cover use. Timings include controller work and application. They exclude the prior targeting pass and other server work. Avoid inferring a frame rate or a recommended battle size. A server run can verify live commands to AI soldiers. Player experience with a new controller still needs an integrated client run.

## Matched pillager comparison

The [control launcher](hosted-control.sh) uses a private Quick demo, TaCZ and Gore Ragdoll. The [scene](src/clientSmoke/java/org/brokenaccord/HostedControlScene.java) starts a zero-bot spectator battle. It places a vanilla pillager and a Broken Accord soldier at opposite five-block offsets from the center. They share a name, pose, helmet, bow and disabled AI. Neither occupies a scored roster slot. After a stable live frame, both receive one lethal generic damage event on the same server tick from the same source without an attacker.

The [observer](../ragdoll-control/src/clientSmoke/java/org/brokenaccord/smoke/control/HostedRagdollControl.java) saves eight original frames. The [reviewer](../ragdoll-control/src/clientSmoke/java/org/brokenaccord/smoke/control/ControlReview.java) checks both actors, timing, hashes, render observations and teardown. Keep steps.log and all available originals in the separate client-control artifact, including incomplete attempts. A successful capture requires both subjects removed and no surviving battle roster or arrows.

Review the entire view and each native detail window from the living baseline through the last frame. Look for separate limb motion, settling, duplication, clipping, particles and visible stains. Compare server identities with each client's rendered type and pre/post counts. None of the counters alone identify the physics implementation. This comparison isolates a possible class difference under generic damage. A working battle integration still requires visible soldier articulation and settling in the intended combat path.
