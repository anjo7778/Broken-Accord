package org.brokenaccord.client.ui;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Role;

/** Shared colors, wording helpers and original artwork drawn from rectangles. */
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

    static void panel(GuiGraphics g, int left, int top, int right, int bottom) {
        g.fill(left, top, right, bottom, PANEL);
        contours(g, left, top, right, bottom);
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

    /** Overcast road from the checkpoint to the village. No world is rendered. */
    static void backdrop(GuiGraphics g, int width, int height) {
        int horizon = height * 58 / 100;
        float drift = BattleOptions.reducedMotion ? 0 : (Util.getMillis() % 3_600_000L) / 1000F;

        g.fillGradient(0, 0, width, horizon, 0xFF636B70, 0xFFB7B5AC);
        for (int band = 0; band < 6; band++) {
            int span = width / 2 + band * width / 11;
            int x = Math.floorMod((int) (band * 137 + drift * (band + 2)), width + span) - span;
            int y = horizon * (band * 13 + 6) / 100;
            g.fillGradient(x, y, x + span, y + 9 + band * 2, 0x08E2E0D8, 0x2CE2E0D8);
        }

        for (int x = 0; x < width; x += 4) {
            int ridge = horizon - (int) (height * (0.08 + 0.035 * Math.sin(x * 0.013) + 0.018 * Math.sin(x * 0.041 + 1)));
            g.fill(x, ridge, x + 4, horizon, 0xFF858B87);
            int wood = horizon - (int) (height * (0.035 + 0.015 * Math.sin(x * 0.03 + 2) + 0.008 * Math.sin(x * 0.35)));
            g.fill(x, wood, x + 4, horizon, 0xFF5E6660);
        }
        g.fillGradient(0, horizon, width, height, 0xFF555B50, 0xFF272A27);

        int unit = Math.max(3, height / 60);
        int village = width * 72 / 100;
        house(g, village - unit * 9, horizon + unit, unit * 6, unit * 4, false);
        house(g, village - unit * 2, horizon + unit, unit * 5, unit * 5, true);
        house(g, village + unit * 5, horizon + unit, unit * 7, unit * 4, false);
        house(g, village + unit * 14, horizon + unit * 2, unit * 6, unit * 5, false);

        for (int y = horizon + unit; y < height; y += 2) {
            double near = (y - horizon) / (double) Math.max(1, height - horizon);
            int center = village + (int) (unit * 3 - near * width * 0.06);
            int half = (int) (unit + near * width * 0.13);
            g.fill(center - half, y, center + half, y + 2, 0xFF4A4B47);
            if ((int) (near * 14) % 2 == 0) {
                int stripe = Math.max(1, half / 24);
                g.fill(center - stripe, y, center + stripe, y + 2, 0xFF9A978B);
            }
        }
        checkpoint(g, width, height, unit);
    }

    private static void house(GuiGraphics g, int x, int base, int width, int height, boolean lit) {
        g.fill(x, base - height, x + width, base, 0xFF4C4F4C);
        for (int row = 0; row < width / 3; row++) {
            g.fill(x - 1 + row, base - height - row, x + width + 1 - row, base - height - row + 1, 0xFF3A3937);
        }
        int pane = Math.max(2, width / 7);
        int top = base - height * 2 / 3;
        g.fill(x + pane, top, x + pane * 2, top + pane, lit ? 0xFFD9A648 : 0xFF2B2E2E);
        g.fill(x + width - pane * 2, top, x + width - pane, top + pane, 0xFF2B2E2E);
    }

    private static void checkpoint(GuiGraphics g, int width, int height, int unit) {
        int ground = height * 88 / 100;
        int post = width * 52 / 100;
        int end = width * 94 / 100;

        g.fill(post - unit * 9, ground - unit * 14, post - unit * 2, ground, 0xFF33383A);
        g.fill(post - unit * 10, ground - unit * 15, post - unit, ground - unit * 14, 0xFF24282A);
        g.fill(post - unit * 8, ground - unit * 12, post - unit * 3, ground - unit * 8, 0xFF14181A);

        g.fill(post, ground - unit * 7, post + unit, ground, 0xFF25292B);
        for (int x = post, part = 0; x < end; x += unit * 4, part++) {
            g.fill(x, ground - unit * 6, Math.min(x + unit * 4, end), ground - unit * 5,
                    part % 2 == 0 ? 0xFFD8D2C4 : 0xFF9C4A42);
        }
        g.fill(end, ground - unit * 7, end + unit, ground, 0xFF25292B);

        for (int row = 0; row < 3; row++) {
            for (int bag = 0; bag < 5 - row; bag++) {
                int x = end - unit * 14 + bag * unit * 4 + row * unit * 2;
                int y = ground - row * unit * 2;
                g.fill(x, y - unit * 2 + 1, x + unit * 4 - 1, y, row % 2 == 0 ? 0xFF6E6856 : 0xFF625D4D);
            }
        }
    }
}
