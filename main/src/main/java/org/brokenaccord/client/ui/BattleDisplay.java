package org.brokenaccord.client.ui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;

/**
 * Original condensed capitals for large headings, drawn as flat shapes so they stay sharp at every size.
 * They cover A to Z only. Any other text uses the game's own font in bold, so every translation stays readable.
 */
final class BattleDisplay {
    private BattleDisplay() {}

    static final int INK = 0xFF0B0F12;

    /** Letters are designed on a grid 20 units tall with upright strokes 3.5 units wide. */
    private static final float TALL = 20;
    private static final float GAP = 1.8F;
    private static final float SPACE = 6;
    private static final float CUT = 2.5F;
    /** Height of the game's font with its tails, so a fallback heading never reaches the item below it. */
    static final int LINE = 9;

    /** Wordmark size in letter units, two lines with a small gap. */
    static final float MARK_WIDE = 69;
    static final float MARK_TALL = 43;

    private static final int TL = 1, TR = 2, BR = 4, BL = 8;

    /** Each part is a convex outline given as x and y pairs. */
    private record Glyph(float wide, float[][] parts) {}

    private static final Map<Character, Glyph> GLYPHS = new HashMap<>();

    static {
        float[] stem = cut(0, 0, 3.5F, 20, 0);
        float[] right = cut(6.5F, 0, 10, 20, 0);
        float[] top = cut(3.5F, 0, 6.5F, 3, 0);
        float[] middle = cut(3.5F, 8.5F, 6.5F, 11.5F, 0);
        float[] bottom = cut(3.5F, 17, 6.5F, 20, 0);
        float[] roundLeft = cut(0, 0, 3.5F, 20, TL | BL);
        float[] roundRight = cut(6.5F, 0, 10, 20, TR | BR);
        float[] bowl = cut(6.5F, 0, 10, 10, TR | BR);

        put('A', 10, cut(0, 0, 3.5F, 20, TL), cut(6.5F, 0, 10, 20, TR), top, cut(3.5F, 10.5F, 6.5F, 13.5F, 0));
        put('B', 10, stem, top, middle, bottom, bowl, cut(6.5F, 10, 10, 20, TR | BR));
        put('C', 10, roundLeft, top, bottom, cut(6.5F, 0, 10, 6.5F, TR), cut(6.5F, 13.5F, 10, 20, BR));
        put('D', 10, stem, top, bottom, roundRight);
        put('E', 9.5F, stem, cut(3.5F, 0, 9.5F, 3, 0), cut(3.5F, 8.5F, 8.5F, 11.5F, 0), cut(3.5F, 17, 9.5F, 20, 0));
        put('F', 9.5F, stem, cut(3.5F, 0, 9.5F, 3, 0), cut(3.5F, 8.5F, 8.5F, 11.5F, 0));
        put('G', 10, roundLeft, top, bottom, cut(6.5F, 0, 10, 6, TR), cut(6.5F, 10, 10, 20, BR), cut(5.2F, 10, 6.5F, 13, 0));
        put('H', 10, stem, right, middle);
        put('I', 3.5F, stem);
        put('J', 9, cut(5.5F, 0, 9, 20, BR), cut(3.5F, 17, 5.5F, 20, 0), cut(0, 13.5F, 3.5F, 20, BL));
        put('K', 10, stem, shape(6.5F, 0, 10, 0, 7, 10, 3.5F, 10), shape(3.5F, 10, 7, 10, 10, 20, 6.5F, 20));
        put('L', 9, stem, cut(3.5F, 17, 9, 20, 0));
        put('M', 13, stem, cut(9.5F, 0, 13, 20, 0),
                shape(3.5F, 0, 6.5F, 7, 6.5F, 14, 3.5F, 7), shape(9.5F, 0, 6.5F, 7, 6.5F, 14, 9.5F, 7));
        put('N', 10, stem, right, shape(3.5F, 1, 6.5F, 10.5F, 6.5F, 19, 3.5F, 9.5F));
        put('O', 10, roundLeft, roundRight, top, bottom);
        put('P', 10, stem, top, cut(3.5F, 9.5F, 6.5F, 12.5F, 0), cut(6.5F, 0, 10, 12.5F, TR | BR));
        put('Q', 10, roundLeft, cut(6.5F, 0, 10, 20, TR), top, bottom, shape(6, 20, 10, 20, 10, 22.5F, 8.5F, 22.5F));
        put('R', 10, stem, top, middle, bowl, cut(6.5F, 10, 10, 20, TR));
        put('S', 10, cut(0, 0, 3.5F, 11.5F, TL | BL), cut(6.5F, 8.5F, 10, 20, TR | BR), top, middle, bottom,
                cut(6.5F, 0, 10, 6, TR), cut(0, 14, 3.5F, 20, BL));
        put('T', 10, cut(0, 0, 10, 3, 0), cut(3.25F, 3, 6.75F, 20, 0));
        put('U', 10, cut(0, 0, 3.5F, 20, BL), cut(6.5F, 0, 10, 20, BR), bottom);
        put('V', 10, shape(0, 0, 3.6F, 0, 6.8F, 20, 3.2F, 20), shape(6.4F, 0, 10, 0, 6.8F, 20, 3.2F, 20));
        put('W', 13, stem, cut(9.5F, 0, 13, 20, 0),
                shape(3.5F, 13, 6.5F, 6, 6.5F, 13, 3.5F, 20), shape(9.5F, 13, 6.5F, 6, 6.5F, 13, 9.5F, 20));
        put('X', 10, shape(0, 0, 3.6F, 0, 10, 20, 6.4F, 20), shape(6.4F, 0, 10, 0, 3.6F, 20, 0, 20));
        put('Y', 10, shape(0, 0, 3.6F, 0, 6.75F, 11, 3.25F, 11), shape(6.4F, 0, 10, 0, 6.75F, 11, 3.25F, 11),
                cut(3.25F, 11, 6.75F, 20, 0));
        put('Z', 10, cut(0, 0, 10, 3, 0), shape(6.2F, 3, 10, 3, 3.8F, 17, 0, 17), cut(0, 17, 10, 20, 0));
        put('-', 5, cut(0, 8.5F, 5, 11.5F, 0));
    }

