package org.brokenaccord.client.ui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Original checkpoint and village, built from ordinary block models and baked once into a lit mesh.
 * It is a display model only. No world is created, read or changed.
 * X grows to the right, Y up, and the road leads away from the viewer along negative Z.
 */
final class BattleDiorama {
    /** Eye position the mesh is centered on, so distance haze can be measured from its origin. */
    static final Vector3f EYE = new Vector3f(0, 1.75F, 0);

    private static final int X0 = -84, X1 = 68, Y0 = -3, Y1 = 34, Z0 = -116, Z1 = 4;
    private static final int WIDTH = X1 - X0, HEIGHT = Y1 - Y0, DEPTH = Z1 - Z0;
    private static final Vector3f SUN = new Vector3f(-0.78F, 0.46F, 0.34F).normalize();
    private static final Vector3f SUN_COLOR = new Vector3f(1.20F, 0.90F, 0.62F);
    private static final int WHITE = 0xFFFFFF;
    /** Largest horizontal slope the camera can see, with room for wide windows. */
    private static final float SPREAD = 1.15F;

    private static final BlockState LIT = Blocks.SHROOMLIGHT.defaultBlockState();
    private static final BlockState EMBER = Blocks.MAGMA_BLOCK.defaultBlockState();
    private static final BlockState CHAR = Blocks.BLACK_CONCRETE.defaultBlockState();

    private record Glow(float x, float y, float z, float reach, float red, float green, float blue) {}

    private final BlockState[] cells = new BlockState[WIDTH * HEIGHT * DEPTH];
    private final boolean[] solid = new boolean[cells.length];
    private final boolean[] shadow = new boolean[cells.length];
    private final List<Glow> glows = new ArrayList<>();
    private final Minecraft mc = Minecraft.getInstance();
    private final RandomSource random = RandomSource.create(0);
    private final VertexConsumer out;
    private final float turn;

    private BattleDiorama(VertexConsumer out, float turn) {
        this.out = out;
        this.turn = turn;
    }

    /** Writes the whole scene as squares in the particle vertex format, relative to the eye. */
    static void bake(VertexConsumer out, float turn) {
        BattleDiorama scene = new BattleDiorama(out, turn);
        scene.ground();
        scene.village();
        scene.forest();
        scene.checkpoint();
        scene.lights();
        scene.blocks();
        scene.details();
    }

    // ---- Cells ----

    private static int index(int x, int y, int z) {
        if (x < X0 || x >= X1 || y < Y0 || y >= Y1 || z < Z0 || z >= Z1) return -1;
        return ((y - Y0) * DEPTH + z - Z0) * WIDTH + x - X0;
    }

    private void set(int x, int y, int z, BlockState state) {
        int at = index(x, y, z);
        if (at < 0) return;
        cells[at] = state;
        solid[at] = state != null && state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        shadow[at] = solid[at];
    }

