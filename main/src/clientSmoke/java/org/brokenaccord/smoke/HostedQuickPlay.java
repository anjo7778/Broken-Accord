package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.Util;
import net.minecraft.client.InputType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.client.PlayerLoadouts;
import net.minecraft.client.gui.components.AbstractWidget;
import org.brokenaccord.client.BattleClient;
import org.brokenaccord.client.QuickPlayClient;
import org.brokenaccord.client.ui.BattleGateway;
import org.brokenaccord.client.ui.BattleUi;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/** Runs only at Home after the ordinary custom 0-bot, 31-ticket walk and server shutdown. */
final class HostedQuickPlay {
    private enum Phase {
        BEGIN, HOME, ENTER, PREVIEW, REJECTION, CANCEL, SELECT, EDIT_RIFLE, RIFLE_DRAFT, RIFLE_RETURN, RIFLE_STALE, CONFIRM, ACTIVE,
        DEATH, REPLACEMENT, RESULT, NEXT, PAUSE, END, STOP, BACK, EXIT, DONE
    }
    private static final Logger LOG = LogUtils.getLogger();
    private static final Settings PRESET = new Settings(8, 300, 120);
    // Escape, Back, first NATO match, Next match with forced replacement, fresh NATO.
    private static final List<Role> ORDER = List.of(Role.NONE, Role.NONE, Role.NATO, Role.NATO, Role.NATO);
    private static final List<String> LABELS = List.of("escape", "back", "first", "next", "fresh");
    private final Map<Path, byte[]> frozen = new HashMap<>();
    private final Set<Path> worlds = new HashSet<>();
    private final Set<Path> originalFolders = new HashSet<>();
    private final Set<Long> matches = new HashSet<>();
    private Phase phase = Phase.BEGIN;
    private long entered, settled;
    private int cycle, writes, frames;
    private MinecraftServer server;
    private Path saves, current;
    private View preview;
    private boolean confirming, ending;
    private int stops;
    private CompletableFuture<Reply> stopReply;
    private CompletableFuture<Reply> action;
    private CompletableFuture<BrokenAccord.RoundSummary> summary;

    private static final HostedRifle trial = HostedRifle.HK416D;
    private static final PlayerKit pick = trial.pick;
    private static final List<Action> REJECT = List.of(Action.NATO, Action.EDC, Action.SPECTATE, Action.LEAVE);
    private int rejected;
    private CompletableFuture<net.minecraft.server.level.ServerPlayer> fallen;
    private net.minecraft.client.player.LocalPlayer prior;
    private byte[] saved;
    private void verifySelection(Minecraft mc) {
        trial.weapon(BattleUi.previewWeapon(Role.NATO));
        verifySlot(mc, pick.label());
    }
    private int editPass, rifleFrames;
    private Path weaponFile;
    private Screen deployment;
    private CompletableFuture<String> bots;
    private RifleCapture pendingRifle;

    private boolean awaitRifle(Minecraft mc, String name, View expected) {
        if (pendingRifle == null) {
            pendingRifle = new RifleCapture(mc.screen, expected, name);
            return false;
        }
        if (pendingRifle.failure != null) throw new IllegalStateException("rifle capture failed", pendingRifle.failure);
        require(pendingRifle.screen == mc.screen && pendingRifle.view.equals(expected)
                && pendingRifle.name.equals(name), "capture changed page or view");
        if (!pendingRifle.done) return false;
        pendingRifle = null;
        return true;
    }

    private void rifleBefore(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) {
        if (pendingRifle != null) pendingRifle.before(event);
    }

    private void rifleAfter(net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
        if (pendingRifle != null) pendingRifle.after(event);
    }

    private final class RifleCapture {
        final Screen screen;
        final View view;
        final String name;
        boolean rendered, done;
        Throwable failure;
        RifleCapture(Screen screen, View view, String name) {
            this.screen = screen;
            this.view = view;
            this.name = name;
        }

        void before(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) {
            if (pendingRifle != this || done || failure != null) return;
            var mc = Minecraft.getInstance();
            rendered = mc.screen == screen && mc.getOverlay() == null && mc.getSingleplayerServer() == server
                    && paused(mc) && view.equals(BattleUi.shownView());
        }

