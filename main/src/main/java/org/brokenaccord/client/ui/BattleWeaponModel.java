package org.brokenaccord.client.ui;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

/**
 * Draws a real item through Minecraft's item renderer, which hands modded weapons to their own renderer.
 * Models differ in size, origin and direction, so each one is measured off screen before it is framed.
 */
final class BattleWeaponModel {
    private BattleWeaponModel() {}

    static final float VIEW = (float) Math.toRadians(28);
    static final float REST_YAW = -0.32F;
    static final float REST_PITCH = 0.14F;

    /**
     * Moves the model's middle to the origin, long side on X and muzzle toward positive X. Half sizes in blocks.
     * Grip is the foot of the pistol grip measured from that middle, or null for a bow or an unclear shape.
     */
    record Fit(Matrix4f center, Vector3f half, Vector2f grip) {}

    private static final int PIXELS = 384;
    /** Half the width of the measuring view, in blocks. */
    private static final float REACH = 3;
    private static final int TRIES = 6;
    private static final long RETRY_MILLIS = 700;

    private static final class Entry {
        final ItemStack stack;
        Fit fit;
        int tries;
        long next;

        Entry(ItemStack stack) { this.stack = stack; }
    }

    private static final List<Entry> CACHE = new ArrayList<>();
    private static Object resources;

    static boolean bow(ItemStack stack) { return stack.getItem() instanceof BowItem; }

    /** Null until the model has drawn something. Models may still be loading, so a few later attempts are made. */
    static Fit fit(GuiGraphics g, ItemStack stack) {
        if (stack.isEmpty()) return null;
        Object current = Minecraft.getInstance().getModelManager().getMissingModel();
        if (current != resources) {
            resources = current;
            CACHE.clear();
        }
        Entry entry = null;
        for (Entry known : CACHE) if (ItemStack.isSameItemSameComponents(known.stack, stack)) entry = known;
        if (entry == null) {
            if (CACHE.size() >= 8) CACHE.removeFirst();
            entry = new Entry(stack.copy());
            CACHE.add(entry);
        }
        long now = Util.getMillis();
        if (entry.fit == null && entry.tries < TRIES && now >= entry.next) {
            entry.tries++;
            entry.next = now + RETRY_MILLIS;
            g.flush();
            try {
                entry.fit = measure(entry.stack);
            } catch (RuntimeException | LinkageError error) {
                entry.tries = TRIES;
                LogUtils.getLogger().warn("Could not display {}", entry.stack, error);
            }
            if (entry.fit == null && entry.tries >= TRIES) BattlePreview.changed();
        }
        return entry.fit;
    }

    /** Lets go of every measured item, for example when the world closes. */
    static void forget() { CACHE.clear(); }

    /** True once every attempt has failed, so the page can say so instead of waiting. */
    static boolean unavailable(ItemStack stack) {
        // Reloaded resources deserve new attempts, even while the page has hidden the model.
        if (Minecraft.getInstance().getModelManager().getMissingModel() != resources) return false;
        for (Entry entry : CACHE)
            if (ItemStack.isSameItemSameComponents(entry.stack, stack)) return entry.fit == null && entry.tries >= TRIES;
        return false;
    }

    /** Draws the measured weapon in the open stage. The matrix places a weapon centered on the origin. */
    static void draw(ItemStack stack, Fit fit, Matrix4f place) {
        RenderSystem.setShaderLights(new Vector3f(-0.45F, 0.75F, 0.65F).normalize(), new Vector3f(0.75F, 0.15F, 0.55F).normalize());
        submit(stack, new Matrix4f(place).mul(fit.center));
        Lighting.setupFor3DItems();
    }

