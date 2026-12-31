package org.brokenaccord.client.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.brokenaccord.BattleMenu.Role;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Real-time view of the checkpoint diorama at dusk. The meshes are baked once per resource reload and live on the
 * graphics card. Only the camera drift, clouds, smoke and embers move, and reduced motion holds all of them still.
 */
final class BattleScene {
    private BattleScene() {}

    /** The camera looks left of the road, which leaves the right side of the frame to the road and the soldiers. */
    private static final float TURN = 0.2F;
    private static final float TILT = 0.02F;
    private static final float VIEW = (float) Math.toRadians(42);
    private static final int HAZE = 0xC3A68C;
    private static final int HORIZON = 0xD2B08E;
    private static final int MIDDLE = 0x8C8F97;
    private static final int ZENITH = 0x34465A;

    private static final BattleModel.Rig DUSK = new BattleModel.Rig(new Vector3f(0.46F, 0.49F, 0.56F), List.of(
            new BattleModel.Lamp(new Vector3f(-0.78F, 0.46F, 0.34F), new Vector3f(1.0F, 0.76F, 0.52F)),
            new BattleModel.Lamp(new Vector3f(0.8F, 0.35F, -0.6F), new Vector3f(0.30F, 0.36F, 0.44F))));

    /** Warm light from the left, a weak front light and a cold edge from behind on the right, so close soldiers stand out. */
    private static final BattleModel.Rig PORTRAIT = new BattleModel.Rig(new Vector3f(0.28F, 0.31F, 0.37F), List.of(
            new BattleModel.Lamp(new Vector3f(-0.72F, 0.42F, 0.30F), new Vector3f(0.94F, 0.68F, 0.43F)),
            new BattleModel.Lamp(new Vector3f(0.10F, 0.20F, 1.0F), new Vector3f(0.21F, 0.21F, 0.23F)),
            new BattleModel.Lamp(new Vector3f(0.85F, 0.30F, -0.35F), new Vector3f(0.34F, 0.46F, 0.62F))));

    /** Line is the squad other pages show. Home is a portrait. Poster shows both sides at the gate. */
    private enum Shot { LINE, HOME, POSTER }

    /**
     * View angle, upward tilt and how far the eye drops. The world is baked for one eye position with hidden faces left
     * out, so new views may zoom and lower the eye slightly but must never raise it or turn it.
     */
    private record Camera(float view, float tilt, float drop) {}

    private record Figure(VertexBuffer mesh, Matrix4f place) {}

    /** Soldiers are added per shot on first use. */
    private record Baked(VertexBuffer sky, VertexBuffer clouds, VertexBuffer world, Map<Shot, List<Figure>> casts) {
        void close() {
            sky.close();
            clouds.close();
            world.close();
            for (List<Figure> cast : casts.values()) for (Figure figure : cast) figure.mesh.close();
        }
    }

    /** Changes on every resource reload, which also moves the block textures the mesh points at. */
    private static Object resources;
    private static Baked baked;
    private static DynamicTexture daylight;

    /** Squad adds the soldiers on the road. Kit pages leave them out, because they show their own. */
    static void render(GuiGraphics g, int width, int height, boolean squad) {
        render(g, 0, 0, width, height, new Camera(VIEW, TILT, 0), squad ? Shot.LINE : null);
    }

    /** Home. A longer lens from a lower eye brings one soldier close on the right and enlarges the church in the distance. */
    static void home(GuiGraphics g, int width, int height) {
        render(g, 0, 0, width, height, new Camera(lens(0.268F, width, height), 0.06F, 0.5F), Shot.HOME);
    }

    /** Play. Both sides at the gate, framed for a wide strip. A taller strip shows more of them, never less. */
    static void poster(GuiGraphics g, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        float up = Math.max(0.2F, 0.714F * height / Math.max(1, width));
        render(g, left, top, right, bottom, new Camera(lens(up, width, height), 0.03F, 0.5F), Shot.POSTER);
    }

    /** Vertical view angle for this half height at distance one. Very wide windows narrow it to what was baked. */
    private static float lens(float up, int width, int height) {
        return 2 * (float) Math.atan(Math.min(up, 1.05F * Math.max(1, height) / Math.max(1, width)));
    }

