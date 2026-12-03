package com.trd.item;

import com.trd.api.tooltip.MachineTooltipHandler;
import com.trd.entity.weapons.grenades.GrenadeIfType;
import com.trd.entity.weapons.grenades.GrenadeType;
import com.trd.entity.ModEntities;
import com.trd.event.industrial.LiquidMetalItem;
import com.trd.event.industrial.SlagItem;
import com.trd.item.industrial.fluids.InfiniteFluidBarrelItem;
import com.trd.main.MainRegistry;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredItem;
import com.trd.block.basic.ModBlocks;

public class ModItems {
    public static final DeferredRegister.Items ITEMS = 
            DeferredRegister.createItems(MainRegistry.MOD_ID);

    // Простые предметы (без кастомной логики)
    public static final DeferredItem<Item> IRON_PLATE = ITEMS.register("iron_plate",
            () -> new Item(new Item.Properties()));
    
    public static final DeferredItem<Item> ALUMINUM_PLATE = ITEMS.register("aluminum_plate",
            () -> new Item(new Item.Properties()));
            
    public static final DeferredItem<Item> STEEL_PLATE = ITEMS.register("steel_plate",
            () -> new Item(new Item.Properties()));
            
    public static final DeferredItem<Item> PROTECTOR_STEEL = ITEMS.register("protector_steel",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> PROTECTOR_LEAD = ITEMS.register("protector_lead",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> PROTECTOR_TUNGSTEN = ITEMS.register("protector_tungsten",
            () -> new Item(new Item.Properties()));
            
    public static final DeferredItem<Item> INDUSTRIAL_COPPER_PLATE = ITEMS.register("industrial_copper_plate",
            () -> new Item(new Item.Properties()));

    public static final DeferredItem<Item> TUNGSTEN_PLATE = ITEMS.register("tungsten_plate",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> LEAD_PLATE = ITEMS.register("lead_plate",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> GOLD_PLATE = ITEMS.register("gold_plate",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> TITANIUM_PLATE = ITEMS.register("titanium_plate",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> ALUMINA = ITEMS.register("alumina",
            () -> new Item(new Item.Properties()));
            
    public static final DeferredItem<Item> SEQUESTRUM = ITEMS.register("sequestrum",
            () -> new Item(new Item.Properties()));
            
    public static final DeferredItem<Item> SALT = ITEMS.register("salt",
            () -> new Item(new Item.Properties()));
            
    public static final DeferredItem<Item> SULFUR = ITEMS.register("sulfur",
            () -> new Item(new Item.Properties()));

    public static final DeferredItem<Item> BAUXITE_CHUNK = ITEMS.register("bauxite_chunk",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> BAUXITE_POWDER = ITEMS.register("bauxite_powder",
            () -> new Item(new Item.Properties()));

    public static final DeferredItem<Item> DOLOMITE_CHUNK = ITEMS.register("dolomite_chunk",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> DOLOMITE_POWDER = ITEMS.register("dolomite_powder",
            () -> new Item(new Item.Properties()));

    public static final DeferredItem<Item> LIMESTONE_CHUNK = ITEMS.register("limestone_chunk",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> LIMESTONE_POWDER = ITEMS.register("limestone_powder",
            () -> new Item(new Item.Properties()));

    public static final DeferredItem<Item> ASBESTOS = ITEMS.register("asbestos",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> TRASH = ITEMS.register("trash",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> BLACK_ASH = ITEMS.register("black_ash",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> SODA_CRYSTAL = ITEMS.register("soda_crystal",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> SODA = ITEMS.register("soda",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> ALUMINUM_HYDROXIDE = ITEMS.register("aluminum_hydroxide",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> QUICKLIME = ITEMS.register("quicklime",
            () -> new Item(new Item.Properties()));

    // Переносные аккумуляторы хранят энергию в компонентах стека — стакуются только по 1
    public static final DeferredItem<Item> CREATIVE_BATTERY = ITEMS.register("battery_creative", () -> new com.trd.item.industrial.energy.ItemCreativeBattery(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> BATTERY = ITEMS.register("battery", () -> new com.trd.item.industrial.energy.ModBatteryItem(new Item.Properties().stacksTo(1), 5000, 100, 100));
    public static final DeferredItem<Item> BATTERY_ADVANCED = ITEMS.register("battery_advanced", () -> new com.trd.item.industrial.energy.ModBatteryItem(new Item.Properties().stacksTo(1), 20000, 500, 500));
    public static final DeferredItem<Item> BATTERY_LITHIUM = ITEMS.register("battery_lithium", () -> new com.trd.item.industrial.energy.ModBatteryItem(new Item.Properties().stacksTo(1), 250000, 1000, 1000));
    public static final DeferredItem<Item> BATTERY_TRIXITE = ITEMS.register("battery_trixite", () -> new com.trd.item.industrial.energy.ModBatteryItem(new Item.Properties().stacksTo(1), 5000000, 40000, 200000));
    public static final DeferredItem<Item> ENERGY_CELL = ITEMS.register("energy_cell_basic", () -> new com.trd.item.industrial.energy.EnergyCellItem(new Item.Properties().stacksTo(1), 1000000, 5000, 5000));

    // Термометры: ртутный показывает столб ртути на левом HUD, электронный — цифровое значение температуры
    public static final DeferredItem<Item> MERCURY_THERMOMETER = ITEMS.register("mercury_thermometer", () -> new com.trd.item.climate.MercuryThermometerItem(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> ELECTRIC_THERMOMETER = ITEMS.register("electric_thermometer", () -> new com.trd.item.climate.ElectricThermometerItem(new Item.Properties().stacksTo(1), 10000, 100, 100));

    public static final DeferredItem<Item> WIRE_COIL = ITEMS.register("wire_coil", () -> new com.trd.item.industrial.energy.WireCoilItem(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> PRESS_CARRIAGE = ITEMS.register("press_carriage", () -> new Item(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> WIRE_CARRIAGE = ITEMS.register("wire_carriage", () -> new Item(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> FREZA_CARRIAGE = ITEMS.register("milling_carriage", () -> new Item(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> INDUSTRIAL_COPPER_WIRE = ITEMS.register("industrial_copper_wire", () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> GOLD_WIRE = ITEMS.register("gold_wire", () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> NEODYMIUM_WIRE = ITEMS.register("neodymium_wire", () -> new Item(new Item.Properties()));
    // =======================================================
    // LIGHTING SYSTEM
    // =======================================================
    public static final DeferredItem<net.minecraft.world.item.BlockItem> EMPTY_SOCKET =
            ITEMS.register("empty_socket", () -> new net.minecraft.world.item.BlockItem(
                    com.trd.block.basic.ModBlocks.EMPTY_SOCKET.get(), new Item.Properties()));

    public static final DeferredItem<com.trd.item.industrial.lighting.LampItem> CARBON_LAMP =
            ITEMS.register("carbon_lamp", () -> new com.trd.item.industrial.lighting.LampItem(
                    com.trd.block.basic.ModBlocks.CARBON_LAMP.get(), new Item.Properties().stacksTo(16)));

    public static final DeferredItem<com.trd.item.industrial.lighting.LampItem> TUNGSTEN_LAMP =
            ITEMS.register("tungsten_lamp", () -> new com.trd.item.industrial.lighting.LampItem(
                    com.trd.block.basic.ModBlocks.TUNGSTEN_LAMP.get(), new Item.Properties().stacksTo(16)));

    public static final DeferredItem<com.trd.item.industrial.lighting.LampItem> FLUORESCENT_LAMP =
            ITEMS.register("fluorescent_lamp", () -> new com.trd.item.industrial.lighting.LampItem(
                    com.trd.block.basic.ModBlocks.FLUORESCENT_LAMP.get(), new Item.Properties().stacksTo(16)));

    public static final DeferredItem<com.trd.item.industrial.lighting.LampItem> LED_LAMP =
            ITEMS.register("led_lamp", () -> new com.trd.item.industrial.lighting.LampItem(
                    com.trd.block.basic.ModBlocks.LED_LAMP.get(), new Item.Properties().stacksTo(16)));

    public static final DeferredItem<net.minecraft.world.item.BlockItem> SINGLE_TUBE_FIXTURE =
            ITEMS.register("single_tube_fixture", () -> new net.minecraft.world.item.BlockItem(
                    com.trd.block.basic.ModBlocks.SINGLE_TUBE_FIXTURE.get(), new Item.Properties()));

    public static final DeferredItem<net.minecraft.world.item.BlockItem> DOUBLE_TUBE_FIXTURE =
            ITEMS.register("double_tube_fixture", () -> new net.minecraft.world.item.BlockItem(
                    com.trd.block.basic.ModBlocks.DOUBLE_TUBE_FIXTURE.get(), new Item.Properties()));

    public static final DeferredItem<com.trd.item.industrial.lighting.LinearTubeItem> FLUORESCENT_TUBE =
            ITEMS.register("fluorescent_tube", () -> new com.trd.item.industrial.lighting.LinearTubeItem(
                    com.trd.block.basic.industrial.lighting.LinearTubeType.FLUORESCENT, new Item.Properties().stacksTo(16)));

    public static final DeferredItem<com.trd.item.industrial.lighting.LinearTubeItem> LED_TUBE =
            ITEMS.register("led_tube", () -> new com.trd.item.industrial.lighting.LinearTubeItem(
                    com.trd.block.basic.industrial.lighting.LinearTubeType.LED, new Item.Properties().stacksTo(16)));

    public static final DeferredItem<net.minecraft.world.item.BlockItem> FLOODLIGHT =
            ITEMS.register("floodlight", () -> new net.minecraft.world.item.BlockItem(
                    com.trd.block.basic.ModBlocks.FLOODLIGHT.get(), new Item.Properties()));

    public static final DeferredItem<Item> SCREWDRIVER = ITEMS.register("screwdriver", () -> new com.trd.item.industrial.tools.ScrewdriverItem(new Item.Properties().stacksTo(1)));

    // New items
    public static final DeferredItem<Item> CINNABAR = ITEMS.register("cinnabar", () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> FLUORITE = ITEMS.register("fluorite", () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> CONGLOMERATE_POWDER = ITEMS.register("conglomerate_powder", () -> new Item(new Item.Properties()));
    
    public static final DeferredItem<Item> CONGLOMERATE_CHUNK = ITEMS.register("conglomerate_chunk", () -> new com.trd.item.nature.conglomerates.ConglomerateItem(new Item.Properties()));
    public static final DeferredItem<Item> OIL_ROCK_CHUNK = ITEMS.register("oil_rock_chunk", () -> new com.trd.item.nature.oil.OilRockChunkItem(new Item.Properties()));
    public static final DeferredItem<Item> FRACTION_CHUNK = ITEMS.register("ore_fraction", () -> new com.trd.item.nature.conglomerates.FractionChunkItem(new Item.Properties()));
    public static final DeferredItem<Item> METAL_PIECE = ITEMS.register("metal_piece", () -> new com.trd.item.nature.conglomerates.MetalPieceItem(new Item.Properties()));

    // Fluid Containers
    public static final DeferredItem<Item> PIPETTE = ITEMS.register("pipette",
            () -> new com.trd.item.industrial.fluids.FluidContainerItem(new Item.Properties().stacksTo(1), 50, 80, 100));
    public static final DeferredItem<Item> PIPETTE_IDUSTRIAL = ITEMS.register("pipette_industrial",
            () -> new com.trd.item.industrial.fluids.FluidContainerItem(new Item.Properties().stacksTo(1), 100, 240, 270));

    public static final DeferredItem<Item> HAMMER = ITEMS.register("hammer",
            () -> new com.trd.item.industrial.fluids.HammerItem());

    public static final DeferredItem<Item> HARD_ROCK = ITEMS.register("hard_rock",
            () -> new Item(new Item.Properties()));

    public static final net.neoforged.neoforge.registries.DeferredItem<net.minecraft.world.item.Item> FLUID_IDENTIFIER = ITEMS.register("fluid_identifier", () -> new com.trd.item.industrial.fluids.FluidIdentifierItem(new net.minecraft.world.item.Item.Properties().stacksTo(1)));
    public static final net.neoforged.neoforge.registries.DeferredItem<net.minecraft.world.item.Item> INFINITE_FLUID_BARREL = ITEMS.register("infinite_fluid_barrel", () -> new InfiniteFluidBarrelItem(new net.minecraft.world.item.Item.Properties().stacksTo(1)));
    public static final net.neoforged.neoforge.registries.DeferredItem<net.minecraft.world.item.Item> FLUID_TANK_IRON = ITEMS.register("fluid_tank_iron", () -> new com.trd.item.industrial.fluids.FluidContainerItem(new net.minecraft.world.item.Item.Properties().stacksTo(16), 1000, 80, 1050));
    // Metallurgy & Casting
    public static final DeferredItem<Item> SLAG = ITEMS.register("slag",
            () -> new SlagItem(new Item.Properties()));
    public static final DeferredItem<Item> POKER = ITEMS.register("poker",
            () -> new com.trd.item.industrial.tools.PokerItem(new Item.Properties().durability(250)));
    public static final DeferredItem<Item> LIQUID_METAL = ITEMS.register("liquid_metal",
            () -> new LiquidMetalItem(new Item.Properties()));

    public static final DeferredItem<Item> CAST_PICKAXE_IRON_BASE = ITEMS.register("cast_pickaxe_iron_base",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> CAST_PICKAXE_STEEL_BASE = ITEMS.register("cast_pickaxe_steel_base",
            () -> new Item(new Item.Properties()));

    public static final DeferredItem<Item> MOLD_INGOT = ITEMS.register("mold_ingot",
            () -> new Item(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> MOLD_PLATE = ITEMS.register("mold_plate",
            () -> new Item(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> MOLD_PICKAXE = ITEMS.register("mold_pickaxe",
            () -> new Item(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> MOLD_EMPTY = ITEMS.register("mold_empty",
            () -> new Item(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> MOLD_NUGGET = ITEMS.register("mold_nugget",
            () -> new Item(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> MOLD_BLOCK = ITEMS.register("mold_block",
            () -> new Item(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<Item> SMELTER_ITEM = ITEMS.register("smelter",
            () -> new com.trd.multiblock.system.MultiblockBlockItem(ModBlocks.SMELTER.get(), new Item.Properties()));
    public static final DeferredItem<Item> CC_MACHINE_ITEM = ITEMS.register("cc_machine",
            () -> new com.trd.multiblock.system.MultiblockBlockItem(ModBlocks.CC_MACHINE.get(), new Item.Properties()));
    public static final DeferredItem<Item> DROBITEL_ITEM = ITEMS.register("ore_crusher",
            () -> new com.trd.multiblock.system.MultiblockBlockItem(ModBlocks.DROBITEL.get(), new Item.Properties()));
    public static final DeferredItem<Item> VISHELASHIVATEL_ITEM = ITEMS.register("ore_leacher",
            () -> new com.trd.multiblock.system.MultiblockBlockItem(ModBlocks.VISHELASHIVATEL.get(), new Item.Properties()));

    public static final DeferredItem<Item> BLADE = ITEMS.register("blade",
            () -> new com.trd.item.industrial.tools.BladeItem(new Item.Properties().stacksTo(1)));

    // Cast Pickaxes
    public static final DeferredItem<Item> CAST_PICKAXE_IRON = ITEMS.register("cast_pickaxe_iron",
            () -> new com.trd.item.industrial.tools.cast_pickaxes.materials.CastPickaxeIronItem(new Item.Properties().stacksTo(1)));
    public static final DeferredItem<Item> CAST_PICKAXE_STEEL = ITEMS.register("cast_pickaxe_steel",
            () -> new com.trd.item.industrial.tools.cast_pickaxes.materials.CastPickaxeSteelItem(new Item.Properties().stacksTo(1)));

    // Rotation / Kinetic Items
    public static final DeferredItem<Item> BELT = ITEMS.register("belt",
            () -> new com.trd.item.industrial.rotation.BeltItem(new Item.Properties()));
    public static final DeferredItem<Item> PULLEY = ITEMS.register("pulley",
            () -> new com.trd.item.industrial.rotation.PulleyItem(new Item.Properties(), 1, 12,
                    com.trd.api.industiral.rotation.ShaftMaterial.IRON,
                    com.trd.api.industiral.rotation.ShaftDiameter.LIGHT,
                    com.trd.api.industiral.rotation.ShaftDiameter.MEDIUM));

    public static final DeferredItem<Item> BEVEL_GEAR = ITEMS.register("bevel_gear",
            () -> new com.trd.item.industrial.rotation.BevelGearItem(new Item.Properties(), com.trd.api.industiral.rotation.ShaftMaterial.STEEL));

    public static final DeferredItem<Item> GEAR1_STEEL = ITEMS.register("steel_gear_small",
            () -> new com.trd.item.industrial.rotation.GearItem(new Item.Properties(), 1, com.trd.api.industiral.rotation.ShaftMaterial.STEEL));

    public static final DeferredItem<Item> GEAR2_STEEL = ITEMS.register("steel_gear_medium",
            () -> new com.trd.item.industrial.rotation.GearItem(new Item.Properties(), 2, com.trd.api.industiral.rotation.ShaftMaterial.STEEL));

    public static final DeferredItem<Item> COPPER_COIL = ITEMS.register("copper_coil",
            () -> new com.trd.item.industrial.energy.StatorCoilItem(new Item.Properties().stacksTo(64), "copper", 1, 500, 20, 3.0f));

    public static final DeferredItem<Item> FLYWHEEL_LIGHT = ITEMS.register("flywheel_light",
            () -> new com.trd.item.industrial.rotation.FlywheelItem(new Item.Properties(),
                    com.trd.api.industiral.rotation.ShaftDiameter.LIGHT,
                    com.trd.api.industiral.rotation.ShaftDiameter.MEDIUM));

    public static final DeferredItem<Item> COPPER_ROTOR = ITEMS.register("copper_rotor",
            () -> new com.trd.item.industrial.rotation.RotorItem(new Item.Properties()));

    public static final DeferredItem<Item> STATOR_ITEM = ITEMS.register("stator",
            () -> new com.trd.item.industrial.rotation.StatorMultiblockItem(ModBlocks.STATOR_BLOCK.get(), new Item.Properties()));

    public static final DeferredItem<Item> FUEL_ASH = ITEMS.register("fuel_ash",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> WOODEN_HANDLE = ITEMS.register("wooden_handle",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> ROPE = ITEMS.register("rope",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> LIGNITE = ITEMS.register("lignite",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> FIRE_SMES = ITEMS.register("fire_mixture",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> DOLOMITE_SMES = ITEMS.register("dolomite_mixture",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> FIREBRICK = ITEMS.register("firebrick",
            () -> new Item(new Item.Properties()));
    public static final DeferredItem<Item> REINFORCEDBRICK = ITEMS.register("reinforcedbrick",
            () -> new Item(new Item.Properties()));

    public static final DeferredItem<Item> BEAM_PLACER = ITEMS.register("beam_placer",
            () -> new com.trd.item.industrial.tools.BeamPlacerItem(new Item.Properties().stacksTo(1)));

    // =======================================================
    // ВЗРЫВЧАТКА
    // =======================================================

    public static final DeferredItem<Item> DETONATOR = ITEMS.register("detonator",
            () -> new com.trd.item.weapons.activators.DetonatorItem(new Item.Properties()));
    public static final DeferredItem<Item> RANGE_DETONATOR = ITEMS.register("range_detonator",
            () -> new com.trd.item.weapons.activators.RangeDetonatorItem(new Item.Properties()));

    static {
        com.trd.api.tooltip.MachineTooltipRegistry.register(DETONATOR, "tooltip.trd.machine.detonator.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(RANGE_DETONATOR, "tooltip.trd.machine.range_detonator.desc");
    }

    // =======================================================
    // ПАТРОНЫ
    // =======================================================

    /**
     * Патроны 20 мм, трассирующие и обычные.
     * <p>
     * Характеристики у пары одинаковые: различается только то, тянет ли пуля за
     * собой светящийся след. Всё, что определяет поведение боезаряда, задано
     * уроном и флагом пробития, а флаг трассера живёт отдельно и на игру не
     * влияет, кроме модели и яркости отрисовки.
     * <p>
     * <b>Про id.</b> Раньше патроны назывались {@code ammo_turret},
     * {@code ammo_turret_piercing} и так далее. Теперь они называются как свои
     * иконки: {@code turret_ammo}, {@code turret_ammo_ap},
     * {@code turret_ammo_tracer} и так далее. Это не косметика: патрон —
     * обычный предмет с двумерным спрайтом, и иконка обязана называться ровно
     * как его id ({@code models/item/<id>.json} →
     * {@code textures/item/ammo/<id>.png}), иначе нарисованные патроны остались
     * бы пустыми. Поэтому переименование id патрона обязано идти парой с
     * переименованием его иконки.
     * <p>
     * Фугасные патроны ({@code turret_ammo_he} и его трассирующая версия) идут
     * последней парой — см. ниже.
     */
    public static final DeferredItem<Item> TURRET_AMMO = ITEMS.register("turret_ammo",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 8.0f, 3.0f, false, false));
    public static final DeferredItem<Item> TURRET_AMMO_TRACER = ITEMS.register("turret_ammo_tracer",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 8.0f, 3.0f, false, true));
    public static final DeferredItem<Item> TURRET_AMMO_AP = ITEMS.register("turret_ammo_ap",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 12.0f, 3.0f, true, false));
    public static final DeferredItem<Item> TURRET_AMMO_AP_TRACER = ITEMS.register("turret_ammo_ap_tracer",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 12.0f, 3.0f, true, true));
    public static final DeferredItem<Item> TURRET_AMMO_HOLLOW = ITEMS.register("turret_ammo_hollow",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 8.0f, 3.0f, false, false));
    public static final DeferredItem<Item> TURRET_AMMO_HOLLOW_TRACER = ITEMS.register("turret_ammo_hollow_tracer",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 8.0f, 3.0f, false, true));
    public static final DeferredItem<Item> TURRET_AMMO_FIRE = ITEMS.register("turret_ammo_fire",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 6.0f, 3.0f, false, false));
    public static final DeferredItem<Item> TURRET_AMMO_FIRE_TRACER = ITEMS.register("turret_ammo_fire_tracer",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 6.0f, 3.0f, false, true));
    public static final DeferredItem<Item> TURRET_AMMO_RADIO = ITEMS.register("turret_ammo_radio",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 9.0f, 3.0f, false, false));
    public static final DeferredItem<Item> TURRET_AMMO_RADIO_TRACER = ITEMS.register("turret_ammo_radio_tracer",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 9.0f, 3.0f, false, true));
    public static final DeferredItem<Item> TURRET_AMMO_HE = ITEMS.register("turret_ammo_he",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 25.0f, 3.0f, false, false));
    public static final DeferredItem<Item> TURRET_AMMO_HE_TRACER = ITEMS.register("turret_ammo_he_tracer",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 25.0f, 3.0f, false, true));
    public static final DeferredItem<Item> TURRET_AMMO_HE_SAVE = ITEMS.register("turret_ammo_he_low_charge",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 17.0f, 3.0f, false, false));
    public static final DeferredItem<Item> TURRET_AMMO_HE_SAVE_TRACER = ITEMS.register("turret_ammo_he_low_charge_tracer",
            () -> new com.trd.item.weapons.ammo.AmmoTurretItem(new Item.Properties(), 17.0f, 3.0f, false, true));

    // =======================================================
    // СНАРЯДЫ
    // =======================================================

    // =======================================================
    // ПУШКА
    // =======================================================

    public static final DeferredItem<Item> MACHINEGUN = ITEMS.register("machinegun",
            () -> new com.trd.item.weapons.guns.MachineGunItem(new Item.Properties().stacksTo(1)));

    static {
        com.trd.api.tooltip.MachineTooltipRegistry.register(MACHINEGUN, "tooltip.trd.machine.machinegun.desc");
    }

    // =======================================================
    // ТУРЕЛИ
    // =======================================================

    // Предмет-форма блока-буфера (turret_light_placer) регистрируется в ModBlocks:
    // helper registerBlock всегда вешает обычный BlockItem, а нужен кастомный
    // TurretLightPlacerBlockItem (GeoItem). Вкладка берёт ModBlocks.TURRET_LIGHT_PLACER.get().
    public static final DeferredItem<Item> TURRET_LIGHT_PORTATIVE_PLACER = ITEMS.register("portable_turret_light_placer",
            () -> new com.trd.item.weapons.turrets.TurretLightPortativePlacer(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<Item> PIG_TURRET_PLACER = ITEMS.register("pig_turret_placer",
            () -> new com.trd.item.weapons.turrets.PigTurretPlacerItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<Item> TURRET_CHIP = ITEMS.register("turret_chip",
            () -> new com.trd.item.weapons.turrets.TurretChipItem(new Item.Properties()));

    static {
        com.trd.api.tooltip.MachineTooltipRegistry.register(TURRET_LIGHT_PORTATIVE_PLACER, "tooltip.trd.machine.turret_portative.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(PIG_TURRET_PLACER, "tooltip.trd.machine.pig_turret.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(TURRET_CHIP, "tooltip.trd.machine.turret_chip.desc");
    }

    public static final DeferredItem<Item> MISSILE_100MM = ITEMS.register("missile_100mm_low_charge",
            () -> new com.trd.item.weapons.missiles.MissileItem(new Item.Properties(), "standard", 25.0f, 1.67f));
    public static final DeferredItem<Item> MISSILE_100MM_HE = ITEMS.register("missile_100mm_he",
            () -> new com.trd.item.weapons.missiles.MissileItem(new Item.Properties(), "he", 40.0f, 1.67f));
    public static final DeferredItem<Item> MISSILE_100MM_FIRE = ITEMS.register("missile_100mm_fire",
            () -> new com.trd.item.weapons.missiles.MissileItem(new Item.Properties(), "fire", 20.0f, 1.67f));

    // =======================================================
    // ГРАНАТЫ
    // =======================================================

    public static final DeferredItem<Item> GRAVITY_GRENADE = ITEMS.register("grenade_gravity",
            () -> new com.trd.item.weapons.grenades.GravityGrenadeItem(
                    new Item.Properties().stacksTo(16), ModEntities.GRAVITY_GRENADE_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADE = ITEMS.register("grenade",
            () -> new com.trd.item.weapons.grenades.GrenadeItem(new Item.Properties().stacksTo(16),
                    GrenadeType.STANDARD, ModEntities.GRENADE_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADEHE = ITEMS.register("grenade_he",
            () -> new com.trd.item.weapons.grenades.GrenadeItem(new Item.Properties().stacksTo(16),
                    GrenadeType.HE, ModEntities.GRENADEHE_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADEFIRE = ITEMS.register("grenade_fire",
            () -> new com.trd.item.weapons.grenades.GrenadeItem(new Item.Properties().stacksTo(16),
                    GrenadeType.FIRE, ModEntities.GRENADEFIRE_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADESLIME = ITEMS.register("grenade_slime",
            () -> new com.trd.item.weapons.grenades.GrenadeItem(new Item.Properties().stacksTo(16),
                    GrenadeType.SLIME, ModEntities.GRENADESLIME_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADESMART = ITEMS.register("grenade_smart",
            () -> new com.trd.item.weapons.grenades.GrenadeItem(new Item.Properties().stacksTo(16),
                    GrenadeType.SMART, ModEntities.GRENADESMART_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADE_IF = ITEMS.register("grenade_if",
            () -> new com.trd.item.weapons.grenades.GrenadeIfItem(new Item.Properties().stacksTo(16),
                    GrenadeIfType.GRENADE_IF, ModEntities.GRENADE_IF_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADE_IF_HE = ITEMS.register("grenade_if_he",
            () -> new com.trd.item.weapons.grenades.GrenadeIfItem(new Item.Properties().stacksTo(16),
                    GrenadeIfType.GRENADE_IF_HE, ModEntities.GRENADE_IF_HE_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADE_IF_SLIME = ITEMS.register("grenade_if_slime",
            () -> new com.trd.item.weapons.grenades.GrenadeIfItem(new Item.Properties().stacksTo(16),
                    GrenadeIfType.GRENADE_IF_SLIME, ModEntities.GRENADE_IF_SLIME_PROJECTILE.get()));

    public static final DeferredItem<Item> GRENADE_IF_FIRE = ITEMS.register("grenade_if_fire",
            () -> new com.trd.item.weapons.grenades.GrenadeIfItem(new Item.Properties().stacksTo(16),
                    GrenadeIfType.GRENADE_IF_FIRE, ModEntities.GRENADE_IF_FIRE_PROJECTILE.get()));

    /**
     * Все ударные гранаты.
     * <p>
     * Список один на всех нужен клиентскому рендереру предмета: у них одна
     * модель, один клип анимации и один набор вариантов текстуры, различается
     * только вид. Объявляется после всех четырёх, иначе последние были бы ещё
     * не инициализированы.
     */
    public static final java.util.List<DeferredItem<Item>> GRENADE_IF_ITEMS = java.util.List.of(
            GRENADE_IF, GRENADE_IF_HE, GRENADE_IF_SLIME, GRENADE_IF_FIRE);

    public static final DeferredItem<Item> GRENADE_NUC = ITEMS.register("grenade_nuc",
            () -> new com.trd.item.weapons.grenades.GrenadeNucItem(new Item.Properties().stacksTo(16),
                    ModEntities.GRENADE_NUC_PROJECTILE.get()));

    /**
     * Все обычные гранаты — те семь, что рисуются на общей glTF-модели ударной.
     * <p>
     * Нужен клиентскому рендереру предмета: у них одна модель и один клип
     * анимации, различаются только вид. Объявляется после всех семи, иначе
     * последние были бы ещё не инициализированы.
     * <p>
     * Это временный набор — своей графики у них нет, см.
     * {@code com.trd.client.gltf.item.grenades.ClassicGrenadeVariants}.
     */
    public static final java.util.List<DeferredItem<Item>> CLASSIC_GRENADE_ITEMS = java.util.List.of(
            GRAVITY_GRENADE, GRENADE, GRENADEHE, GRENADEFIRE, GRENADESLIME, GRENADESMART, GRENADE_NUC);

    // ЯЙЦА ПРИЗЫВА
    public static final DeferredItem<Item> DEPTH_WORM_SPAWN_EGG = ITEMS.register("depth_worm_spawn_egg",
            () -> new com.trd.item.mobs.DepthWormSpawnEggItem(new Item.Properties()));

    public static final DeferredItem<Item> DEPTH_WORM_BRUTAL_SPAWN_EGG = ITEMS.register("depth_worm_brutal_spawn_egg",
            () -> new com.trd.item.mobs.DepthWormBrutalSpawnEggItem(new Item.Properties()));

    static {
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADE, "tooltip.trd.grenade.standard.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADEHE, "tooltip.trd.grenade.he.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADEFIRE, "tooltip.trd.grenade.fire.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADESLIME, "tooltip.trd.grenade.slime.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADESMART, "tooltip.trd.grenade.smart.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADE_IF, "tooltip.trd.grenade_if.standard.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADE_IF_HE, "tooltip.trd.grenade_if.he.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADE_IF_FIRE, "tooltip.trd.grenade_if.fire.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADE_IF_SLIME, "tooltip.trd.grenade_if.slime.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRENADE_NUC, "tooltip.trd.grenade_nuc.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GRAVITY_GRENADE, "tooltip.trd.grenade_gravity.desc");
    }

    // =======================================================
    // МОБЫ
    // =======================================================

    public static final DeferredItem<Item> GRENADIER_ZOMBIE_SPAWN_EGG = ITEMS.register("grenadier_zombie_spawn_egg",
            () -> new net.minecraft.world.item.SpawnEggItem(ModEntities.GRENADIER_ZOMBIE.get(), 0x4C7F52, 0x8B0000,
                    new Item.Properties()));

    // =======================================================
    // БРОНЯ
    // =======================================================

    // 1.21.1: прочность больше не берётся из материала, её задаёт Item.Properties.
    // В 1.20.1 было 13 (слот HEAD) * 15 (durabilityMultiplier) = 195.
    public static final DeferredItem<Item> GRENADIER_GOGGLES = ITEMS.register("grenadier_goggles",
            () -> new com.trd.item.armor.GrenadierGogglesItem(
                    com.trd.item.armor.GrenadierArmorMaterial.GRENADIER,
                    net.minecraft.world.item.ArmorItem.Type.HELMET,
                    new Item.Properties().stacksTo(1).durability(
                            com.trd.item.armor.GrenadierArmorMaterial.DURABILITY)));

    // ═══════════════════════════════════════════════════════
    // ИНТЕРАКТИВНЫЕ ТУЛТИПЫ (Shift — подробное описание)
    // ═══════════════════════════════════════════════════════

    /**
     * Подробные описания предметов. Без записи здесь
     * {@link MachineTooltipHandler} не знает ключ перевода и
     * предмет не показывает подсказку «Зажми Shift».
     *
     * <p>Блоки регистрируются отдельно в {@link com.trd.block.basic.ModBlocks},
     * потому что часть из них заводится как отдельный {@code DeferredItem} блока,
     * а не как предмет из этого класса.
     *
     * <p>Сама функция {@code MachineTooltipRegistry.register} резолвит предмет
     * лениво, так что статический инициализатор не зависит от порядка регистрации.
     */
    static {
        // Металлургия и переработка
        com.trd.api.tooltip.MachineTooltipRegistry.register(SMELTER_ITEM, "tooltip.trd.machine.smelter.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(DROBITEL_ITEM, "tooltip.trd.machine.drobitel.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(BLADE, "tooltip.trd.machine.blade.desc");

        // Статор
        com.trd.api.tooltip.MachineTooltipRegistry.register(STATOR_ITEM, "tooltip.trd.machine.stator.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(COPPER_ROTOR, "tooltip.trd.machine.rotor.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(COPPER_COIL, "tooltip.trd.machine.stator_coil.desc");

        // Передаточные механизмы
        com.trd.api.tooltip.MachineTooltipRegistry.register(BEAM_PLACER, "tooltip.trd.machine.beam_placer.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(BELT, "tooltip.trd.machine.belt.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(FLYWHEEL_LIGHT, "tooltip.trd.machine.flywheel.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(PULLEY, "tooltip.trd.machine.pulley.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GEAR1_STEEL, "tooltip.trd.machine.gear.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(GEAR2_STEEL, "tooltip.trd.machine.gear.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(BEVEL_GEAR, "tooltip.trd.machine.bevel_gear.desc");

        // Электричество и жидкости
        com.trd.api.tooltip.MachineTooltipRegistry.register(ENERGY_CELL, "tooltip.trd.machine.energy_cell.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(WIRE_COIL, "tooltip.trd.machine.wire_coil.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(FLUID_IDENTIFIER, "tooltip.trd.machine.fluid_identifier.desc");

        // Инструменты и броня
        com.trd.api.tooltip.MachineTooltipRegistry.register(SCREWDRIVER, "tooltip.trd.machine.screwdriver.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(HAMMER, "tooltip.trd.machine.hammer.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(POKER, "tooltip.trd.machine.poker.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(PROTECTOR_STEEL, "tooltip.trd.machine.protector.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(PROTECTOR_LEAD, "tooltip.trd.machine.protector.desc");
        com.trd.api.tooltip.MachineTooltipRegistry.register(PROTECTOR_TUNGSTEN, "tooltip.trd.machine.protector.desc");
    }

    public static void register(IEventBus eventBus) {
        ITEMS.register(eventBus);
    }
}
