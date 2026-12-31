package org.brokenaccord.client.ui;

import com.mojang.math.Axis;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import org.brokenaccord.BattleMenu.Role;

/** Original soldier and weapon illustrations built from rectangles. They describe no statistics or attachments. */
final class BattleArt {
    private BattleArt() {}

    /** Design size of every weapon illustration. */
    private static final float WEAPON_WIDTH = 200;
    private static final float WEAPON_HEIGHT = 60;
    /** Design height of the soldier, boots at 240. */
    private static final float SOLDIER_HEIGHT = 240;

    private static final int METAL = 0xFF23282B;
    private static final int METAL_LIGHT = 0xFF6D777D;
    private static final int METAL_MID = 0xFF3A4145;
    private static final int WOOD = 0xFF7A4E30;
    private static final int WOOD_LIGHT = 0xFFA06C45;

    /** A straight bar between two points. */
    static void limb(GuiGraphics g, float x1, float y1, float x2, float y2, int thick, int color) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        g.pose().pushPose();
        g.pose().translate(x1, y1, 0);
        g.pose().mulPose(Axis.ZP.rotation((float) Math.atan2(dy, dx)));
        g.fill(0, -thick / 2, Math.round(Mth.sqrt(dx * dx + dy * dy)), thick - thick / 2, color);
        g.pose().popPose();
    }

    /** A filled shape whose left and right edges change evenly from top to bottom. */
    static void taper(GuiGraphics g, int top, int bottom, int left1, int right1, int left2, int right2, int color) {
        for (int y = top; y < bottom; y++) {
            float t = (y - top) / (float) Math.max(1, bottom - top - 1);
            g.fill(Math.round(Mth.lerp(t, left1, left2)), y, Math.round(Mth.lerp(t, right1, right2)), y + 1, color);
        }
    }

    /** Lowercase name before the slash. A label such as "M4A1 / bow fallback" names the fallback after it. */
    private static String primary(String weapon) {
        int slash = weapon.indexOf('/');
        return (slash < 0 ? weapon : weapon.substring(0, slash)).toLowerCase(Locale.ROOT);
    }

    private static boolean bow(String weapon) { return primary(weapon).contains("bow"); }

    /** Fits the illustration for the reported weapon name inside a box. A blank name draws nothing. */
    static void weapon(GuiGraphics g, String weapon, int left, int top, int right, int bottom) {
        if (weapon == null || weapon.isBlank() || right <= left || bottom <= top) return;
        float scale = Math.min((right - left) / WEAPON_WIDTH, (bottom - top) / WEAPON_HEIGHT);
        g.pose().pushPose();
        g.pose().translate((left + right - WEAPON_WIDTH * scale) / 2, (top + bottom - WEAPON_HEIGHT * scale) / 2, 0);
        g.pose().scale(scale, scale, 1);
        weapon(g, weapon);
        g.pose().popPose();
    }

    private static void weapon(GuiGraphics g, String weapon) {
        if (bow(weapon)) bow(g);
        else if (primary(weapon).contains("ak")) curvedMagazineRifle(g);
        else straightMagazineRifle(g);
    }

    private static void bow(GuiGraphics g) {
        limb(g, 10, 45, 190, 45, 1, 0xFFD8D2C4);
        limb(g, 10, 45, 50, 19, 5, WOOD);
        limb(g, 49, 19, 100, 10, 6, WOOD);
        limb(g, 100, 10, 151, 19, 6, WOOD);
        limb(g, 150, 19, 190, 45, 5, WOOD);
        limb(g, 50, 17, 100, 8, 1, WOOD_LIGHT);
        limb(g, 100, 8, 150, 17, 1, WOOD_LIGHT);
        g.fill(90, 7, 110, 15, METAL_MID);
    }

    private static void straightMagazineRifle(GuiGraphics g) {
        g.fill(2, 15, 8, 37, METAL);
        g.fill(8, 17, 34, 30, METAL_MID);
        g.fill(8, 17, 34, 18, METAL_LIGHT);
        g.fill(30, 18, 50, 23, METAL);
        limb(g, 58, 29, 52, 50, 9, METAL_MID);
        limb(g, 82, 28, 87, 55, 14, METAL_MID);
        limb(g, 78, 32, 82, 54, 1, METAL_LIGHT);
        g.fill(46, 14, 97, 31, METAL);
        g.fill(74, 18, 90, 23, METAL_MID);
        g.fill(62, 35, 76, 37, METAL);
        g.fill(75, 31, 77, 37, METAL);
        g.fill(97, 15, 150, 27, METAL_MID);
        for (int slot = 102; slot < 146; slot += 9) g.fill(slot, 19, slot + 5, 22, METAL);
        g.fill(50, 11, 150, 14, METAL);
        for (int notch = 52; notch < 148; notch += 5) g.fill(notch, 11, notch + 2, 12, METAL_LIGHT);
        g.fill(54, 6, 60, 11, METAL);
        g.fill(145, 5, 149, 12, METAL);
        g.fill(150, 19, 188, 22, METAL);
        g.fill(150, 19, 188, 20, METAL_LIGHT);
        g.fill(186, 17, 198, 24, METAL);
        g.fill(46, 14, 97, 15, METAL_LIGHT);
    }

    private static void curvedMagazineRifle(GuiGraphics g) {
        limb(g, 48, 21, 4, 32, 13, WOOD);
        limb(g, 47, 15, 4, 26, 1, WOOD_LIGHT);
        limb(g, 4, 25, 4, 39, 3, METAL);
        limb(g, 58, 29, 52, 50, 9, WOOD);
        limb(g, 84, 28, 90, 44, 14, METAL_MID);
        limb(g, 89, 41, 101, 57, 13, METAL_MID);
        limb(g, 81, 33, 85, 45, 1, METAL_LIGHT);
        g.fill(46, 13, 100, 30, METAL);
        g.fill(46, 13, 100, 14, METAL_LIGHT);
        g.fill(70, 18, 90, 21, METAL_MID);
        g.fill(62, 35, 76, 37, METAL);
        g.fill(75, 30, 77, 37, METAL);
        g.fill(100, 15, 138, 27, WOOD);
        g.fill(100, 15, 138, 16, WOOD_LIGHT);
        g.fill(100, 10, 144, 14, METAL_MID);
        g.fill(94, 7, 100, 13, METAL);
        g.fill(138, 19, 190, 22, METAL);
        g.fill(138, 19, 190, 20, METAL_LIGHT);
        g.fill(172, 7, 176, 19, METAL);
        g.fill(188, 17, 197, 24, METAL);
    }

    /**
     * Rifleman facing the viewer with the reported weapon. Colors differ by side and the armband repeats
     * the side's shape, so the two remain distinct without color.
     */
    static void soldier(GuiGraphics g, Role role, String weapon, float centerX, float footY, float height) {
        boolean nato = role == Role.NATO;
        int cloth = nato ? 0xFF7B7B62 : 0xFF6A6660;
        int fold = nato ? 0xFF65664F : 0xFF55524E;
        int vest = nato ? 0xFF4C523F : 0xFF35383B;
        int pouch = nato ? 0xFF5B624B : 0xFF45494D;
        int seam = nato ? 0xFF3A3F30 : 0xFF26292B;
        int helmet = nato ? 0xFF676C54 : 0xFF484C50;
        int helmetLight = nato ? 0xFF858A6E : 0xFF62676C;
        int boot = 0xFF2B2723;
        int glove = 0xFF26282A;

        float scale = height / SOLDIER_HEIGHT;
        g.pose().pushPose();
        g.pose().translate(centerX - 50 * scale, footY - SOLDIER_HEIGHT * scale, 0);
        g.pose().scale(scale, scale, 1);

        g.fill(18, 234, 84, 240, 0x50000000);
        g.fill(26, 231, 76, 243, 0x40000000);

        // Boots, trousers and knee pads.
        g.fill(31, 214, 44, 236, boot);
        g.fill(27, 230, 44, 238, boot);
        g.fill(57, 214, 70, 236, boot);
        g.fill(57, 230, 74, 238, boot);
        taper(g, 126, 217, 35, 51, 30, 44, cloth);
        taper(g, 126, 217, 51, 67, 57, 71, cloth);
        taper(g, 126, 217, 46, 51, 40, 44, fold);
        taper(g, 126, 217, 62, 67, 67, 71, fold);
        g.fill(31, 168, 46, 183, pouch);
        g.fill(31, 175, 46, 176, seam);
        g.fill(55, 168, 70, 183, pouch);
        g.fill(55, 175, 70, 176, seam);

        // Jacket, vest and belt.
        taper(g, 56, 130, 30, 72, 35, 67, cloth);
        taper(g, 60, 114, 33, 69, 36, 66, vest);
        g.fill(36, 60, 41, 72, seam);
        g.fill(61, 60, 66, 72, seam);
        for (int row = 76; row < 92; row += 5) g.fill(38, row, 64, row + 1, seam);
        for (int x = 37; x < 64; x += 10) {
            g.fill(x, 95, x + 8, 111, pouch);
            g.fill(x, 95, x + 8, 98, seam);
        }
        g.fill(34, 116, 68, 122, seam);
        g.fill(48, 116, 54, 122, METAL_LIGHT);

        // Covered head, goggles and helmet.
        g.fill(43, 46, 59, 60, fold);
        g.fill(41, 28, 61, 51, 0xFF343634);
        g.fill(41, 34, 61, 42, 0xFF14191C);
        g.fill(43, 35, 52, 37, 0xFF6E8792);
        taper(g, 13, 22, 45, 57, 39, 63, helmet);
        g.fill(37, 22, 65, 32, helmet);
        g.fill(36, 31, 66, 33, seam);
        g.fill(37, 32, 42, 44, helmet);
        g.fill(60, 32, 65, 44, helmet);
        g.fill(43, 16, 53, 18, helmetLight);
        g.fill(48, 21, 54, 27, seam);

        boolean bow = bow(weapon);
        if (bow) {
            limb(g, 29, 63, 20, 96, 13, cloth);
            limb(g, 20, 94, 24, 120, 11, fold);
            g.fill(19, 118, 29, 128, glove);
            limb(g, 73, 63, 82, 96, 13, cloth);
            limb(g, 82, 94, 84, 113, 11, fold);
        } else {
            limb(g, 29, 63, 20, 93, 13, cloth);
            limb(g, 73, 63, 81, 95, 13, cloth);
        }
        BattleTheme.mark(g, role, 71, 72);

        if (!weapon.isBlank()) {
            g.pose().pushPose();
            if (bow) {
                g.pose().translate(89, 62, 0);
                g.pose().mulPose(Axis.ZP.rotationDegrees(90));
                g.pose().scale(0.5F, 0.5F, 1);
            } else {
                g.pose().translate(24, 74, 0);
                g.pose().mulPose(Axis.ZP.rotationDegrees(33));
                g.pose().scale(0.4F, 0.4F, 1);
            }
            weapon(g, weapon);
            g.pose().popPose();
        }
        if (bow) g.fill(79, 107, 89, 117, glove);
        else {
            limb(g, 19, 92, 34, 100, 11, fold);
            limb(g, 82, 93, 62, 108, 11, fold);
            g.fill(31, 95, 41, 105, glove);
            g.fill(55, 103, 66, 113, glove);
        }
        g.pose().popPose();
    }
}
