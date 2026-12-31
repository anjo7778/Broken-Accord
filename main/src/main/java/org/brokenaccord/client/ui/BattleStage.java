package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

/**
 * A perspective view inside one rectangle of the screen, for models that need real depth.
 * The camera sits at the origin and looks along negative Z. Closing it puts back every piece of render
 * state it changed, so ordinary interface drawing continues as if nothing happened.
 */
final class BattleStage implements AutoCloseable {
    private final GuiGraphics graphics;
    private final Matrix4f oldProjection;
    private final VertexSorting oldSorting;
    private final float oldFogStart;
    private final float oldFogEnd;
    private final float[] oldFogColor;
    private final FogShape oldFogShape;
    private final int oldTexture;
    private final int oldLightmap;
    private final boolean oldDepth;
    private final boolean oldBlend;
    private final boolean oldCull;

    private BattleStage(GuiGraphics g, int left, int top, int right, int bottom, float fov, float near, float far) {
        graphics = g;
        g.flush();
        oldProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        oldSorting = RenderSystem.getVertexSorting();
        oldFogStart = RenderSystem.getShaderFogStart();
        oldFogEnd = RenderSystem.getShaderFogEnd();
        oldFogColor = RenderSystem.getShaderFogColor().clone();
        oldFogShape = RenderSystem.getShaderFogShape();
        oldTexture = RenderSystem.getShaderTexture(0);
        oldLightmap = RenderSystem.getShaderTexture(2);
        oldDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        oldBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        oldCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);

        var window = Minecraft.getInstance().getWindow();
        double scale = window.getGuiScale();
        RenderSystem.enableScissor((int) Math.round(left * scale), (int) Math.round(window.getHeight() - bottom * scale),
                Math.max(1, (int) Math.round((right - left) * scale)), Math.max(1, (int) Math.round((bottom - top) * scale)));
        clearDepth();

        // The usual perspective, moved and shrunk into the rectangle. The viewport itself never changes.
        float width = (float) (window.getWidth() / scale);
        float height = (float) (window.getHeight() / scale);
        Matrix4f projection = new Matrix4f()
                .translation((left + right) / width - 1, 1 - (top + bottom) / height, 0)
                .scale((right - left) / width, (bottom - top) / height, 1)
                .perspective(fov, (right - left) / (float) Math.max(1, bottom - top), near, far);
        RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);
        var view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.identity();
        RenderSystem.applyModelViewMatrix();
        clearFog();
        opaque();
    }

    static BattleStage open(GuiGraphics g, int left, int top, int right, int bottom, float fov, float near, float far) {
        return new BattleStage(g, left, top, right, bottom, fov, near, far);
    }

    private static void clearDepth() {
        RenderSystem.depthMask(true);
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
    }

    /** Solid geometry: depth on, blending off, both sides of a face visible. */
    void opaque() {
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        RenderSystem.setShaderColor(1, 1, 1, 1);
    }

    /** Smoke, mist and shadows: tested against the scene without hiding each other. */
    void translucent() {
        opaque();
        RenderSystem.depthMask(false);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
    }

    void fog(float start, float end, int color) {
        RenderSystem.setShaderFogStart(start);
        RenderSystem.setShaderFogEnd(end);
        RenderSystem.setShaderFogColor((color >> 16 & 255) / 255F, (color >> 8 & 255) / 255F, (color & 255) / 255F, 1);
        RenderSystem.setShaderFogShape(FogShape.SPHERE);
    }

    void clearFog() {
        RenderSystem.setShaderFogStart(Float.MAX_VALUE);
        RenderSystem.setShaderFogEnd(Float.MAX_VALUE);
        RenderSystem.setShaderFogColor(0, 0, 0, 0);
    }

    /** Colored geometry built this frame. Null means nothing was added. */
    void draw(MeshData mesh, Matrix4f model) {
        if (mesh == null) return;
        var view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.mul(model);
        RenderSystem.applyModelViewMatrix();
        try {
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            BufferUploader.drawWithShader(mesh);
        } finally {
            view.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    /** Geometry already stored on the graphics card. */
    void draw(VertexBuffer mesh, Matrix4f model, ShaderInstance shader) {
        if (mesh == null || shader == null) return;
        mesh.bind();
        mesh.drawWithShader(model, RenderSystem.getProjectionMatrix(), shader);
        VertexBuffer.unbind();
    }

    /** Camera distance that keeps a box of these half sizes inside the view at this rotation. */
    static float distance(Vector3f half, float yaw, float pitch, float fov, float aspect) {
        float up = (float) Math.tan(fov / 2) * 0.92F;
        float across = up * aspect;
        Matrix4f turn = new Matrix4f().rotateX(pitch).rotateY(yaw);
        Vector3f corner = new Vector3f();
        float need = 0;
        for (int i = 0; i < 8; i++) {
            corner.set((i & 1) == 0 ? -half.x : half.x, (i & 2) == 0 ? -half.y : half.y, (i & 4) == 0 ? -half.z : half.z);
            turn.transformPosition(corner);
            need = Math.max(need, Math.max(Math.abs(corner.x) / across, Math.abs(corner.y) / up) + corner.z);
        }
        return need;
    }

    @Override public void close() {
        // Item models may still be waiting in the shared buffers and need this view's matrices.
        Minecraft.getInstance().renderBuffers().bufferSource().endBatch();
        clearDepth();
        RenderSystem.disableScissor();
        RenderSystem.getModelViewStack().popMatrix();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setProjectionMatrix(oldProjection, oldSorting);
        RenderSystem.setShaderFogStart(oldFogStart);
        RenderSystem.setShaderFogEnd(oldFogEnd);
        RenderSystem.setShaderFogColor(oldFogColor[0], oldFogColor[1], oldFogColor[2], oldFogColor[3]);
        RenderSystem.setShaderFogShape(oldFogShape);
        RenderSystem.setShaderTexture(0, oldTexture);
        RenderSystem.setShaderTexture(2, oldLightmap);
        RenderSystem.setShaderColor(1, 1, 1, 1);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.defaultBlendFunc();
        if (oldDepth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
        if (oldBlend) RenderSystem.enableBlend(); else RenderSystem.disableBlend();
        if (oldCull) RenderSystem.enableCull(); else RenderSystem.disableCull();
        // Minecraft draws every interface under this lighting.
        Lighting.setupFor3DItems();
        graphics.flush();
    }
}
