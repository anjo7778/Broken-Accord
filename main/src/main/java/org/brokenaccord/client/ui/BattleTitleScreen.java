package org.brokenaccord.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.gui.ModListScreen;

/** Front page. Resume is absent because battles do not persist across world sessions. */
public final class BattleTitleScreen extends BattleScreen {
    private int panelRight;

    public BattleTitleScreen() { super(Component.literal("Broken Accord"), null); }

    @Override protected boolean readsBattle() { return false; }
    @Override public boolean shouldCloseOnEsc() { return false; }

    @Override public void added() { BattleUi.cancelWaiting(); }

    @Override protected void layout() {
        panelRight = Math.min(width, Math.max(176, Math.min(width * 2 / 5, 230)));
        int x = 16;
        int room = panelRight - 32;
        int y = Math.max(76, Math.min(height / 3, height - 142));
        button(x, y, room, BattleTheme.text("title.play", "Play Broken Accord"), () -> go(new BattlePlayScreen(this)));
        button(x, y + 22, room, BattleTheme.text("title.worlds", "Minecraft Worlds"), () -> go(new SelectWorldScreen(this)));
        button(x, y + 44, room, BattleTheme.text("title.settings", "Settings"), () -> go(new BattleOptionsScreen(this)));
        button(x, y + 66, room, BattleTheme.text("title.mods", "Mods"), () -> go(new ModListScreen(this)));
        button(x, y + 88, room, BattleTheme.text("title.standard", "Standard title screen"), BattleUi::showStandardTitle);
        button(x, y + 110, room, BattleTheme.text("title.quit", "Quit"), () -> Minecraft.getInstance().stop());
    }

    @Override protected void update() { }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        BattleTheme.backdrop(g, width, height);
        g.fill(0, 0, panelRight, height, BattleTheme.PANEL);
        BattleTheme.contours(g, 0, 0, panelRight, height);
        g.fill(panelRight, 0, panelRight + 1, height, BattleTheme.LINE);

        g.pose().pushPose();
        g.pose().translate(16, 13, 0);
        g.pose().scale(2.5F, 2.5F, 1);
        g.drawString(font, "BROKEN", 0, 0, BattleTheme.TEXT, false);
        g.drawString(font, "ACCORD", 0, 12, BattleTheme.TEXT, false);
        g.pose().popPose();
        // A divided line between the two words, one side for each faction.
        g.fill(16, 36, 60, 39, BattleTheme.BLUE);
        g.fill(66, 38, 110, 41, BattleTheme.RED);
    }
}
