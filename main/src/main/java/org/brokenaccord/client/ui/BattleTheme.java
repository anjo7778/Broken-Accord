package org.brokenaccord.client.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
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

    /** Enlarged text. Long translations shrink to the available room and are never cut off. */
    static void large(GuiGraphics g, Font font, Component text, int x, int y, float scale, int room, int color) {
        float fitted = Math.min(scale, Math.max(1, room) / (float) Math.max(1, font.width(text)));
        g.pose().pushPose();
        g.pose().translate(x, y + (scale - fitted) * 4, 0);
        g.pose().scale(fitted, fitted, 1);
        g.drawString(font, text, 0, 0, color, true);
        g.pose().popPose();
    }

    /** Darkens the left side for the controls and leaves the right side of the scene clear. */
    static void scrim(GuiGraphics g, int top, int right, int bottom) {
        int steps = 32;
        for (int i = 0; i < steps; i++) {
            int alpha = 0xC0 * (steps - i) / steps;
            g.fill(right * i / steps, top, right * (i + 1) / steps, bottom, alpha << 24 | 0x14181A);
        }
    }

    /** Lit backing, so dark equipment stays visible. */
    static void stage(GuiGraphics g, int left, int top, int right, int bottom) {
        g.fillGradient(left, top, right, bottom, 0xF0646E72, 0xF02B3134);
        g.renderOutline(left, top, right - left, bottom - top, LINE);
    }

    /** Faint map contours that stay below text contrast. */
    static void contours(GuiGraphics g, int left, int top, int right, int bottom) {
        int height = bottom - top;
        for (int band = 0; band < 3; band++) {
            for (int x = left; x < right; x += 4) {
                double wave = Math.sin((x - left) * 0.021 + band * 0.7) * 0.06
                        + Math.sin((x - left) * 0.049 + band) * 0.025;
                int y = top + (int) (height * (0.52 + band * 0.13 + wave));
                g.fill(x, y, Math.min(x + 4, right), y + 1, 0x16F3EDE0);
            }
        }
    }
}
