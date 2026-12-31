package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.View;

/** Full-screen shell with a slim heading, an action strip, view updates and guarded submission. */
abstract class BattleScreen extends Screen {
    /** Squad is the scene with soldiers. Scene is the empty checkpoint behind a page's own content. */
    protected enum Backdrop { SQUAD, SCENE, STUDIO, WORLD }

    protected final Screen parent;
    protected int left;
    protected int right;
    /** Content area between the heading and the action strip. */
    protected int contentTop;
    protected int contentBottom;
    private Component notice = Component.empty();
    private int seen = -1;
    private int seenKit = -1;

    protected BattleScreen(Component title, Screen parent) {
        super(title);
        this.parent = parent;
    }

    /** Creates widgets. Runs again on every resize and return. */
    protected abstract void layout();
    /** Applies the current view to existing widgets without moving focus. */
    protected abstract void update();
    /** Presentation-only screens return false and never contact the server. */
    protected boolean readsBattle() { return true; }
    /** World keeps the player's surroundings visible behind the controls. */
    protected Backdrop backdrop() { return Minecraft.getInstance().level == null ? Backdrop.SQUAD : Backdrop.WORLD; }
    /** Position in the setup, deployment and weapon sequence, or -1 on other pages. */
    protected int step() { return -1; }

    @Override public void added() {
        if (readsBattle()) BattleFeed.request();
    }

    @Override protected final void init() {
        left = width >= 480 ? 12 : 0;
        right = Math.min(width - left, left + 1240);
        contentTop = height >= 300 ? 44 : 30;
        contentBottom = height - 56;
        layout();
        seen = BattleFeed.version();
        seenKit = BattlePreview.version();
        update();
    }

    @Override public void tick() {
        if (!readsBattle()) return;
        BattleFeed.tick();
        if (step() >= 0) BattleTerrain.tick(view());
        if (seen == BattleFeed.version() && seenKit == BattlePreview.version()) return;
        seen = BattleFeed.version();
        seenKit = BattlePreview.version();
        update();
    }

    protected final View view() { return BattleFeed.view(); }

    /** Width of the left control column as a share of the content, capped for large windows. */
    protected final int column(int percent) { return Math.min(260, (right - left - 24) * percent / 100); }

    protected final BattleButton button(int x, int y, int width, Component label, Runnable action) {
        return addRenderableWidget(new BattleButton(x, y, width, label, action, this::say));
    }

    /** Evenly spaced position along the action strip. */
    protected final BattleButton footer(int slot, int slots, Component label, Runnable action) {
        int room = right - left - 16 - (slots - 1) * 6;
        int each = Math.min(180, room / slots);
        return button(left + 8 + slot * (each + 6), height - 27, each, label, action);
    }

    protected final void go(Screen next) { Minecraft.getInstance().setScreen(next); }

    protected final void say(Component message) {
        notice = message;
        if (!message.getString().isEmpty()) Minecraft.getInstance().getNarrator().sayNow(message);
    }

    /** Null when the shown preview is current and the server allows the action. */
    protected final Component blocked(Action action) {
        if (BattleFeed.pending()) return BattleTheme.text("waiting", "Waiting for the battle to confirm.");
        if (BattleFeed.busy()) return BattleTheme.text("checking", "Checking the current battle.");
        View view = view();
        return view.allows(action) ? null : Component.literal(view.reason(action));
    }

    protected final void send(Action action, Settings settings, Runnable accepted) {
        Component reason = blocked(action);
        if (reason != null) {
            say(reason);
            return;
        }
        BattleFeed.submit(view(), action, settings, reply -> {
            Component message = Component.literal(reply.message() == null ? "" : reply.message());
            if (Minecraft.getInstance().screen != this) {
                // The player left while waiting. Report the outcome without reopening anything.
                BattleHud.notice(message);
                return;
            }
            say(message);
            seen = BattleFeed.version();
            update();
            if (reply.accepted()) accepted.run();
        });
        if (Minecraft.getInstance().screen == this && BattleFeed.pending()) {
            say(BattleTheme.text("waiting", "Waiting for the battle to confirm."));
            update();
        }
    }

    protected final Component notice() { return notice; }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        int bar = contentTop - 8;
        int foot = contentBottom + 3;
        switch (backdrop()) {
            case SQUAD -> {
                BattleScene.render(g, width, height, true);
                BattleTheme.scrim(g, 0, width * 2 / 3, height);
            }
            case SCENE -> {
                BattleScene.render(g, width, height, false);
                // Dimmed, so the soldier and map in front stay the brightest things on the page.
                g.fill(0, 0, width, height, 0x700E1214);
                BattleTheme.scrim(g, 0, width / 2, height);
            }
            case STUDIO -> BattleTheme.studio(g, width, height, contentTop + (contentBottom - contentTop) * 62 / 100);
            case WORLD -> {
                g.fill(0, 0, width, height, 0x80101315);
                BattleTheme.scrim(g, 0, width * 3 / 4, height);
            }
        }
        g.fillGradient(0, 0, width, bar + 14, 0xE00E1214, 0x000E1214);
        g.fillGradient(0, foot - 18, width, foot, 0x000E1214, 0xE00E1214);
        g.fill(0, foot, width, height, 0xE00E1214);
        g.fill(left + 8, foot, right - 8, foot + 1, 0x60F3EDE0);

        boolean tall = height >= 300;
        int x = left + 8;
        int trail = right - left >= 400 ? trail(g, bar) : 0;
        BattleTheme.large(g, font, getTitle(), x,tall ? 12 : 8, tall ? 2 : 1, right - 8 - x - trail, BattleTheme.TEXT);
        g.fill(x, bar - 2, x + 24, bar, BattleTheme.AMBER);

        var lines = font.split(notice, right - left - 16);
        for (int i = 0; i < Math.min(2, lines.size()); i++)
            g.drawString(font, lines.get(i), x, height - 49 + i * 10, BattleTheme.AMBER, false);
    }

    /** Shows where this page sits in the flow. The strip below holds the actual controls. Returns the width used. */
    private int trail(GuiGraphics g, int bar) {
        int y = bar / 2 - 5;
        if (step() < 0) {
            int brand = font.width("BROKEN ACCORD");
            g.drawString(font, "BROKEN ACCORD", right - 8 - brand, y, BattleTheme.MUTED, false);
            return brand + 16;
        }
        Component[] names = {BattleTheme.text("step.setup", "Setup"), BattleTheme.text("step.deploy", "Deploy"),
                BattleTheme.text("step.weapon", "Weapon")};
        int end = right - 8;
        // Quick Play has no setup page.
        for (int i = names.length - 1; i >= (BattleUi.quickPlay() ? 1 : 0); i--) {
            int wide = font.width(names[i]);
            boolean here = i == step();
            g.drawString(font, names[i], end - wide, y, here ? BattleTheme.TEXT : BattleTheme.MUTED, false);
            if (here) g.fill(end - wide, y + 11, end, y + 12, BattleTheme.AMBER);
            end -= wide + 14;
        }
        return right - 8 - end + 8;
    }

    @Override public void onClose() { go(parent); }
}
