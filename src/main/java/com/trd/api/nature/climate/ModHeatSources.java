package com.trd.api.nature.climate;

import com.trd.api.nature.climate.system.HeatSourceDef;
import com.trd.api.nature.climate.system.HeatSourceRegistry;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.function.Predicate;

/**
 * <b>Стержень тепловой системы.</b> Все числа источников живут только здесь.
 *
 * <p>Главная характеристика источника — {@code conductivity} (доля температуры,
 * доходящая до воздуха). Отдача тепла ({@code outputHeat}/{@code coolingPower})
 * и радиус вычисляются из неё в {@link HeatSourceDef.Builder#build()}:
 * {@code output = surfaceTemp × min(k, 0.9)}, {@code radius = clamp(20k, 1, 20)}
 * для природных блоков; активные приборы получают радиус от мощности.
 *
 * <p>Цепочки истощения пассивных источников: лава → магма → базальт;
 * синий лёд → плотный лёд → лёд → вода; костёр гаснет ({@code LIT=false}).
 * Текучая лава запаса не имеет и отступает сама после застывания источника.
 */
public final class ModHeatSources {

    private ModHeatSources() {
    }

    /** Заполняет реестр (клиент и сервер заполняют одинаково). */
    public static void registerAll() {
        registerVanilla();
        registerModMachines();
    }

    // ═══════════════════════════════════════════════════════════
    // ВАНИЛЬНЫЕ ИСТОЧНИКИ
    // ═══════════════════════════════════════════════════════════

    private static void registerVanilla() {

        // костры: тратят запас в герметичных комнатах и гаснут (LIT=false)
        register(Blocks.CAMPFIRE, HeatSourceDef.builder("minecraft:campfire")
                .heater().passive().surfaceTemp(100.0f).conductivity(0.07f)
                .spread(0.45f).phaseTemp(50.0f).drainRate(0.0015f)
                .negligibleInLargeRooms(true).depletesToUnlit().build(),
                state -> state.getValue(CampfireBlock.LIT));

        register(Blocks.SOUL_CAMPFIRE, HeatSourceDef.builder("minecraft:soul_campfire")
                .heater().passive().surfaceTemp(100.0f).conductivity(0.06f)
                .spread(0.40f).phaseTemp(50.0f).drainRate(0.0015f)
                .negligibleInLargeRooms(true).depletesToUnlit().build(),
                state -> state.getValue(CampfireBlock.LIT));

        // печи
        furnace(Blocks.FURNACE, "minecraft:furnace", 24.0f, 300.0f, 0.50f);
        furnace(Blocks.SMOKER, "minecraft:smoker", 28.0f, 450.0f, 0.55f);
        furnace(Blocks.BLAST_FURNACE, "minecraft:blast_furnace", 35.0f, 600.0f, 0.6f);

        // лава: источник остывает в блок магмы, магма — в базальт.
        // Текучая лава запас не тратит и из системы истощения исключена:
        // её блоки отступают сами по ванильной механике после застывания родителя.
        register(Blocks.LAVA, HeatSourceDef.builder("minecraft:lava")
                .heater().passive().surfaceTemp(700.0f).conductivity(0.07f)
                .spread(0.90f).phaseTemp(300.0f).drainRate(0.0015f).restoreRate(0.0015f)
                .depletedBlock("minecraft:magma_block").build(),
                state -> state.getValue(LiquidBlock.LEVEL) == 0);

        register(Blocks.LAVA, HeatSourceDef.builder("minecraft:flowing_lava")
                .heater().passive().surfaceTemp(550.0f).conductivity(0.055f)
                .spread(0.85f).phaseTemp(300.0f).build(),
                state -> state.getValue(LiquidBlock.LEVEL) > 0);

        register(Blocks.FIRE, HeatSourceDef.builder("minecraft:fire")
                .heater().passive().surfaceTemp(300.0f).conductivity(0.053f)
                .spread(0.60f).phaseTemp(0.0f).build(), state -> true);

        register(Blocks.MAGMA_BLOCK, HeatSourceDef.builder("minecraft:magma_block")
                .heater().passive().surfaceTemp(450.0f).conductivity(0.027f)
                .spread(0.65f).phaseTemp(150.0f).drainRate(0.0015f).restoreRate(0.0010f)
                .depletedBlock("minecraft:basalt").build(),
                state -> true);

        // охладители: цепочка таяния синий лёд → плотный лёд → лёд → вода.
        // Расход запаса зависит от температуры среды (см. HeatSourceDef#meltDrainAt).
        cooler(Blocks.ICE, "minecraft:ice", 0.0f, 0.30f, 0.50f, 0.005f, "minecraft:water");
        cooler(Blocks.PACKED_ICE, "minecraft:packed_ice", -18.0f, 0.30f, 0.45f, 0.005f, "minecraft:ice");
        cooler(Blocks.BLUE_ICE, "minecraft:blue_ice", -50.0f, 0.35f, 0.40f, 0.004f, "minecraft:packed_ice");

        register(Blocks.WATER, HeatSourceDef.builder("minecraft:water")
                .heater().passive().surfaceTemp(20.0f).conductivity(0.01f)
                .spread(0.40f).phaseTemp(0.0f).drainRate(0.0005f)
                .depletedBlock("minecraft:ice").build(), state -> true);
    }

