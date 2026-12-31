# Claude Code assignment • single-player front end

Build the first walkable menu flow for Broken Accord on Minecraft Java 1.21.1, NeoForge 21.1.262, Java 21. HQ has assigned this area to the Claude Code worker.

## Separate files

Own only `main/src/main/java/org/brokenaccord/client/ui/`, `main/src/main/resources/assets/brokenaccord/textures/gui/` and `ui-notes/`. Put proposed translations in ui-notes for the main worker to merge. Avoid editing shared entry points, Gradle, AI, match state, networking, saves, other mods, CI and other workers' files. Use client-only classes. Provide a screen factory and a small interface for the main developer to connect. Use sample data until connected. No local builds, tests, mod downloads or Git pushes. HQ handles GitHub Actions and integration.

## Art direction

Use original artwork. A low, overcast view of the checkpoint and village connects the menu to the first map. Place a legible Broken Accord wordmark and left-aligned navigation on a charcoal panel. Use warm white text, restrained map contours, blue NATO markings, red EDC markings and amber focus outlines. Pair team colors with different shapes and text. Favor readable labels over decorative military jargon. Offer reduced motion. Avoid an always-running 3D world behind the menu.

## First delivery

1. **Title** — Play Broken Accord, Minecraft Worlds, Settings, Mods, Quit. Allow returning to the standard title screen and disabling the replacement. Resume only when valid saved state exists.
2. **Play** — delegate world creation and selection to Minecraft. Offer the quick demo in a disposable world. For existing saves, explain any world changes before deployment. Preserve the selected world on Back.
3. **Battle setup** — show Breakthrough, checkpoint → village, bot count per side, tickets and time per sector. Keep unreleased modes out of the selector. Display disabled reasons when a world or optional integration is unavailable.
4. **Deployment** — default selection NATO rifleman. Let the player choose EDC or Spectate. Preview gear, side, objective, and spawn. Never auto-join. Prevent duplicate submissions while waiting for confirmation.
5. **In battle** — compact objective, progress, tickets, clock and direction. Handle fractional progress, contested state and a sector change. Pause offers resume, settings, redeploy when allowed and end battle with confirmation. Retain Minecraft's save and quit.
6. **Round end** — show winner, reason, sectors, time and verified statistics only. Allow replay, change setup or return to the world. Release input focus and stale state when leaving.

## Boundary and proof

The main worker supplies an immutable view of world readiness, allowed actions, current settings, loadouts, team, objective, timer, tickets, status and failure messages. Client sends intents only. The integrated server validates every action and owns state. Keep sample data out of normal play. No screens should imply support for a feature that is not wired.

Deliver the title → setup → deployment flow first. Then apply the same layout system to HUD, pause, settings, respawn and results. Provide a state diagram, integration checklist and screenshot scenarios. On GitHub-hosted clients validate 16:9 and 4:3, narrow windows, GUI scales 2–4 where supported, keyboard navigation, narration, controls remapping, long labels, Escape/Back, missing mods, repeated entry, failed deployment and save safety. A mockup or clean compile is insufficient evidence for a working menu.
