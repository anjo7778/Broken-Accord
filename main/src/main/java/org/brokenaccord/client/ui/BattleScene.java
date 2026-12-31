package org.brokenaccord.client.ui;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import org.brokenaccord.BattleMenu.Role;

/**
 * Overcast checkpoint on the road to the village. Original artwork, no world is rendered.
 * Drawn on a canvas 360 units high and as wide as the window needs, then batched into one draw.
 */
final class BattleScene {
    private BattleScene() {}

    private static final int HEIGHT = 360;
    private static final int HORIZON = 196;
    private static final int GROUND = 326;

    static void checkpoint(GuiGraphics g, int width, int height) {
        float scale = Math.max(1, height) / (float) HEIGHT;
        int span = Mth.ceil(width / scale) + 1;
        float seconds = BattleOptions.reducedMotion ? 0 : (Util.getMillis() % 3_600_000L) / 1000F;
        g.drawManaged(() -> {
            g.pose().pushPose();
            g.pose().scale(scale, scale, 1);
            sky(g, span, seconds);
            hills(g, span);
            village(g, span * 73 / 100, seconds);
            road(g, span);
            poles(g, span);
            post(g, span);
            // Darker edges keep attention on the road and help the text above the scene.
            g.fillGradient(0, 0, span, 90, 0x70101315, 0x00101315);
            g.fillGradient(0, 250, span, HEIGHT + 1, 0x00101315, 0xB0101315);
            g.pose().popPose();
        });
    }

    private static int mix(int from, int to, float t) {
        int red = (int) Mth.lerp(t, from >> 16 & 255, to >> 16 & 255);
        int green = (int) Mth.lerp(t, from >> 8 & 255, to >> 8 & 255);
        int blue = (int) Mth.lerp(t, from & 255, to & 255);
        return 0xFF000000 | red << 16 | green << 8 | blue;
    }

    private static void sky(GuiGraphics g, int span, float seconds) {
        g.fillGradient(0, 0, span, HORIZON, 0xFF3B464E, 0xFFB4AFA2);
        g.fillGradient(0, HORIZON - 74, span, HORIZON, 0x00E0B983, 0x70E0B983);
        for (int band = 0; band < 6; band++) {
            int size = span / 2 + band * span / 11;
            float x = Mth.positiveModulo(band * 137 + seconds * (band + 2), (float) (span + size)) - size;
            int y = 8 + band * 25;
            int deep = 12 + band * 2;
            g.pose().pushPose();
            g.pose().translate(x, 0, 0);
            g.fillGradient(0, y, size, y + deep, 0x06E2E0D8, 0x28E2E0D8);
            g.fillGradient(size / 9, y + deep, size * 8 / 9, y + deep + 8, 0x28E2E0D8, 0x00E2E0D8);
            g.pose().popPose();
        }
    }

    private static void hills(GuiGraphics g, int span) {
        for (int x = 0; x < span; x += 3) {
            int far = HORIZON - (int) (34 + 14 * Math.sin(x * 0.011) + 6 * Math.sin(x * 0.034 + 1));
            g.fill(x, far, x + 3, HORIZON, 0xFF8D9291);
        }
        g.fillGradient(0, HORIZON - 40, span, HORIZON, 0x00CFC6B4, 0x60CFC6B4);
        for (int x = 0; x < span; x += 3) {
            int near = HORIZON - (int) (17 + 7 * Math.sin(x * 0.021 + 2) + 3 * Math.sin(x * 0.083));
            g.fill(x, near, x + 3, HORIZON, 0xFF68716D);
        }
        for (int x = 0; x < span; x += 5) {
            int tall = 6 + Math.floorMod(x * 31, 7);
            g.fill(x, HORIZON - tall, x + 5, HORIZON + 2, 0xFF474F4A);
            g.fill(x + 1, HORIZON - tall - 3, x + 3, HORIZON - tall, 0xFF474F4A);
        }
        g.fillGradient(0, HORIZON, span, HEIGHT + 1, 0xFF60664F, 0xFF1F221E);
        for (int y = HORIZON + 6, step = 3; y < HEIGHT; y += step, step += 2)
            g.fill(0, y, span, y + 1 + step / 6, 0x14101315);
    }

