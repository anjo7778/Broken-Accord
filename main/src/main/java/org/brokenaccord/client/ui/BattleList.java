package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.CommonInputs;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;

/** Compact rows that scroll by wheel or arrow keys. It is one stop for Tab, so long lists do not slow navigation down. */
final class BattleList extends AbstractWidget {
    /** Swatch is a solid color, or zero for none. A blocked row stays reachable, so its reason can be read. */
    record Row(Component label, Component value, int swatch, boolean selected, boolean blocked) {}

    private static final int CAPTION = 11;

    private final int rowHeight;
    private final boolean titled;
    private final IntConsumer moved;
    private final IntConsumer picked;
    private List<Row> rows = List.of();
    private int cursor;
    private int first;

    /** Moved runs when another row is highlighted, picked when one is clicked or confirmed. */
    BattleList(int x, int y, int width, int height, int rowHeight, boolean titled, IntConsumer moved, IntConsumer picked) {
        super(x, y, width, height, Component.empty());
        this.rowHeight = rowHeight;
        this.titled = titled;
        this.moved = moved;
        this.picked = picked;
    }

    /** Height that shows this many rows under a title without scrolling. */
    static int height(int rows, int rowHeight) { return CAPTION + rows * rowHeight; }

    void show(Component title, List<Row> content, int highlighted) {
        setMessage(title);
        boolean resized = rows.size() != content.size();
        rows = List.copyOf(content);
        int next = Mth.clamp(highlighted, 0, Math.max(0, rows.size() - 1));
        // Scrolling by wheel is kept while the battle view refreshes underneath.
        if (next == cursor && !resized) return;
        cursor = next;
        reveal();
    }

    int cursor() { return cursor; }

    private int top() { return getY() + (titled ? CAPTION : 0); }
    private int fits() { return Math.max(1, (getY() + getHeight() - top()) / rowHeight); }
    private int limit() { return Math.max(0, rows.size() - fits()); }

    private void reveal() {
        first = Mth.clamp(first, cursor - fits() + 1, cursor);
        first = Mth.clamp(first, 0, limit());
    }

    private boolean to(int row) {
        int next = Mth.clamp(row, 0, Math.max(0, rows.size() - 1));
        if (next == cursor) return false;
        cursor = next;
        reveal();
        moved.accept(cursor);
        return true;
    }

    private int rowAt(double mouseY) {
        if (mouseY < top()) return -1;
        int row = first + (int) ((mouseY - top()) / rowHeight);
        return row < Math.min(rows.size(), first + fits()) ? row : -1;
    }

    @Override public void onClick(double mouseX, double mouseY) {
        int row = rowAt(mouseY);
        if (row < 0) return;
        to(row);
        picked.accept(row);
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!isMouseOver(mouseX, mouseY)) return false;
        int next = Mth.clamp(first - (int) Math.signum(scrollY), 0, limit());
        if (next == first) return false;
        first = next;
        return true;
    }

    /** At either end the arrow keys fall through to ordinary focus navigation. */
    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (CommonInputs.selected(key) && !rows.isEmpty()) {
            reveal();
            playDownSound(Minecraft.getInstance().getSoundManager());
            picked.accept(cursor);
            return true;
        }
        return switch (key) {
            case InputConstants.KEY_UP -> to(cursor - 1);
            case InputConstants.KEY_DOWN -> to(cursor + 1);
            case InputConstants.KEY_PAGEUP -> to(cursor - fits());
            case InputConstants.KEY_PAGEDOWN -> to(cursor + fits());
            case InputConstants.KEY_HOME -> to(0);
            case InputConstants.KEY_END -> to(rows.size() - 1);
            default -> false;
        };
    }

    @Override protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var font = Minecraft.getInstance().font;
        int x = getX();
        int right = x + getWidth();
        int shown = Math.min(fits(), rows.size() - first);
        int bottom = top() + shown * rowHeight;
        g.fill(x, getY(), right, bottom, BattleTheme.BACKING);
        if (titled) g.drawString(font, BattleTheme.shorten(font, getMessage().getString(), getWidth() - 10),
                x + 5, getY() + 2, BattleTheme.MUTED, false);
        boolean scrolls = limit() > 0;
        int pointed = isHovered() ? rowAt(mouseY) : -1;
        for (int i = 0; i < shown; i++)
            row(g, font, first + i, x, top() + i * rowHeight, scrolls ? right - 5 : right, first + i == pointed);
        if (scrolls) {
            int track = shown * rowHeight - 2;
            int thumb = Math.max(8, track * fits() / rows.size());
            int from = top() + 1 + (track - thumb) * first / limit();
            g.fill(right - 3, from, right - 1, from + thumb, BattleTheme.MUTED);
        }
        if (isFocused()) g.renderOutline(x, getY(), getWidth(), bottom - getY(), BattleTheme.AMBER);
    }

    private void row(GuiGraphics g, Font font, int index, int x, int y, int right, boolean pointed) {
        Row row = rows.get(index);
        boolean highlighted = isFocused() && index == cursor;
        if (pointed || highlighted) g.fill(x, y, right, y + rowHeight, 0xF0343A40);
        else if (row.selected) g.fill(x, y, right, y + rowHeight, 0xD8262A2E);
        if (row.selected) g.fill(x, y, x + 3, y + rowHeight, BattleTheme.AMBER);
        if (highlighted) g.renderOutline(x + 3, y, right - x - 3, rowHeight, BattleTheme.AMBER);

        int end = right - 4;
        if (row.swatch != 0) {
            int edge = y + (rowHeight - 7) / 2;
            g.fill(end - 7, edge, end, edge + 7, 0xFFF3EDE0);
            g.fill(end - 6, edge + 1, end - 1, edge + 6, row.swatch);
            end -= 11;
        }
        int start = x + 7;
        int textY = y + (rowHeight - 7) / 2;
        int color = row.blocked ? 0xFFA5A098 : BattleTheme.TEXT;
        int label = font.width(row.label);
        if (label > end - start) {
            if (pointed || highlighted) renderScrollingString(g, font, row.label, start, y, end, y + rowHeight, color);
            else g.drawString(font, BattleTheme.shorten(font, row.label.getString(), end - start), start, textY, color, false);
            return;
        }
        g.drawString(font, row.label, start, textY, color, false);
        int room = end - start - label - 8;
        String value = row.value.getString();
        if (value.isEmpty() || room < 40) return;
        value = BattleTheme.shorten(font, value, room);
        g.drawString(font, value, end - font.width(value), textY, BattleTheme.MUTED, false);
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        if (rows.isEmpty()) {
            output.add(NarratedElementType.TITLE, getMessage());
            return;
        }
        Row row = rows.get(cursor);
        MutableComponent text = row.value.getString().isEmpty() ? row.label.copy()
                : BattleTheme.text("slot.value", "%s: %s", row.label, row.value);
        if (row.blocked) text = BattleTheme.text("list.blocked", "%s, unavailable", text);
        else if (titled && row.selected) text = BattleTheme.text("selected", "%s, selected", text);
        output.add(NarratedElementType.TITLE, Component.empty().append(getMessage()).append(", ").append(text));
        output.add(NarratedElementType.POSITION, BattleTheme.text("list.position", "%s of %s", cursor + 1, rows.size()));
        output.add(NarratedElementType.USAGE, BattleTheme.text("list.usage", "Up and Down choose, Enter confirms."));
    }
}