    private static void render(GuiGraphics g, int left, int top, int right, int bottom, Camera camera, Shot shot) {
        if (right <= left || bottom <= top) return;
        // Also the whole backdrop if the scene could not be built.
        g.fillGradient(left, top, right, bottom, 0xFF000000 | ZENITH, 0xFF000000 | HAZE);
        Baked scene = scene();
        if (scene == null) return;
        List<Figure> cast = shot == null ? List.of() : scene.casts.computeIfAbsent(shot, BattleScene::cast);
        boolean close = shot == Shot.HOME || shot == Shot.POSTER;
        float time = BattleOptions.reducedMotion ? 0 : (Util.getMillis() % 3_600_000L) / 1000F;
        float driftX = 0.10F * Mth.sin(time * 0.17F);
        float driftY = 0.035F * Mth.sin(time * 0.23F + 1) - 0.035F * Mth.sin(1);
        Matrix4f turn = new Matrix4f().rotateX(-camera.tilt).rotateY(-TURN - 0.006F * Mth.sin(time * 0.11F));
        Matrix4f view = new Matrix4f(turn).translate(-driftX, camera.drop - driftY, 0);

        try (BattleStage stage = BattleStage.open(g, left, top, right, bottom, camera.view, 0.1F, 700)) {
            stage.translucent();
            stage.draw(scene.sky, turn, GameRenderer.getPositionColorShader());

            Minecraft mc = Minecraft.getInstance();
            mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).setFilter(false, true);
            RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_BLOCKS);
            // The world's own light map would tint the scene by its time of day.
            RenderSystem.setShaderTexture(2, daylight.getId());

            stage.opaque();
            stage.fog(70, 330, HORIZON);
            stage.draw(scene.clouds, new Matrix4f(view).translate(16 * Mth.sin(time * 0.012F), 0, 0),
                    GameRenderer.getParticleShader());
            stage.fog(16, 124, HAZE);
            stage.draw(scene.world, view, GameRenderer.getParticleShader());
            stage.clearFog();
            for (Figure figure : cast)
                stage.draw(figure.mesh, new Matrix4f(view).mul(figure.place), GameRenderer.getPositionColorShader());