        void after(net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
            if (pendingRifle != this || !rendered || done || failure != null) return;
            rendered = false;
            var mc = Minecraft.getInstance();
            if (mc.getOverlay() != null) return;
            try {
                require(mc.screen == screen && paused(mc) && mc.getSingleplayerServer() == server
                        && view.equals(BattleUi.shownView()) && mc.player.getInventory().isEmpty()
                        && ORDER.get(cycle) == Role.NATO, "rifle frame lost selection");
                if (name.equals("draft")) {
                    require(phase == Phase.RIFLE_DRAFT && screen.getTitle().getString().equals("Loadout: " + Role.NATO)
                            && Files.notExists(weaponFile), "draft role or file changed");
                    unsaved(mc);
                } else {
                    require(phase == Phase.RIFLE_RETURN && screen == deployment && Files.isRegularFile(weaponFile)
                            && ready(mc, "Deploy") && view.playerKits().get(Role.NATO) == pick, "saved frame changed");
                    var field = deployment.getClass().getDeclaredField("draft");
                    require(field.trySetAccessible(), "missing deploy draft");
                    var draft = field.get(deployment);
                    var role = draft.getClass().getDeclaredMethod("role");
                    require(role.trySetAccessible() && role.invoke(draft) == Role.NATO, "saved role changed");
                    verifySelection(mc);
                }
                rifleFrame(mc, name);
                done = true;
            } catch (Exception | LinkageError error) {
                failure = error;
            }
        }
    }

    private void unsaved(Minecraft mc) {
        HostedRifle.chosen(mc, pick);
        require(mc.screen.children().stream().noneMatch(child -> child instanceof AbstractWidget widget
                && widget.visible && widget.getClass().getSimpleName().equals("BattleSlot"))
                && mc.screen.children().stream().anyMatch(child -> child instanceof AbstractWidget widget
                && widget.visible && widget.getMessage().getString().contains("hands stay empty")),
                "unsaved weapon was presented as issued");
    }


    private static AbstractWidget focusControl(Minecraft mc, String title) {
        mc.setLastInputType(InputType.KEYBOARD_TAB);
        for (int i = 0; i < mc.screen.children().size(); i++) {
            mc.screen.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
            if (mc.screen.getFocused() instanceof AbstractWidget w && w.isFocused()
                    && w.visible && w.active && w.getMessage().getString().equals(title)) return w;
        }
        throw new IllegalStateException("Missing editor control " + title);
    }

