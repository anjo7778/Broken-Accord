package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import org.brokenaccord.equipment.Finish;

/** Color samples of the finishes one item comes in. The chosen one is always named, so color is never the only cue. */
final class BattleFinishes extends AbstractWidget {
    static final int TALL = 26;
    private static final int WIDE = 18;
    private static final int STEP = 22;

    private final Consumer<Finish> picked;
    private List<Finish> finishes = List.of();
    private int chosen;

    BattleFinishes(int x, int y, int width, Consumer<Finish> picked) {
        super(x, y, width, TALL, Component.empty());
        this.picked = picked;
    }

    /** An empty list hides the control. */
    void show(List<Finish> available, Finish current) {
        finishes = available;
        visible = !available.isEmpty();
        // Immutable lists reject a search for null, which is what an empty slot has.
        chosen = current == null ? 0 : Math.max(0, available.indexOf(current));
        if (visible) setMessage(BattleTheme.text("loadout.finish", "Finish: %s", BattleLoadout.name(finishes.get(chosen))));
    }

    private boolean to(int index) {
        if (index < 0 || index >= finishes.size() || index == chosen) return false;
        picked.accept(finishes.get(index));
        return true;
    }

    private int at(double mouseX) {
        int index = (int) Math.floor((mouseX - getX() - 5) / STEP);
        return index >= 0 && index < finishes.size() ? index : -1;
    }

    @Override public void onClick(double mouseX, double mouseY) { to(at(mouseX)); }

    /** Past the first or last sample the keys move focus as usual. */
    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        return switch (key) {
            case InputConstants.KEY_LEFT -> to(chosen - 1);
            case InputConstants.KEY_RIGHT -> to(chosen + 1);
            default -> false;
        };
    }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        int x = getX(), y = getY(), right = x + getWidth(), bottom = y + getHeight();
        g.fill(x, y, right, bottom, BattleTheme.BACKING);
        g.drawString(font, BattleTheme.shorten(font, getMessage().getString(), getWidth() - 10), x + 5, y + 2, BattleTheme.TEXT, false);
        int pointed = isHovered() ? at(mouseX) : -1;
        for (int i = 0; i < finishes.size(); i++) {
            Finish finish = finishes.get(i);
            int left = x + 5 + i * STEP;
            int top = y + 13;
            if (i == chosen) g.fill(left - 2, top - 2, left + WIDE + 2, top + 12, BattleTheme.AMBER);
            g.fill(left - 1, top - 1, left + WIDE + 1, top + 11, i == chosen ? BattleTheme.SOLID : i == pointed ? BattleTheme.TEXT : 0xFF6A7177);
            g.fill(left, top, left + 10, top + 10, 0xFF000000 | finish.primary);
            g.fill(left + 10, top, left + 14, top + 10, 0xFF000000 | finish.secondary);
            g.fill(left + 14, top, left + WIDE, top + 10, 0xFF000000 | finish.accent);
        }
        if (isFocused()) g.renderOutline(x, y, getWidth(), getHeight(), BattleTheme.AMBER);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        output.add(NarratedElementType.TITLE, getMessage());
        if (finishes.size() < 2) return;
        output.add(NarratedElementType.POSITION, BattleTheme.text("list.position", "%s of %s", chosen + 1, finishes.size()));
        output.add(NarratedElementType.USAGE, BattleTheme.text("loadout.finish_usage", "Left and Right change the finish."));
    }
}
