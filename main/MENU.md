# Single-player menu adapter

The public UI contract is [BattleMenu](src/main/java/org/brokenaccord/BattleMenu.java). [BattleClient](src/main/java/org/brokenaccord/client/BattleClient.java) is the only client bridge. [MenuController](src/main/java/org/brokenaccord/MenuController.java) runs on the integrated server. [BrokenAccordClient](src/main/java/org/brokenaccord/client/BrokenAccordClient.java) is the physical client entry point. It calls Claude's [BattleUi.install](src/main/java/org/brokenaccord/client/ui/BattleUi.java) once. BattleGateway.LIVE delegates to BattleClient. The client HUD owns objective presentation so Minecraft's action bar stays free. Commands and GameTests require no client classes. [Hosted compilation and headless launch passed](https://github.com/anjo7778/Broken-Accord/actions/runs/52916485570/job/163826120689). Graphical acceptance is pending.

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

## GitHub-hosted graphical check

The [driver](src/clientSmoke/java/org/brokenaccord/smoke/HostedClientSmoke.java) uses a physical-client [NeoForge event subscriber](https://docs.neoforged.net/docs/1.21.1/concepts/events/). Normal builds type-check it with the game classpath in a separate `compileClientSmoke` task under `check`. Its output is excluded from the gameplay jar and the Jupiter runtime. The [ModDevGradle client run](https://github.com/neoforged/ModDevGradle#runs) uses a fresh game directory only when explicitly enabled in Actions.

Integration can run the [launcher](hosted-client.sh) from the repository root in separate GitHub-hosted Ubuntu jobs with Java 21, Gradle setup, Xvfb, xauth, Mesa software rendering and a 25-minute job timeout. Use `bash main/hosted-client.sh standalone` in one job and `bash main/hosted-client.sh mods` in the other. The latter calls the pinned dependency helper. Never run this harness on a personal computer or reuse a world. Keep any client failures visible alongside the existing six suites.

The driver enters Quick demo from the title screen, awaits a paused integrated server, reads the actual plan, and confirms the default NATO deployment. It inspects the server role and inventory space, waits for the client weapon and supply stacks, posts the default menu key and uses End battle and its confirmation. It checks for an idle server view, then repeats as EDC and as a HUD-only observer in Survival. The observer retains prior equipment without receiving more. The trace lists any key conflicts. Synthetic clicks and key events exercise in-game handlers without testing physical keyboard input. The compatibility check counts TaCZ stacks by namespace and quantity. It cannot identify their gun components or prove player firing.

Keep `evidence/client-standalone/` and `evidence/client-mods/` as separate workflow artifacts, including on failure. Each successful job requires a clean process exit, its own `BA_CLIENT PASS` trace and 19 readable 1280×720 PNG files from [Minecraft's framebuffer](https://mappings.dev/1.21.1/net/minecraft/client/Screenshot.html). [FrameReview](src/clientSmoke/java/org/brokenaccord/smoke/FrameReview.java) rejects blank images and unchanged adjacent screens. The collapsed Actions log group contains a 640×360 base64 JPEG preview for each frame from the disposable demo. The original PNGs remain in the workflow artifact. Inspect the screenshots before reporting visual results. Missing or obscured widgets, bad scaling, blank frames and input conflicts need manual review. Do not upload world folders, raw launcher logs or dependency jars. The new demo uses random terrain seed settings. This check cannot establish comparable frame times.

## Remaining hosted acceptance

Use a GitHub-hosted graphical client in a disposable world. Confirm that reads and submissions finish while Setup and Deployment pause the integrated world. Check the B binding alongside TaCZ and verify that remapping updates the hint. Check the HUD stripes when Round reports Contested. Check that title and Back never start a match, that loading a world preserves choice without joining, and that an invalid spawn leaves the current save intact. Double-click deployment and confirm exactly one round and kit. Move between preview and confirm and require a refreshed preview. Retry after a full inventory. Exercise NATO, EDC, spectator mode, HUD-only watching, death, pause, resume, end, replay and reopening the save. Ensure closing a screen or changing worlds drops outdated replies. Verify the host's 16:9, 4:3, narrow-window, scale, keyboard and narration matrix. Repeat without optional mods. No local launch is permitted.

The headless scenario exercises battle logic and the JUnit contract tests exercise settings, disabled offline actions and immutable preview matching. They cannot establish screen layout, integrated-world operation, visual compatibility or input focus.