    private static void put(char letter, float wide, float[]... parts) { GLYPHS.put(letter, new Glyph(wide, parts)); }

    /** Rectangle with the chosen corners cut off at an angle. */
    private static float[] cut(float x0, float y0, float x1, float y1, int corners) {
        FloatArrayList points = new FloatArrayList();
        corner(points, (corners & TL) != 0, x0 + CUT, y0, x0, y0 + CUT, x0, y0);
        corner(points, (corners & BL) != 0, x0, y1 - CUT, x0 + CUT, y1, x0, y1);
        corner(points, (corners & BR) != 0, x1 - CUT, y1, x1, y1 - CUT, x1, y1);
        corner(points, (corners & TR) != 0, x1, y0 + CUT, x1 - CUT, y0, x1, y0);
        return points.toFloatArray();
    }

    private static void corner(FloatArrayList points, boolean cut, float ax, float ay, float bx, float by, float x, float y) {
        if (cut) {
            points.add(ax);
            points.add(ay);
            points.add(bx);
            points.add(by);
        } else {
            points.add(x);
            points.add(y);
        }
    }

    /** Convex outline in the winding the interface draws. The opposite order would be culled. */
    private static float[] shape(float... points) {
        int count = points.length / 2;
        float area = 0;
        for (int i = 0; i < count; i++) {
            int next = (i + 1) % count;
            area += points[i * 2] * points[next * 2 + 1] - points[next * 2] * points[i * 2 + 1];
        }
        if (area <= 0) return points;
        float[] turned = new float[points.length];
        for (int i = 0; i < count; i++) {
            turned[i * 2] = points[(count - 1 - i) * 2];
            turned[i * 2 + 1] = points[(count - 1 - i) * 2 + 1];
        }
        return turned;
    }

    // ---- Text ----

    /** Capitals in the player's language, or null when a character has no letter shape here. */
    private static String capitals(Component text) {
        Locale language = Locale.forLanguageTag(Minecraft.getInstance().getLanguageManager().getSelected().replace('_', '-'));
        String upper = text.getString().toUpperCase(language);
        for (int i = 0; i < upper.length(); i++)
            if (upper.charAt(i) != ' ' && !GLYPHS.containsKey(upper.charAt(i))) return null;
        return upper;
    }

