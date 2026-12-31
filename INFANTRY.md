# Infantry and equipment decision record

**Recommendation for 0.1** — own the match and squad orders. Keep the current soldiers available. Try Dochi for individual combat in a separate integration test. Evaluate real-world-inspired gear independently so a player can wear it even if the NPC experiment fails.

[GitHub Actions inspection](https://github.com/anjo7778/Broken-Accord/actions/runs/52909371673) · [Workflow](.github/workflows/npc-review.yml)

The hosted review checked manifests, selected public Java signatures and equipment model filenames. It never launched Minecraft. An exposed method can change between versions. An item model is not proof of a usable item ID. No external code or assets are included.

## Who controls the battle?

Broken Accord already has a round timer, tickets, sector checks, bot slots, replacement logic and cleanup in [Battle](main/src/main/java/org/brokenaccord/Battle.java) and [Round](main/src/main/java/org/brokenaccord/Round.java). The current soldier extends Pillager. The team lookup and order loop assume our own class, and the sector handoff currently discards bots and replaces them. Adding another jar alone cannot transfer this behavior.

| Option | Evidence | Decision |
|---|---|---|
| [Dochi's Warfare 0.3.6](https://www.curseforge.com/minecraft/mc-mods/dochis-warfare/files/10499206) | The public faction API can assign and query membership and check relations to NPCs and players. [Target rules](https://github.com/gdochi/DRM/blob/docs-pages/content/en/34-tacz-target-filters.md) allow filters. Requires TaCZ and Player Animator 2.0+. | First choice to trial for firing, reloading, perception and suppression. Keep friendly-fire tests separate from targeting. |
| [Dochi's NPC Core 0.2.0](https://www.curseforge.com/minecraft/mc-mods/dochi-s-npc-core/files/10678088) with [RPG Maker 0.3.6](https://www.curseforge.com/minecraft/mc-mods/neofore-dochi-s-rpg-mkaer/files/10270561) | NPC Core supplies a pathfinding actor. RPG Maker's NpcTemplateRegistry offers list, prepare, capture and create returning a living entity. NpcActorControl exposes a control lease. | Most promising route to spawning at our own coordinates and retaining precise ownership. Prove that DW combat settings survive creation and control handoff. NPC Core's own snapshot methods are a less stable alternative. Do not assume control and combat run simultaneously. |
| [Warfare Expanded 0.3.6](https://www.curseforge.com/minecraft/mc-mods/dochi-s-warfare-expanded/files/10610652) | The [operator command](https://github.com/gdochi/DRM/blob/docs-pages/content/en/47b-warfare-expanded-support-run.md) can trigger authored [clone waves or area routes](https://github.com/gdochi/DRM/blob/docs-pages/content/en/47a-warfare-expanded-support-actions.md). Busy actors can be excluded and clones expire. Requires Superb Warfare 0.8.9.1 or 0.8.9.2. | Save for scripted encounters and vehicles. A simulation stop method does not establish live cancellation or per-unit ownership. |
| [Villager Recruits 1.15.2](https://www.curseforge.com/minecraft/mc-mods/recruits/files/9436841) | RecruitCommanderUtil exposes group move, hold, move-and-hold, follow and aggression commands. [Unofficial TaCZ bridge](https://www.curseforge.com/minecraft/mc-addons/tacz-recruits-neoforge-unnoficial-port) advertises NeoForge 1.21.1. | Best backup for squad orders. The bridge was reviewed by listing only. Verify autonomous EDC without a player owner, appearance and TaCZ 1.2.0-hotfix2 before considering it. |
| [SmartBrainLib](https://www.curseforge.com/minecraft/mc-mods/smartbrainlib) | Configurable AI sensors and behaviors. | Use if we keep our own AI and need more complex decisions. It supplies no armies. |
| [Lithium](https://modrinth.com/mod/lithium/versions?g=1.21.1&l=neoforge) | General game logic optimization. | Benchmark independently, then with our optional targeting mod. Avoid making two controllers choose targets on one NPC. |

## Smallest useful hosted trial

1. Prepare one original rifleman template per side. In an integrated single-player world, create two per side without per-unit clicks or hiring. Log the four UUIDs, assign teams, disable competing respawns and leave an unrelated NPC nearby.
2. Join NATO. Verify that allies ignore the player as a target and EDC engages. Test real TaCZ damage, ammunition use, reload and AI vs AI combat. Kill one attacker, charge one ticket and create one replacement. Distinguish death from removal.
3. Take the first point while one bot is still fighting. Redirect surviving units, confirm orders persist after the fight and ensure NATO advances without the player issuing orders. If retaining survivors fails, test the existing sector redeployment behavior separately.
4. Die, respawn and verify faction recognition. Stop mid-wave, restart three times and reopen the save. Reject leftover bots, late spawns, duplicate scoring or changes to the unrelated NPC. Repeat with EDC and spectator. If any ownership or cleanup requirement fails, keep the built-in provider.
5. Only after the small trial passes, increase to 8v8 and compare with the built-in soldiers. Use GitHub-hosted runs only. Retain separate visual evidence for player equipment and NPC deaths.

## Reference gear only

The [current roadmap](ROADMAP.md) prioritizes original models and interchangeable parts. Neither pack below is the proposed art direction or a required install. The older trial notes describe optional comparisons.

Start with [Modern Warfare Cubed Equipment 1.2.0](https://www.curseforge.com/minecraft/mc-mods/modern-warfare-cubed-equipment) and Curios 9.0.0+ alongside official TaCZ. Disable unrelated natural patrols and bandits. Model names in the inspected archive include marine_helmet, marine_chest, usmc_vest, ceramic_plate, spetznaz_helmet and spetznaz_chest. Verify registration and slots before creating kits. Use a US Marine-inspired NATO kit and a visually distinct Eastern-inspired EDC kit. These are fictional loadout choices.

Test the player first. Check armor clipping, reload from pouches, damage with and without plates, and inventory safety on respawn. Then check each NPC model, including whether it supports the vest slot. Verify armor on Gore Ragdoll bodies separately. Do not stack plate systems.

[Fracture Point 4.2.0](https://www.curseforge.com/minecraft/mc-mods/fracture-point/files/10319489) is the alternative for vest storage and animated plates. Requires Curios 9+ and Pack Engine 1.2.0+. Defer selecting a default until the player and NPC checks pass.
