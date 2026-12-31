package org.brokenaccord.client.ui;

import com.mojang.blaze3d.platform.NativeImage;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import org.brokenaccord.BattleMenu.Point;
import org.brokenaccord.BattleMenu.View;

/**
 * Surface picture of the area around the route, read only from chunks the client already holds.
 * A fixed grid is filled a little each tick and kept, so setup and deployment show the same ground and
 * drawing a frame never reads the world. Cells without a loaded chunk stay hatched.
 */
final class BattleTerrain {
    private BattleTerrain() {}

    static final int CELLS = 128;
    private static final int PER_TICK = 2048;
    private static final int UNKNOWN = Integer.MIN_VALUE;
    /** Pauses between passes. Missing chunks are checked again sooner. */
    private static final int RETRY_TICKS = 40;
    private static final int REFRESH_TICKS = 300;

    private static final int[] HEIGHTS = new int[CELLS * CELLS];
    private static final int[] COLORS = new int[CELLS * CELLS];
    private static WeakReference<ClientLevel> world = new WeakReference<>(null);
    private static List<Point> route = List.of();
    private static int west;
    private static int north;
    private static int step = 1;
    private static int cursor;
    private static int wait;
    private static int missing;
    private static int unknown = CELLS * CELLS;
    private static DynamicTexture texture;
    private static ResourceLocation location;

    /** Call once per client tick while a map page is open. */
    static void tick(View view) {
        ClientLevel level = Minecraft.getInstance().level;
        boolean here = level != null && view.ready() && !view.route().isEmpty()
                && level.dimension().location().toString().equals(view.dimension());
        if (!here) {
            if (!route.isEmpty()) begin(null, List.of());
            return;
        }
        if (world.get() != level || !route.equals(view.route())) begin(level, view.route());
        if (wait > 0) {
            wait--;
            return;
        }
        int end = Math.min(HEIGHTS.length, cursor + PER_TICK);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (; cursor < end; cursor++) if (!sample(level, cursor, pos)) missing++;
        upload();
        if (cursor == HEIGHTS.length) {
            unknown = missing;
            wait = missing > 0 ? RETRY_TICKS : REFRESH_TICKS;
            cursor = 0;
            missing = 0;
        }
    }

    private static void begin(ClientLevel level, List<Point> next) {
        world = new WeakReference<>(level);
        route = List.copyOf(next);
        cursor = 0;
        wait = 0;
        missing = 0;
        unknown = HEIGHTS.length;
        Arrays.fill(HEIGHTS, UNKNOWN);
        if (route.isEmpty()) return;
        int[] area = area(route);
        int width = area[2] - area[0];
        int depth = area[3] - area[1];
        step = step(area);
        west = area[0] + width / 2 - reach(area);
        north = area[1] + depth / 2 - reach(area);
    }

    /** Blocks per cell that cover the whole area with room around it. */
    private static int step(int[] area) {
        int span = Math.max(CELLS, Math.max(area[2] - area[0], area[3] - area[1]) * 3 / 2);
        return Mth.positiveCeilDiv(span, CELLS);
    }

    /** How many blocks the picture extends from the middle of the area in each direction. */
    static int reach(int[] area) { return step(area) * CELLS / 2; }

    /** West, north, east and south limits of every objective area with a margin. */
    static int[] area(List<Point> points) {
        int[] area = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (Point point : points) {
            int room = point.radius() + 14;
            area[0] = Math.min(area[0], point.x() - room);
            area[1] = Math.min(area[1], point.z() - room);
            area[2] = Math.max(area[2], point.x() + room);
            area[3] = Math.max(area[3], point.z() + room);
        }
        return area;
    }

    /** True when some of the pictured ground was not loaded in the last full pass. */
    static boolean partial() { return unknown > 0; }

