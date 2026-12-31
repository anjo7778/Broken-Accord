# Mod design and licensing review

Reviewed upstream descriptions and license notices on 2026-12-31. This review covers design ideas and the listed projects. It does not certify compatibility or grant redistribution rights. No implementation, assets, dependencies or binaries from these mods are included in this module.

| Project | What the project documents | Broken Accord decision |
| --- | --- | --- |
| [Lithium](https://github.com/CaffeineMC/lithium) · [LGPL-3.0](https://github.com/CaffeineMC/lithium/blob/HEAD/LICENSE.md) | General server and client optimizations with an emphasis on preserving behavior. | Compare ordered decisions to a reference implementation. Keep the optional provider behind the existing AI boundary. Profile the current bounded scan before adding a spatial index. |
| [Async](https://github.com/AxalotLDev/Async) · [GPL-3.0](https://github.com/AxalotLDev/Async/blob/HEAD/LICENSE) | Parallel entity processing, synchronous exceptions and runtime statistics. | Limit parallelism to arithmetic on immutable values. Expose queue and expiry counts. Leave AI orders, tick events, combat and every mod callback on the server thread. |
| [C2ME](https://github.com/RelativityMC/C2ME-fabric) · [mixed license notice](https://github.com/RelativityMC/C2ME-fabric/blob/dev/26.4.1/LICENSE.md) | Separates parallel chunk work and covers thread-safety risks. Most files on the reviewed branch use LGPL-3.0-only. The OpenCL acceleration directory is proprietary. | Bound task lifetime and cancel on unload. Do not import any module or assume the whole repository has a single license. No world-generation or chunk access in workers. |

The designs here are independently implemented with Java 21 collections and executors. The project should review the exact file, version, notices and distribution terms before any future source or asset reuse. The Gradle launcher is standard Gradle build tooling and retains its upstream notices.

## Isolated rendering and memory trials

The following NeoForge 1.21.1 candidates have version-specific upstream listings. All are optional experiments. No source or assets have been imported. Compatibility with the gameplay stack and effects on this PC are unknown.

| Trial | Pinned listing and license | Evidence to collect |
| --- | --- | --- |
| sodium | [Sodium 0.6.13](https://modrinth.com/mod/sodium/version/mc1.21.1-0.6.13-neoforge) · Polyform Shield 1.0.0 | Frame pacing during checkpoint traversal, chunk rebuilds, rifle rendering and particles. |
| immediatelyfast | [ImmediatelyFast 1.6.13](https://modrinth.com/mod/immediatelyfast/version/1.6.13%2B1.21.1-neoforge) · LGPL-3.0-or-later | HUD, names, transparent overlays, sight picture and animation load. |
| entityculling | [Entity Culling 1.9.4](https://modrinth.com/mod/entityculling/version/p1xJ9gcC) · tr7zw Protective License | Occluded soldiers, reappearing threats, spectator camera transitions and ragdolls. Reject visible pop-in or missing targets. |
| ferritecore | [FerriteCore 7.0.2](https://modrinth.com/mod/ferrite-core/version/7.0.2-neoforge) · MIT | Peak sampled heap, CPU time, stalls and repeated world entry under fixed heap settings. |

The hosted staging script selects a single release by Modrinth project and version ID and verifies upstream SHA-512 metadata. It does not authorize redistribution. Keep upstream binaries out of project artifacts. Treat a missing dependency or incompatible launch as an unresolved comparison.

## Optional gameplay stack

HQ's `ci/mods.sh` selects [TaCZ 1.2.0-hotfix2](https://modrinth.com/mod/timeless-and-classics-zero/version/ynVt8gti) (GPL-3.0-only) and [Gore Ragdoll 0.6.1](https://www.curseforge.com/minecraft/mc-mods/gore-ragdoll/files/10667466) (GPLv3), both for NeoForge 1.21.1. The hosted compatibility jobs obtain hash-pinned upstream jars separately. Runtime dependencies and pack availability must be confirmed by those jobs.

Main owns the `tacz` and `activeragdoll` integrations. Targeting submits live actors only through a server-thread snapshot. A target removed, killed or replaced before drain is rejected. A visual corpse must never enter the roster. Keep shot creation, ammunition, damage, death handling, respawns and ragdoll rendering outside the pool.

On revision 488848e, the [local targeting job](https://github.com/anjo7778/Broken-Accord/actions/runs/52915349498/job/163822401983) and [combined job](https://github.com/anjo7778/Broken-Accord/actions/runs/52915349498/job/163822401749) passed the headless checks with both add-ons loaded, rifle shots and deaths, and zero fallback arrows. The combined battle used 933 worker suggestions in orders. Visible weapons and ragdolls still require client evidence.