    /** Frames the whole weapon in a rectangle. Returns false when there is no model to show. */
    static boolean draw(GuiGraphics g, ItemStack stack, int left, int top, int right, int bottom, float yaw, float pitch) {
        if (right - left < 4 || bottom - top < 4) return false;
        Fit fit = fit(g, stack);
        if (fit == null) return false;
        float size = 1 / Math.max(0.01F, Math.max(fit.half.x, fit.half.y));
        // A bow runs corner to corner in its picture. Laid flat, its length is the diagonal.
        boolean bow = bow(stack);
        Vector3f half = bow ? new Vector3f(1.42F, 0.8F, fit.half.z * size) : new Vector3f(fit.half).mul(size);
        float aspect = (right - left) / (float) (bottom - top);
        // Never closer than the resting view, so turning the muzzle forward does not zoom in.
        float distance = Math.max(BattleStage.distance(half, yaw, pitch, VIEW, aspect),
                BattleStage.distance(half, REST_YAW, REST_PITCH, VIEW, aspect));
        try (BattleStage stage = BattleStage.open(g, left, top, right, bottom, VIEW, 0.05F, 100)) {
            Matrix4f place = new Matrix4f().translation(0, 0, -distance).rotateX(pitch).rotateY(yaw).scale(size);
            if (bow) place.rotateZ((float) -Math.PI / 4);
            draw(stack, fit, place);
        }
        return true;
    }

    private static void submit(ItemStack stack, Matrix4f matrix) {
        Minecraft mc = Minecraft.getInstance();
        var buffers = mc.renderBuffers().bufferSource();
        PoseStack pose = new PoseStack();
        pose.last().pose().mul(matrix);
        pose.last().normal().mul(matrix.normalize3x3(new Matrix3f()));
        try {
            // Modded guns draw a flat icon for the inventory view, so ask for a placed item instead.
            mc.getItemRenderer().renderStatic(stack, bow(stack) ? ItemDisplayContext.GROUND : ItemDisplayContext.FIXED,
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, pose, buffers, mc.level, 0);
        } finally {
            buffers.endBatch();
        }
    }

    // ---- Measuring ----

    /** Size of one measured pixel, in blocks. */
    private static final float UNIT = 2 * REACH / PIXELS;

    /** Filled area of one straight view, in blocks. The heights describe each end, the floor each column's underside. */
    private record Outline(float left, float right, float low, float high, float startHeight, float endHeight, float[] floor) {}

    /** Distance of a measured column from the weapon's middle, positive toward the muzzle. */
    private static float along(int column, Vector3f middle, boolean flipped) {
        return ((column + 0.5F) * UNIT - REACH - middle.x) * (flipped ? -1 : 1);
    }

    /**
     * Foot of the pistol grip: the first part that hangs down behind the magazine. A fixed stretch cannot find it,
     * because a rifle without a stock has its grip near the rear end and its magazine where other grips are.
     * The search starts at the magazine's foot, passes the trigger guard and ends before any stock.
     */
    private static Vector2f grip(Outline side, Vector3f middle, Vector3f half, boolean flipped) {
        float[] floor = side.floor;
        int magazine = -1;
        for (int x = 0; x < PIXELS; x++) {
            float at = along(x, middle, flipped);
            if (Float.isNaN(floor[x]) || at < -0.4F * half.x || at > 0.15F * half.x) continue;
            if (magazine < 0 || floor[x] < floor[magazine]) magazine = x;
        }
        if (magazine < 0) return null;

        int rearward = flipped ? 1 : -1;
        float guard = floor[magazine];
        int first = -1, last = -1, foot = -1;
        for (int x = magazine; x >= 0 && x < PIXELS; x += rearward) {
            float level = floor[x];
            if (Float.isNaN(level)) continue;
            if (foot < 0) {
                guard = Math.max(guard, level);
                // The underside must drop again, and well below the middle. A trigger guard alone does not.
                if (level > guard - 0.15F * half.y || level > middle.y - 0.4F * half.y) continue;
                first = x;
                foot = x;
            } else if (level > floor[foot] + 0.3F * half.y) {
                break;
            } else if (level < floor[foot]) {
                foot = x;
            }
            last = x;
        }
        if (foot < 0) return null;

        float total = 0;
        int columns = 0;
        for (int x = Math.min(first, last); x <= Math.max(first, last); x++)
            if (floor[x] <= floor[foot] + 0.12F * half.y) {
                total += along(x, middle, flipped);
                columns++;
            }
        return new Vector2f(total / columns, floor[foot] - middle.y);
    }