    private static Component bold(Component text) { return text.copy().withStyle(ChatFormatting.BOLD); }

    private static float pixels() { return (float) Minecraft.getInstance().getWindow().getGuiScale(); }

    private static float wide(String capitals) {
        float total = -GAP;
        for (int i = 0; i < capitals.length(); i++) total += advance(capitals.charAt(i));
        return Math.max(1, total);
    }

    private static float advance(char letter) { return letter == ' ' ? SPACE : GLYPHS.get(letter).wide + GAP; }

    /** Largest height up to the wanted one at which the whole text fits the room. Text is never cut off. */
    static float fit(Font font, Component text, float height, float room) {
        float space = Math.max(1, room);
        String capitals = capitals(text);
        if (capitals != null) return Math.min(height, TALL * space / wide(capitals));
        float scale = Math.min(height / LINE, space / Math.max(1, font.width(bold(text))));
        // Whole screen pixels keep the strokes of the game's font even.
        float even = Mth.floor(scale * pixels()) / pixels();
        return LINE * (even > 0 ? even : scale);
    }

    /** Draws at a height taken from fit, with the top of the capitals at y. Returns the right edge. */
    static float draw(GuiGraphics g, Font font, Component text, float x, float y, float height, int color, boolean shadow) {
        String capitals = capitals(text);
        if (capitals == null) {
            float scale = height / LINE;
            g.pose().pushPose();
            g.pose().translate(x, y, 0);
            g.pose().scale(scale, scale, 1);
            g.drawString(font, bold(text), 0, 0, color, shadow);
            g.pose().popPose();
            return x + font.width(bold(text)) * scale;
        }
        float unit = height / TALL;
        VertexConsumer out = g.bufferSource().getBuffer(RenderType.gui());
        Matrix4f pose = g.pose().last().pose();
        if (shadow) {
            float drop = Math.max(1 / pixels(), height / 22);
            letters(capitals, x + drop, y + drop, unit, part -> emit(out, pose, part, INK));
        }
        letters(capitals, x, y, unit, part -> emit(out, pose, part, color));
        g.flush();
        return x + wide(capitals) * unit;
    }

    /** Every letter starts on a whole screen pixel and rounds from there, so equal strokes stay equally wide. */
    private static void letters(String capitals, float x, float y, float unit, Consumer<float[]> out) {
        float pixels = pixels();
        float top = Math.round(y * pixels) / pixels;
        float at = x;
        for (int i = 0; i < capitals.length(); i++) {
            char letter = capitals.charAt(i);
            if (letter != ' ') {
                float left = Math.round(at * pixels) / pixels;
                for (float[] part : GLYPHS.get(letter).parts) {
                    float[] placed = new float[part.length];
                    for (int p = 0; p < part.length; p += 2) {
                        placed[p] = left + Math.round(part[p] * unit * pixels) / pixels;
                        placed[p + 1] = top + Math.round(part[p + 1] * unit * pixels) / pixels;
                    }
                    out.accept(placed);
                }
            }
            at += advance(letter) * unit;
        }
    }

    // ---- Wordmark ----

    /**
     * The name on two lines of equal width, broken by one crack that runs through both. The halves have slipped apart
     * along it, with a blue and a red edge meeting in the middle for the two sides.
     */
    static void wordmark(GuiGraphics g, float x, float y, float unit) {
        float fromX = x, fromY = y + 33 * unit;
        float toX = x + MARK_WIDE * unit, toY = y + 10 * unit;
        float length = Mth.sqrt((toX - fromX) * (toX - fromX) + (toY - fromY) * (toY - fromY));
        float alongX = (toX - fromX) / length, alongY = (toY - fromY) / length;
        // Points up and away from the crack.
        float upX = alongY, upY = -alongX;
        float half = 0.9F * unit;
        float slip = 0.7F * unit;

        VertexConsumer out = g.bufferSource().getBuffer(RenderType.gui());
        Matrix4f pose = g.pose().last().pose();
        Consumer<float[]> split = part -> {
            emit(out, pose, move(clip(part, fromX, fromY, upX, upY, half), alongX * slip, alongY * slip), BattleTheme.TEXT);
            emit(out, pose, move(clip(part, fromX, fromY, -upX, -upY, half), -alongX * slip, -alongY * slip), BattleTheme.TEXT);
        };
        letters("BROKEN", x, y, unit, split);
        letters("ACCORD", x, y + 23 * unit, unit, split);

        float over = 3 * unit;
        float middle = length / 2;
        float thin = 0.35F * unit;
        emit(out, pose, strip(fromX, fromY, alongX, alongY, -over, middle - 0.6F * unit, thin), BattleTheme.BLUE);
        emit(out, pose, strip(fromX, fromY, alongX, alongY, middle + 0.6F * unit, length + over, thin), BattleTheme.RED);
        g.flush();
    }