    private void rifleFrame(Minecraft mc, String name) throws IOException {
        var path = mc.gameDirectory.toPath().resolve("frames/access-1280x720-g2-loadout" + name + ".png");
        require(Files.notExists(path) && mc.getWindow().getGuiScale() == 2, "repeated or wrong-scale editor view");
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image.getWidth() == 1280 && image.getHeight() == 720, "wrong editor dimensions");
            image.writeToFile(path);
        }
        rifleFrames++;
    }

    private static String observeRifles(MinecraftServer owner) {
        int nato = 0, edc = 0;
        try {
            var api = Class.forName("com.tacz.guns.api.item.IGun");
            var get = api.getMethod("getIGunOrNull", ItemStack.class);
            var id = api.getMethod("getGunId", ItemStack.class);
            for (var entity : owner.overworld().getAllEntities()) {
                if (!(entity instanceof net.minecraft.world.entity.monster.Pillager soldier)
                        || !soldier.isAlive() || !soldier.getClass().getName().equals("org.brokenaccord.Soldier")) continue;
                var stack = soldier.getMainHandItem();
                Object gun = get.invoke(null, stack);
                require(gun != null, "player choice removed NPC rifle");
                String item = id.invoke(gun, stack).toString();
                if (soldier.getName().getString().equals("NATO") && item.equals("tacz:m4a1")) nato++;
                else if (soldier.getName().getString().equals("EDC") && item.equals("tacz:ak47")) edc++;
                else throw new IllegalStateException("wrong NPC weapon");
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot read bot rifles", failure);
        }
        require(nato > 0 && edc > 0, "missing live NPCs");
        return "natoM4=" + nato + " edcAK=" + edc;
    }

    private final BattleGateway watch = new BattleGateway() {
        @Override public boolean pending() { return LIVE.pending(); }
        @Override public CompletableFuture<Reply> read() { return LIVE.read(); }
        @Override public CompletableFuture<Reply> submit(View v, Action a, Settings settings) {
            if (a == Action.END) {
                require(ending && phase == Phase.END && cycle >= 3 && stops == cycle - 3
                        && stopReply == null && action == null && !confirming
                        && v.stage() == Stage.ACTIVE && v.role() == ORDER.get(cycle)
                        && PRESET.equals(settings) && preview.route().equals(v.route()),
                        "unexpected or repeated stop");
                stops++;
                return stopReply = LIVE.submit(v, a, settings);
            }
            require(confirming && action == null && v.revision().equals(preview.revision())
                    && a == Action.valueOf(ORDER.get(cycle).name()) && PRESET.equals(settings),
                    "unexpected, repeated or modified deployment");
            writes++;
            return action = LIVE.submit(v, a, settings);
        }
    };

    boolean tick(Minecraft mc, KeyMapping menu, boolean mods) throws IOException {
        long elapsed = Util.getMillis() - entered;
        if (phase != Phase.BEGIN)
            require(elapsed < (phase == Phase.RESULT ? 360_000 : 90_000), "timeout at " + screen(mc));
        String page = screen(mc);
        require(!page.equals("BattleModeScreen") && !page.equals("BattleSetupScreen")
                && !page.equals("BattlePlayScreen") && !page.equals("SelectWorldScreen")
                && !page.equals("CreateWorldScreen"), "unexpected detour " + page);
        if (phase != Phase.BEGIN && (mc.getOverlay() != null || elapsed < 350)) return false;
        switch (phase) {
            case BEGIN -> {
                Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
                require(Boolean.getBoolean("brokenaccord.clientSmoke") && "true".equals(System.getenv("GITHUB_ACTIONS"))
                        && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                        && "Linux".equals(System.getenv("RUNNER_OS")) && "true".equals(System.getenv("BA_QUICK_TRIAL"))
                        && mc.gameDirectory.toPath().toRealPath().equals(home)
                        && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                        && home.getFileName().toString().startsWith("ba-client-"), "wrong isolated home");
                require(System.getenv("BA_LOADOUT_BOW") == null && System.getenv("BA_LOADOUT_RIFLE") == null
                        && "true".equals(System.getenv("BA_QUICK_ONLY"))
                        && "refs/heads/test/client-menus-v05-c2ce3fa-nato1".equals(System.getenv("GITHUB_REF")),
                        "wrong NATO trial");
                weaponFile = home.resolve("config/brokenaccord-player-weapons.properties");
                require(Files.notExists(weaponFile), "expected a fresh profile");
                if (mods) {
                    net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(this::rifleBefore);
                    net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(this::rifleAfter);
                }
                saves = mc.getLevelSource().getBaseDir().toRealPath();
                require(saves.equals(home.resolve("saves")) && page.equals("BattleTitleScreen")
                        && mc.level == null && mc.getSingleplayerServer() == null, "custom still attached");
                try (var list = Files.list(saves)) {
                    for (Path folder : list.toList()) if (Files.isDirectory(folder)) {
                        require(folder.toRealPath().equals(folder), "unexpected save link");
                        originalFolders.add(folder);
                        if (Files.isRegularFile(folder.resolve("level.dat"))) freeze(folder);
                    }
                }
                require(!frozen.isEmpty(), "missing custom world");
                emptyCatalogue(mc, false);
                BattleUi.connect(watch);
                next(Phase.HOME);
            }
            case HOME -> {
                require(page.equals("BattleTitleScreen") && !BattleUi.quickPlay() && mc.level == null
                        && mc.getSingleplayerServer() == null && !BattleClient.pending(), "home still bound");
                unchanged();
                require(ready(mc, "Play Breakthrough") && ready(mc, "Custom Games")
                        && button(mc, "Play Broken Accord") == null, "wrong Home actions");
                if (cycle == 0) {
                    if (mc.screen.getFocused() == null) {
                        mc.setLastInputType(InputType.KEYBOARD_TAB);
                        mc.screen.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0);
                    }
                    next(Phase.ENTER); // Render the focused action before recording it.
                } else {
                    mc.setLastInputType(InputType.MOUSE);
                    if (cycle == 1) capture(mc, "mouse");
                    Screen home = mc.screen;
                    var quick = button(mc, "Play Breakthrough");
                    click(mc, "Play Breakthrough");
                    if (cycle == 1) repeat(home, quick, false);
                    LOG.info("BA_CLIENT QUICK direct={} input=mouse", cycle);
                    next(Phase.PREVIEW);
                }
            }
            case ENTER -> {
                require(page.equals("BattleTitleScreen") && ready(mc, "Play Breakthrough")
                        && mc.screen.getFocused() == button(mc, "Play Breakthrough")
                        && button(mc, "Play Breakthrough").isFocused(), "first Quick Play focus lost");
                Screen home = mc.screen;
                var quick = button(mc, "Play Breakthrough");
                require(notice(home).equals("No compatible battlefield. Retry with Play Breakthrough."),
                        "Home lost the empty catalogue notice");
                capture(mc, "enter");
                require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Play Breakthrough Enter unhandled");
                repeat(home, quick, true);
                LOG.info("BA_CLIENT QUICK direct={} input=enter", cycle);
                next(Phase.PREVIEW);
            }
            case PREVIEW -> {
                if (!page.equals("BattleDeployScreen") || !paused(mc) || !ready(mc, "Deploy")
                        || !BattleUi.shownView().ready()) {
                    settled = 0;
                    return false;
                }
                if (settled == 0) settled = Util.getMillis();
                if (Util.getMillis() - settled < 900) return false;
                if (cycle == 3 && server != null) {
                    require(server.isStopped(), "Next match overlapped servers");
                    freeze(current);
                }
                server = mc.getSingleplayerServer();
                require(server != null && !server.isPublished() && mc.player != null && mc.level != null
                        && !mc.player.isCreative() && !mc.player.isSpectator(), "not private Survival");
                current = server.getWorldPath(LevelResource.ROOT).toRealPath();
                unchanged();
                require(current.getParent().equals(saves) && !frozen.containsKey(current) && worlds.add(current)
                        && current.getFileName().toString().startsWith("Broken Accord - Training Ground"),
                        "ordinary or repeated world");
                checkFolders();
                preview = BattleUi.shownView();
                require(BattleUi.quickPlay() && "Training Ground".equals(BattleUi.quickMapName())
                        && mc.screen.getTitle().getString().equals("Deployment: Training Ground")
                        && preview.stage() == Stage.SETUP && preview.role() == Role.NONE
                        && preview.objective() == null && preview.result() == null && preview.route().size() == 2
                        && PRESET.equals(preview.settings()) && preview.freeSlots() == 36
                        && mc.player.getInventory().isEmpty() && !BattleClient.pending()
                        && preview.rifleKits() == mods && writes == Math.max(0, cycle - 2), "incorrect first view");
                require(button(mc, "Choose side") == null && button(mc, "Change setup") == null
                        && button(mc, "NATO rifleman") == null && button(mc, "EDC rifleman") == null
                        && button(mc, "Watch with HUD") == null && mc.screen.getFocused() == button(mc, "Deploy")
                        && !preview.allows(Action.EDC) && !preview.allows(Action.SPECTATE)
                        && !preview.allows(Action.LEAVE) && preview.allows(Action.NATO)
                        && preview.reinforcements().attacker() == Role.NATO
                        && preview.reinforcements().unlimited(Role.EDC)
                        && preview.reinforcements().tickets() == 300, "editable Quick side or wrong attack role");
                verifySlot(mc, preview.natoWeapon());
                if (mods) {
                    HostedRifle.offered(Role.NATO);
                    require(preview.playerKits().nato() == (cycle < 3 ? PlayerKit.M4A1 : pick)
                            && preview.playerKits().edc() == PlayerKit.AK47, "unexpected saved kit");
                    if (cycle >= 3) {
                        verifySelection(mc);
                        require(Arrays.equals(saved, Files.readAllBytes(weaponFile)), "saved weapon file changed");
                    }
                } else require(PlayerLoadouts.choices(Role.NATO).isEmpty()
                        && PlayerLoadouts.choices(Role.EDC).isEmpty() && BattleUi.previewWeapon(Role.NATO).isEmpty()
                        && preview.natoWeapon().equals("No rifle available") && Files.notExists(weaponFile),
                        "empty catalogue exposed a weapon");
                capture(mc, LABELS.get(cycle) + "preview");
                LOG.info("BA_CLIENT QUICK preview={} map={} folder={} route={} rules={} default=NATO",
                        cycle, BattleUi.quickMapName(), current.getFileName(), preview.route(), preview.settings());
                if (cycle == 0) {
                    // Exercise the real server rejection separately from button submissions.
                    action = BattleClient.submit(preview, Action.NATO, new Settings(7, 31, 90));
                    next(Phase.REJECTION);
                } else next(cycle == 1 ? Phase.CANCEL : Phase.SELECT);
            }
            case REJECTION -> {
                if (!action.isDone()) return false;
                var response = action.join();
                var denied = REJECT.get(rejected);
                require(!response.accepted() && response.view().equals(preview)
                        && (denied == Action.NATO ? response.message().contains("automatic rules")
                            : response.message().equals(preview.reason(denied)) && !response.message().isEmpty())
                        && writes == 0 && mc.player.getInventory().isEmpty(), "invalid action escaped validation " + denied);
                LOG.info("BA_CLIENT QUICK denied={} unchanged=true", denied);
                action = null;
                if (++rejected == REJECT.size()) next(Phase.CANCEL);
                else action = BattleClient.submit(preview, REJECT.get(rejected), PRESET);
            }
            case CANCEL -> {
                require(writes == 0 && mc.player.getInventory().isEmpty() && BattleUi.shownView().equals(preview),
                        "unconfirmed change");
                if (cycle == 0) {
                    verifySlot(mc, preview.natoWeapon());
                    escape(mc);
                } else click(mc, "Back");
                next(Phase.EXIT);
            }
            case SELECT -> {
                if (cycle == 2) {
                    deployment = mc.screen;
                    click(mc, "Edit Loadout");
                    next(Phase.EDIT_RIFLE);
                } else next(Phase.CONFIRM);
            }
            case EDIT_RIFLE -> {
                require(page.equals("BattleLoadoutScreen") && paused(mc)
                        && mc.screen.getTitle().getString().equals("Loadout: " + Role.NATO)
                        && mc.getSingleplayerServer() == server && mc.player.getInventory().isEmpty(),
                        "wrong Quick editor");
                var options = mc.screen.getFocused() instanceof AbstractWidget w && w.isFocused()
                        && w.active && w.visible && w.getMessage().getString().equals("Weapon")
                        ? w : focusControl(mc, "Weapon");
                HostedRifle.choose(mc, options, Role.NATO, pick);
                next(Phase.RIFLE_DRAFT);
            }
            case RIFLE_DRAFT -> {
                require(page.equals("BattleLoadoutScreen") && paused(mc) && BattleUi.shownView().equals(preview)
                        && PlayerLoadouts.saved(Role.NATO) == PlayerLoadouts.defaults(Role.NATO)
                        && Files.notExists(weaponFile) && mc.player.getInventory().isEmpty(), "draft wrote a weapon");
                unsaved(mc);
                if (editPass == 0 && !awaitRifle(mc, "draft", preview)) return false;
                if (editPass == 0) click(mc, "Cancel");
                else if (editPass == 1) {
                    click(mc, "Reset kit");
                    require(mc.screen.getClass().getSimpleName().equals("BattleLoadoutScreen")
                            && notice(mc.screen).equals("Default " + Role.NATO + " kit restored. Save to keep it.")
                            && Files.notExists(weaponFile) && mc.player.getInventory().isEmpty()
                            && PlayerLoadouts.saved(Role.NATO) == PlayerLoadouts.defaults(Role.NATO)
                            && BattleUi.shownView().equals(preview), "reset did not restore an unsaved default");
                    HostedRifle.chosen(mc, PlayerLoadouts.defaults(Role.NATO));
                    verifySlot(mc, preview.natoWeapon());
                    escape(mc);
                } else click(mc, "Save");
                next(Phase.RIFLE_RETURN);
            }
            case RIFLE_RETURN -> {
                require(mc.screen == deployment && paused(mc) && mc.getSingleplayerServer() == server
                        && mc.player.getInventory().isEmpty() && writes == cycle - 2
                        && mc.screen.getFocused() == button(mc, "Edit Loadout"), "editor lost parent or changed match");
                if (!ready(mc, "Deploy")) return false;
                View refreshed = BattleUi.shownView();
                if (editPass < 2) {
                    editPass++;
                    require(refreshed.equals(preview) && Files.notExists(weaponFile)
                            && PlayerLoadouts.saved(Role.NATO) == PlayerLoadouts.defaults(Role.NATO), "cancel wrote preferences");
                    verifySlot(mc, preview.natoWeapon());
                    click(mc, "Edit Loadout");
                    next(Phase.EDIT_RIFLE);
                    return false;
                }
                Role other = Role.EDC;
                require(Files.isRegularFile(weaponFile) && PlayerLoadouts.saved(Role.NATO) == pick
                        && refreshed.playerKits().get(Role.NATO) == pick && refreshed.rifleKits()
                        && refreshed.playerKits().get(other) == preview.playerKits().get(other)
                        && PlayerLoadouts.saved(other) == PlayerLoadouts.defaults(other)
                        && refreshed.route().equals(preview.route()) && refreshed.revision().equals(preview.revision()),
                        "weapon preview did not converge");
                verifySelection(mc);
                if (!awaitRifle(mc, "saved", refreshed)) return false;
                editPass++;
                saved = Files.readAllBytes(weaponFile);
                action = BattleClient.submit(preview, Action.NATO, PRESET);
                preview = refreshed;
                next(Phase.RIFLE_STALE);
            }
            case RIFLE_STALE -> {
                if (!action.isDone()) return false;
                var reply = action.join();
                require(!reply.accepted() && reply.view().equals(preview)
                        && reply.message().contains("Review the updated preview") && mc.player.getInventory().isEmpty()
                        && mc.screen == deployment && writes == cycle - 2, "stale rifle preview deployed");
                action = null;
                next(Phase.CONFIRM);
            }
            case CONFIRM -> {
                String label = "Deploy";
                if (!ready(mc, label)) return false;
                require(BattleUi.shownView().equals(preview) && mc.player.getInventory().isEmpty(), "premature issue");
                verifySelection(mc);
                capture(mc, LABELS.get(cycle) + "confirm");
                Screen before = mc.screen;
                confirming = true;
                try { click(mc, label); } finally { confirming = false; }
                require(action != null && BattleClient.pending(), "no pending server submission");
                escape(mc);
                require(mc.screen == before && BattleUi.quickPlay() && BattleClient.pending(),
                        "Escape abandoned a pending deployment");
                next(Phase.ACTIVE);
            }
            case ACTIVE -> {
                if (!action.isDone() || mc.screen != null || mc.isPaused() || elapsed < 950) return false;
                Reply reply = action.join();
                View live = BattleUi.shownView();
                Role role = ORDER.get(cycle);
                require(reply.accepted() && reply.view().role() == role && reply.view().stage() == Stage.ACTIVE
                        && PRESET.equals(reply.view().settings()) && reply.view().objective().tickets() == 300
                        && reply.view().reinforcements().tickets() == 300 && live.reinforcements().unlimited(Role.EDC)
                        && live.reinforcements().attacker() == Role.NATO && live.reinforcements().tickets() == live.objective().tickets()
                        && !live.allows(Action.EDC) && !live.allows(Action.SPECTATE) && !live.allows(Action.LEAVE)
                        && reply.view().objective().seconds() == 120 && live.stage() == Stage.ACTIVE
                        && live.role() == role && live.route().equals(preview.route()) && PRESET.equals(live.settings())
                        && live.freeSlots() == 34 && !BattleClient.pending(),
                        "wrong live deployment " + live);
                if (bots == null) {
                    MinecraftServer owner = server;
                    var playerId = mc.player.getUUID();
                    bots = owner.submit(() -> {
                        var player = owner.getPlayerList().getPlayer(playerId);
                        require(player != null && player.isAlive(), "missing deployed player");
                        trial.verify(player);
                        return observeRifles(owner);
                    });
                }
                if (!bots.isDone()) return false;
                require(live.rifleKits() && live.playerKits().get(role) == pick && editPass == 3 && rifleFrames == 2
                        && Arrays.equals(saved, Files.readAllBytes(weaponFile)), "lost saved preference");
                String issued = trial.verify(mc.player);
                LOG.info("BA_CLIENT LOADOUT rifle={} role={} cycle={} issued={} magazine=29 chamber=1 reserve={} count=30 client=true server=true {}",
                        trial, role, cycle, issued, trial.reserve, bots.join());
                bots = null;
                deployment = null;
                capture(mc, LABELS.get(cycle) + "hud");
                LOG.info("BA_CLIENT QUICK active={} kit={} pendingEscape=blocked slots={} tickets=300 seconds=120 defender=EDC unlimited=true",
                        role, issued, 36 - live.freeSlots());
                action = null;
                if (cycle == 2) next(Phase.RESULT);
                else if (cycle == 3) {
                    var owner = server;
                    prior = mc.player;
                    var id = prior.getUUID();
                    fallen = owner.submit(() -> {
                        var player = owner.getPlayerList().getPlayer(id);
                        require(player != null && player.isAlive() && owner.isSingleplayerOwner(player.getGameProfile())
                                && owner.isSingleplayer() && !owner.isPublished() && owner.getPlayerCount() == 1
                                && owner.getWorldPath(LevelResource.ROOT).normalize().equals(current)
                                && worlds.contains(current) && !originalFolders.contains(current), "not the private next match");
                        player.kill();
                        return player;
                    });
                    next(Phase.DEATH);
                } else {
                    KeyMapping.click(menu.getDefaultKey());
                    next(Phase.PAUSE);
                }
            }
            case DEATH -> {
                if (!fallen.isDone()) return false;
                fallen.join();
                if (!(mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen) || !ready(mc, "Respawn")
                        || !ready(mc, "Edit Loadout")) return false;
                require(mc.player == prior && prior.isDeadOrDying(), "missing death editor");
                capture(mc, "death");
                click(mc, "Respawn");
                next(Phase.REPLACEMENT);
            }
            case REPLACEMENT -> {
                var live = BattleUi.shownView();
                if (mc.screen != null || mc.player == null || mc.player == prior || !mc.player.isAlive()
                        || !live.ready() || live.freeSlots() != 34 || mc.player.getMainHandItem().isEmpty()) return false;
                require(mc.player.getUUID().equals(prior.getUUID()) && live.stage() == Stage.ACTIVE
                        && live.role() == Role.NATO && live.playerKits().nato() == pick && !live.allows(Action.LEAVE)
                        && live.reinforcements().unlimited(Role.EDC) && live.reinforcements().tickets() < 300
                        && Arrays.equals(saved, Files.readAllBytes(weaponFile)), "wrong replacement session");
                if (bots == null) {
                    var owner = server;
                    var id = mc.player.getUUID();
                    var original = fallen.join();
                    bots = owner.submit(() -> {
                        var player = owner.getPlayerList().getPlayer(id);
                        require(player != null && player != original && player.isAlive(), "no server replacement");
                        return trial.verify(player);
                    });
                }
                if (!bots.isDone()) return false;
                require(bots.join().equals(trial.verify(mc.player)), "replacement weapon mismatch");
                capture(mc, "rejoined");
                LOG.info("BA_CLIENT QUICK replacement=NATO gun={} tickets={} client=true server=true", bots.join(), live.reinforcements().tickets());
                bots = null;
                prior = null;
                fallen = null;
                KeyMapping.click(menu.getDefaultKey());
                next(Phase.PAUSE);
            }
            case RESULT -> {
                if (mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
                    if (ready(mc, "Respawn")) click(mc, "Respawn");
                    return false;
                }
                if (!page.equals("BattleResultScreen") || !paused(mc) || !ready(mc, "Next match")) return false;
                View view = BattleUi.shownView();
                if (view.stage() != Stage.RESULT || view.result() == null) return false;
                require(button(mc, "Replay") == null && button(mc, "Change setup") == null
                        && view.result().winner() != Role.NONE && !view.allows(Action.NATO), "unsafe result actions");
                if (!finished(view.result().winner())) return false;
                next(Phase.NEXT);
            }
            case NEXT -> {
                capture(mc, "result");
                emptyCatalogue(mc, true);
                Screen result = mc.screen;
                click(mc, "Next match");
                require(!BattleUi.nextQuickMatch(result).getString().isEmpty(), "duplicate Next match accepted");
                cycle++;
                next(Phase.PREVIEW);
            }
            case PAUSE -> {
                if (!page.equals("BattlePauseScreen") || !paused(mc) || !ready(mc, "End battle...")) return false;
                require(button(mc, "Choose side") == null && button(mc, "Leave side") == null
                        && (button(mc, "Leave battle") == null || !button(mc, "Leave battle").active) && !BattleUi.shownView().allows(Action.LEAVE),
                        "available side switch during Quick");
                click(mc, "End battle...");
                next(Phase.END);
            }
            case END -> {
                if (!page.equals("BattleEndScreen") || !paused(mc) || !ready(mc, "End battle")) return false;
                ending = true;
                try { click(mc, "End battle"); } finally { ending = false; }
                require(stopReply != null, "End did not submit");
                next(Phase.STOP);
            }
            case STOP -> {
                if (mc.screen != null || mc.isPaused() || BattleClient.pending()
                        || BattleUi.shownView().stage() != Stage.SETUP) return false;
                if (!stopReply.isDone()) return false;
                Reply stopped = stopReply.join();
                require(stopped.accepted() && stopped.view().stage() == Stage.SETUP
                        && stopped.view().role() == Role.NONE, "End was rejected");
                if (!finished(Role.NONE)) return false;
                stopReply = null;
                KeyMapping.click(menu.getDefaultKey());
                next(Phase.BACK);
            }
            case BACK -> {
                if (!page.equals("BattleDeployScreen") || !paused(mc) || !ready(mc, "Deploy")) return false;
                require(BattleUi.quickPlay() && PRESET.equals(BattleUi.shownView().settings()),
                        "B after stop lost the quick preset");
                click(mc, "Back");
                next(Phase.EXIT);
            }
            case EXIT -> {
                if (!page.equals("BattleTitleScreen") || !server.isStopped()) return false;
                require(mc.level == null && mc.player == null && mc.getSingleplayerServer() == null
                        && !BattleUi.quickPlay() && !BattleClient.pending(), "world leaked past exit");
                freeze(current);
                unchanged();
                server = null;
                checkFolders();
                if (++cycle < (mods ? ORDER.size() : 2)) next(Phase.HOME);
                else {
                    BattleUi.connect(BattleGateway.LIVE);
                    require(rejected == 4, "missing denied actions");
                    if (mods) {
                        require(writes == 3 && stops == 2 && matches.size() == 3 && worlds.size() == 5 && frames == 16
                                && rifleFrames == 2 && deployment == null && PlayerLoadouts.saved(Role.NATO) == pick
                                && Arrays.equals(saved, Files.readAllBytes(weaponFile)), "incomplete NATO sequence");
                        LOG.info("BA_CLIENT QUICK PASS maps=1 worlds=5 cancel=2 writes=3 results=1 stops=2 frames=16 priorLevelData=unchanged");
                    } else {
                        require(writes == 0 && stops == 0 && worlds.size() == 2 && frames == 4
                                && Files.notExists(weaponFile), "empty profile changed");
                        LOG.info("BA_CLIENT QUICK EMPTY PASS worlds=2 cancel=2 writes=0 frames=4 priorLevelData=unchanged");
                    }
                    next(Phase.DONE);
                    return true;
                }
            }
            case DONE -> throw new IllegalStateException("Quick Play ran twice");
        }
        return false;
    }

    private void checkFolders() throws IOException {
        Set<Path> expected = new HashSet<>(originalFolders);
        expected.addAll(worlds);
        try (var list = Files.list(saves)) {
            require(expected.equals(new HashSet<>(list.filter(Files::isDirectory).toList())),
                    "unexpected world folder after Quick Play");
        }
    }

    private static String notice(Screen home) {
        try {
            var reader = home.getClass().getSuperclass().getDeclaredMethod("notice");
            require(reader.trySetAccessible(), "missing notice reader");
            return ((net.minecraft.network.chat.Component) reader.invoke(home)).getString();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot read Home notice", failure);
        }
    }

    // Send the repeated input to the original widget, never an unrelated loading screen.
    private void repeat(Screen home, AbstractButton quick, boolean keyboard) {
        Screen loading = Minecraft.getInstance().screen;
        require(notice(home).isEmpty(), "initial action rejected");
        boolean handled = keyboard ? quick.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0)
                : quick.mouseClicked(quick.getX() + quick.getWidth() / 2.0, quick.getY() + quick.getHeight() / 2.0, 0);
        require(handled && Minecraft.getInstance().screen == loading && writes == 0
                && notice(home).equals("Wait for the current action to finish."), "duplicate Quick Play accepted");
        LOG.info("BA_CLIENT QUICK repeat={} blocked=true", keyboard ? "enter" : "mouse");
    }

    private void emptyCatalogue(Minecraft mc, boolean next) throws IOException {
        // Exercise the real selector with no recipes, before any save reservation.
        // The Home notice is visible on the Enter frame. Preserve the real result frame.
        try {
            var entry = QuickPlayClient.class.getDeclaredMethod("start", Screen.class, boolean.class, List.class);
            require(entry.trySetAccessible(), "missing catalogue overload");
            Screen before = mc.screen;
            var notice = (net.minecraft.network.chat.Component) entry.invoke(null, before, next, List.of());
            String action = next ? "Next match" : "Play Breakthrough";
            require(notice.getString().equals("No compatible battlefield. Retry with " + action + ".")
                    && before == mc.screen && BattleUi.quickPlay() == next && !BattleClient.pending()
                    && mc.getSingleplayerServer() == (next ? server : null), "empty pool changed world or route");
            if (!next) BattleUi.quickNotice(before, notice);
            checkFolders();
            unchanged();
            LOG.info("BA_CLIENT QUICK {}=blocked customSaves={}", next ? "emptyNext" : "empty", frozen.size());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Quick Play catalogue probe failed", failure);
        }
    }

    private boolean finished(Role winner) {
        if (summary == null) {
            var owner = server;
            summary = owner.submit(() -> BrokenAccord.lastRound(owner.overworld()).orElseThrow());
        }
        if (!summary.isDone()) return false;
        var row = summary.join();
        summary = null;
        require(row.winner() == winner && row.matchId() > 0 && matches.add(row.matchId())
                && row.natoDeployed() == 8 && row.edcDeployed() == 8 && row.remainingSoldiers() == 0
                && row.remainingArrows() == 0 && row.targetingFailures() == 0 && row.soldierFallbacks() == 0
                && row.watcherSeconds() == 0 && row.edcPlayerSeconds() == 0
                && (cycle == 2 || row.playerDeaths() == (cycle == 3 ? 1 : 0)), "bad final summary " + row);
        if (cycle == 2) require(row.natoPlayerSeconds() > 0 && row.rifleShots() > 0
                && row.arrowsFired() == 0, "no NATO rifle combat");
        LOG.info("BA_CLIENT QUICK finished={} row={}", ORDER.get(cycle), row);
        return true;
    }

    private void freeze(Path folder) throws IOException {
        require(folder.getParent().equals(saves) && !frozen.containsKey(folder), "duplicate save");
        byte[] bytes = Files.readAllBytes(folder.resolve("level.dat"));
        require(bytes.length != 0, "empty save");
        frozen.put(folder, bytes);
    }

    private void unchanged() throws IOException {
        for (var e : frozen.entrySet())
            require(Arrays.equals(e.getValue(), Files.readAllBytes(e.getKey().resolve("level.dat"))),
                    "prior level.dat changed");
    }

    private static void verifySlot(Minecraft mc, String name) {
        var label = net.minecraft.network.chat.Component.translatable("brokenaccord.ui.slot.value",
                net.minecraft.network.chat.Component.translatable("brokenaccord.ui.slot.primary"), name);
        require(button(mc, label.getString()) != null, "wrong preview weapon " + name);
    }


    private static String screen(Minecraft mc) {
        return mc.screen == null ? "" : mc.screen.getClass().getSimpleName();
    }
    private static boolean paused(Minecraft mc) {
        return mc.isPaused() && mc.getSingleplayerServer() != null && mc.getSingleplayerServer().isPaused();
    }
    private static AbstractButton button(Minecraft mc, String label) {
        AbstractButton found = null;
        for (var child : mc.screen.children())
            if (child instanceof AbstractButton b && b.visible && label.equals(b.getMessage().getString())) found = b;
        return found;
    }
    private static boolean ready(Minecraft mc, String label) {
        var b = button(mc, label);
        return b != null && b.active && b.getTooltip() == null;
    }
    private static void click(Minecraft mc, String label) {
        var b = button(mc, label);
        require(ready(mc, label) && mc.screen.mouseClicked(b.getX() + b.getWidth() / 2.0,
                b.getY() + b.getHeight() / 2.0, 0), "cannot press " + label);
    }
    private static void escape(Minecraft mc) {
        mc.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
    }

    private void capture(Minecraft mc, String name) throws IOException {
        var w = mc.getWindow();
        require(w.getWidth() == 1280 && w.getHeight() == 720 && w.getGuiScale() == 2, "wrong quick frame size");
        var path = mc.gameDirectory.toPath().resolve("frames/access-1280x720-g2-quick" + name + ".png");
        require(Files.notExists(path), "repeated quick frame " + name);
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(path);
        }
        frames++;
    }

    private void next(Phase value) {
        entered = Util.getMillis();
        settled = 0;
        phase = value;
        LOG.info("BA_CLIENT QUICK cycle={} phase={}", cycle, value);
    }
    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalStateException("Quick Play " + message);
    }
}
