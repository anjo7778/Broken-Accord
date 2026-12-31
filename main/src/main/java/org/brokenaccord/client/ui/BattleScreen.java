package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.View;

/** Full-screen shell with a heading bar, notice line, view updates and guarded submission. */
abstract class BattleScreen extends Screen {
    protected final Screen parent;
    protected int left;
    protected int right;
    /** Content area between the heading bar and the notice line. */
    protected int contentTop;
    protected int contentBottom;
    private Component notice = Component.empty();
    private int seen = -1;
    private Component heroTitle;
    private Component heroLine;
    private int heroLeft;
    private int heroBottom;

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
    /** True draws the checkpoint artwork. False keeps the player's world visible behind the controls. */
    protected boolean scene() { return Minecraft.getInstance().level == null; }

    @Override public void added() {
        if (readsBattle()) BattleFeed.request();
    }

    @Override protected final void init() {
        left = width >= 480 ? 12 : 0;
        right = Math.min(width - left, left + 900);
        contentTop = height >= 300 ? 44 : 30;
        contentBottom = height - 56;
        heroTitle = null;
        layout();
        seen = BattleFeed.version();
        update();
    }

    @Override public void tick() {
        if (!readsBattle()) return;
        BattleFeed.tick();
        if (seen == BattleFeed.version()) return;
        seen = BattleFeed.version();
        update();
    }

    protected final View view() { return BattleFeed.view(); }

    /** Width of the left control column as a share of the content, capped for large windows. */
    protected final int column(int percent) { return Math.min(230, (right - left - 24) * percent / 100); }

    /**
     * Reserves room for a large heading over the artwork and returns the y where content may start.
     * Small windows skip it, because the text below carries the warnings.
     */
    protected final int hero(int x, Component heading, Component line) {
        int room = contentBottom - contentTop;
        if (right - left < 400 || room < 150) return contentTop;
        heroTitle = heading;
        heroLine = room < 200 ? null : line;
        heroLeft = x;
        heroBottom = contentTop + (room < 200 ? 26 : room / 3);
        return heroBottom;
    }

    protected final BattleButton button(int x, int y, int width, Component label, Runnable action) {
        return addRenderableWidget(new BattleButton(x, y, width, label, action, this::say));
    }

    /** Evenly spaced position along the bottom row. */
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
        if (scene()) BattleScene.checkpoint(g, width, height);
        else g.fill(0, 0, width, height, 0x80101315);

        boolean tall = height >= 300;
        int bar = contentTop - 8;
        int foot = contentBottom + 3;
        BattleTheme.scrim(g, bar, width * 3 / 4, foot);
        g.fill(0, 0, width, bar, BattleTheme.PANEL);
        g.fill(0, bar, width, bar + 1, BattleTheme.LINE);
        g.fill(0, foot, width, height, BattleTheme.PANEL);
        g.fill(0, foot, width, foot + 1, BattleTheme.LINE);

        int x = left + 8;
        int brand = font.width("BROKEN ACCORD");
        boolean branded = right - left >= 400;
        BattleTheme.large(g, font, title, x, tall ? 10 : 7, tall ? 2 : 1,
                right - 8 - x - (branded ? brand + 16 : 0), BattleTheme.TEXT);
        g.fill(x, bar - 2, x + 32, bar, BattleTheme.AMBER);
        if (branded) g.drawString(font, "BROKEN ACCORD", right - 8 - brand, (bar - 8) / 2, BattleTheme.MUTED, false);

        if (heroTitle != null) {
            boolean large = heroLine != null;
            int y = heroBottom - (large ? 46 : 22);
            g.fillGradient(heroLeft, y - 8, right - 8, heroBottom, 0x00101315, 0xC0101315);
            BattleTheme.large(g, font, heroTitle, heroLeft + 6, y, large ? 3 : 2, right - heroLeft - 20, BattleTheme.TEXT);
            if (large) BattleTheme.large(g, font, heroLine, heroLeft + 6, heroBottom - 14, 1,
                    right - heroLeft - 20, BattleTheme.TEXT);
        }

        var lines = font.split(notice, right - left - 16);
        for (int i = 0; i < Math.min(2, lines.size()); i++)
            g.drawString(font, lines.get(i), x, height - 49 + i * 10, BattleTheme.AMBER, false);
    }

    @Override public void onClose() { go(parent); }
}
