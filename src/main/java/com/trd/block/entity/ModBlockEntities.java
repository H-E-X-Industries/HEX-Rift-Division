package com.trd.block.entity;

import com.trd.block.basic.ModBlocks;
import com.trd.block.entity.nature.climate.AtmosphericScannerBlockEntity;
import com.trd.block.entity.nature.climate.ElectricThermometerBlockEntity;
import com.trd.block.entity.nature.climate.InsulationControllerBlockEntity;
import com.trd.block.entity.nature.climate.MercuryThermometerBlockEntity;
import com.trd.block.entity.industrial.rotation.MillstoneBlockEntity;
import com.trd.main.MainRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.function.Supplier;

public class ModBlockEntities {
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MainRegistry.MOD_ID);

    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.multiblock.system.MultiblockPartEntity>> MULTIBLOCK_PART = BLOCK_ENTITIES.register("multiblock_part", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(com.trd.multiblock.system.MultiblockPartEntity::new, com.trd.block.basic.ModBlocks.MULTIBLOCK_PART.get()).build(null));


    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.energy.ElectricFurnaceBlockEntity>> ELECTRIC_FURNACE_BE = BLOCK_ENTITIES.register("electric_furnace", () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.energy.ElectricFurnaceBlockEntity::new, ModBlocks.ELECTRO_FURNACE.get()).build(null));

    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.block.entity.industrial.fluids.FluidBarrelBlockEntity>> FLUID_BARREL_BE =
            BLOCK_ENTITIES.register("fluid_barrel_be", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.fluids.FluidBarrelBlockEntity::new,
                    com.trd.block.basic.ModBlocks.CORRUPTED_BARREL.get(),
                    com.trd.block.basic.ModBlocks.LEAKING_BARREL.get(),
                    com.trd.block.basic.ModBlocks.IRON_BARREL.get(),
                    com.trd.block.basic.ModBlocks.STEEL_BARREL.get(),
                    com.trd.block.basic.ModBlocks.LEAD_BARREL.get()
            ).build(null));

    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.block.entity.industrial.fluids.ValveBlockEntity>> VALVE_BE =
            BLOCK_ENTITIES.register("valve_be", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(com.trd.block.entity.industrial.fluids.ValveBlockEntity::new, com.trd.block.basic.ModBlocks.VALVE.get()).build(null));
    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.block.entity.industrial.fluids.LowPressureSteamCondenserBlockEntity>> LOW_PRESSURE_STEAM_CONDENSER_BE = BLOCK_ENTITIES.register("low_pressure_steam_condenser_be", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(com.trd.block.entity.industrial.fluids.LowPressureSteamCondenserBlockEntity::new, com.trd.block.basic.ModBlocks.LOW_PRESSURE_STEAM_CONDENSER.get()).build(null));
    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.block.entity.industrial.fluids.WaterPumpBlockEntity>> WATER_PUMP_BE = BLOCK_ENTITIES.register("water_pump_be", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(com.trd.block.entity.industrial.fluids.WaterPumpBlockEntity::new, com.trd.block.basic.ModBlocks.WATER_PUMP.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.drilling.MudCrossBlockEntity>> MUD_CROSS_BE = BLOCK_ENTITIES.register("mud_cross_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.drilling.MudCrossBlockEntity::new, ModBlocks.MUD_CROSS.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.drilling.RotaryTableBlockEntity>> ROTARY_TABLE_BE = BLOCK_ENTITIES.register("rotary_table_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.drilling.RotaryTableBlockEntity::new, ModBlocks.ROTARY_TABLE.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.drilling.PipeDrumBlockEntity>> PIPE_DRUM_BE = BLOCK_ENTITIES.register("pipe_drum_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.drilling.PipeDrumBlockEntity::new, ModBlocks.PIPE_DRUM.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.drilling.DrillPipeBlockEntity>> DRILL_PIPE_BE = BLOCK_ENTITIES.register("drill_pipe_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.drilling.DrillPipeBlockEntity::new, ModBlocks.DRILL_PIPE.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.drilling.DerrickCollisionBlockEntity>> DERRICK_COLLISION_BE = BLOCK_ENTITIES.register("derrick_collision_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.drilling.DerrickCollisionBlockEntity::new, ModBlocks.DERRICK_COLLISION.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlockEntity>> THREE_PHASE_SEPARATOR_BE = BLOCK_ENTITIES.register("3separator_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlockEntity::new, ModBlocks.THREE_PHASE_SEPARATOR.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.compressor.CompressorBlockEntity>> COMPRESSOR_BE = BLOCK_ENTITIES.register("compressor_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.compressor.CompressorBlockEntity::new, ModBlocks.COMPRESSOR.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.heaters.HeaterBlockEntity>> HEATER_BE = BLOCK_ENTITIES.register("heater_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.heaters.HeaterBlockEntity::new, ModBlocks.HEATER.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.boiler.BoilerBlockEntity>> BOILER_BE = BLOCK_ENTITIES.register("boiler_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.boiler.BoilerBlockEntity::new, ModBlocks.BOILER.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.steam_engine.SteamEngineBlockEntity>> STEAM_ENGINE_BE = BLOCK_ENTITIES.register("steam_engine_be", () -> BlockEntityType.Builder.of(com.trd.multiblock.industrial.steam_engine.SteamEngineBlockEntity::new, ModBlocks.STEAM_ENGINE.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.rotation.StatorBlockEntity>> STATOR_BE = BLOCK_ENTITIES.register("stator_be", () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.rotation.StatorBlockEntity::new, ModBlocks.STATOR_BLOCK.get()).build(null));
    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.block.entity.industrial.fluids.PaintablePipeBlockEntity>> PAINTABLE_PIPE_BE = BLOCK_ENTITIES.register("paintable_pipe_be", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(com.trd.block.entity.industrial.fluids.PaintablePipeBlockEntity::new, com.trd.block.basic.ModBlocks.PAINTABLE_PIPE.get()).build(null));
    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.block.entity.industrial.fluids.FluidPipeBlockEntity>> FLUID_PIPE_BE = BLOCK_ENTITIES.register("fluid_pipe_be", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.fluids.FluidPipeBlockEntity::new,
                    com.trd.block.basic.ModBlocks.BRONZE_FLUID_PIPE.get(),
                    com.trd.block.basic.ModBlocks.STEEL_FLUID_PIPE.get(),
                    com.trd.block.basic.ModBlocks.LEAD_FLUID_PIPE.get(),
                    com.trd.block.basic.ModBlocks.TUNGSTEN_FLUID_PIPE.get(),
                    com.trd.block.basic.ModBlocks.PAINTABLE_PIPE.get()
            ).build(null));

    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.multiblock.industrial.fueltanks.FuelTankBlockEntity>> FUEL_TANK_BE =
            BLOCK_ENTITIES.register("fuel_tank_be", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.fueltanks.FuelTankBlockEntity::new,
                    com.trd.block.basic.ModBlocks.FUEL_TANK_BIG.get()
            ).build(null));

    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.multiblock.industrial.fueltanks.small.FuelTankSmallBlockEntity>> FUEL_TANK_SMALL_BE =
            BLOCK_ENTITIES.register("fuel_tank_small_be", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.fueltanks.small.FuelTankSmallBlockEntity::new,
                    com.trd.block.basic.ModBlocks.FUEL_TANK_SMALL.get()
            ).build(null));

    public static final java.util.function.Supplier<net.minecraft.world.level.block.entity.BlockEntityType<com.trd.block.entity.nature.conglomerate.ConglomerateBlockEntity>> CONGLOMERATE =
            BLOCK_ENTITIES.register("conglomerate", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
                    com.trd.block.entity.nature.conglomerate.ConglomerateBlockEntity::new,
                    com.trd.block.basic.ModBlocks.CONGLOMERATE.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.nature.hive.DepthWormNestBlockEntity>> DEPTH_WORM_NEST =
            BLOCK_ENTITIES.register("depth_worm_nest",
                    () -> BlockEntityType.Builder.of(com.trd.block.entity.nature.hive.DepthWormNestBlockEntity::new,
                            ModBlocks.DEPTH_WORM_NEST.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.nature.hive.HiveSoilBlockEntity>> HIVE_SOIL =
            BLOCK_ENTITIES.register("hive_soil", () ->
                    BlockEntityType.Builder.of(com.trd.block.entity.nature.hive.HiveSoilBlockEntity::new, ModBlocks.HIVE_SOIL.get())
                            .build(null)
            );


    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.energy.MachineBatteryBlockEntity>> MACHINE_BATTERY_BE = BLOCK_ENTITIES.register("machine_battery_be", () -> { net.minecraft.world.level.block.Block[] validBlocks = ModBlocks.BATTERY_BLOCKS.stream().map(java.util.function.Supplier::get).toArray(net.minecraft.world.level.block.Block[]::new); return BlockEntityType.Builder.of(com.trd.block.entity.industrial.energy.MachineBatteryBlockEntity::new, validBlocks).build(null); });
    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.energy.WireBlockEntity>> WIRE_BE = BLOCK_ENTITIES.register("wire_be", () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.energy.WireBlockEntity::new, ModBlocks.WIRE_COATED.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.energy.ConverterBlockEntity>> CONVERTER_BE = BLOCK_ENTITIES.register("converter_be", () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.energy.ConverterBlockEntity::new, ModBlocks.CONVERTER_BLOCK.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.energy.SwitchBlockEntity>> SWITCH_BE = BLOCK_ENTITIES.register("switch_be", () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.energy.SwitchBlockEntity::new, ModBlocks.SWITCH.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.energy.ConnectorBlockEntity>> CONNECTOR_BE = BLOCK_ENTITIES.register("connector", () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.energy.ConnectorBlockEntity::new, ModBlocks.CONNECTOR.get(), ModBlocks.MEDIUM_CONNECTOR.get(), ModBlocks.LARGE_CONNECTOR.get()).build(null));
    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.energy.PaintableWireBlockEntity>> PAINTABLE_WIRE_BE = BLOCK_ENTITIES.register("paintable_wire_be", () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.energy.PaintableWireBlockEntity::new, ModBlocks.PAINTABLE_WIRE.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.conveyors.ConveyorBufferBlockEntity>> CONVEYOR_BUFFER_BE =
            BLOCK_ENTITIES.register("conveyor_buffer", () -> BlockEntityType.Builder.of(
                    (pos, state) -> {
                        if (state.is(com.trd.block.basic.ModBlocks.CONVEYOR_IZVLEKATEL.get()))
                            return new com.trd.block.entity.industrial.conveyors.ConveyorBufferBlockEntity(pos, state, com.trd.block.entity.industrial.conveyors.ConveyorBufferBlockEntity.Mode.EXTRACTOR);
                        return new com.trd.block.entity.industrial.conveyors.ConveyorBufferBlockEntity(pos, state, com.trd.block.entity.industrial.conveyors.ConveyorBufferBlockEntity.Mode.INSERTER);
                    },
                    com.trd.block.basic.ModBlocks.CONVEYOR_VSTAVSHIK.get(),
                    com.trd.block.basic.ModBlocks.CONVEYOR_IZVLEKATEL.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.conveyors.ConveyorBlockEntity>> CONVEYOR_BE =
            BLOCK_ENTITIES.register("conveyor",
                    () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.conveyors.ConveyorBlockEntity::new, com.trd.block.basic.ModBlocks.CONVEYOR.get(), com.trd.block.basic.ModBlocks.CONVEYOR_ELEVATOR.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.conveyors.SortirovshikBlockEntity>> SORTIROVSHIK_BE =
            BLOCK_ENTITIES.register("sortirovshik_be",
                    () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.conveyors.SortirovshikBlockEntity::new, com.trd.block.basic.ModBlocks.SORTIROVSHIK.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<MillstoneBlockEntity>> MILLSTONE = BLOCK_ENTITIES.register("millstone",
            () -> BlockEntityType.Builder.of(MillstoneBlockEntity::new, ModBlocks.MILLSTONE.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.OpticMicroscopeBlockEntity>> OPTIC_MICROSCOPE_BE =
            BLOCK_ENTITIES.register("optic_microscope_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.OpticMicroscopeBlockEntity::new,
                    com.trd.block.basic.ModBlocks.OPTIC_MICROSCOPE.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.rotation.ShaftBlockEntity>> SHAFT_BE =
            BLOCK_ENTITIES.register("shaft_be", () -> {
                net.minecraft.world.level.block.Block[] validBlocks = ModBlocks.ALL_SHAFTS.stream().map(Supplier::get).toArray(net.minecraft.world.level.block.Block[]::new);
                return BlockEntityType.Builder.of(com.trd.block.entity.industrial.rotation.ShaftBlockEntity::new, validBlocks).build(null);
            });

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.rotation.BearingBlockEntity>> BEARING_BE =
            BLOCK_ENTITIES.register("bearing_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.rotation.BearingBlockEntity::new,
                    ModBlocks.BEARING_BLOCK.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.rotation.HandCrankBlockEntity>> HAND_CRANK_BE =
            BLOCK_ENTITIES.register("hand_crank_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.rotation.HandCrankBlockEntity::new,
                    ModBlocks.HAND_CRANK_BLOCK.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.rotation.ClutchBlockEntity>> CLUTCH_BE =
            BLOCK_ENTITIES.register("clutch_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.rotation.ClutchBlockEntity::new,
                    ModBlocks.CLUTCH.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.rotation.MotorElectroBlockEntity>> MOTOR_ELECTRO_BE =
            BLOCK_ENTITIES.register("motor_electro_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.rotation.MotorElectroBlockEntity::new,
                    ModBlocks.MOTOR_ELECTRO.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.rotation.TachometerBlockEntity>> TACHOMETER_BE =
            BLOCK_ENTITIES.register("tachometer_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.rotation.TachometerBlockEntity::new,
                    ModBlocks.TACHOMETER.get()
            ).build(null));

    // Metallurgy & Casting
    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.smelter.SmelterBlockEntity>> SMELTER_BE =
            BLOCK_ENTITIES.register("smelter_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.smelter.SmelterBlockEntity::new,
                    ModBlocks.SMELTER.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.ccmachine.CCMachineBlockEntity>> CC_MACHINE_BE =
            BLOCK_ENTITIES.register("cc_machine_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.ccmachine.CCMachineBlockEntity::new,
                    ModBlocks.CC_MACHINE.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.casting.CastingPotBlockEntity>> CASTING_POT =
            BLOCK_ENTITIES.register("casting_pot", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.casting.CastingPotBlockEntity::new,
                    ModBlocks.CASTING_POT.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.casting.SmallSmelterBlockEntity>> SMALL_SMELTER_BE =
            BLOCK_ENTITIES.register("small_smelter", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.casting.SmallSmelterBlockEntity::new,
                    ModBlocks.SMALL_SMELTER.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.casting.CastingDescentBlockEntity>> CASTING_DESCENT =
            BLOCK_ENTITIES.register("casting_descent", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.casting.CastingDescentBlockEntity::new,
                    ModBlocks.CASTING_DESCENT.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.drobitel.DrobitelBlockEntity>> DROBITEL_BE =
            BLOCK_ENTITIES.register("drobitel_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.drobitel.DrobitelBlockEntity::new,
                    ModBlocks.DROBITEL.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.centrifuge.CentrifugeMotorBlockEntity>> CENTRIFUGE_MOTOR_BE =
            BLOCK_ENTITIES.register("centrifuge_motor_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.centrifuge.CentrifugeMotorBlockEntity::new,
                    ModBlocks.CENTRIFUGE_MOTOR.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.centrifuge.conus.CentrifugeConusBlockEntity>> CENTRIFUGE_CONUS_BE =
            BLOCK_ENTITIES.register("centrifuge_conus_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.centrifuge.conus.CentrifugeConusBlockEntity::new,
                    ModBlocks.CENTRIFUGE_CONUS.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.centrifuge.cylinder.CentrifugeCylinderBlockEntity>> CENTRIFUGE_CYLINDER_BE =
            BLOCK_ENTITIES.register("centrifuge_cylinder_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.centrifuge.cylinder.CentrifugeCylinderBlockEntity::new,
                    ModBlocks.CENTRIFUGE_CYLINDER.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.vishelashivatel.VishelashivatelBlockEntity>> VISHELASHIVATEL_BE =
            BLOCK_ENTITIES.register("vishelashivatel_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.vishelashivatel.VishelashivatelBlockEntity::new,
                    ModBlocks.VISHELASHIVATEL.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.chemistry.ChemicalPlantReactionChamberBlockEntity>> CHEMICAL_PLANT_REACTION_CHAMBER_BE =
            BLOCK_ENTITIES.register("chemical_plant_reaction_chamber_be",
                    () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.chemistry.ChemicalPlantReactionChamberBlockEntity::new,
                            ModBlocks.CHEMICAL_PLANT_REACTION_CHAMBER.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.chemistry.ChemicalPlantPortBlockEntity>> CHEMICAL_PLANT_PORT_BE =
            BLOCK_ENTITIES.register("chemical_plant_port_be",
                    () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.chemistry.ChemicalPlantPortBlockEntity::new,
                            ModBlocks.CHEMICAL_PLANT_PORT.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.chemistry.ChemicalPlantHeaterBlockEntity>> CHEMICAL_PLANT_HEATER_BE =
            BLOCK_ENTITIES.register("chemical_plant_heater_be",
                    () -> BlockEntityType.Builder.of(com.trd.block.entity.industrial.chemistry.ChemicalPlantHeaterBlockEntity::new,
                            ModBlocks.CHEMICAL_PLANT_HEATER.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.coccer.CoccerOvenBlockEntity>> COCCER_OVEN_BE =
            BLOCK_ENTITIES.register("coccer_oven_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.coccer.CoccerOvenBlockEntity::new,
                    ModBlocks.COCCER_OVEN.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.stanok.StanokBlockEntity>> STANOK_BE =
            BLOCK_ENTITIES.register("stanok_be", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.stanok.StanokBlockEntity::new,
                    ModBlocks.STANOK.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.multiblock.industrial.steel_storage.SteelStorageBlockEntity>> STEEL_STORAGE_BE =
            BLOCK_ENTITIES.register("steel_storage", () -> BlockEntityType.Builder.of(
                    com.trd.multiblock.industrial.steel_storage.SteelStorageBlockEntity::new,
                    ModBlocks.STEEL_STORAGE.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.deco.BeamCollisionBlockEntity>> BEAM_COLLISION_BE =
            BLOCK_ENTITIES.register("beam_collision", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.deco.BeamCollisionBlockEntity::new,
                    ModBlocks.BEAM_COLLISION.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.weapons.TurretLightPlacerBlockEntity>> TURRET_LIGHT_PLACER_BE =
            BLOCK_ENTITIES.register("turret_light_placer", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
                    com.trd.block.entity.weapons.TurretLightPlacerBlockEntity::new,
                    ModBlocks.TURRET_LIGHT_PLACER.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.weapons.MissileTurretBlockEntity>> MISSILE_TURRET_BE =
            BLOCK_ENTITIES.register("missile_turret", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
                    com.trd.block.entity.weapons.MissileTurretBlockEntity::new,
                    ModBlocks.TROMBONE.get()).build(null));

    // ═══════════════════════════════════════════════════════
    // РЕДСТОУН-РАДИО
    // ═══════════════════════════════════════════════════════

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.redstone.RedstoneRadioTransmitterBlockEntity>> REDSTONE_RADIO_TRANSMITTER_BE =
            BLOCK_ENTITIES.register("redstone_radio_transmitter", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.redstone.RedstoneRadioTransmitterBlockEntity::new,
                    ModBlocks.REDSTONE_RADIO_TRANSMITTER.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.redstone.RedstoneRadioReceiverBlockEntity>> REDSTONE_RADIO_RECEIVER_BE =
            BLOCK_ENTITIES.register("redstone_radio_receiver", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.redstone.RedstoneRadioReceiverBlockEntity::new,
                    ModBlocks.REDSTONE_RADIO_RECEIVER.get()).build(null));

    // ═══════════════════════════════════════════════════════
    // КЛИМАТИЧЕСКАЯ СИСТЕМА
    // ═══════════════════════════════════════════════════════

    public static final java.util.function.Supplier<BlockEntityType<InsulationControllerBlockEntity>> INSULATION_CONTROLLER_BE =
            BLOCK_ENTITIES.register("insulation_controller", () -> BlockEntityType.Builder.of(
                    InsulationControllerBlockEntity::new,
                    ModBlocks.INSULATION_CONTROLLER.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<AtmosphericScannerBlockEntity>> ATMOSPHERIC_SCANNER_BE =
            BLOCK_ENTITIES.register("atmospheric_scanner", () -> BlockEntityType.Builder.of(
                    AtmosphericScannerBlockEntity::new,
                    ModBlocks.ATMOSPHERIC_SCANNER.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<MercuryThermometerBlockEntity>> THERMOMETER_MERC_BE =
            BLOCK_ENTITIES.register("thermometer_merc_be", () -> BlockEntityType.Builder.of(
                    MercuryThermometerBlockEntity::new,
                    ModBlocks.THERMOMETER_MERC.get()).build(null));

    public static final java.util.function.Supplier<BlockEntityType<ElectricThermometerBlockEntity>> ELECTRIC_THERMOMETER_BE =
            BLOCK_ENTITIES.register("electric_thermometer_be", () -> BlockEntityType.Builder.of(
                    ElectricThermometerBlockEntity::new,
                    ModBlocks.ELECTRIC_THERMOMETER_BLOCK.get()).build(null));

    // ═══════════════════════════════════════════════════════
    // СИСТЕМА ОСВІТЛЕННЯ (LIGHTING SYSTEM)
    // ═══════════════════════════════════════════════════════

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.lighting.SocketBlockEntity>> SOCKET_BE =
            BLOCK_ENTITIES.register("socket_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.lighting.SocketBlockEntity::new,
                    ModBlocks.EMPTY_SOCKET.get(),
                    ModBlocks.CARBON_LAMP.get(),
                    ModBlocks.TUNGSTEN_LAMP.get(),
                    ModBlocks.FLUORESCENT_LAMP.get(),
                    ModBlocks.LED_LAMP.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.lighting.FloodlightBlockEntity>> FLOODLIGHT_BE =
            BLOCK_ENTITIES.register("floodlight_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.lighting.FloodlightBlockEntity::new,
                    ModBlocks.FLOODLIGHT.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity>> LINEAR_FIXTURE_BE =
            BLOCK_ENTITIES.register("linear_fixture_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity::new,
                    ModBlocks.SINGLE_TUBE_FIXTURE.get(),
                    ModBlocks.DOUBLE_TUBE_FIXTURE.get()
            ).build(null));

    public static final java.util.function.Supplier<BlockEntityType<com.trd.block.entity.industrial.radio.PortableRadioBlockEntity>> PORTABLE_RADIO_BE =
            BLOCK_ENTITIES.register("portable_radio_be", () -> BlockEntityType.Builder.of(
                    com.trd.block.entity.industrial.radio.PortableRadioBlockEntity::new,
                    ModBlocks.PORTABLE_RADIO.get()
            ).build(null));

    public static void register(IEventBus eventBus) {
        BLOCK_ENTITIES.register(eventBus);
    }
}