    private void set(int x, int y, int z, Block block) { set(x, y, z, block.defaultBlockState()); }

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1, Block block) {
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) set(x, y, z, block);
    }

    /** Lets fine detail that is not made of blocks still shade the ground. */
    private void shade(int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            int at = index(x, y, z);
            if (at >= 0) shadow[at] = true;
        }
    }

    private boolean solid(int x, int y, int z) {
        int at = index(x, y, z);
        return at >= 0 && solid[at];
    }

    static float ease(float t) { return t * t * (3 - 2 * t); }

    /** Smooth variation for terrain and ground cover. */
    private static float field(float x, float z) {
        int column = Mth.floor(x);
        int row = Mth.floor(z);
        float dx = ease(x - column);
        float dz = ease(z - row);
        return Mth.lerp(dz, Mth.lerp(dx, BattleModel.noise(column, 7, row), BattleModel.noise(column + 1, 7, row)),
                Mth.lerp(dx, BattleModel.noise(column, 7, row + 1), BattleModel.noise(column + 1, 7, row + 1)));
    }

    // ---- Terrain ----

    private static int height(int x, int z) {
        int side = Math.abs(x);
        if (side <= 8) return 0;
        float rise = Mth.clamp((side - 8) / 16F, 0, 1) * 3.2F * field(x * 0.07F + 40, z * 0.07F);
        if (z < -36 && z > -84) rise *= Mth.clamp((side - 30) / 14F, 0, 1);
        if (z <= -84) rise += (-84 - z) * 0.5F * field(x * 0.05F, 3) * Mth.clamp((side - 8) / 10F, 0, 1);
        return Mth.floor(rise);
    }

    private void ground() {
        for (int z = Z0; z < Z1; z++) {
            for (int x = X0; x < X1; x++) {
                int top = height(x, z) - 1;
                for (int y = Math.max(Y0, top - 3); y < top; y++) set(x, y, z, Blocks.DIRT);
                float pick = BattleModel.noise(x, 1, z);
                float patch = field(x * 0.22F, z * 0.22F);
                int side = Math.abs(x);
                Block block;
                if (side <= 4) block = pick < 0.05F ? Blocks.GRAVEL : pick < 0.08F ? Blocks.COBBLESTONE
                        : pick < 0.24F ? Blocks.GRAY_CONCRETE : Blocks.GRAY_CONCRETE_POWDER;
                else if (side <= 6) block = pick < 0.45F ? Blocks.GRAVEL : pick < 0.8F ? Blocks.COARSE_DIRT : Blocks.DIRT_PATH;
                else if (patch > 0.68F) block = pick < 0.6F ? Blocks.COARSE_DIRT : Blocks.PODZOL;
                else if (patch < 0.24F) block = pick < 0.5F ? Blocks.ROOTED_DIRT : Blocks.COARSE_DIRT;
                else block = Blocks.GRASS_BLOCK;
                set(x, top, z, block);
                if (side > 6 && z > -60 && block == Blocks.GRASS_BLOCK && pick > 0.80F) set(x, top + 1, z, Blocks.SHORT_GRASS);
                else if (side > 6 && z > -50 && block == Blocks.COARSE_DIRT && pick > 0.56F) set(x, top + 1, z, Blocks.DEAD_BUSH);
            }
        }
        crater(-2, -28, 2);
        crater(6, -39, 3);
        crater(-13, -17, 3);
    }

    private void crater(int x, int z, int radius) {
        for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
            if (dx * dx + dz * dz > radius * radius + 1) continue;
            int top = height(x + dx, z + dz);
            set(x + dx, top, z + dz, (BlockState) null);
            set(x + dx, top - 1, z + dz, (BlockState) null);
            set(x + dx, top - 2, z + dz, Blocks.COARSE_DIRT);
            if (dx * dx + dz * dz >= radius * radius - 1 && BattleModel.noise(x + dx, 5, z + dz) > 0.5F)
                set(x + dx, top - 1, z + dz, Blocks.GRAVEL);
        }
    }

    private void forest() {
        for (int z = -112; z < -10; z += 4) {
            for (int x = X0 + 3; x < X1 - 3; x += 4) {
                float pick = BattleModel.noise(x, 21, z);
                int px = x + (int) (pick * 97) % 3;
                int pz = z + (int) (pick * 53) % 3;
                int side = Math.abs(px);
                boolean villageLand = z < -36 && z > -84 && side < 32;
                if (side < 13 || villageLand) continue;
                if (pick > (z < -80 ? 0.72F : 0.42F)) continue;
                if (pick < 0.07F) deadTree(px, height(px, pz), pz);
                else spruce(px, height(px, pz), pz, 6 + (int) (pick * 131) % 5);
            }
        }
        deadTree(-14, height(-14, -20), -20);
        deadTree(12, height(12, -33), -33);
    }

    private void spruce(int x, int y, int z, int tall) {
        for (int i = 0; i < tall; i++) set(x, y + i, z, Blocks.SPRUCE_LOG);
        for (int i = 2; i <= tall + 1; i++) {
            int radius = i > tall ? 0 : i > tall - 2 ? 1 : 1 + (tall - i) % 3 * (i < tall - 3 ? 1 : 0);
            for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
                if (Math.abs(dx) + Math.abs(dz) > radius + (radius > 1 ? 1 : 0)) continue;
                int at = index(x + dx, y + i, z + dz);
                if (at >= 0 && cells[at] == null) {
                    set(x + dx, y + i, z + dz, Blocks.SPRUCE_LEAVES);
                    shadow[at] = true;
                }
            }
        }
    }

    private void deadTree(int x, int y, int z) {
        for (int i = 0; i < 6; i++) set(x, y + i, z, Blocks.STRIPPED_DARK_OAK_LOG);
        set(x + 1, y + 4, z, Blocks.STRIPPED_DARK_OAK_LOG);
        set(x + 1, y + 5, z, Blocks.STRIPPED_DARK_OAK_LOG);
        set(x - 1, y + 3, z, Blocks.STRIPPED_DARK_OAK_LOG);
        set(x + 2, y + 6, z, Blocks.STRIPPED_DARK_OAK_LOG);
    }

    // ---- Village ----

    private void village() {
        Block stone = Blocks.STONE_BRICKS, cracked = Blocks.CRACKED_STONE_BRICKS;
        Block plaster = Blocks.WHITE_TERRACOTTA, mud = Blocks.MUD_BRICKS, brick = Blocks.BRICKS;
        house(8, -52, 8, 9, 6, plaster, cracked, Blocks.DEEPSLATE_TILE_STAIRS, 0.42F);
        house(9, -66, 9, 8, 5, brick, mud, Blocks.DARK_OAK_STAIRS, 0);
        house(21, -58, 8, 10, 7, stone, cracked, Blocks.DEEPSLATE_TILE_STAIRS, 0.3F);
        house(8, -80, 8, 9, 6, mud, brick, Blocks.DARK_OAK_STAIRS, 0);
        house(-17, -50, 9, 9, 6, brick, cracked, Blocks.DARK_OAK_STAIRS, 0.25F);
        house(-29, -60, 9, 9, 5, plaster, mud, Blocks.DEEPSLATE_TILE_STAIRS, 0);
        house(-17, -82, 9, 9, 6, stone, cracked, Blocks.DEEPSLATE_TILE_STAIRS, 0);
        church(-14, -68);
        // Broken garden walls and rubble tie the houses to the road.
        for (int z = -80; z < -42; z++) {
            float pick = BattleModel.noise(3, 11, z);
            if (pick > 0.3F) set(7, 0, z, pick > 0.65F ? Blocks.COBBLESTONE : Blocks.MOSSY_COBBLESTONE);
            if (pick > 0.72F) set(7, 1, z, Blocks.COBBLESTONE);
            if (pick < 0.55F) set(-8, 0, z, Blocks.COBBLESTONE);
        }
        rubble(11, -42, 4);
        rubble(-13, -40, 3);
    }

    private void rubble(int x, int z, int radius) {
        for (int dz = -radius; dz <= radius; dz++) for (int dx = -radius; dx <= radius; dx++) {
            int tall = (int) ((radius - Mth.sqrt(dx * dx + dz * dz)) * BattleModel.noise(x + dx, 13, z + dz) * 1.4F);
            for (int y = 0; y < tall; y++)
                set(x + dx, y, z + dz, BattleModel.noise(x + dx, y, z + dz) > 0.5F ? Blocks.COBBLESTONE : Blocks.CRACKED_STONE_BRICKS);
        }
    }

    /** Gable house with its ridge along the road. Damage opens the upper walls and roof. */
    private void house(int x0, int z0, int wide, int deep, int tall, Block wall, Block mixed, Block roof, float damage) {
        int x1 = x0 + wide - 1;
        int z1 = z0 + deep - 1;
        for (int y = 0; y < tall; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            if (broken(x, y, z, tall, damage)) continue;
            boolean edgeX = x == x0 || x == x1;
            boolean edgeZ = z == z0 || z == z1;
            if (!edgeX && !edgeZ) {
                set(x, y, z, CHAR);
                continue;
            }
            float pick = BattleModel.noise(x, y + 30, z);
            boolean corner = edgeX && edgeZ;
            boolean opening = !corner && (y % 4 == 1 || y % 4 == 2) && Math.floorMod(edgeX ? z - z0 : x - x0, 3) == 2;
            boolean door = edgeZ && x == x0 + wide / 2 && y < 2;
            if (door) set(x, y, z, Blocks.DARK_OAK_PLANKS);
            else if (opening) set(x, y, z, BattleModel.noise(x, y / 4, z + 17) > 0.72F ? LIT : CHAR);
            else if (corner) set(x, y, z, Blocks.STONE_BRICKS);
            else set(x, y, z, pick > 0.78F ? mixed : wall);
        }
        for (int layer = 0; ; layer++) {
            int low = x0 - 1 + layer;
            int high = x1 + 1 - layer;
            if (low > high) break;
            int y = tall + layer - 1;
            for (int z = z0 - 1; z <= z1 + 1; z++) {
                if (broken(low, y, z, tall, damage)) continue;
                if (low == high) set(low, y, z, Blocks.POLISHED_DEEPSLATE);
                else {
                    set(low, y, z, roof.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
                    if (!broken(high, y, z, tall, damage))
                        set(high, y, z, roof.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST));
                }
                if (z == z0 || z == z1)
                    for (int x = low + 1; x < high; x++) if (y >= tall) set(x, y, z, wall);
            }
        }
        // Chimney.
        if (damage < 0.4F) for (int y = tall; y < tall + wide / 2 + 2; y++) set(x1 - 1, y, z0 + 2, Blocks.BRICKS);
    }

    private static boolean broken(int x, int y, int z, int tall, float damage) {
        if (damage <= 0 || y < 2) return false;
        float bite = field(x * 0.3F + 5, z * 0.3F) + BattleModel.noise(x, y, z) * 0.18F;
        return bite < damage * (0.55F + 0.75F * y / tall);
    }

    private void church(int x, int z) {
        house(x, z - 11, 7, 11, 7, Blocks.STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS, Blocks.DEEPSLATE_TILE_STAIRS, 0.22F);
        for (int y = 0; y < 15; y++) for (int dz = 0; dz < 5; dz++) for (int dx = 1; dx < 6; dx++) {
            boolean edge = dz == 0 || dz == 4 || dx == 1 || dx == 5;
            boolean belfry = y >= 11 && y <= 12 && (dx == 3 || dz == 2);
            if (belfry && edge) {
                set(x + dx, y, z + dz, (BlockState) null);
                continue;
            }
            float pick = BattleModel.noise(x + dx, y, z + dz);
            set(x + dx, y, z + dz, !edge ? CHAR : (pick > 0.7F ? Blocks.CRACKED_STONE_BRICKS : Blocks.STONE_BRICKS).defaultBlockState());
        }
        set(x + 3, 7, z + 4, LIT);
        set(x + 3, 8, z + 4, LIT);
        for (int layer = 0; layer < 7; layer++) {
            int inset = layer / 2;
            for (int dz = inset; dz < 5 - inset; dz++) for (int dx = 1 + inset; dx < 6 - inset; dx++)
                set(x + dx, 15 + layer, z + dz, Blocks.DEEPSLATE_TILES);
        }
    }

    // ---- Checkpoint ----

    private void checkpoint() {
        // Earth-filled barriers funnel the road.
        for (int z = -27; z <= -15; z++) {
            fill(6, 0, z, 7, z % 5 == 0 ? 2 : 1, z, Blocks.PACKED_MUD);
            if (z < -17) fill(-7, 0, z, -6, 1, z, Blocks.PACKED_MUD);
        }
        // Guard booth.
        fill(7, 0, -33, 10, 3, -30, Blocks.LIGHT_GRAY_CONCRETE);
        fill(7, 0, -30, 10, 0, -30, Blocks.GRAY_CONCRETE);
        set(8, 2, -30, LIT);
        set(9, 2, -30, LIT);
        set(7, 2, -31, CHAR);
        set(7, 2, -32, CHAR);
        fill(6, 4, -34, 11, 4, -29, Blocks.GRAY_CONCRETE);

        // Watchtower on the left shoulder.
        for (int x : new int[] {-12, -9}) for (int z : new int[] {-29, -26})
            for (int y = 0; y < 11; y++) set(x, y, z, Blocks.STRIPPED_SPRUCE_LOG);
        fill(-13, 6, -30, -8, 6, -25, Blocks.DARK_OAK_PLANKS);
        for (int x = -13; x <= -8; x++) for (int z = -30; z <= -25; z++)
            if (x == -13 || x == -8 || z == -30 || z == -25) set(x, 7, z, Blocks.MUD_BRICKS);
        fill(-13, 11, -30, -8, 11, -25, Blocks.DARK_OAK_PLANKS);
        fill(-12, 12, -29, -9, 12, -26, Blocks.DARK_OAK_PLANKS);
        set(-10, 10, -26, LIT);

        // Supplies beside the barriers.
        set(-5, 0, -19, Blocks.BARREL);
        set(-5, 0, -20, Blocks.BARREL);
        set(-5, 1, -20, Blocks.BARREL);
        set(5, 0, -27, Blocks.SPRUCE_PLANKS);
        set(5, 0, -28, Blocks.SPRUCE_PLANKS);
        set(5, 1, -28, Blocks.SPRUCE_PLANKS);
        // Burning debris in front of the damaged houses, where the scene adds flames and smoke.
        set(10, 0, -39, EMBER);
        set(11, 0, -39, EMBER);
        set(-13, 0, -37, EMBER);

        // Shadows for the vehicle, figures and barriers, which are not made of whole blocks.
        shade(2, 0, -23, 4, 2, -18);
        shade(0, 0, -6, 0, 1, -6);
        shade(2, 0, -10, 2, 1, -10);
        shade(-3, 0, -12, -3, 1, -12);
        shade(-5, 0, -9, -3, 0, -9);
        shade(3, 0, -12, 5, 0, -12);
    }

    private void lights() {
        glows.add(new Glow(8.5F, 2.4F, -28.5F, 9, 1.0F, 0.72F, 0.38F));
        glows.add(new Glow(-10, 9.5F, -25, 8, 0.9F, 0.65F, 0.35F));
        glows.add(new Glow(11, 1.8F, -37.5F, 13, 1.7F, 0.72F, 0.22F));
        glows.add(new Glow(-12.5F, 1.8F, -35.5F, 11, 1.4F, 0.6F, 0.2F));
        glows.add(new Glow(5.3F, 5.6F, -15, 13, 0.75F, 0.72F, 0.62F));
    }

    // ---- Block meshes ----

    private void blocks() {
        BlockState[] order = cells;
        for (int y = Y0; y < Y1; y++) for (int z = Z0; z < Z1; z++) for (int x = X0; x < X1; x++) {
            BlockState state = order[index(x, y, z)];
            if (state == null || !seen(x + 0.5F, z + 0.5F)) continue;
            BakedModel model = mc.getBlockRenderer().getBlockModel(state);
            long seed = Mth.getSeed(x, y, z);
            for (Direction side : Direction.values()) {
                if (solid(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ())) continue;
                // Whole faces that point away from the fixed camera are never visible.
                float away = side.getStepX() * (EYE.x - x - 0.5F) + side.getStepY() * (EYE.y - y - 0.5F)
                        + side.getStepZ() * (EYE.z - z - 0.5F);
                if (away < 0.1F) continue;
                random.setSeed(seed);
                for (BakedQuad quad : model.getQuads(state, side, random)) quad(quad, state, x, y, z);
            }
            random.setSeed(seed);
            for (BakedQuad quad : model.getQuads(state, null, random)) quad(quad, state, x, y, z);
        }
    }

    /** Generous test against the view cone, so a small camera drift never reveals a gap. */
    private boolean seen(float x, float z) {
        float across = x * Mth.cos(turn) - z * Mth.sin(turn);
        float ahead = -(x * Mth.sin(turn) + z * Mth.cos(turn));
        return ahead > -2 && Math.abs(across) < ahead * SPREAD + 5;
    }

    private void quad(BakedQuad quad, BlockState state, int x, int y, int z) {
        int[] data = quad.getVertices();
        Direction side = quad.getDirection();
        int tint = WHITE;
        if (quad.isTinted()) {
            float dry = field(x * 0.13F + 9, z * 0.13F);
            tint = state.is(Blocks.SPRUCE_LEAVES) ? blend(0x4E5A3C, 0x66683F, dry) : blend(0x7D8450, 0xA39A62, dry);
        }
        float middleX = 0, middleY = 0, middleZ = 0;
        for (int i = 0; i < 4; i++) {
            middleX += Float.intBitsToFloat(data[i * 8]) / 4;
            middleY += Float.intBitsToFloat(data[i * 8 + 1]) / 4;
            middleZ += Float.intBitsToFloat(data[i * 8 + 2]) / 4;
        }
        boolean glowing = state == LIT || state == EMBER;
        for (int i = 0; i < 4; i++) {
            float px = Float.intBitsToFloat(data[i * 8]);
            float py = Float.intBitsToFloat(data[i * 8 + 1]);
            float pz = Float.intBitsToFloat(data[i * 8 + 2]);
            vertex(x + px, y + py, z + pz, side.getStepX(), side.getStepY(), side.getStepZ(),
                    (middleX - px) * 0.15F, (middleY - py) * 0.15F, (middleZ - pz) * 0.15F,
                    Float.intBitsToFloat(data[i * 8 + 4]), Float.intBitsToFloat(data[i * 8 + 5]), tint, glowing, shadow);
        }
    }

    private static int blend(int from, int to, float amount) {
        return (int) Mth.lerp(amount, from >> 16 & 255, to >> 16 & 255) << 16
                | (int) Mth.lerp(amount, from >> 8 & 255, to >> 8 & 255) << 8
                | (int) Mth.lerp(amount, from & 255, to & 255);
    }

    /** Sun, sky, contact shading and nearby lamps, multiplied into the texture. The inset avoids shadow leaks at corners. */
    private void vertex(float x, float y, float z, float nx, float ny, float nz, float insetX, float insetY, float insetZ,
                        float u, float v, int tint, boolean glowing, boolean[] blockers) {
        float red = 1.25F, green = 1.12F, blue = 0.9F;
        if (!glowing) {
            float open = openness(x, y, z, nx, ny, nz);
            float sky = 0.42F + 0.12F * ny;
            red = sky * 0.94F * open;
            green = sky * open;
            blue = sky * 1.16F * open;
            float facing = nx * SUN.x + ny * SUN.y + nz * SUN.z;
            if (facing > 0 && !shaded(x + insetX + nx * 0.06F, y + insetY + ny * 0.06F, z + insetZ + nz * 0.06F, blockers)) {
                float sun = facing * (0.55F + 0.45F * open);
                red += SUN_COLOR.x * sun;
                green += SUN_COLOR.y * sun;
                blue += SUN_COLOR.z * sun;
            }
            for (Glow glow : glows) {
                float dx = glow.x - x, dy = glow.y - y, dz = glow.z - z;
                float far = Mth.sqrt(dx * dx + dy * dy + dz * dz);
                if (far >= glow.reach) continue;
                float fall = 1 - far / glow.reach;
                float power = fall * fall * (0.35F + 0.65F * Math.max(0, (dx * nx + dy * ny + dz * nz) / Math.max(0.01F, far)));
                red += glow.red * power;
                green += glow.green * power;
                blue += glow.blue * power;
            }
        }
        out.addVertex(x - EYE.x, y - EYE.y, z - EYE.z).setUv(u, v)
                .setColor(channel(tint >> 16 & 255, red), channel(tint >> 8 & 255, green), channel(tint & 255, blue), 255)
                .setUv2(0, 0);
    }

    private static int channel(int base, float light) { return Mth.clamp((int) (base * light), 0, 255); }

    /** Four cells touch each corner in front of a face. Filled ones darken it. */
    private float openness(float x, float y, float z, float nx, float ny, float nz) {
        int covered = 0;
        for (int i = 0; i < 4; i++) {
            float a = (i & 1) == 0 ? -0.5F : 0.5F;
            float b = (i & 2) == 0 ? -0.5F : 0.5F;
            float sx = x + nx * 0.5F + (nx != 0 ? 0 : a);
            float sy = y + ny * 0.5F + (ny != 0 ? 0 : nx != 0 ? a : b);
            float sz = z + nz * 0.5F + (nz != 0 ? 0 : b);
            if (solid(Mth.floor(sx), Mth.floor(sy), Mth.floor(sz))) covered++;
        }
        return 1 - 0.19F * covered;
    }

    private static boolean shaded(float x, float y, float z, boolean[] blockers) {
        for (float step = 0.3F; step < 60; step += 0.45F) {
            float py = y + SUN.y * step;
            if (py >= Y1) return false;
            int at = index(Mth.floor(x + SUN.x * step), Mth.floor(py), Mth.floor(z + SUN.z * step));
            if (at >= 0 && blockers[at]) return true;
        }
        return false;
    }

    // ---- Fine detail ----

    private TextureAtlasSprite sprite(String name) {
        return mc.getTextureAtlas(TextureAtlas.LOCATION_BLOCKS).apply(ResourceLocation.withDefaultNamespace("block/" + name));
    }

    /** Textured box of any size and rotation. Long faces repeat the texture once per block. */
    private void box(Matrix4f frame, float x0, float y0, float z0, float x1, float y1, float z1,
                     TextureAtlasSprite sprite, int tint, boolean glowing) {
        float[] low = {Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1)};
        float[] high = {Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1)};
        for (int axis = 0; axis < 3; axis++) for (int end = 0; end < 2; end++) {
            // Vertical faces keep the texture upright.
            int across = axis == 0 ? 2 : 0;
            int along = axis == 1 ? 2 : 1;
            Vector3f normal = frame.transformDirection(new Vector3f(axis == 0 ? end * 2 - 1 : 0,
                    axis == 1 ? end * 2 - 1 : 0, axis == 2 ? end * 2 - 1 : 0)).normalize();
            float[] local = new float[3];
            local[axis] = end == 0 ? low[axis] : high[axis];
            for (float a = low[across]; a < high[across] - 0.001F; a += 1) for (float b = low[along]; b < high[along] - 0.001F; b += 1) {
                float a1 = Math.min(a + 1, high[across]);
                float b1 = Math.min(b + 1, high[along]);
                for (int corner = 0; corner < 4; corner++) {
                    boolean right = corner == 1 || corner == 2;
                    boolean top = corner >= 2;
                    local[across] = right ? a1 : a;
                    local[along] = top ? b1 : b;
                    Vector3f at = frame.transformPosition(new Vector3f(local[0], local[1], local[2]));
                    float u = Mth.lerp(right ? a1 - a : 0, sprite.getU0(), sprite.getU1());
                    float v = Mth.lerp(top ? b1 - b : 0, sprite.getV1(), sprite.getV0());
                    // Tested against blocks only. The stand-in shadow cells would darken the detail itself.
                    vertex(at.x, at.y, at.z, normal.x, normal.y, normal.z, 0, 0, 0, u, v, tint, glowing, solid);
                }
            }
        }
    }

    private void details() {
        TextureAtlasSprite concrete = sprite("light_gray_concrete");
        TextureAtlasSprite white = sprite("white_concrete");
        TextureAtlasSprite dark = sprite("black_concrete");
        TextureAtlasSprite metal = sprite("iron_block");
        TextureAtlasSprite cloth = sprite("packed_mud");
        TextureAtlasSprite wood = sprite("stripped_dark_oak_log");
        Matrix4f base = new Matrix4f();

        // Worn center line.
        for (int z = -100; z < -2; z += 5)
            if (BattleModel.noise(1, 2, z) > 0.18F) box(base, -0.12F, 0, z, 0.12F, 0.015F, z + 2.4F, white, 0xB9B5A6, false);
        // Broken wheel tracks behind the truck only, in a tone the road already has. In front they read as black bands.
        TextureAtlasSprite worn = sprite("gray_concrete");
        for (int z = -36; z < -25; z++) for (int side = 0; side < 2; side++) {
            float x = 2.05F + side * 2.35F;
            if (BattleModel.noise(side, 8, z) > 0.2F) box(base, x, 0, z, x + 0.5F, 0.01F, z + 1, worn, WHITE, false);
        }

        // Concrete barriers force a slow turn through the position.
        barrier(-3.9F, -8.8F, 0.16F, concrete, dark);
        barrier(-1.5F, -16.4F, -0.1F, concrete, dark);
        barrier(3.9F, -11.6F, -0.2F, concrete, dark);
        barrier(-4.1F, -13.4F, 0.05F, concrete, dark);

        // Sandbag position on the right shoulder.
        for (int row = 0; row < 4; row++) for (int bag = 0; bag < 7 - row; bag++) {
            float x = 4.5F + bag * 0.62F + (row % 2) * 0.31F;
            float shift = (BattleModel.noise(bag, row, 9) - 0.5F) * 0.12F;
            box(new Matrix4f().translation(x, row * 0.27F, -13.4F + shift).rotateY(shift), -0.3F, 0, -0.24F, 0.3F, 0.25F, 0.24F,
                    cloth, (row + bag) % 2 == 0 ? 0xF2DFB8 : 0xD8C49A, false);
        }

        gate(white, dark, metal);
        vehicle(new Matrix4f().translation(3.1F, 0, -17.2F).rotateY(-0.08F), dark, metal, white, cloth);
        floodlight(5.3F, -15.6F, metal, dark, white);
        poles(wood, dark);

        // Camouflage strips over the watchtower rail.
        for (int i = 0; i < 9; i++)
            box(new Matrix4f().translation(-12.8F + i * 0.62F, 8.05F, -23.93F).rotateZ((BattleModel.noise(i, 3, 3) - 0.5F) * 0.2F),
                    -0.27F, -0.9F - BattleModel.noise(i, 4, 4) * 0.8F, 0, 0.27F, 0, 0.05F, cloth, i % 2 == 0 ? 0x8E9468 : 0xB9AE7E, false);
    }

    private void barrier(float x, float z, float angle, TextureAtlasSprite concrete, TextureAtlasSprite dark) {
        Matrix4f at = new Matrix4f().translation(x, 0, z).rotateY(angle);
        box(at, -1.15F, 0, -0.36F, 1.15F, 0.2F, 0.36F, concrete, 0xE6E2D6, false);
        box(at, -1.12F, 0.2F, -0.24F, 1.12F, 0.42F, 0.24F, concrete, 0xF4F0E4, false);
        box(at, -1.1F, 0.42F, -0.14F, 1.1F, 0.95F, 0.14F, concrete, WHITE, false);
        for (int i = -2; i <= 2; i++)
            box(at, i * 0.44F - 0.1F, 0.6F, 0.14F, i * 0.44F + 0.1F, 0.78F, 0.16F, dark, i % 2 == 0 ? 0xE0A43A : 0x3A3C3D, false);
    }

    private void gate(TextureAtlasSprite white, TextureAtlasSprite dark, TextureAtlasSprite metal) {
        Matrix4f base = new Matrix4f();
        box(base, 4.75F, 0, -14.3F, 5.15F, 1.25F, -13.9F, metal, 0x5C6468, false);
        box(base, 5.15F, 0.75F, -14.45F, 5.85F, 1.25F, -13.75F, dark, 0xFFFFFF, false);
        box(base, -4.75F, 0, -14.2F, -4.5F, 1.05F, -14, metal, 0x5C6468, false);
        // The arm is slightly open, so its angle reads against the level road.
        Matrix4f arm = new Matrix4f().translation(4.9F, 1.12F, -14.05F).rotateZ(-0.09F);
        for (int part = 0; part < 12; part++)
            box(arm, -part * 0.78F - 0.78F, -0.09F, -0.07F, -part * 0.78F, 0.09F, 0.07F, white,
                    part % 2 == 0 ? 0xF2EEE2 : 0xB4382E, false);
    }

    /** Original armored patrol truck facing the viewer. */
    private void vehicle(Matrix4f at, TextureAtlasSprite dark, TextureAtlasSprite metal, TextureAtlasSprite plain,
                         TextureAtlasSprite cloth) {
        int paint = 0x7E7C5C, shade = 0x64634A, black = 0x8A8A8A;
        for (int side = -1; side <= 1; side += 2) for (float z : new float[] {-1.15F, -4.6F}) {
            float in = side * 0.92F, outer = side * 1.42F;
            box(at, in, 0.12F, z - 0.55F, outer, 1.0F, z + 0.55F, dark, black, false);
            box(at, in, 0, z - 0.36F, outer, 1.12F, z + 0.36F, dark, black, false);
            box(at, side * 1.40F, 0.33F, z - 0.24F, side * 1.46F, 0.79F, z + 0.24F, metal, shade, false);
        }
        box(at, -0.9F, 0.55F, -5.5F, 0.9F, 1.05F, -0.1F, dark, black, false);
        box(at, -1.35F, 1.05F, -5.6F, 1.35F, 1.95F, -1.75F, plain, paint, false);
        box(at, -1.18F, 1.0F, -1.8F, 1.18F, 1.72F, -0.12F, plain, paint, false);
        box(at, -1.42F, 1.12F, -1.85F, 1.42F, 1.28F, -0.4F, plain, shade, false);
        box(at, -1.28F, 1.95F, -5.5F, 1.28F, 2.72F, -2.05F, plain, paint, false);
        box(at, -1.36F, 2.72F, -5.6F, 1.36F, 2.84F, -1.95F, plain, shade, false);
        for (int side = -1; side <= 1; side += 2) {
            box(at, side * 0.08F, 2.02F, -2.06F, side * 1.12F, 2.6F, -1.99F, dark, 0xB8CAD6, false);
            box(at, side * 0.72F, 1.22F, -0.13F, side * 1.04F, 1.48F, -0.05F, plain, 0xFFE3A8, true);
            box(at, side * 1.3F, 1.95F, -2.35F, side * 1.62F, 2.45F, -2.2F, dark, black, false);
            box(at, side * 1.27F, 2.1F, -3.4F, side * 1.31F, 2.55F, -2.5F, dark, 0xB8CAD6, false);
            box(at, side * 1.34F, 1.2F, -5.2F, side * 1.6F, 1.8F, -3.9F, plain, shade, false);
            box(at, side * 1.0F, 0.42F, -0.16F, side * 1.12F, 0.62F, 0.2F, metal, 0xB0B0B0, false);
        }
        for (int bar = 0; bar < 5; bar++)
            box(at, -0.6F, 1.12F + bar * 0.1F, -0.13F, 0.6F, 1.17F + bar * 0.1F, -0.05F, dark, black, false);
        box(at, -1.3F, 0.6F, -0.14F, 1.3F, 0.98F, 0.12F, plain, shade, false);
        box(at, -0.28F, 0.66F, 0.12F, 0.28F, 0.9F, 0.14F, plain, 0x3D86D8, false);
        // Shielded roof position and stowed rolls.
        box(at, -0.62F, 2.84F, -4.3F, 0.62F, 3.0F, -3.0F, plain, shade, false);
        box(at, -0.66F, 3.0F, -3.08F, -0.12F, 3.6F, -3.0F, plain, paint, false);
        box(at, 0.12F, 3.0F, -3.08F, 0.66F, 3.6F, -3.0F, plain, paint, false);
        box(at, -0.05F, 3.2F, -3.3F, 0.05F, 3.3F, -1.9F, dark, 0xFFFFFF, false);
        box(at, -1.1F, 2.84F, -5.4F, 1.1F, 3.12F, -4.75F, cloth, 0xB9AE86, false);
        box(at, 1.18F, 2.84F, -5.3F, 1.22F, 4.6F, -5.26F, dark, 0xFFFFFF, false);
    }

    private void floodlight(float x, float z, TextureAtlasSprite metal, TextureAtlasSprite dark, TextureAtlasSprite white) {
        Matrix4f at = new Matrix4f().translation(x, 0, z);
        box(at, -0.07F, 0, -0.07F, 0.07F, 5.9F, 0.07F, metal, 0x6B7276, false);
        box(at, -0.5F, 0, -0.5F, 0.5F, 0.5F, 0.5F, dark, 0xFFFFFF, false);
        box(at, -0.8F, 5.75F, -0.05F, 0.8F, 5.87F, 0.05F, metal, 0x6B7276, false);
        for (int side = -1; side <= 1; side += 2) {
            Matrix4f head = new Matrix4f(at).translate(side * 0.55F, 6.05F, 0).rotateX(0.35F);
            box(head, -0.3F, -0.2F, -0.14F, 0.3F, 0.2F, 0.1F, dark, 0xFFFFFF, false);
            box(head, -0.25F, -0.15F, 0.1F, 0.25F, 0.15F, 0.13F, white, 0xFFF3D2, true);
        }
    }

    private void poles(TextureAtlasSprite wood, TextureAtlasSprite dark) {
        Matrix4f base = new Matrix4f();
        float gap = 13;
        // The line starts this far down the road, where its top stays below the wordmark at every window shape.
        for (int i = 0; i < 4; i++) {
            float z = -37 - i * gap;
            box(base, -8.65F, 0, z - 0.14F, -8.37F, 8.2F, z + 0.14F, wood, 0xA79C8C, false);
            box(base, -9.8F, 7.3F, z - 0.08F, -7.2F, 7.5F, z + 0.08F, wood, 0xA79C8C, false);
            // Two sagging lines to the next pole.
            for (int part = 0; part < 13; part++) {
                float t = (part + 0.5F) / 13 * 2 - 1;
                float y = 7.6F - 0.9F * (1 - t * t);
                for (float x : new float[] {-9.6F, -7.4F})
                    box(base, x - 0.02F, y - 0.02F, z - part - 1, x + 0.02F, y + 0.02F, z - part, dark, 0xFFFFFF, false);
            }
        }
    }
}
