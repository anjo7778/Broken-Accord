package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.gui.ModListScreen;

/** Front page. Resume is absent because battles do not persist across world sessions. */
public final class BattleTitleScreen extends BattleScreen {
    private static final int MARGIN = 16;
    private int column;
    private int callTop;
    private boolean call;

    public BattleTitleScreen() { super(Component.literal("Broken Accord"), null); }

    @Override protected boolean readsBattle() { return false; }
    @Override public boolean shouldCloseOnEsc() { return false; }

    /** Opening Home again drops an earlier error. A resize keeps it. */
    @Override public void added() {
        BattleUi.cancelWaiting();
        say(Component.empty());
    }

    @Override protected void layout() {
        int panel = Math.min(width, Math.max(176, Math.min(width * 2 / 5, 230)));
        column = panel - 2 * MARGIN;
        // Narrow windows keep the same route through Play Broken Accord.
        call = width - MARGIN - Math.max(panel + MARGIN, width - 316) >= 180 && height >= 200;
        callTop = height - MARGIN - 46;
        int gap = height >= 300 ? 22 : 20;
        int room = (call ? callTop - 4 : height - 8) - 6 * gap;
        int y = Math.max(height >= 300 ? 84 : 56, Math.min(height / 3, room));
        nav(y, BattleTheme.text("title.play", "Play Broken Accord"), () -> go(new BattleModeScreen(this)));
        nav(y + gap, BattleTheme.text("title.worlds", "Minecraft Worlds"), () -> go(new SelectWorldScreen(this)));
        nav(y + gap * 2, BattleTheme.text("title.settings", "Settings"), () -> go(new BattleOptionsScreen(this)));
        nav(y + gap * 3, BattleTheme.text("title.mods", "Mods"), () -> go(new ModListScreen(this)));
        nav(y + gap * 4, BattleTheme.text("title.standard", "Standard title screen"), BattleUi::showStandardTitle);
        nav(y + gap * 5, BattleTheme.text("title.quit", "Quit"), () -> Minecraft.getInstance().stop());
        if (call) button(MARGIN, height - MARGIN - 20, column,
                BattleTheme.text("title.quick", "Play Breakthrough"), () -> say(BattleUi.startQuickPlay(this))).primary();
    }

    private void nav(int y, Component label, Runnable action) { button(MARGIN, y, column, label, action).quiet(); }

    @Override protected void update() { }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        BattleScene.render(g, width, height, true);
        BattleTheme.scrim(g, 0, Math.min(width, Math.max(240, width * 58 / 100)), height);
        g.fillGradient(0, height - 70, width, height, 0x000E1214, 0xA00E1214);
        g.fillGradient(0, 0, width, 50, 0x700E1214, 0x000E1214);

        int size = height >= 300 ? 3 : 2;
        int line = 9 * size;
        int accordLeft = MARGIN + (font.width("BROKEN") + 5) * size;
        boolean single = accordLeft + font.width("ACCORD") * size <= Math.max(column + MARGIN, width / 2);
        g.pose().pushPose();
        g.pose().translate(MARGIN, 14, 0);
        g.pose().scale(size, size, 1);
        g.drawString(font, "BROKEN", 0, 0, BattleTheme.TEXT, true);
        if (single) g.drawString(font, "ACCORD", font.width("BROKEN") + 5, 0, BattleTheme.TEXT, true);
        else g.drawString(font, "ACCORD", 0, 9, BattleTheme.TEXT, true);
        g.pose().popPose();
        // A divided line, one part for each side, stepped where the accord broke.
        int under = 14 + line * (single ? 1 : 2);
        int half = font.width("BROKEN") * size;
        g.fill(MARGIN, under, MARGIN + (single ? half : half / 2 - 2), under + 2, BattleTheme.BLUE);
        g.fill(single ? accordLeft : MARGIN + half / 2 + 2, under + 2,
                single ? accordLeft + font.width("ACCORD") * size : MARGIN + half, under + 4, BattleTheme.RED);

        // Why a match could not start, beside the navigation so it covers no button.
        if (!notice().getString().isEmpty()) {
            int from = column + 3 * MARGIN;
            var lines = font.split(notice(), Math.min(300, width - MARGIN - from) - 12);
            int top = height - MARGIN - 9 - lines.size() * 10;
            g.fill(from, top, Math.min(from + 300, width - MARGIN), height - MARGIN, BattleTheme.SOLID);
            g.fill(from, top, from + 2, height - MARGIN, BattleTheme.AMBER);
            for (int i = 0; i < lines.size(); i++)
                g.drawString(font, lines.get(i), from + 7, top + 5 + i * 10, BattleTheme.AMBER, false);
        }

        if (!call) return;
        BattleTheme.large(g, font, BattleTheme.mode(), MARGIN, callTop, 2, column, BattleTheme.TEXT);
    }
}
