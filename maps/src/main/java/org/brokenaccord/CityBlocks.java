package org.brokenaccord;

import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;

/** Same state mapping for isolated walk-through and production placement. */
final class CityBlocks {
    static BlockState state(CityLayout.Cell cell, CityLayout.Tile tile) {
        BlockState state = block(tile).defaultBlockState();
        return switch (tile) {
            // Lots are mirrored around the avenue, with front walls on their respective sides of x=0.
            case STEP -> state.setValue(BlockStateProperties.HORIZONTAL_FACING,
                    cell.x() > 0 ? Direction.EAST : Direction.WEST);
            case MONITOR -> state.setValue(BlockStateProperties.EAST, true)
                    .setValue(BlockStateProperties.WEST, true);
            case SEAT -> state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH);
            case SEAT_N -> state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
            case SEAT_E -> state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
            case SEAT_W -> state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.WEST);
            case HEDGE -> state.setValue(BlockStateProperties.PERSISTENT, true);
            case FORGE -> state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
            case CRATE -> state.setValue(BlockStateProperties.FACING, Direction.UP);
            case BED_HEAD, BED_FOOT -> state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH)
                    .setValue(BlockStateProperties.BED_PART, tile == CityLayout.Tile.BED_HEAD ? BedPart.HEAD : BedPart.FOOT);
            case DESK, CAP -> state.setValue(BlockStateProperties.SLAB_TYPE, SlabType.TOP);
            default -> state;
        };
    }

    private static Block block(CityLayout.Tile tile) {
        return switch (tile) {
            case ROAD -> Blocks.GRAY_CONCRETE;
            case STRIPE -> Blocks.WHITE_CONCRETE;
            case PAVING -> Blocks.SMOOTH_STONE;
            case BRICK -> Blocks.BRICKS;
            case STONE -> Blocks.STONE_BRICKS;
            case TRIM -> Blocks.POLISHED_DEEPSLATE;
            case GLASS -> Blocks.GRAY_STAINED_GLASS;
            case COVER -> Blocks.ANDESITE;
            case OCHRE -> Blocks.YELLOW_TERRACOTTA;
            case BLUE -> Blocks.LIGHT_BLUE_CONCRETE;
            case TIMBER -> Blocks.SPRUCE_PLANKS;
            case PLASTER -> Blocks.WHITE_TERRACOTTA;
            case STEEL -> Blocks.IRON_BLOCK;
            case CRATE -> Blocks.BARREL;
            case DESK -> Blocks.DARK_OAK_SLAB;
            case SHELF -> Blocks.BOOKSHELF;
            case LIGHT -> Blocks.SEA_LANTERN;
            case RUBBLE -> Blocks.COBBLESTONE;
            case EARTH -> Blocks.COARSE_DIRT;
            case TURF -> Blocks.MOSS_BLOCK;
            case PIT -> Blocks.AIR;
            case STEP -> Blocks.POLISHED_ANDESITE_STAIRS;
            case SEAT -> Blocks.SPRUCE_STAIRS;
            case BENCH -> Blocks.CRAFTING_TABLE;
            case FORGE -> Blocks.FURNACE;
            case SINK -> Blocks.CAULDRON;
            case MAP_TABLE -> Blocks.CARTOGRAPHY_TABLE;
            case TOOL_TABLE -> Blocks.SMITHING_TABLE;
            case HAY -> Blocks.HAY_BLOCK;
            case BED_FOOT, BED_HEAD -> Blocks.BLUE_BED;
            case POT -> Blocks.POTTED_FERN;
            case RAIL -> Blocks.SPRUCE_PLANKS;
            case WHITE -> Blocks.SMOOTH_QUARTZ;
            case BASALT -> Blocks.POLISHED_BLACKSTONE;
            case COPPER -> Blocks.WAXED_WEATHERED_CUT_COPPER;
            case SMOKE -> Blocks.CYAN_STAINED_GLASS;
            case CLEAR -> Blocks.GLASS;
            case PANEL -> Blocks.LIGHT_GRAY_CONCRETE;
            case WOOD -> Blocks.OAK_PLANKS;
            case LINO -> Blocks.GRAY_CONCRETE;
            case TILE -> Blocks.POLISHED_DIORITE;
            case WARM -> Blocks.OCHRE_FROGLIGHT;
            case MOSS -> Blocks.MUD_BRICKS;
            case HEDGE -> Blocks.AZALEA_LEAVES;
            case SILL -> Blocks.SMOOTH_STONE_SLAB;
            case CAP -> Blocks.SMOOTH_QUARTZ_SLAB;
            case SEAT_N, SEAT_E, SEAT_W -> Blocks.SPRUCE_STAIRS;
            case RUST -> Blocks.ORANGE_TERRACOTTA;
            case TEAL -> Blocks.CYAN_TERRACOTTA;
            case ASH -> Blocks.TUFF;
            case MONITOR -> Blocks.BLACK_STAINED_GLASS_PANE;
            case CONSOLE -> Blocks.BLACK_CONCRETE;
            case PAPER -> Blocks.HEAVY_WEIGHTED_PRESSURE_PLATE;
            case VENT -> Blocks.CHISELED_TUFF_BRICKS;
            case GRILLE -> Blocks.WAXED_EXPOSED_COPPER_GRATE;
            case PILLAR -> Blocks.QUARTZ_PILLAR;
            case BLACK -> Blocks.BLACKSTONE;
            case RED -> Blocks.RED_CONCRETE;
            case STRAP -> Blocks.YELLOW_CONCRETE;
            case STOVE -> Blocks.SMOKER;
            case LAMP -> Blocks.PEARLESCENT_FROGLIGHT;
            case ARCHIVE -> Blocks.CHISELED_BOOKSHELF;
            case EQUIPMENT -> Blocks.LODESTONE;
            case FLOWERS -> Blocks.POTTED_AZURE_BLUET;
            case RUG -> Blocks.RED_CARPET;
            case MAT -> Blocks.CYAN_CARPET;
            case SHADE -> Blocks.BLACK_STAINED_GLASS;
            case DECK -> Blocks.STONE;
        };
    }
}