    private static Fit measure(ItemStack stack) {
        TextureTarget target = new TextureTarget(PIXELS, PIXELS, true, Minecraft.ON_OSX);
        Matrix4f oldProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting oldSorting = RenderSystem.getVertexSorting();
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();
        float[] fogColor = RenderSystem.getShaderFogColor().clone();
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        var view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        try {
            view.identity();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(-REACH, REACH, -REACH, REACH, -12, 12),
                    VertexSorting.ORTHOGRAPHIC_Z);
            RenderSystem.setShaderFogStart(Float.MAX_VALUE);
            RenderSystem.setShaderFogEnd(Float.MAX_VALUE);
            RenderSystem.setShaderFogColor(0, 0, 0, 0);
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);

            // From above: image right is X, image up is negative Z.
            Outline above = outline(target, stack, new Matrix4f().rotateX((float) Math.PI / 2));
            if (above == null) return null;
            float middleX = (above.left + above.right) / 2;
            float middleZ = -(above.low + above.high) / 2;
            boolean lengthwise = above.high - above.low > above.right - above.left;
            Matrix4f turn = new Matrix4f();
            if (lengthwise) turn.rotateY((float) Math.PI / 2);
            float thick = lengthwise ? above.right - above.left : above.high - above.low;

            Outline side = outline(target, stack, turn);
            if (side == null) return null;
            Vector3f half = new Vector3f((side.right - side.left) / 2, (side.high - side.low) / 2, Math.max(0.01F, thick / 2));
            // Turning by a quarter sends X to negative Z.
            Vector3f middle = new Vector3f((side.left + side.right) / 2, (side.low + side.high) / 2, lengthwise ? -middleX : middleZ);
            Matrix4f center = new Matrix4f();
            // A barrel is slimmer than a stock, so the slimmer end is the muzzle.
            boolean flipped = !bow(stack) && side.startHeight < side.endHeight;
            if (flipped) center.rotateY((float) Math.PI);
            center.translate(-middle.x, -middle.y, -middle.z).mul(turn);
            return new Fit(center, half, bow(stack) ? null : grip(side, middle, half, flipped));
        } finally {
            view.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(oldProjection, oldSorting);
            RenderSystem.setShaderFogStart(fogStart);
            RenderSystem.setShaderFogEnd(fogEnd);
            RenderSystem.setShaderFogColor(fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
            target.destroyBuffers();
            Minecraft.getInstance().getMainRenderTarget().bindWrite(true);
            if (depth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
            if (blend) RenderSystem.enableBlend(); else RenderSystem.disableBlend();
            Lighting.setupFor3DItems();
        }
    }

    private static Outline outline(TextureTarget target, ItemStack stack, Matrix4f turn) {
        target.setClearColor(0, 0, 0, 0);
        target.clear(Minecraft.ON_OSX);
        target.bindWrite(true);
        submit(stack, turn);
        try (NativeImage image = new NativeImage(PIXELS, PIXELS, false)) {
            RenderSystem.bindTexture(target.getColorTextureId());
            image.downloadTexture(0, false);
            int left = PIXELS, right = -1, low = PIXELS, high = -1;
            int[] tall = new int[PIXELS];
            float[] floor = new float[PIXELS];
            Arrays.fill(floor, Float.NaN);
            for (int x = 0; x < PIXELS; x++) {
                int first = -1, last = -1;
                // Row zero is the bottom of the view.
                for (int y = 0; y < PIXELS; y++) {
                    if (image.getPixelRGBA(x, y) >>> 24 < 16) continue;
                    if (first < 0) first = y;
                    last = y;
                }
                if (first < 0) continue;
                tall[x] = last - first + 1;
                floor[x] = first * UNIT - REACH;
                left = Math.min(left, x);
                right = Math.max(right, x);
                low = Math.min(low, first);
                high = Math.max(high, last);
            }
            if (right < 0) return null;
            int end = Math.max(1, (right - left + 1) / 6);
            float start = 0, finish = 0;
            for (int i = 0; i < end; i++) {
                start += tall[left + i];
                finish += tall[right - i];
            }
            return new Outline(left * UNIT - REACH, (right + 1) * UNIT - REACH, low * UNIT - REACH, (high + 1) * UNIT - REACH,
                    start / end, finish / end, floor);
        }
    }
}
