package com.trd.api.nature.climate.system.block;

import com.trd.block.basic.ModBlocks;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Правила выгорания блоков при нагреве.
 * <p>
 * Нагретые ванильные блоки сначала загораются, а потом превращаются в
 * выжженные версии мода ({@code waste_*}). Порог зависит от материала:
 * трава сохнет быстрее дерева. Блоки без выжженной формы (листва, шерсть)
 * просто сгорают. Снег не горит — он тает при +1 °C.
 */
public final class BlockHeatRules {

    private BlockHeatRules() {
    }

    /**
     * Блоки, которые просто исчезают при нагреве выше порога (снег тает при +1 °C).
     * Возвращает температуру плавления или {@link Float#NaN}, если правило не применимо.
     */
    public static float meltAwayTemp(BlockState state) {
        if (state.is(Blocks.SNOW) || state.is(Blocks.SNOW_BLOCK)) {
            return 1.0f;
        }
        return Float.NaN;
    }

    /** Порог, °C, с которого блок начинает накапливать прогрев (MAX_VALUE — не горит). */
    public static float igniteTemp(BlockState state) {
        if (isPlant(state)) {
            return 80.0f;
        }
        if (isGrass(state)) {
            return 110.0f;
        }
        if (isWooden(state)) {
            return 160.0f;
        }
        if (state.is(BlockTags.LEAVES) || state.is(BlockTags.WOOL)) {
            return 130.0f;
        }
        return Float.MAX_VALUE;
    }

    /** Может ли блок вообще выгорать. */
    public static boolean canBurn(BlockState state) {
        return igniteTemp(state) < Float.MAX_VALUE;
    }

    /** Выжженная форма блока или {@code null}, если её нет. */
    public static BlockState wasteVariant(BlockState state) {
        BlockState target = null;
        if (isGrass(state)) {
            target = ModBlocks.WASTE_GRASS.get().defaultBlockState();
        } else if (state.is(BlockTags.LOGS)) {
            target = ModBlocks.WASTE_LOG.get().defaultBlockState();
        } else if (state.is(BlockTags.PLANKS)) {
            target = ModBlocks.WASTE_PLANKS.get().defaultBlockState();
        } else if (state.is(BlockTags.WOODEN_STAIRS)) {
            target = ModBlocks.WASTE_PLANKS_STAIRS.get().defaultBlockState();
        } else if (state.is(BlockTags.WOODEN_SLABS)) {
            target = ModBlocks.WASTE_PLANKS_SLAB.get().defaultBlockState();
        } else if (state.is(BlockTags.WOODEN_FENCES)) {
            target = ModBlocks.WASTE_FENCE.get().defaultBlockState();
        } else if (state.is(BlockTags.FENCE_GATES)) {
            target = ModBlocks.WASTE_FENCE_GATE.get().defaultBlockState();
        } else if (state.is(BlockTags.WOODEN_PRESSURE_PLATES)) {
            target = ModBlocks.WASTE_PRESSURE_PLATE.get().defaultBlockState();
        }
        return target == null ? null : copyProperties(state, target);
    }

    /** Растения (трава, цветы, саженцы, посевы): сгорают без выжженной формы. */
    private static boolean isPlant(BlockState state) {
        return state.is(BlockTags.REPLACEABLE_BY_TREES)
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.CROPS)
                || state.is(BlockTags.FLOWERS)
                || state.is(Blocks.SHORT_GRASS)
                || state.is(Blocks.TALL_GRASS)
                || state.is(Blocks.FERN)
                || state.is(Blocks.LARGE_FERN)
                || state.is(Blocks.DEAD_BUSH);
    }

    private static boolean isGrass(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM);
    }

    private static boolean isWooden(BlockState state) {
        return state.is(BlockTags.LOGS)
                || state.is(BlockTags.PLANKS)
                || state.is(BlockTags.WOODEN_STAIRS)
                || state.is(BlockTags.WOODEN_SLABS)
                || state.is(BlockTags.WOODEN_FENCES)
                || state.is(BlockTags.FENCE_GATES)
                || state.is(BlockTags.WOODEN_PRESSURE_PLATES);
    }

    /**
     * Переносит общие свойства (ось бревна, форму ступеней, направление заб��ра...)
     * с исходного блока на выжженную форму.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState copyProperties(BlockState from, BlockState to) {
        BlockState result = to;
        for (Property property : from.getProperties()) {
            if (result.hasProperty(property)) {
                result = result.setValue(property, from.getValue(property));
            }
        }
        return result;
    }
}