    private static boolean sample(ClientLevel level, int index, BlockPos.MutableBlockPos pos) {
        int x = west + index % CELLS * step + step / 2;
        int z = north + index / CELLS * step + step / 2;
        LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
        if (chunk == null || chunk.isEmpty()) {
            HEIGHTS[index] = UNKNOWN;
            return false;
        }
        int floor = level.getMinBuildHeight();
        int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        // A roofed dimension would only show its ceiling, so look down from just above the route.
        if (level.dimensionType().hasCeiling()) y = Math.min(y, route.getFirst().y() + 16);
        BlockState state = chunk.getBlockState(pos.set(x, y, z));
        MapColor color = state.getMapColor(level, pos);
        while (color == MapColor.NONE && y > floor) {
            state = chunk.getBlockState(pos.set(x, --y, z));
            color = state.getMapColor(level, pos);
        }
        if (color == MapColor.NONE) {
            HEIGHTS[index] = UNKNOWN;
            return false;
        }
        HEIGHTS[index] = y;
        int rgb = color.col;
        if (!state.getFluidState().isEmpty()) {
            int deep = 0;
            while (deep < 10 && y - deep > floor && !chunk.getBlockState(pos.set(x, y - deep, z)).getFluidState().isEmpty()) deep++;
            rgb = scale(rgb, 1.02F - deep * 0.045F);
        } else if (state.is(Blocks.DIRT_PATH)) {
            // Vanilla paths share the color of plain dirt. Lift them so roads can be followed.
            rgb = 0xD3B27C;
        }
        COLORS[index] = rgb;
        return true;
    }

    private static int scale(int rgb, float light) {
        return Mth.clamp((int) ((rgb >> 16 & 255) * light), 0, 255) << 16
                | Mth.clamp((int) ((rgb >> 8 & 255) * light), 0, 255) << 8
                | Mth.clamp((int) ((rgb & 255) * light), 0, 255);
    }

    /** Slopes facing northwest are lit, the usual convention for printed maps. */
    private static float relief(int index) {
        int height = HEIGHTS[index];
        int column = index % CELLS;
        int up = index >= CELLS && HEIGHTS[index - CELLS] != UNKNOWN ? HEIGHTS[index - CELLS] : height;
        int side = column > 0 && HEIGHTS[index - 1] != UNKNOWN ? HEIGHTS[index - 1] : height;
        float light = 0.86F + Mth.clamp((height * 2 - up - side) * 0.07F, -0.34F, 0.30F);
        // Faint contour every five blocks of height on gentle ground.
        boolean contour = Math.floorDiv(height, 5) != Math.floorDiv(up, 5) || Math.floorDiv(height, 5) != Math.floorDiv(side, 5);
        return contour && Math.abs(height - up) < 4 && Math.abs(height - side) < 4 ? light * 0.8F : light;
    }

    private static void upload() {
        if (texture == null) {
            texture = new DynamicTexture(CELLS, CELLS, false);
            location = Minecraft.getInstance().getTextureManager().register("brokenaccord_terrain", texture);
        }
        NativeImage image = texture.getPixels();
        if (image == null) return;
        for (int index = 0; index < HEIGHTS.length; index++) {
            int x = index % CELLS;
            int y = index / CELLS;
            int rgb = HEIGHTS[index] == UNKNOWN ? (x + y) % 6 < 2 ? 0x343B3F : 0x1D2225 : scale(COLORS[index], relief(index));
            image.setPixelRGBA(x, y, 0xFF000000 | (rgb & 255) << 16 | rgb & 0xFF00 | rgb >> 16 & 255);
        }
        texture.upload();
    }

    /**
     * Draws the picture for a map whose left and top edges are the given world positions.
     * The caller has already limited drawing to the map area.
     */
    static void draw(GuiGraphics g, List<Point> shown, int left, int top, double worldLeft, double worldTop, double pixelsPerBlock) {
        if (location == null || !route.equals(shown)) return;
        int x = left + (int) Math.round((west - worldLeft) * pixelsPerBlock);
        int y = top + (int) Math.round((north - worldTop) * pixelsPerBlock);
        int size = (int) Math.round(CELLS * step * pixelsPerBlock);
        g.blit(location, x, y, size, size, 0, 0, CELLS, CELLS, CELLS, CELLS);
    }
}