    /** Keeps the part of a convex outline at least this far along the given direction from a point. */
    private static float[] clip(float[] points, float x, float y, float wayX, float wayY, float least) {
        FloatArrayList kept = new FloatArrayList();
        int count = points.length / 2;
        for (int i = 0; i < count; i++) {
            int next = (i + 1) % count;
            float ax = points[i * 2], ay = points[i * 2 + 1];
            float bx = points[next * 2], by = points[next * 2 + 1];
            float a = (ax - x) * wayX + (ay - y) * wayY - least;
            float b = (bx - x) * wayX + (by - y) * wayY - least;
            if (a >= 0) {
                kept.add(ax);
                kept.add(ay);
            }
            if (a >= 0 != b >= 0) {
                kept.add(Mth.lerp(a / (a - b), ax, bx));
                kept.add(Mth.lerp(a / (a - b), ay, by));
            }
        }
        return kept.toFloatArray();
    }

    private static float[] move(float[] points, float x, float y) {
        for (int i = 0; i < points.length; i += 2) {
            points[i] += x;
            points[i + 1] += y;
        }
        return points;
    }

    private static float[] strip(float x, float y, float alongX, float alongY, float from, float to, float half) {
        float sideX = -alongY * half, sideY = alongX * half;
        return shape(x + alongX * from - sideX, y + alongY * from - sideY, x + alongX * to - sideX, y + alongY * to - sideY,
                x + alongX * to + sideX, y + alongY * to + sideY, x + alongX * from + sideX, y + alongY * from + sideY);
    }

    // ---- Shapes ----

    /** Two arrowheads pointing right, the sign for the page's main action. As wide as they are tall. */
    static void chevrons(GuiGraphics g, float x, float y, float size, int color) {
        VertexConsumer out = g.bufferSource().getBuffer(RenderType.gui());
        Matrix4f pose = g.pose().last().pose();
        float half = size / 2;
        float thick = size * 0.24F;
        for (int i = 0; i < 2; i++) {
            float at = x + i * size * 0.42F;
            emit(out, pose, shape(at, y, at + thick, y, at + thick + half * 0.7F, y + half, at + half * 0.7F, y + half), color);
            emit(out, pose, shape(at + half * 0.7F, y + half, at + thick + half * 0.7F, y + half, at + thick, y + size, at, y + size), color);
        }
        g.flush();
    }

    /** Smooth change of color from left to right. The game only offers top to bottom. */
    static void fade(GuiGraphics g, float left, float top, float right, float bottom, int from, int to) {
        VertexConsumer out = g.bufferSource().getBuffer(RenderType.gui());
        Matrix4f pose = g.pose().last().pose();
        out.addVertex(pose, left, top, 0).setColor(from);
        out.addVertex(pose, left, bottom, 0).setColor(from);
        out.addVertex(pose, right, bottom, 0).setColor(to);
        out.addVertex(pose, right, top, 0).setColor(to);
        g.flush();
    }

    /** Fills a convex outline with four-cornered pieces, repeating the last corner where one is left over. */
    private static void emit(VertexConsumer out, Matrix4f pose, float[] points, int color) {
        int count = points.length / 2;
        for (int i = 1; i + 1 < count; i += 2) {
            corner(out, pose, points, 0, color);
            corner(out, pose, points, i, color);
            corner(out, pose, points, i + 1, color);
            corner(out, pose, points, Math.min(i + 2, count - 1), color);
        }
    }

    private static void corner(VertexConsumer out, Matrix4f pose, float[] points, int at, int color) {
        out.addVertex(pose, points[at * 2], points[at * 2 + 1], 0).setColor(color);
    }
}
