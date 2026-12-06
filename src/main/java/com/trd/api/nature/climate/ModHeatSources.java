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
 * <b>Стержень тепловой системы.
 *
 * <p>Главная характеристика источника - {@code conductivity} (доля температуры,
 * доходящая до воздуха). Отдача тепла ({@code outputHeat}/{@code coolingPower})
 * и радиус вычисляются из неё в {@link HeatSourceDef.Builder#build()}:
 * {@code output = surfaceTemp × min(k, 0.9)}, {@code radius = clamp(20k, 1, 20)}
 * для природных блоков; активные приборы получают радиус от мощности.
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


        furnace(Blocks.FURNACE, "minecraft:furnace", 0.08f, 300.0f, 0.50f);

        furnace(Blocks.SMOKER, "minecraft:smoker", 0.06f, 450.0f, 0.55f);

        furnace(Blocks.BLAST_FURNACE, "minecraft:blast_furnace", 0.06f, 600.0f, 0.6f);


        register(Blocks.LAVA, HeatSourceDef.builder("minecraft:lava")
                .heater().passive().surfaceTemp(700.0f).conductivity(0.07f)
                .spread(0.90f).phaseTemp(300.0f).drainRate(0.0015f).restoreRate(0.0015f)
                .depletedBlock("minecraft:magma_block").directHeatBoost(3.0f).build(),
                state -> state.getValue(LiquidBlock.LEVEL) == 0);

        register(Blocks.LAVA, HeatSourceDef.builder("minecraft:flowing_lava")
                .heater().passive().surfaceTemp(550.0f).conductivity(0.06f)
                .spread(0.85f).phaseTemp(300.0f)
                .background().directHeatBoost(3.0f).build(),
                state -> state.getValue(LiquidBlock.LEVEL) > 0);


        // Огонь: в герметичной комнате тратит запас и прогорает (иначе горящий
        // незерк/песок душ грел бы комнату бесконечно). На улице живёт по ванили.
        register(Blocks.FIRE, HeatSourceDef.builder("minecraft:fire")
                .heater().passive().surfaceTemp(300.0f).conductivity(0.05f)
                .spread(0.60f).phaseTemp(0.0f).drainRate(0.0020f)
                .depletedBlock("minecraft:air").build(), state -> true);

        register(Blocks.SOUL_FIRE, HeatSourceDef.builder("minecraft:soul_fire")
                .heater().passive().surfaceTemp(400.0f).conductivity(0.05f)
                .spread(0.55f).phaseTemp(0.0f).drainRate(0.0020f)
                .depletedBlock("minecraft:air").build(), state -> true);


        register(Blocks.MAGMA_BLOCK, HeatSourceDef.builder("minecraft:magma_block")
                .heater().passive().surfaceTemp(450.0f).conductivity(0.03f)
                .spread(0.65f).phaseTemp(150.0f).drainRate(0.0015f).restoreRate(0.0010f)
                .depletedBlock("minecraft:basalt").build(),
                state -> true);


        cooler(Blocks.ICE, "minecraft:ice", 0.0f, 0.30f, 0.50f, 0.005f, "minecraft:water");

        cooler(Blocks.PACKED_ICE, "minecraft:packed_ice", -20.0f, 0.30f, 0.45f, 0.005f, "minecraft:ice");

        cooler(Blocks.BLUE_ICE, "minecraft:blue_ice", -35.0f, 0.40f, 0.40f, 0.004f, "minecraft:packed_ice");


        register(Blocks.WATER, HeatSourceDef.builder("minecraft:water")
                .heater().passive().surfaceTemp(20.0f).conductivity(0.01f)
                .spread(0.40f).phaseTemp(0.0f).drainRate(0.0005f)
                .depletedBlock("minecraft:ice").build(), state -> true);
    }

    private static void registerModMachines() {


        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.HEATER.get(),
                machine("trd:heater", 0.05f, 1600.0f, 0.40f, 200.0f, 1600.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.BOILER.get(),
                machine("trd:boiler", 0.25f, 600.0f, 0.70f, 80.0f, 600.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.SMELTER.get(),
                machine("trd:smelter", 0.05f, 1600.0f, 0.45f, 300.0f, 1600.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.COCCER_OVEN.get(),
                machine("trd:coking_oven", 0.03f, 2700.0f, 0.50f, 300.0f, 2700.0f));

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.SMALL_SMELTER.get(),
                machine("trd:small_smelter", 0.015f, 1100.0f, 0.50f, 200.0f, 1100.0f));


        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.CHEMICAL_PLANT_HEATER.get(),
                HeatSourceDef.builder("trd:chemical_plant_heater")
                        .heater().active().surfaceTemp(100.0f).conductivity(0.08f)
                        .spread(0.65f).deviceScale(50.0f, 100.0f)
                        .dynamicConductivity().warmup(200)
                        .build());

        HeatSourceRegistry.registerIdOnly(com.trd.block.basic.ModBlocks.ELECTRO_FURNACE.get(),
                HeatSourceDef.builder("trd:electro_furnace")
                        .heater().active().surfaceTemp(1200.0f).conductivity(0.015f)
                        .spread(0.55f).deviceScale(1.0f, 1.0f)
                        .dynamicConductivity().warmup(100)
                        .build());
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
     * Ванильная печь: проводимость {@code k} задаёт отдачу ({@code temp × k})
     * и радиус. Печи — приборы вкл/выкл без собственного прогрева, поэтому
     * проводимость динамическая: полная отдача за 200 тиков (10 секунд).
     */
    private static void furnace(Block block, String id, float conductivity, float temp, float spread) {
        register(block, HeatSourceDef.builder(id)
                .heater().active().surfaceTemp(temp).conductivity(conductivity)
                .spread(spread).dynamicConductivity().warmup(200).build(),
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
     * Прибор мода с собственным постепенным прогревом: {@code k} — проводимость
     * (отдача = {@code temp × k}), {@code temp} — паспортная температура,
     * {@code spread} — форма спада, {@code scaleMin..scaleMax} — диапазон шкалы.
     * Проводимость фиксированная: разгон такой машины делает её собственная
     * температура (через {@code powerAt}).
     */
    private static HeatSourceDef machine(String id, float conductivity, float temp, float spread,
                                         float scaleMin, float scaleMax) {
        return HeatSourceDef.builder(id)
                .heater().active().surfaceTemp(temp).conductivity(conductivity)
                .spread(spread)
                .deviceScale(scaleMin, scaleMax)
                .build();
    }

    /** Проверка, что блок является источником тепла (для диагностики). */
    public static boolean isVanillaSource(BlockState state) {
        return HeatSourceRegistry.resolveState(state) != null;
    }
}