    private static void village(GuiGraphics g, int x, float seconds) {
        // One thin smoke column, still when motion is reduced.
        float phase = seconds * 0.3F % 1;
        for (int i = 0; i < 11; i++) {
            float rise = i + phase;
            int alpha = (int) (84 * (1 - rise / 12));
            int size = 5 + (int) (rise * 3);
            g.pose().pushPose();
            g.pose().translate(x + 62 + rise * rise * 0.8F, HORIZON - 24 - rise * 13, 0);
            g.fill(-size, -size, size, size, alpha << 24 | 0x33383A);
            g.pose().popPose();
        }
        g.fill(x - 21, HORIZON - 44, x - 9, HORIZON + 6, 0xFF565A56);
        BattleArt.taper(g, HORIZON - 58, HORIZON - 44, x - 16, x - 14, x - 23, x - 7, 0xFF35373A);
        g.fill(x - 17, HORIZON - 38, x - 13, HORIZON - 31, 0xFF23282A);

        g.fill(x + 91, HORIZON - 30, x + 93, HORIZON + 6, 0xFF3A3F40);
        g.fill(x + 103, HORIZON - 30, x + 105, HORIZON + 6, 0xFF3A3F40);
        BattleArt.limb(g, x + 92, HORIZON - 28, x + 104, HORIZON - 4, 1, 0xFF3A3F40);
        g.fill(x + 88, HORIZON - 46, x + 108, HORIZON - 30, 0xFF555B5C);
        g.fill(x + 88, HORIZON - 46, x + 108, HORIZON - 44, 0xFF767D7E);

        house(g, x - 70, HORIZON + 7, 36, 18, false);
        house(g, x - 38, HORIZON + 6, 28, 22, true);
        house(g, x + 14, HORIZON + 6, 32, 24, true);
        house(g, x + 48, HORIZON + 8, 40, 19, false);
        house(g, x + 110, HORIZON + 9, 34, 21, true);
        // Damaged wall between the houses.
        for (int i = 0; i < 6; i++)
            g.fill(x - 8 + i * 4, HORIZON + 6 - 5 - Math.floorMod(i * 5, 7), x - 4 + i * 4, HORIZON + 6, 0xFF4B4F4C);
    }

    private static void house(GuiGraphics g, int x, int base, int width, int height, boolean lit) {
        g.fill(x, base - height, x + width, base, 0xFF535753);
        g.fill(x + width * 2 / 3, base - height, x + width, base, 0xFF454946);
        int peak = height * 2 / 3;
        BattleArt.taper(g, base - height - peak, base - height, x + width / 2 - 1, x + width / 2 + 1,
                x - 2, x + width + 2, 0xFF3A3837);
        int pane = Math.max(3, width / 8);
        int top = base - height * 2 / 3;
        g.fill(x + pane, top, x + pane * 2, top + pane, lit ? 0xFFE3AE4C : 0xFF25292A);
        g.fill(x + width - pane * 2, top, x + width - pane, top + pane, 0xFF25292A);
        if (lit) g.fill(x + pane - 2, top - 2, x + pane * 2 + 2, top + pane + 2, 0x30FFC75C);
    }

    private static float near(int y) { return (y - HORIZON) / (float) (HEIGHT - HORIZON); }
    private static float center(int span, float near) { return Mth.lerp(near, span * 0.73F, span * 0.62F); }
    private static float half(float near) { return 3 + near * 130; }

    private static void road(GuiGraphics g, int span) {
        for (int y = HORIZON + 5; y < HEIGHT; y++) {
            float near = near(y);
            int middle = (int) center(span, near);
            int half = (int) half(near);
            int edge = Math.max(1, half / 26);
            g.fill(middle - half - edge * 3, y, middle + half + edge * 3, y + 1, mix(0xFF6F6E5F, 0xFF2E2F2A, near));
            g.fill(middle - half, y, middle + half, y + 1, mix(0xFF7E7E77, 0xFF353837, near));
            g.fill(middle - half * 5 / 9, y, middle - half / 3, y + 1, 0x18E6D9BC);
            g.fill(middle + half / 3, y, middle + half * 5 / 9, y + 1, 0x18E6D9BC);
            if (near > 0.07F && (int) (5 / near) % 2 == 0)
                g.fill(middle - edge, y, middle + edge, y + 1, mix(0xFFB6B2A4, 0xFF8F8C80, near));
        }
    }

    private static void poles(GuiGraphics g, int span) {
        float lastX = 0;
        float lastY = 0;
        for (int i = 0; i < 4; i++) {
            float near = 0.07F + i * i * 0.07F;
            float x = center(span, near) - half(near) - 8 - near * 70;
            float foot = HORIZON + near * (HEIGHT - HORIZON);
            float top = foot - 18 - near * 190;
            int thick = 1 + (int) (near * 7);
            int arm = 4 + (int) (near * 26);
            BattleArt.limb(g, x, top, x, foot, thick, 0xFF33383A);
            BattleArt.limb(g, x - arm, top + thick * 2, x + arm, top + thick * 2, thick, 0xFF33383A);
            if (i > 0) BattleArt.limb(g, lastX, lastY, x, top + thick * 2, 1, 0x902A2E30);
            lastX = x;
            lastY = top + thick * 2;
        }
    }

