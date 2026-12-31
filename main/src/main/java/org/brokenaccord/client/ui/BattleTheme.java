package org.brokenaccord.client.ui;

import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import org.brokenaccord.BattleMenu.Role;

/** Shared colors, wording helpers and small drawing helpers. */
final class BattleTheme {
    private BattleTheme() {}

    static final int PANEL = 0xEE1B1E21;
    static final int SOLID = 0xFF1B1E21;
    static final int LINE = 0xFF4A5157;
    static final int TEXT = 0xFFF3EDE0;
    static final int MUTED = 0xFFB8B1A4;
    static final int BLUE = 0xFF6BA6E0;
    static final int RED = 0xFFE8776D;
    static final int AMBER = 0xFFFFB32C;
    /** Text backing over the scene. Dark enough for contrast, clear enough to keep the depth behind it. */
    static final int BACKING = 0xC0101315;

    /** Readable before the main worker merges the translations. */
    static MutableComponent text(String key, String fallback, Object... args) {
        return Component.translatableWithFallback("brokenaccord.ui." + key, fallback, args);
    }

    static Component mode() { return text("mode.breakthrough", "Breakthrough"); }
    static Component modeSummary() {
        return text("mode.summary", "NATO attacks. EDC defends. Bots fight on both sides.");
    }

    static Component role(Role role) {
        return switch (role) {
            case NATO -> text("role.nato", "NATO rifleman");
            case EDC -> text("role.edc", "EDC rifleman");
            case SPECTATE -> text("role.spectate", "Spectating");
            case NONE -> text("role.none", "Not deployed");
        };
    }

    static int color(Role role) {
        return role == Role.NATO ? BLUE : role == Role.EDC ? RED : MUTED;
    }

    /** Scenario names apply to the two-sector route only. Longer plans are numbered. */
    static Component sector(int number, int count) {
        if (count == 2 && number == 1) return text("sector.checkpoint", "Checkpoint");
        if (count == 2 && number == 2) return text("sector.village", "Village");
        return text("sector.numbered", "Sector %s", number);
    }

    static String clock(int seconds) {
        int safe = Math.max(0, seconds);
        return safe / 60 + ":" + (safe % 60 < 10 ? "0" : "") + safe % 60;
    }

    /** Frame for NATO, diamond for EDC, hollow square for observers. Fits in 10 by 9 pixels. */
    static void mark(GuiGraphics g, Role role, int x, int y) {
        switch (role) {
            case NATO -> {
                g.fill(x, y + 1, x + 10, y + 8, BLUE);
                g.fill(x + 2, y + 3, x + 8, y + 6, SOLID);
            }
            case EDC -> {
                for (int row = 0; row < 9; row++) {
                    int half = 4 - Math.abs(4 - row);
                    g.fill(x + 4 - half, y + row, x + 5 + half, y + row + 1, RED);
                }
            }
            case SPECTATE -> g.renderOutline(x + 1, y + 1, 7, 7, MUTED);
            case NONE -> { }
        }
    }

    /**
     * Enlarged text. Long translations shrink to the available room and are never cut off.
     * Sizes land on whole screen pixels where they can, so letters keep even strokes.
     */
    static void large(GuiGraphics g, Font font, Component text, int x, int y, float scale, int room, int color) {
        float fitted = Math.min(scale, Math.max(1, room) / (float) Math.max(1, font.width(text)));
        float pixel = (float) Minecraft.getInstance().getWindow().getGuiScale();
        float even = Mth.floor(fitted * pixel) / pixel;
        if (even > 0) fitted = even;
        g.pose().pushPose();
        g.pose().translate(x, y + Math.round((scale - fitted) * 4), 0);
        g.pose().scale(fitted, fitted, 1);
        g.drawString(font, text, 0, 0, color, true);
        g.pose().popPose();
    }

    /** One line that scrolls only when it does not fit. */
    static String shorten(Font font, String label, int room) {
        if (font.width(label) <= room) return label;
        return font.plainSubstrByWidth(label, Math.max(0, room - font.width("..."))) + "...";
    }

    /** Darkens one side for text and fades out toward the scene. */
    static void scrim(GuiGraphics g, int top, int right, int bottom) {
        int steps = 48;
        for (int i = 0; i < steps; i++) {
            float left = 1 - i / (float) steps;
            int alpha = (int) (0xD8 * Math.min(1, left * left * 0.5F + left * 0.62F));
            g.fill(right * i / steps, top, right * (i + 1) / steps, bottom, alpha << 24 | 0x0E1214);
        }
    }

    /** Neutral photo backdrop with a lit floor, light enough to show dark metal. */
    static void studio(GuiGraphics g, int width, int height, int horizon) {
        g.fillGradient(0, 0, width, horizon, 0xFF56626A, 0xFFB4BAB6);
        g.fillGradient(0, horizon, width, height, 0xFF8E9592, 0xFF333A3E);
        g.fillGradient(0, horizon - 1, width, horizon + 12, 0x30FFFFFF, 0x00FFFFFF);
    }

    /** Straight bar between two points. */
    static void bar(GuiGraphics g, float x1, float y1, float x2, float y2, int thick, int color) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        g.pose().pushPose();
        g.pose().translate(x1, y1, 0);
        g.pose().mulPose(Axis.ZP.rotation((float) Math.atan2(dy, dx)));
        g.fill(0, -thick / 2, Math.round(Mth.sqrt(dx * dx + dy * dy)), thick - thick / 2, color);
        g.pose().popPose();
    }
}
