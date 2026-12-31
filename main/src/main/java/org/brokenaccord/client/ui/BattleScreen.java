package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.View;

/** Common panel, notice line, view updates and guarded submission. */
abstract class BattleScreen extends Screen {
    protected final Screen parent;
    protected int left;
    protected int top;
    protected int right;
    protected int bottom;
    /** Content area between the heading and the notice line. */
    protected int contentTop;
    protected int contentBottom;
    private Component notice = Component.empty();
    private int seen = -1;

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

    @Override public void added() {
        if (readsBattle()) BattleFeed.request();
    }

    @Override protected final void init() {
        left = 8;
        top = 8;
        right = Math.min(width - 8, left + 460);
        bottom = height - 8;
        contentTop = top + 24;
        contentBottom = bottom - 52;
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

    protected final BattleButton button(int x, int y, int width, Component label, Runnable action) {
        return addRenderableWidget(new BattleButton(x, y, width, label, action, this::say));
    }

    /** Evenly spaced position along the bottom row. */
    protected final BattleButton footer(int slot, int slots, Component label, Runnable action) {
        int room = right - left - 16 - (slots - 1) * 6;
        int each = room / slots;
        return button(left + 8 + slot * (each + 6), bottom - 27, each, label, action);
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
        if (Minecraft.getInstance().level == null) BattleTheme.backdrop(g, width, height);
        else g.fill(0, 0, width, height, 0x80101315);
        BattleTheme.panel(g, left, top, right, bottom);
        g.drawString(font, title, left + 8, top + 8, BattleTheme.TEXT, false);
        g.fill(left + 8, top + 19, left + 32, top + 20, BattleTheme.AMBER);
        var lines = font.split(notice, right - left - 16);
        for (int i = 0; i < Math.min(2, lines.size()); i++)
            g.drawString(font, lines.get(i), left + 8, bottom - 49 + i * 10, BattleTheme.AMBER, false);
    }

    @Override public void onClose() { go(parent); }
}