    private static void registerModMachines() {
        // machine() — отдача и радиус вычисляются кодом из проводимости (heat / temp).

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.HEATER.get(),
                machine("trd:heater", 20.0f, 1600.0f, 0.40f, 200.0f, 1600.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.BOILER.get(),
                machine("trd:boiler", 14.0f, 600.0f, 0.70f, 100.0f, 600.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.SMELTER.get(),
                machine("trd:smelter", 22.0f, 1600.0f, 0.45f, 300.0f, 1600.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.COCCER_OVEN.get(),
                machine("trd:coking_oven", 25.0f, 2700.0f, 0.50f, 300.0f, 2700.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.SMALL_SMELTER.get(),
                machine("trd:small_smelter", 16.0f, 1100.0f, 0.50f, 200.0f, 1100.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.CHEMICAL_PLANT_HEATER.get(),
                machine("trd:chemical_plant_heater", 8.0f, 100.0f, 0.65f, 50.0f, 100.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.ELECTRO_FURNACE.get(),
                machine("trd:electro_furnace", 14.0f, 1200.0f, 0.55f, 1.0f, 1.0f));
    }

    // ═══════════════════════════════════════════════════════════
    // ОБЩИЕ ШАБЛОНЫ РЕГИСТРАЦИИ
    // ═══════════════════════════════════════════════════════════

    private static void register(Block block, HeatSourceDef def, Predicate<BlockState> stateTest) {
        HeatSourceRegistry.register(block, def, stateTest);
    }

    private static void torch(Block block, String id) {
        register(block, HeatSourceDef.builder(id)
                .heater().passive().surfaceTemp(100.0f).conductivity(0.02f)
                .spread(0.30f).phaseTemp(0.0f).negligibleInLargeRooms(true).build(),
                state -> true);
    }

    /**
     * Ванильная печь: {@code output} — желаемый потолок жара (°C), {@code temp} —
     * паспортная температура. Проводимость выводится как {@code output / temp},
     * поэтому отдача честно равна {@code surfaceTemp × k}. Проводимость динамическая:
     * печь выходит на полную отдачу постепенно, а не за секунду после включения.
     */
    private static void furnace(Block block, String id, float output, float temp, float spread) {
        register(block, HeatSourceDef.builder(id)
                .heater().active().surfaceTemp(temp).conductivity(output / temp)
                .spread(spread).dynamicConductivity().build(),
                state -> state.getValue(AbstractFurnaceBlock.LIT));
    }

    /**
     * Охладитель: {@code coolingPower} вычисляется как {@code (15 − temp) × k}.
     * Расход запаса зависит от температуры среды (до 50%/сек при 500 °C).
     */
    private static void cooler(Block block, String id, float temp, float conductivity,
                               float spread, float restoreRate, String depleted) {
        register(block, HeatSourceDef.builder(id)
                .cooler().passive().surfaceTemp(temp).conductivity(conductivity)
                .spread(spread).phaseTemp(0.0f).restoreRate(restoreRate)
                .depletedBlock(depleted).build(), state -> true);
    }

    /**
     * Регистрация прибора мода: {@code id}, {@code heat} (потолок жара, °C),
     * паспортная {@code temp}, {@code spread} и диапазон шкалы {@code scaleMin..scaleMax}.
     * Проводимость ({@code heat / temp}), отдача и радиус — честно вычислены кодом;
     * проводимость динамическая (разгон по времени работы).
     */
    private static HeatSourceDef machine(String id, float heat, float temp, float spread,
                                         float scaleMin, float scaleMax) {
        return HeatSourceDef.builder(id)
                .heater().active().surfaceTemp(temp).conductivity(heat / temp)
                .spread(spread).dynamicConductivity()
                .deviceScale(scaleMin, scaleMax)
                .build();
    }

    /** Проверка, что блок является источником тепла (для диагностики). */
    public static boolean isVanillaSource(BlockState state) {
        return HeatSourceRegistry.resolveState(state) != null;
    }
}