    private static void post(GuiGraphics g, int span) {
        int middle = (int) center(span, near(GROUND));
        int booth = middle - 156;
        int light = middle + 158;

        // Floodlight behind the position.
        g.fill(light, GROUND - 150, light + 4, GROUND, 0xFF24292B);
        BattleArt.limb(g, light + 2, GROUND - 40, light - 10, GROUND, 2, 0xFF24292B);
        BattleArt.limb(g, light + 2, GROUND - 40, light + 14, GROUND, 2, 0xFF24292B);
        g.fill(light - 14, GROUND - 160, light + 12, GROUND - 149, 0xFF1C2022);
        g.fill(light - 12, GROUND - 152, light - 2, GROUND - 149, 0xFFFFF1C9);
        g.fill(light, GROUND - 152, light + 10, GROUND - 149, 0xFFFFF1C9);
        for (int y = 0; y < 146; y += 2) {
            int beam = 12 + y * 5 / 9;
            int shift = y * 2 / 5;
            g.fill(light - shift - beam, GROUND - 148 + y, light - shift + beam, GROUND - 146 + y, 0x10FFE7B0);
        }

        // Guard booth.
        g.fill(booth, GROUND - 86, booth + 52, GROUND, 0xFF3A4144);
        g.fill(booth + 40, GROUND - 86, booth + 52, GROUND, 0xFF2D3336);
        g.fill(booth - 5, GROUND - 92, booth + 58, GROUND - 85, 0xFF22272A);
        g.fill(booth - 5, GROUND - 92, booth + 58, GROUND - 91, 0xFF788085);
        g.fill(booth + 6, GROUND - 74, booth + 36, GROUND - 46, 0xFF15191B);
        g.fill(booth + 8, GROUND - 72, booth + 34, GROUND - 48, 0xFF6F5B33);
        g.fill(booth + 20, GROUND - 74, booth + 22, GROUND - 46, 0xFF15191B);
        for (int stripe = 0; stripe < 52; stripe += 13)
            g.fill(booth + stripe, GROUND - 36, Math.min(booth + stripe + 7, booth + 52), GROUND - 30, 0xFFC9A24A);

        BattleArt.soldier(g, Role.NATO, "rifle", booth + 74, GROUND + 2, 72);

        // Barrier arm, slightly raised.
        int pivot = middle - 96;
        g.fill(pivot - 5, GROUND - 40, pivot + 5, GROUND, 0xFF252A2C);
        g.fill(pivot - 18, GROUND - 42, pivot - 5, GROUND - 28, 0xFF1C2022);
        g.pose().pushPose();
        g.pose().translate(pivot, GROUND - 36, 0);
        g.pose().mulPose(com.mojang.math.Axis.ZP.rotationDegrees(-5));
        for (int part = 0; part < 11; part++) {
            g.fill(part * 18, -4, part * 18 + 18, 3, part % 2 == 0 ? 0xFFDDD6C6 : 0xFFA4483F);
            g.fill(part * 18, 1, part * 18 + 18, 3, 0x40000000);
        }
        g.pose().popPose();
        g.fill(middle + 104, GROUND - 46, middle + 109, GROUND, 0xFF252A2C);

        // Sandbags and a second sentry.
        BattleArt.soldier(g, Role.NATO, "rifle", middle + 142, GROUND - 2, 72);
        for (int row = 0; row < 4; row++) {
            for (int bag = 0; bag < 6 - row; bag++) {
                int x = middle + 112 + bag * 18 + row * 9;
                int y = GROUND + 6 - row * 8;
                g.fill(x, y - 7, x + 17, y, (row + bag) % 2 == 0 ? 0xFF77705B : 0xFF69634F);
                g.fill(x + 1, y - 7, x + 16, y - 6, 0xFF928A72);
            }
        }

        // Concrete blocks narrow the road in the foreground.
        block(g, middle - 150, GROUND + 14);
        block(g, middle - 96, GROUND + 20);
        block(g, middle + 88, GROUND + 22);
    }

    private static void block(GuiGraphics g, int x, int base) {
        BattleArt.taper(g, base - 24, base - 8, x + 8, x + 40, x + 6, x + 42, 0xFF7C7E79);
        BattleArt.taper(g, base - 8, base, x + 2, x + 46, x, x + 48, 0xFF676964);
        g.fill(x + 8, base - 24, x + 40, base - 23, 0xFFA3A59E);
    }
}
