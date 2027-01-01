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
import net.minecraft.world.item.Items;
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
        BEGIN, HOME, ENTER, PREVIEW, REJECTION, CANCEL, SELECT, EDIT_BOW, BOW_DRAFT, BOW_RETURN, BOW_STALE, CONFIRM, ACTIVE,
        RESULT, NEXT, PAUSE, END, STOP, BACK, EXIT, DONE
    }
    private static final Logger LOG = LogUtils.getLogger();
    private static final Settings PRESET = new Settings(8, 30, 120);
    // Keyboard Escape, mouse Back, watcher to a natural result, Next match, fresh EDC.
    private static final List<Role> ORDER = List.of(Role.NONE, Role.NONE, Role.SPECTATE, Role.NATO, Role.EDC);
    private static final List<String> LABELS = List.of("escape", "back", "watch", "nato", "edc");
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

    private static final String BOW_TRIAL = System.getenv("BA_LOADOUT_BOW");
    private Role bowRole;
    private HostedRifle trial;
    private PlayerKit pick = PlayerKit.BOW;

    private void verifySelection(Minecraft mc) {
        ItemStack item = BattleUi.previewWeapon(bowRole);
        if (trial == null) require(item.is(Items.BOW), "wrong bow preview");
        else trial.weapon(item);
        verifySlot(mc, trial == null ? "Bow and arrows" : pick.label() + " / bow fallback");
    }
    private int editPass, bowFrames;
    private Path weaponFile;
    private Screen deployment;
    private CompletableFuture<String> bots;
    private BowCapture pendingBow;

    private boolean awaitBow(Minecraft mc, String name, View expected) {
        if (pendingBow == null) {
            pendingBow = new BowCapture(mc.screen, expected, name);
            return false;
        }
        if (pendingBow.failure != null) throw new IllegalStateException("bow capture failed", pendingBow.failure);
        require(pendingBow.screen == mc.screen && pendingBow.view.equals(expected)
                && pendingBow.name.equals(name), "capture changed page or view");
        if (!pendingBow.done) return false;
        pendingBow = null;
        return true;
    }

    private void bowBefore(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) {
        if (pendingBow != null) pendingBow.before(event);
    }

    private void bowAfter(net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
        if (pendingBow != null) pendingBow.after(event);
    }

    private final class BowCapture {
        final Screen screen;
        final View view;
        final String name;
        boolean rendered, done;
        Throwable failure;
        BowCapture(Screen screen, View view, String name) {
            this.screen = screen;
            this.view = view;
            this.name = name;
        }

        void before(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) {
            if (pendingBow != this || done || failure != null) return;
            var mc = Minecraft.getInstance();
            rendered = mc.screen == screen && mc.getOverlay() == null && mc.getSingleplayerServer() == server
                    && paused(mc) && view.equals(BattleUi.shownView());
        }

        void after(net.neoforged.neoforge.client.event.RenderFrameEvent.Post event) {
            if (pendingBow != this || !rendered || done || failure != null) return;
            rendered = false;
            var mc = Minecraft.getInstance();
            if (mc.getOverlay() != null) return;
            try {
                require(mc.screen == screen && paused(mc) && mc.getSingleplayerServer() == server
                        && view.equals(BattleUi.shownView()) && mc.player.getInventory().isEmpty()
                        && ORDER.get(cycle) == bowRole, "bow frame lost selection");
                if (name.equals("draft")) {
                    require(phase == Phase.BOW_DRAFT && screen.getTitle().getString().equals("Loadout: " + bowRole)
                            && Files.notExists(weaponFile), "draft role or file changed");
                    unsaved(mc);
                } else {
                    require(phase == Phase.BOW_RETURN && screen == deployment && Files.isRegularFile(weaponFile)
                            && ready(mc, "Deploy") && view.playerKits().get(bowRole) == pick, "saved frame changed");
                    var field = deployment.getClass().getDeclaredField("draft");
                    require(field.trySetAccessible(), "missing deploy draft");
                    var draft = field.get(deployment);
                    var role = draft.getClass().getDeclaredMethod("role");
                    require(role.trySetAccessible() && role.invoke(draft) == bowRole, "saved role changed");
                    verifySelection(mc);
                }
                bowFrame(mc, name);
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

    private void bowFrame(Minecraft mc, String name) throws IOException {
        var path = mc.gameDirectory.toPath().resolve("frames/access-1280x720-g2-loadout" + name + ".png");
        require(Files.notExists(path) && mc.getWindow().getGuiScale() == 2, "repeated or wrong-scale editor view");
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            require(image.getWidth() == 1280 && image.getHeight() == 720, "wrong editor dimensions");
            image.writeToFile(path);
        }
        bowFrames++;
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
                String rifle = System.getenv("BA_LOADOUT_RIFLE");
                if (rifle != null) {
                    require(mods && BOW_TRIAL == null && "true".equals(System.getenv("BA_QUICK_ONLY")),
                            "invalid focused rifle settings");
                    trial = HostedRifle.valueOf(rifle);
                    pick = trial.pick;
                }
                if (BOW_TRIAL != null || trial != null) {
                    bowRole = trial == null ? Role.valueOf(BOW_TRIAL) : trial.role;
                    net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(this::bowBefore);
                    net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(this::bowAfter);
                    weaponFile = home.resolve("config/brokenaccord-player-weapons.properties");
                    require(mods && (bowRole == Role.NATO || bowRole == Role.EDC)
                            && Files.notExists(weaponFile), "expected a fresh rifle profile");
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
                verifySlot(mc, preview.natoWeapon());
                require(button(mc, "Choose side") == null && button(mc, "Change setup") == null, "editable setup");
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
                require(!response.accepted() && response.message().contains("preset")
                        && response.view().equals(preview) && writes == 0, "custom rules escaped validation");
                action = null;
                click(mc, "EDC rifleman");
                next(Phase.CANCEL);
            }
            case CANCEL -> {
                require(writes == 0 && mc.player.getInventory().isEmpty() && BattleUi.shownView().equals(preview),
                        "unconfirmed change");
                if (cycle == 0) {
                    verifySlot(mc, preview.edcWeapon());
                    escape(mc);
                } else click(mc, "Back");
                next(Phase.EXIT);
            }
            case SELECT -> {
                if (cycle == 2) click(mc, "Watch with HUD");
                if (cycle == 4) click(mc, "EDC rifleman");
                if (ORDER.get(cycle) == bowRole) {
                    deployment = mc.screen;
                    click(mc, "Edit Loadout");
                    next(Phase.EDIT_BOW);
                } else next(Phase.CONFIRM);
            }
            case EDIT_BOW -> {
                require(page.equals("BattleLoadoutScreen") && paused(mc)
                        && mc.screen.getTitle().getString().equals("Loadout: " + bowRole)
                        && mc.getSingleplayerServer() == server && mc.player.getInventory().isEmpty(),
                        "wrong Quick editor");
                var options = mc.screen.getFocused() instanceof AbstractWidget w && w.isFocused()
                        && w.active && w.visible && w.getMessage().getString().equals("Weapon")
                        ? w : focusControl(mc, "Weapon");
                HostedRifle.choose(mc, options, bowRole, pick);
                next(Phase.BOW_DRAFT);
            }
            case BOW_DRAFT -> {
                require(page.equals("BattleLoadoutScreen") && paused(mc) && BattleUi.shownView().equals(preview)
                        && PlayerLoadouts.saved(bowRole) == PlayerLoadouts.defaults(bowRole)
                        && Files.notExists(weaponFile) && mc.player.getInventory().isEmpty(), "draft wrote a weapon");
                unsaved(mc);
                if (editPass == 0 && !awaitBow(mc, "draft", preview)) return false;
                if (editPass == 0) click(mc, "Cancel");
                else if (editPass == 1) {
                    click(mc, "Reset kit");
                    require(mc.screen.getClass().getSimpleName().equals("BattleLoadoutScreen")
                            && notice(mc.screen).equals("Default " + bowRole + " kit restored. Save to keep it.")
                            && Files.notExists(weaponFile) && mc.player.getInventory().isEmpty()
                            && PlayerLoadouts.saved(bowRole) == PlayerLoadouts.defaults(bowRole)
                            && BattleUi.shownView().equals(preview), "reset did not restore an unsaved default");
                    HostedRifle.chosen(mc, PlayerLoadouts.defaults(bowRole));
                    verifySlot(mc, bowRole == Role.NATO ? preview.natoWeapon() : preview.edcWeapon());
                    escape(mc);
                } else click(mc, "Save");
                next(Phase.BOW_RETURN);
            }
            case BOW_RETURN -> {
                require(mc.screen == deployment && paused(mc) && mc.getSingleplayerServer() == server
                        && mc.player.getInventory().isEmpty() && writes == cycle - 2
                        && mc.screen.getFocused() == button(mc, "Edit Loadout"), "editor lost parent or changed match");
                if (!ready(mc, "Deploy")) return false;
                View refreshed = BattleUi.shownView();
                if (editPass < 2) {
                    editPass++;
                    require(refreshed.equals(preview) && Files.notExists(weaponFile)
                            && PlayerLoadouts.saved(bowRole) == PlayerLoadouts.defaults(bowRole), "cancel wrote preferences");
                    verifySlot(mc, bowRole == Role.NATO ? preview.natoWeapon() : preview.edcWeapon());
                    click(mc, "Edit Loadout");
                    next(Phase.EDIT_BOW);
                    return false;
                }
                Role other = bowRole == Role.NATO ? Role.EDC : Role.NATO;
                require(Files.isRegularFile(weaponFile) && PlayerLoadouts.saved(bowRole) == pick
                        && refreshed.playerKits().get(bowRole) == pick && refreshed.rifleKits()
                        && refreshed.playerKits().get(other) == preview.playerKits().get(other)
                        && PlayerLoadouts.saved(other) == PlayerLoadouts.defaults(other)
                        && refreshed.route().equals(preview.route()) && refreshed.revision().equals(preview.revision()),
                        "weapon preview did not converge");
                verifySelection(mc);
                if (!awaitBow(mc, "saved", refreshed)) return false;
                editPass++;
                action = BattleClient.submit(preview, Action.valueOf(bowRole.name()), PRESET);
                preview = refreshed;
                next(Phase.BOW_STALE);
            }
            case BOW_STALE -> {
                if (!action.isDone()) return false;
                var reply = action.join();
                require(!reply.accepted() && reply.view().equals(preview)
                        && reply.message().contains("Review the updated preview") && mc.player.getInventory().isEmpty()
                        && mc.screen == deployment && writes == cycle - 2, "stale rifle preview deployed");
                action = null;
                next(Phase.CONFIRM);
            }
            case CONFIRM -> {
                String label = cycle == 2 ? "Watch with HUD" : "Deploy";
                if (!ready(mc, label)) return false;
                require(BattleUi.shownView().equals(preview) && mc.player.getInventory().isEmpty(), "premature issue");
                if (cycle != 2) verifySlot(mc, cycle == 3 ? preview.natoWeapon() : preview.edcWeapon());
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
                        && PRESET.equals(reply.view().settings()) && reply.view().objective().tickets() == 30
                        && reply.view().objective().seconds() == 120 && live.stage() == Stage.ACTIVE
                        && live.role() == role && live.route().equals(preview.route()) && PRESET.equals(live.settings())
                        && live.freeSlots() == (cycle == 2 ? 36 : 34) && !BattleClient.pending(),
                        "wrong live deployment " + live);
                if (role == bowRole) {
                    if (bots == null) {
                        MinecraftServer owner = server;
                        var playerId = mc.player.getUUID();
                        var requested = trial;
                        bots = owner.submit(() -> {
                            if (requested != null) {
                                var player = owner.getPlayerList().getPlayer(playerId);
                                require(player != null && player.isAlive(), "missing deployed player");
                                requested.verify(player);
                            }
                            return observeRifles(owner);
                        });
                    }
                    if (!bots.isDone()) return false;
                    require(live.rifleKits() && live.playerKits().get(role) == pick,
                            "lost saved preference or rifle capability");
                }
                String issued = role == bowRole && trial != null ? trial.verify(mc.player)
                        : kit(mc, mods && role != bowRole, role);
                if (role == bowRole) {
                    require(bowFrames == 2 && editPass == 3, "incomplete editor selections");
                    if (trial != null) {
                        LOG.info("BA_CLIENT LOADOUT rifle={} role={} cancel=true resetEscape=true staleRejected=true "
                                + "issued={} magazine=29 chamber=1 reserve={} count=30 client=true server=true {}",
                                trial, role, issued, trial.reserve, bots.join());
                    } else {
                        require(issued.equals("bow"), "missing intentional bow");
                        LOG.info("BA_CLIENT LOADOUT bow={} cancel=true resetEscape=true staleRejected=true issued=bow arrows=32 {}",
                                role, bots.join());
                    }
                    deployment = null;
                }
                capture(mc, LABELS.get(cycle) + "hud");
                LOG.info("BA_CLIENT QUICK active={} kit={} pendingEscape=blocked slots={} tickets=30 seconds=120",
                        role, issued, 36 - live.freeSlots());
                action = null;
                if (cycle == 2) next(Phase.RESULT);
                else {
                    KeyMapping.click(menu.getDefaultKey());
                    next(Phase.PAUSE);
                }
            }
            case RESULT -> {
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
                if (++cycle < ORDER.size()) next(Phase.HOME);
                else {
                    require(writes == 3 && stops == 2 && matches.size() == 3 && worlds.size() == 5 && frames == 14,
                            "incomplete Quick Play sequence");
                    if (bowRole != null) require(bowFrames == 2 && deployment == null && bots != null
                            && bots.isDone() && PlayerLoadouts.saved(bowRole) == pick, "missing saved preference");
                    BattleUi.connect(BattleGateway.LIVE);
                    LOG.info("BA_CLIENT QUICK PASS maps=1 worlds=5 cancel=2 writes=3 results=1 stops=2 frames=14 priorLevelData=unchanged");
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
                && row.playerDeaths() == 0, "bad final summary " + row);
        if (cycle == 2) require(row.watcherSeconds() > 0 && row.natoPlayerSeconds() == 0
                && row.edcPlayerSeconds() == 0 && row.rifleShots() + row.arrowsFired() > 0, "no AI combat");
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

    private String kit(Minecraft mc, boolean mods, Role role) {
        ItemStack stack = mc.player.getMainHandItem();
        if (role == Role.SPECTATE) {
            require(mc.player.getInventory().isEmpty(), "watcher kit");
            return "none";
        }
        if (!mods) {
            require(stack.is(Items.BOW) && mc.player.getInventory().items.stream()
                    .anyMatch(i -> i.is(Items.ARROW) && i.getCount() == 32), "missing bow or arrows");
            return "bow";
        }
        return (role == Role.NATO ? HostedRifle.M4A1 : HostedRifle.AK47).verify(mc.player);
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
        return found; // The footer is last when Watch with HUD also labels the selected role.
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
