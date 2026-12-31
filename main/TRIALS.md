# Hosted gameplay trials

The opt-ins use the existing GitHub Actions candidate workflow. Integration runs them in separate fresh Linux jobs. They do not enable features in ordinary worlds. Keep normal gameplay checks and both single-player client checks on the same commit.

## Friendly fire

The [lane launcher](hosted-lane.sh) runs `standalone` with bows and `mods` with the pinned TaCZ and Gore Ragdoll files. The two [lane GameTests](src/laneTrial/java/org/brokenaccord/HostedLaneTrial.java) use separate battles and batches, one for each shooting side. The ordinary four controls still run with the guard off. Only the two opt-in battles create `Battle.Lanes`. The production path from Battle.orders through Soldier.order to Weapons.fire reads the same-side roster immediately before each rifle or bow attempt. A refusal or predicted obstruction delays firing until the next order. Each check uses a fresh sample, including a bow attempt after a rifle error. The existing friendly damage cancellation stays in force.

On each side one live soldier has an eight-block sight line to the nearer of two enemies. An allied soldier starts at the midpoint, then moves four blocks sideways. The test controls poses and other soldiers' cooldowns. It leaves target selection, aiming, the shooter's retries, projectiles and damage to the game. The intended target has extra health and knockback resistance. TaCZ runs at paced ticks so the real operator clock can advance.

Review the `BA_LANE START`, `HOLD` and `PASS` rows in each steps.log. Require at least six WAIT decisions naming the same ally, unobstructed sight to the same enemy, no recheck or fallback, and no weapon, ammunition, policy fault or combat counter change while blocked. After clearance require damage to that enemy. Rifle ammunition includes the chamber and must drop by the number of successful shots. Bow ammunition is created per shot, with no magazine to decrement. Require a live arrow owned by the shooter and zero attempts through the rifle path. Check both matches close with no retained soldiers or arrows.

These tests concern a stationary bot blocker. A player crossing, respawn and sector transitions, long-range ballistic allowances, and costs in a full battle still need hosted review before ordinary activation.

## Squad orders

The [launcher](hosted-squad.sh) uses an isolated GameTest world, Java 21, NeoForge 21.1.262 and the standalone bow loadout. It leaves the four existing GameTests intact. The fifth test enables [SquadRuntime](src/main/java/org/brokenaccord/squadruntime/SquadRuntime.java) on a single [Battle](src/main/java/org/brokenaccord/Battle.java) before the first server tick. In that round the ordinary targeting pass supplies each soldier's opponent once. The controller chooses movement destinations. Main rechecks the target, applies the resulting movement through vanilla navigation and uses the ordinary soldier combat and scoring paths.

Start with 2v2. The 8v8 run waits for successful review of 2v2. The [trial](src/squadTrial/java/org/brokenaccord/HostedSquadTrial.java) uses two sectors, 30 tickets and 35 seconds per sector. Two stone posts beside the first approach give cover queries something to inspect. Only this temporary structure receives those blocks. There is no scripted targeting, movement, score or damage.

Compare `BA_SQUAD OBSERVED` with `BA_SQUAD PASS` in the job's steps.log. Require both sides to receive and follow orders, reach the point, score positive NATO capture progress, exchange fire, suffer casualties, end naturally and release all soldiers, arrows and controller history. The per-side movement counts record at least 0.25 block of horizontal improvement toward the objective on the observation after an accepted move. They count observations, so one soldier can contribute repeatedly. Peak points are the highest sampled progress within a sector. The near-target scan remains the normal fallback when the performance mod is absent. Controller fallbacks are separate and must be zero.

Probes count block reads including rechecks. Paths count terrain walk queries. A positive count alone does not prove successful cover use. Timings include controller work and application. They exclude the prior targeting pass and other server work. Avoid inferring a frame rate or a recommended battle size. A server run can verify live commands to AI soldiers. Player experience with a new controller still needs an integrated client run.

## Matched pillager comparison

The [control launcher](hosted-control.sh) uses a private Quick demo, TaCZ and Gore Ragdoll. The [scene](src/clientSmoke/java/org/brokenaccord/HostedControlScene.java) starts a zero-bot spectator battle. It places a vanilla pillager and a Broken Accord soldier at opposite five-block offsets from the center. They share a name, pose, helmet, bow and disabled AI. Neither occupies a scored roster slot. After a stable live frame, both receive one lethal generic damage event on the same server tick from the same source without an attacker.

The [observer](../ragdoll-control/src/clientSmoke/java/org/brokenaccord/smoke/control/HostedRagdollControl.java) saves eight original frames. The [reviewer](../ragdoll-control/src/clientSmoke/java/org/brokenaccord/smoke/control/ControlReview.java) checks both actors, timing, hashes, render observations and teardown. Keep steps.log and all available originals in the separate client-control artifact, including incomplete attempts. A successful capture requires both subjects removed and no surviving battle roster or arrows.

Review the entire view and each native detail window from the living baseline through the last frame. Look for separate limb motion, settling, duplication, clipping, particles and visible stains. Compare server identities with each client's rendered type and pre/post counts. None of the counters alone identify the physics implementation. This comparison isolates a possible class difference under generic damage. A working battle integration still requires visible soldier articulation and settling in the intended combat path.