            stage.translucent();
            stage.draw(air(time, close), view);
        }
    }

    private static Baked scene() {
        Object current = Minecraft.getInstance().getModelManager().getMissingModel();
        if (current == resources) return baked;
        resources = current;
        if (baked != null) baked.close();
        baked = null;
        try {
            if (daylight == null) {
                daylight = new DynamicTexture(16, 16, false);
                for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) daylight.getPixels().setPixelRGBA(x, y, 0xFFFFFFFF);
                daylight.upload();
            }
            baked = new Baked(store(DefaultVertexFormat.POSITION_COLOR, BattleScene::sky),
                    store(DefaultVertexFormat.PARTICLE, BattleScene::clouds),
                    store(DefaultVertexFormat.PARTICLE, out -> BattleDiorama.bake(out, TURN)), new EnumMap<>(Shot.class));
        } catch (RuntimeException error) {
            LogUtils.getLogger().warn("Could not build the menu scene. A plain backdrop is used until resources reload", error);
        }
        return baked;
    }

    private static VertexBuffer store(VertexFormat format, Consumer<VertexConsumer> content) {
        try (ByteBufferBuilder bytes = new ByteBufferBuilder(1 << 20)) {
            BufferBuilder builder = new BufferBuilder(bytes, VertexFormat.Mode.QUADS, format);
            content.accept(builder);
            MeshData mesh = builder.buildOrThrow();
            VertexBuffer buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
            buffer.bind();
            buffer.upload(mesh);
            VertexBuffer.unbind();
            return buffer;
        }
    }

    // ---- Figures ----

    /** An empty list leaves the scene without soldiers rather than failing again on every frame. */
    private static List<Figure> cast(Shot shot) {
        List<Figure> cast = new ArrayList<>();
        try {
            switch (shot) {
                case LINE -> {
                    // The leader stands closest. The others hold the barrier line behind.
                    cast.add(figure(0.6F, -5.5F, -0.32F, 0, BattleArt.Pose.RIFLE));
                    cast.add(figure(2.55F, -9.6F, 0.42F, 0.05F, BattleArt.Pose.RIFLE));
                    cast.add(figure(-2.4F, -11.7F, -0.85F, 0.08F, BattleArt.Pose.RIFLE));
                }
                case HOME -> {
                    cast.add(portrait(Role.NATO, 0.24F, 2.5F, -0.45F, 0));
                    cast.add(portrait(Role.NATO, -0.06F, 7.5F, -0.55F, 0.07F));
                    cast.add(portrait(Role.NATO, 0.045F, 12, 0.5F, 0.16F));
                }
                case POSTER -> {
                    cast.add(portrait(Role.NATO, 0.18F, 3.4F, 0.2F, 0));
                    cast.add(portrait(Role.EDC, 0.52F, 4.2F, -0.7F, 0));
                    cast.add(portrait(Role.NATO, 0.02F, 9, 0.5F, 0.10F));
                    cast.add(portrait(Role.EDC, 0.355F, 10, -0.6F, 0.13F));
                }
            }
        } catch (RuntimeException error) {
            LogUtils.getLogger().warn("Could not build the soldiers of the menu scene", error);
        }
        return cast;
    }

    /**
     * Placed relative to the camera's direction, so a shot can be composed directly. Across is the sideways share of the
     * distance, and a yaw of zero faces the camera.
     */
    private static Figure portrait(Role side, float across, float far, float yaw, float haze) {
        BattleModel model = BattleArt.soldier(side, BattleArt.Pose.RIFLE, true);
        Matrix4f place = new Matrix4f().rotateY(TURN).translate(across * far, -BattleDiorama.EYE.y, -far)
                .rotateY(yaw).scale(1.9F / BattleArt.HEIGHT);
        return new Figure(store(DefaultVertexFormat.POSITION_COLOR, out -> model.emit(out, PORTRAIT, TURN + yaw, HAZE, haze)), place);
    }

    private static Figure figure(float x, float z, float yaw, float haze, BattleArt.Pose pose) {
        BattleModel model = BattleArt.soldier(Role.NATO, pose, true);
        Matrix4f place = new Matrix4f().translation(x - BattleDiorama.EYE.x, -BattleDiorama.EYE.y, z - BattleDiorama.EYE.z)
                .rotateY(yaw).scale(1.9F / BattleArt.HEIGHT);
        return new Figure(store(DefaultVertexFormat.POSITION_COLOR, out -> model.emit(out, DUSK, yaw, HAZE, haze)), place);
    }

    // ---- Sky ----

    private static int mix(int from, int to, float amount) {
        float t = Mth.clamp(amount, 0, 1);
        return (int) Mth.lerp(t, from >> 16 & 255, to >> 16 & 255) << 16
                | (int) Mth.lerp(t, from >> 8 & 255, to >> 8 & 255) << 8
                | (int) Mth.lerp(t, from & 255, to & 255);
    }

    /** Warm horizon, cooler overhead, brighter where the sun has just gone down. */
    private static int skyColor(float side, float up) {
        int color = up < 15 ? mix(HORIZON, MIDDLE, BattleDiorama.ease(Mth.clamp(up / 15, 0, 1)))
                : mix(MIDDLE, ZENITH, BattleDiorama.ease(Mth.clamp((up - 15) / 35, 0, 1)));
        float dx = (side + 16) / 34;
        float dy = (up - 2) / 13;
        return mix(color, 0xFFD49A, 0.85F * (float) Math.exp(-(dx * dx + dy * dy)));
    }

    private static void sky(VertexConsumer out) {
        int step = 3;
        for (int side = -84; side < 84; side += step)
            for (int up = -24; up < 72; up += step) {
                dome(out, side, up);
                dome(out, side + step, up);
                dome(out, side + step, up + step);
                dome(out, side, up + step);
            }
        ridge(out, 420, 15, 7, 0.55F, 11);
        ridge(out, 380, 8, 5, 0.30F, 47);
    }

    private static void dome(VertexConsumer out, float side, float up) {
        float a = side * Mth.DEG_TO_RAD;
        float b = up * Mth.DEG_TO_RAD;
        out.addVertex(500 * Mth.sin(a) * Mth.cos(b), 500 * Mth.sin(b), -500 * Mth.cos(a) * Mth.cos(b))
                .setColor(0xFF000000 | skyColor(side, Math.max(0, up)));
    }

    /** Stepped mountain outline that fades into the haze at its foot. */
    private static void ridge(VertexConsumer out, float far, float tall, float rough, float haze, int seed) {
        int columns = 150;
        for (int i = 0; i < columns; i++) {
            float from = (-82 + i * 164F / columns) * Mth.DEG_TO_RAD;
            float to = (-82 + (i + 1) * 164F / columns) * Mth.DEG_TO_RAD;
            float rise = tall * (0.9F + 0.6F * Mth.sin(i * 0.07F + seed) + 0.35F * Mth.sin(i * 0.19F + seed * 2))
                    + rough * BattleModel.noise(i / 2, seed, 0);
            float top = Math.round(Math.max(3, rise) / 3) * 3 * far / 200;
            int peak = 0xFF000000 | mix(0x55606C, HORIZON, haze);
            int foot = 0xFF000000 | mix(0x55606C, HORIZON, 0.85F);
            out.addVertex(far * Mth.sin(from), -20, -far * Mth.cos(from)).setColor(foot);
            out.addVertex(far * Mth.sin(to), -20, -far * Mth.cos(to)).setColor(foot);
            out.addVertex(far * Mth.sin(to), top, -far * Mth.cos(to)).setColor(peak);
            out.addVertex(far * Mth.sin(from), top, -far * Mth.cos(from)).setColor(peak);
        }
    }

    // ---- Clouds ----

    private static final int CLOUD = 9;

    private static boolean cloudy(int column, int row) {
        float broad = BattleModel.noise(Math.floorDiv(column, 4), 71, Math.floorDiv(row, 3));
        return broad > 0.42F && BattleModel.noise(column, 72, row) < broad + 0.12F;
    }

    private static void clouds(VertexConsumer out) {
        TextureAtlasSprite sprite = Minecraft.getInstance().getTextureAtlas(TextureAtlas.LOCATION_BLOCKS)
                .apply(ResourceLocation.withDefaultNamespace("block/white_concrete"));
        float u = (sprite.getU0() + sprite.getU1()) / 2;
        float v = (sprite.getV0() + sprite.getV1()) / 2;
        float low = 58, high = 62;
        for (int row = -34; row < -5; row++) for (int column = -34; column < 30; column++) {
            if (!cloudy(column, row)) continue;
            float x0 = column * CLOUD, x1 = x0 + CLOUD, z0 = row * CLOUD, z1 = z0 + CLOUD;
            // Dusk light catches the near edge while the underside stays gray.
            cloud(out, u, v, 0xA79B9A, x0, low, z0, x1, low, z0, x1, low, z1, x0, low, z1);
            if (!cloudy(column, row + 1)) cloud(out, u, v, 0xE7C7A6, x0, low, z1, x1, low, z1, x1, high, z1, x0, high, z1);
            if (!cloudy(column - 1, row)) cloud(out, u, v, 0xF3CFA2, x0, low, z0, x0, low, z1, x0, high, z1, x0, high, z0);
            if (!cloudy(column + 1, row)) cloud(out, u, v, 0xB9A8A2, x1, low, z0, x1, low, z1, x1, high, z1, x1, high, z0);
        }
    }

    private static void cloud(VertexConsumer out, float u, float v, int color, float... at) {
        for (int i = 0; i < 12; i += 3)
            out.addVertex(at[i], at[i + 1], at[i + 2]).setUv(u, v).setColor(0xFF000000 | color).setUv2(0, 0);
    }

    // ---- Moving air ----

    /** Ground mist, two smoke columns with their fires, and embers. Built each frame from a few hundred squares. */
    private static MeshData air(float time, boolean close) {
        BufferBuilder out = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        mist(out, -74, 9, 0x70);
        smoke(out, 11, 1.8F, -38.2F, 30, 1.1F, time);
        fire(out, 11, 1, -37.8F, 1.3F, time);
        smoke(out, -12.5F, 1.4F, -36.2F, 22, 0.7F, time + 40);
        fire(out, -12.5F, 1, -35.8F, 0.9F, time + 7);
        mist(out, -34, 4.5F, 0x48);
        mist(out, -20, 2.2F, 0x24);
        for (int i = 0; i < 26; i++) {
            float life = Mth.frac(time * (0.035F + 0.03F * BattleModel.noise(i, 1, 81)) + BattleModel.noise(i, 2, 81));
            float x = -5 + 13 * BattleModel.noise(i, 3, 81) + 1.4F * Mth.sin(life * 7 + i) + life * 1.6F;
            float y = 0.2F + life * 5;
            float z = -6 - 16 * BattleModel.noise(i, 4, 81);
            int alpha = (int) (190 * Mth.sin(life * Mth.PI));
            square(out, x, y, z, 0.022F, alpha << 24 | 0xFFB45A);
        }
        // Ash and sparks just in front of the close soldiers.
        if (close) for (int i = 0; i < 14; i++) {
            float life = Mth.frac(time * (0.03F + 0.025F * BattleModel.noise(i, 1, 84)) + BattleModel.noise(i, 2, 84));
            float far = 1.3F + 1.6F * BattleModel.noise(i, 3, 84);
            float across = -0.15F + 0.75F * BattleModel.noise(i, 4, 84) + 0.05F * Mth.sin(life * 5 + i);
            float x = far * (across * Mth.cos(TURN) - Mth.sin(TURN));
            float z = -far * (across * Mth.sin(TURN) + Mth.cos(TURN));
            int alpha = (int) (170 * Mth.sin(life * Mth.PI));
            square(out, x, 0.8F + life * 1.3F, z, 0.003F + 0.003F * BattleModel.noise(i, 5, 84),
                    alpha << 24 | (i % 3 == 0 ? 0xD8D2C8 : 0xFFB45A));
        }
        return out.build();
    }

    private static void mist(VertexConsumer out, float z, float tall, int alpha) {
        float ground = -BattleDiorama.EYE.y;
        int solid = alpha << 24 | HAZE;
        out.addVertex(-130, ground, z).setColor(solid);
        out.addVertex(130, ground, z).setColor(solid);
        out.addVertex(130, ground + tall, z).setColor(HAZE);
        out.addVertex(-130, ground + tall, z).setColor(HAZE);
    }

    private static void smoke(VertexConsumer out, float x, float y, float z, int puffs, float size, float time) {
        for (int i = 0; i < puffs; i++) {
            float life = Mth.frac((i + time * 0.55F) / puffs);
            float wander = BattleModel.noise(i, 6, 82) - 0.5F;
            float radius = size * (0.6F + life * 4.6F);
            int alpha = (int) (150 * (1 - life) * Math.min(1, life * 9 + 0.25F));
            int color = mix(0x2A2624, 0x8E8079, life * 1.1F);
            square(out, x + life * life * 15 + wander * (1 + life * 4), y + life * 27, z + wander * 1.5F, radius, alpha << 24 | color);
        }
    }

    private static void fire(VertexConsumer out, float x, float y, float z, float size, float time) {
        for (int i = 0; i < 12; i++) {
            float life = Mth.frac(time * 1.1F + BattleModel.noise(i, 7, 83));
            float side = (BattleModel.noise(i, 8, 83) - 0.5F) * 2.2F * size * (1 - life * 0.6F);
            int alpha = (int) (215 * (1 - life));
            square(out, x + side, y + life * 2.4F * size, z, 0.34F * size * (1 - life * 0.6F),
                    alpha << 24 | mix(0xFFD27A, 0xD6491C, life));
        }
    }

    /** Square facing the camera. */
    private static void square(VertexConsumer out, float x, float y, float z, float radius, int color) {
        float middle = y - BattleDiorama.EYE.y;
        float across = radius * Mth.cos(TURN);
        float away = -radius * Mth.sin(TURN);
        out.addVertex(x - across, middle - radius, z - away).setColor(color);
        out.addVertex(x + across, middle - radius, z + away).setColor(color);
        out.addVertex(x + across, middle + radius, z + away).setColor(color);
        out.addVertex(x - across, middle + radius, z - away).setColor(color);
    }
}
