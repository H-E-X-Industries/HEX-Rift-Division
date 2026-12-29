package com.trd.client;

import com.trd.block.basic.deco.ScorchedBasaltBlock;
import com.trd.block.basic.deco.CraterBasaltBlock;
import com.trd.block.entity.ModBlockEntities;
import com.trd.client.render.visual.MillstoneVisual;
import com.trd.client.render.flywheel.ModModels;
import com.trd.main.MainRegistry;
import dev.engine_room.flywheel.api.visual.BlockEntityVisual;
import dev.engine_room.flywheel.api.visualization.BlockEntityVisualizer;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.api.visualization.VisualizerRegistry;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;

@EventBusSubscriber(modid = MainRegistry.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public class ModClientSetup {

@SubscribeEvent
    public static void registerScreens(net.neoforged.neoforge.client.event.RegisterMenuScreensEvent event) {
        event.register(com.trd.menu.ModMenuTypes.MACHINE_BATTERY_MENU.get(), com.trd.client.overlay.gui.GUIMachineBattery::new);
        event.register(com.trd.menu.ModMenuTypes.ELECTRIC_FURNACE_MENU.get(), com.trd.client.overlay.gui.GUIElectricFurnace::new);
        event.register(com.trd.menu.ModMenuTypes.FLUID_BARREL_MENU.get(), com.trd.client.overlay.gui.GUIFluidBarrel::new);
        event.register(com.trd.menu.ModMenuTypes.FUEL_TANK_MENU.get(), com.trd.client.overlay.gui.GUIFuelTank::new);
        event.register(com.trd.menu.ModMenuTypes.CONVEYOR_BUFFER_MENU.get(), com.trd.client.overlay.gui.ConveyorBufferScreen::new);
        event.register(com.trd.menu.ModMenuTypes.SORTIROVSHIK_MENU.get(), com.trd.client.overlay.gui.GUISortirovshik::new);
        event.register(com.trd.menu.ModMenuTypes.OPTIC_MICROSCOPE_MENU.get(), com.trd.client.overlay.gui.GUIOpticMicroscope::new);
        event.register(com.trd.menu.ModMenuTypes.MOTOR_ELECTRO_MENU.get(), com.trd.client.overlay.gui.GUIMotorElectro::new);
        event.register(com.trd.menu.ModMenuTypes.HEATER_MENU.get(), com.trd.client.overlay.gui.GUIHeater::new);
        event.register(com.trd.menu.ModMenuTypes.SMELTER_MENU.get(), com.trd.client.overlay.gui.GUISmelter::new);
        event.register(com.trd.menu.ModMenuTypes.SMALL_SMELTER_MENU.get(), com.trd.client.overlay.gui.GUISmallSmelter::new);
        event.register(com.trd.menu.ModMenuTypes.CC_MACHINE_MENU.get(), com.trd.client.overlay.gui.GUICCMachine::new);
        event.register(com.trd.menu.ModMenuTypes.DROBITEL_MENU.get(), com.trd.client.overlay.gui.DrobitelScreen::new);
        event.register(com.trd.menu.ModMenuTypes.CENTRIFUGE_MENU.get(), com.trd.client.overlay.gui.CentrifugeScreen::new);
        event.register(com.trd.menu.ModMenuTypes.CENTRIFUGE_CYLINDER_MENU.get(), com.trd.client.overlay.gui.CentrifugeCylinderScreen::new);
        event.register(com.trd.menu.ModMenuTypes.VISHELASHIVATEL_MENU.get(), com.trd.client.overlay.gui.VishelashivatelScreen::new);
        event.register(com.trd.menu.ModMenuTypes.CHEMICAL_PLANT_PORT_MENU.get(), com.trd.client.overlay.gui.GUIChemicalPlantPort::new);
        event.register(com.trd.menu.ModMenuTypes.CHEMICAL_PLANT_REACTION_CHAMBER_MENU.get(), com.trd.client.overlay.gui.GUIChemicalPlantReactionChamber::new);
        event.register(com.trd.menu.ModMenuTypes.COCCER_OVEN_MENU.get(), com.trd.client.overlay.gui.CoccerOvenScreen::new);
        event.register(com.trd.menu.ModMenuTypes.STANOK_MENU.get(), com.trd.client.overlay.gui.GUIStanok::new);
        event.register(com.trd.menu.ModMenuTypes.STEEL_STORAGE_MENU.get(), com.trd.client.overlay.gui.SteelStorageScreen::new);
        event.register(com.trd.menu.ModMenuTypes.TURRET_AMMO_MENU.get(), com.trd.client.overlay.gui.GUITurretAmmo::new);
        event.register(com.trd.menu.ModMenuTypes.TROMBONE_MENU.get(), com.trd.client.overlay.gui.GUITrombone::new);
        event.register(com.trd.menu.ModMenuTypes.REDSTONE_RADIO_MENU.get(), com.trd.client.overlay.gui.GUIRedstoneRadio::new);
        event.register(com.trd.menu.ModMenuTypes.PORTABLE_RADIO_MENU.get(), com.trd.client.overlay.gui.PortableRadioScreen::new);
        event.register(com.trd.menu.ModMenuTypes.COMPRESSOR_MENU.get(), com.trd.client.overlay.gui.GUICompressor::new);
    }

    @SubscribeEvent
    public static void onRegisterShaders(net.neoforged.neoforge.client.event.RegisterShadersEvent event) {
        com.trd.client.render.ber.FloodlightBeamShaders.onRegisterShaders(event);
    }

    @SubscribeEvent
    public static void onRegisterAdditional(net.neoforged.neoforge.client.event.ModelEvent.RegisterAdditional event) {
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_base")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_yoke")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_drum")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_drum_lit")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_drum_housing")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_drum_lens")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_drum_lens_lit")));

        // Standalone linear T8 fixture & tube meshes baked into chunk geometry via LinearFixtureBakedModel
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/single_tube_fixture")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/double_tube_fixture")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_caps")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass_lit")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass_broken")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_caps")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser_lit")));
        event.register(net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser_broken")));
        event.register(com.trd.client.render.ber.PortableRadioBlockEntityRenderer.MRL_KNOB_VOL);
        event.register(com.trd.client.render.ber.PortableRadioBlockEntityRenderer.MRL_KNOB_TUNE);
    }

    @SubscribeEvent
    public static void registerRenderers(net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.MACHINE_BATTERY_BE.get(), com.trd.client.gecko.block.energy.MachineBatteryRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.CONNECTOR_BE.get(), com.trd.client.renderer.ConnectorRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.FUEL_TANK_BE.get(), com.trd.client.render.ber.FuelTankRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.PAINTABLE_PIPE_BE.get(), com.trd.client.render.ber.PaintableConduitRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.PAINTABLE_WIRE_BE.get(), com.trd.client.render.ber.PaintableConduitRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.CONVEYOR_BE.get(), com.trd.client.render.ber.ConveyorRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.CASTING_POT.get(), com.trd.client.renderer.CastingPotRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.CASTING_DESCENT.get(), com.trd.client.renderer.CastingDescentRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.CC_MACHINE_BE.get(), com.trd.client.renderer.CCMachineRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.CENTRIFUGE_CYLINDER_BE.get(), com.trd.client.render.ber.CentrifugeCylinderRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.VISHELASHIVATEL_BE.get(), com.trd.client.render.ber.VishelachivatelRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.STANOK_BE.get(), com.trd.client.render.StanokRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.FUEL_TANK_SMALL_BE.get(), com.trd.client.render.ber.FuelTankSmallRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.BOILER_BE.get(), com.trd.client.render.ber.BoilerRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.THREE_PHASE_SEPARATOR_BE.get(), com.trd.client.render.ber.ThreePhaseSeparatorRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.STEAM_ENGINE_BE.get(), com.trd.client.render.ber.SteamEngineRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.MOTOR_ELECTRO_BE.get(), com.trd.client.render.ber.MotorElectroRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.WATER_PUMP_BE.get(), com.trd.client.render.ber.WaterPumpRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.MILLSTONE.get(), com.trd.client.render.ber.MillstoneRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.BEARING_BE.get(), com.trd.client.render.ber.BearingRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.CLUTCH_BE.get(), com.trd.client.render.ber.ClutchRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.HAND_CRANK_BE.get(), com.trd.client.render.ber.HandCrankRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.TACHOMETER_BE.get(), com.trd.client.render.ber.TachometerRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.STATOR_BE.get(), com.trd.client.render.ber.StatorRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.DROBITEL_BE.get(), com.trd.client.render.ber.DrobitelRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.SHAFT_BE.get(), com.trd.client.render.ber.ShaftRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.FLOODLIGHT_BE.get(), com.trd.client.render.ber.FloodlightBlockEntityRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.SOCKET_BE.get(), com.trd.client.render.ber.SocketBlockEntityRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.LINEAR_FIXTURE_BE.get(), com.trd.client.render.ber.LinearFixtureBlockEntityRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.MUD_CROSS_BE.get(),
                com.trd.client.gltf.blockentity.drilling.MudCrossRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.ROTARY_TABLE_BE.get(),
                com.trd.client.gltf.blockentity.drilling.RotaryTableRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.PIPE_DRUM_BE.get(),
                com.trd.client.gltf.blockentity.drilling.PipeDrumRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.COMPRESSOR_BE.get(),
                com.trd.client.gltf.blockentity.compressor.CompressorRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.DRILL_PIPE_BE.get(),
                com.trd.client.render.ber.DrillPipeRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.PORTABLE_RADIO_BE.get(),
                com.trd.client.render.ber.PortableRadioBlockEntityRenderer::new);

        // Пять текстур пули сшиваются в один атлас вариантов. Звать надо до
        // первого выстрела, иначе первые пули просто не рисуются: модель
        // грузится асинхронно, а рендерер на пустой модели выходит.
        com.trd.client.gltf.entity.bullets.TurretBulletVariants.load();

        event.registerEntityRenderer(com.trd.entity.ModEntities.TURRET_BULLET.get(),
                com.trd.client.gltf.entity.bullets.TurretBulletGltfRenderer::new);
        event.registerEntityRenderer(com.trd.entity.ModEntities.GILSE.get(),
                com.trd.client.gltf.entity.bullets.GilseRenderer::new);
        event.registerEntityRenderer(com.trd.entity.ModEntities.TURRET_LIGHT.get(),
                com.trd.client.gecko.entity.turrets.TurretLightRenderer::new);
        event.registerEntityRenderer(com.trd.entity.ModEntities.TURRET_LIGHT_LINKED.get(),
                com.trd.client.gecko.entity.turrets.TurretLightLinkedRenderer::new);
        event.registerEntityRenderer(com.trd.entity.ModEntities.MISSILE_LIGHT.get(),
                com.trd.client.renderer.MissileLightRenderer::new);
        event.registerEntityRenderer(com.trd.entity.ModEntities.GRENADIER_ZOMBIE.get(),
                com.trd.client.renderer.GrenadierZombieRenderer::new);
        event.registerEntityRenderer(com.trd.entity.ModEntities.DEPTH_WORM.get(),
                com.trd.client.gecko.entity.mobs.DepthWormRenderer::new);
        event.registerEntityRenderer(com.trd.entity.ModEntities.DEPTH_WORM_BRUTAL.get(),
                com.trd.client.gecko.entity.mobs.DepthWormBrutalRenderer::new);
        event.registerEntityRenderer(com.trd.entity.ModEntities.LAUNCHED_DRILL_PIPE.get(),
                com.trd.client.render.entity.LaunchedDrillPipeRenderer::new);
        event.registerBlockEntityRenderer(com.trd.block.entity.ModBlockEntities.TURRET_LIGHT_PLACER_BE.get(),
                com.trd.client.gecko.block.turrets.TurretLightPlacerRenderer::new);


        // Обычные гранаты в полёте — на glTF, той же моделью, что и предмет в
        // руке. Своей модели у них пока нет, и до её появления это подставка:
        // см. ClassicGrenadeVariants. Вид берётся по типу снаряда, текстура
        // зашита в саму модель, так что подменять рендерер на
        // ThrownItemRenderer нельзя — тот рисует плоский спрайт из
        // models/item. Модели грузятся асинхронно, и пока нужная не готова,
        // граната просто не рисуется.
        for (var grenade : java.util.List.of(
                com.trd.entity.ModEntities.GRAVITY_GRENADE_PROJECTILE,
                com.trd.entity.ModEntities.GRENADE_PROJECTILE,
                com.trd.entity.ModEntities.GRENADEHE_PROJECTILE,
                com.trd.entity.ModEntities.GRENADEFIRE_PROJECTILE,
                com.trd.entity.ModEntities.GRENADESMART_PROJECTILE,
                com.trd.entity.ModEntities.GRENADESLIME_PROJECTILE,
                com.trd.entity.ModEntities.GRENADE_NUC_PROJECTILE)) {
            event.registerEntityRenderer(grenade.get(),
                    com.trd.client.gltf.entity.grenades.ClassicGrenadeGltfRenderer::new);
        }

        // Ударные гранаты — на glTF, той же моделью, что и предмет в руке, но у
        // каждого вида своя: текстура зашита в саму модель, поэтому брать её надо
        // по типу снаряда. Модели грузятся асинхронно, и пока нужная не готова,
        // граната просто не рисуется.
        for (var grenadeIf : java.util.List.of(
                com.trd.entity.ModEntities.GRENADE_IF_PROJECTILE,
                com.trd.entity.ModEntities.GRENADE_IF_HE_PROJECTILE,
                com.trd.entity.ModEntities.GRENADE_IF_SLIME_PROJECTILE,
                com.trd.entity.ModEntities.GRENADE_IF_FIRE_PROJECTILE)) {
            event.registerEntityRenderer(grenadeIf.get(),
                    com.trd.client.gltf.entity.grenades.GrenadeIfGltfRenderer::new);
        }
    }

    @SubscribeEvent
    public static void registerKeyMappings(net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent event) {
        event.register(com.trd.api.capabilities.config.ModKeyBindings.RELOAD_KEY);
        event.register(com.trd.api.capabilities.config.ModKeyBindings.UNLOAD_KEY);
        event.register(com.trd.api.capabilities.config.ModKeyBindings.DEBUG_RENDER_KEY);
    }

    @SubscribeEvent
    public static void registerItemColors(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item event) {
        event.register((stack, tintIndex) -> {
            if (tintIndex == 1) { // 1 is usually the overlay layer with the fluid drop
                String fluidId = com.trd.item.industrial.fluids.FluidIdentifierItem.getSelectedFluid(stack);
                if (!fluidId.equals("none")) {
                    if (fluidId.contains("lava")) return 0xFFE64306;
                    if (fluidId.contains("water")) return 0xFF4487FF;

                    try {
                        net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(fluidId);
                        if (id != null) {
                            net.minecraft.world.level.material.Fluid fluid = net.minecraft.core.registries.BuiltInRegistries.FLUID.getOptional(id).orElse(null);
                            if (fluid != null) {
                                return net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions.of(fluid.getFluidType())
                                        .getTintColor(new net.neoforged.neoforge.fluids.FluidStack(fluid, 1000)) | 0xFF000000;
                            }
                        }
                    } catch (Exception e) {}
                } else {
                    return 0xFF717070; // none
                }
            }
            return -1; // Default no tint
        }, com.trd.item.ModItems.FLUID_IDENTIFIER.get());

        event.register((stack, tintIndex) -> {
            if (tintIndex == 1 && stack.getItem() instanceof com.trd.item.industrial.fluids.FluidContainerItem) {
                net.neoforged.neoforge.fluids.FluidStack fluid = com.trd.item.industrial.fluids.FluidContainerItem.getFluid(stack);
                if (!fluid.isEmpty()) {
                    return net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions.of(fluid.getFluid())
                            .getTintColor(fluid) | 0xFF000000;
                }
            }
            return -1;
        }, com.trd.item.ModItems.PIPETTE.get(), com.trd.item.ModItems.PIPETTE_IDUSTRIAL.get(), com.trd.item.ModItems.FLUID_TANK_IRON.get());

        for (net.neoforged.neoforge.registries.DeferredHolder<net.minecraft.world.item.Item, ? extends net.minecraft.world.item.Item> dropObj : com.trd.api.industiral.fluids.ModFluids.getAllFluidDrops().values()) {
            event.register((stack, tintIndex) -> {
                if (tintIndex == 0) {
                    if (stack.getItem() instanceof com.trd.api.industiral.fluids.system.FluidDropItem drop) {
                        return net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions.of(drop.getFluidType())
                                .getTintColor() | 0xFF000000;
                    }
                }
                return -1;
            }, dropObj.get());
        }

        // Overwrite specific ones
        event.register((stack, tintIndex) -> tintIndex == 0 ? 0xFF717070 : -1, com.trd.api.industiral.fluids.ModFluids.FLUID_DROP_NONE.get());
        event.register((stack, tintIndex) -> tintIndex == 0 ? 0xFFE64306 : -1, com.trd.api.industiral.fluids.ModFluids.FLUID_DROP_LAVA.get());
        event.register((stack, tintIndex) -> tintIndex == 0 ? 0xFF4487FF : -1, com.trd.api.industiral.fluids.ModFluids.FLUID_DROP_WATER.get());

        // === Metallurgy Heat Gradients ===
        com.trd.api.industiral.metallurgy.system.ItemHeatColorRegistry.registerMixed(
                com.trd.api.industiral.metallurgy.system.ItemHeatColorRegistry.HeatGradient.RED_TO_WHITE,
                net.minecraft.world.item.Items.NETHERITE_INGOT,
                net.minecraft.world.item.Items.NETHERITE_BLOCK,
                net.minecraft.world.item.Items.NETHERITE_PICKAXE,
                net.minecraft.world.item.Items.NETHERITE_AXE,
                net.minecraft.world.item.Items.NETHERITE_SHOVEL,
                net.minecraft.world.item.Items.NETHERITE_HOE,
                net.minecraft.world.item.Items.NETHERITE_SWORD,
                net.minecraft.world.item.Items.NETHERITE_HELMET,
                net.minecraft.world.item.Items.NETHERITE_CHESTPLATE,
                net.minecraft.world.item.Items.NETHERITE_LEGGINGS,
                net.minecraft.world.item.Items.NETHERITE_BOOTS
        );

        com.trd.api.industiral.metallurgy.system.ItemHeatColorRegistry.registerMixed(
                com.trd.api.industiral.metallurgy.system.ItemHeatColorRegistry.HeatGradient.ORANGE_TO_WHITE,
                net.minecraft.world.item.Items.COPPER_INGOT,
                net.minecraft.world.item.Items.COPPER_BLOCK,
                net.minecraft.world.item.Items.RAW_COPPER,
                net.minecraft.world.item.Items.RAW_COPPER_BLOCK,
                net.minecraft.world.item.Items.COPPER_ORE,
                net.minecraft.world.item.Items.DEEPSLATE_COPPER_ORE,
                net.minecraft.world.item.Items.LIGHTNING_ROD,
                net.minecraft.world.item.Items.IRON_INGOT,
                net.minecraft.world.item.Items.IRON_NUGGET,
                net.minecraft.world.item.Items.IRON_BLOCK,
                net.minecraft.world.item.Items.RAW_IRON,
                net.minecraft.world.item.Items.RAW_IRON_BLOCK,
                net.minecraft.world.item.Items.IRON_ORE,
                net.minecraft.world.item.Items.DEEPSLATE_IRON_ORE,
                net.minecraft.world.item.Items.IRON_PICKAXE,
                net.minecraft.world.item.Items.IRON_AXE,
                net.minecraft.world.item.Items.IRON_SHOVEL,
                net.minecraft.world.item.Items.IRON_HOE,
                net.minecraft.world.item.Items.IRON_SWORD,
                net.minecraft.world.item.Items.IRON_HELMET,
                net.minecraft.world.item.Items.IRON_CHESTPLATE,
                net.minecraft.world.item.Items.IRON_LEGGINGS,
                net.minecraft.world.item.Items.IRON_BOOTS,
                net.minecraft.world.item.Items.GOLD_INGOT,
                net.minecraft.world.item.Items.GOLD_NUGGET,
                net.minecraft.world.item.Items.GOLD_BLOCK,
                net.minecraft.world.item.Items.RAW_GOLD,
                net.minecraft.world.item.Items.RAW_GOLD_BLOCK,
                net.minecraft.world.item.Items.GOLD_ORE,
                net.minecraft.world.item.Items.DEEPSLATE_GOLD_ORE,
                net.minecraft.world.item.Items.GOLDEN_PICKAXE,
                net.minecraft.world.item.Items.GOLDEN_AXE,
                net.minecraft.world.item.Items.GOLDEN_SHOVEL,
                net.minecraft.world.item.Items.GOLDEN_HOE,
                net.minecraft.world.item.Items.GOLDEN_SWORD,
                net.minecraft.world.item.Items.GOLDEN_HELMET,
                net.minecraft.world.item.Items.GOLDEN_CHESTPLATE,
                net.minecraft.world.item.Items.GOLDEN_LEGGINGS,
                net.minecraft.world.item.Items.GOLDEN_BOOTS,
                com.trd.item.ModItems.CAST_PICKAXE_STEEL_BASE.get(),
                com.trd.item.ModItems.CAST_PICKAXE_IRON_BASE.get(),
                com.trd.item.ModItems.STEEL_PLATE.get(),
                com.trd.item.ModItems.TUNGSTEN_PLATE.get(),
                com.trd.item.ModItems.ALUMINUM_PLATE.get(),
                com.trd.item.ModItems.TITANIUM_PLATE.get(),
                com.trd.item.ModItems.INDUSTRIAL_COPPER_PLATE.get(),
                com.trd.item.ModItems.GOLD_PLATE.get(),
                com.trd.item.ModItems.LEAD_PLATE.get(),
                com.trd.item.ModItems.IRON_PLATE.get(),
                com.trd.item.ModItems.ALUMINA.get(),
                com.trd.main.ResourceRegistry.getMainUnit("steel"),
                com.trd.main.ResourceRegistry.getSmallUnit("steel"),
                com.trd.main.ResourceRegistry.getBlock("steel"),
                com.trd.main.ResourceRegistry.getMainUnit("aluminum"),
                com.trd.main.ResourceRegistry.getSmallUnit("aluminum"),
                com.trd.main.ResourceRegistry.getBlock("aluminum"),
                com.trd.main.ResourceRegistry.getMainUnit("bronze"),
                com.trd.main.ResourceRegistry.getSmallUnit("bronze"),
                com.trd.main.ResourceRegistry.getBlock("bronze"),
                com.trd.main.ResourceRegistry.getMainUnit("tin"),
                com.trd.main.ResourceRegistry.getSmallUnit("tin"),
                com.trd.main.ResourceRegistry.getBlock("tin"),
                com.trd.main.ResourceRegistry.getMainUnit("titanium"),
                com.trd.main.ResourceRegistry.getSmallUnit("titanium"),
                com.trd.main.ResourceRegistry.getBlock("titanium"),
                com.trd.main.ResourceRegistry.getBlock("industrial_copper"),
                com.trd.main.ResourceRegistry.getMainUnit("industrial_copper"),
                com.trd.main.ResourceRegistry.getSmallUnit("industrial_copper"),
                com.trd.main.ResourceRegistry.getMainUnit("lead"),
                com.trd.main.ResourceRegistry.getSmallUnit("lead"),
                com.trd.main.ResourceRegistry.getBlock("lead"),
                com.trd.main.ResourceRegistry.getMainUnit("tungsten"),
                com.trd.main.ResourceRegistry.getSmallUnit("tungsten"),
                com.trd.main.ResourceRegistry.getBlock("tungsten"),
                com.trd.main.ResourceRegistry.getMainUnit("beryllium"),
                com.trd.main.ResourceRegistry.getSmallUnit("beryllium"),
                com.trd.main.ResourceRegistry.getBlock("beryllium"),
                com.trd.main.ResourceRegistry.getMainUnit("zinc"),
                com.trd.main.ResourceRegistry.getSmallUnit("zinc"),
                com.trd.main.ResourceRegistry.getBlock("zinc")
        );

        com.trd.api.industiral.metallurgy.system.ItemHeatColorRegistry.registerMixed(
                com.trd.api.industiral.metallurgy.system.ItemHeatColorRegistry.HeatGradient.BLUE_TO_WHITE,
                com.trd.main.ResourceRegistry.getMainUnit("neodymium"),
                com.trd.main.ResourceRegistry.getSmallUnit("neodymium"),
                com.trd.main.ResourceRegistry.getBlock("neodymium")
        );

        // Heat item color registration
        registerItemHeatColor(event,
                net.minecraft.world.item.Items.IRON_INGOT, net.minecraft.world.item.Items.IRON_NUGGET,
                net.minecraft.world.item.Items.IRON_BLOCK,
                net.minecraft.world.item.Items.RAW_IRON, net.minecraft.world.item.Items.RAW_IRON_BLOCK,
                net.minecraft.world.item.Items.IRON_ORE, net.minecraft.world.item.Items.DEEPSLATE_IRON_ORE,
                net.minecraft.world.item.Items.IRON_PICKAXE, net.minecraft.world.item.Items.IRON_AXE,
                net.minecraft.world.item.Items.IRON_SHOVEL, net.minecraft.world.item.Items.IRON_HOE, net.minecraft.world.item.Items.IRON_SWORD,
                net.minecraft.world.item.Items.IRON_HELMET, net.minecraft.world.item.Items.IRON_CHESTPLATE,
                net.minecraft.world.item.Items.IRON_LEGGINGS, net.minecraft.world.item.Items.IRON_BOOTS,
                com.trd.main.ResourceRegistry.getMainUnit("steel"),
                com.trd.main.ResourceRegistry.getSmallUnit("steel"),
                com.trd.item.ModItems.CAST_PICKAXE_STEEL_BASE.get(),
                com.trd.item.ModItems.CAST_PICKAXE_IRON_BASE.get(),
                com.trd.main.ResourceRegistry.getBlock("steel"),
                net.minecraft.world.item.Items.GOLD_INGOT, net.minecraft.world.item.Items.GOLD_NUGGET,
                net.minecraft.world.item.Items.GOLD_BLOCK,
                net.minecraft.world.item.Items.RAW_GOLD, net.minecraft.world.item.Items.RAW_GOLD_BLOCK,
                net.minecraft.world.item.Items.GOLD_ORE, net.minecraft.world.item.Items.DEEPSLATE_GOLD_ORE,
                net.minecraft.world.item.Items.GOLDEN_PICKAXE, net.minecraft.world.item.Items.GOLDEN_AXE,
                net.minecraft.world.item.Items.GOLDEN_SHOVEL, net.minecraft.world.item.Items.GOLDEN_HOE, net.minecraft.world.item.Items.GOLDEN_SWORD,
                net.minecraft.world.item.Items.GOLDEN_HELMET, net.minecraft.world.item.Items.GOLDEN_CHESTPLATE,
                net.minecraft.world.item.Items.GOLDEN_LEGGINGS, net.minecraft.world.item.Items.GOLDEN_BOOTS,
                net.minecraft.world.item.Items.COPPER_INGOT,
                net.minecraft.world.item.Items.COPPER_BLOCK,
                net.minecraft.world.item.Items.RAW_COPPER, net.minecraft.world.item.Items.RAW_COPPER_BLOCK,
                net.minecraft.world.item.Items.COPPER_ORE, net.minecraft.world.item.Items.DEEPSLATE_COPPER_ORE,
                net.minecraft.world.item.Items.LIGHTNING_ROD,
                net.minecraft.world.item.Items.NETHERITE_INGOT,
                com.trd.item.ModItems.ALUMINA.get(),
                net.minecraft.world.item.Items.NETHERITE_BLOCK,
                net.minecraft.world.item.Items.NETHERITE_PICKAXE, net.minecraft.world.item.Items.NETHERITE_AXE,
                net.minecraft.world.item.Items.NETHERITE_SHOVEL, net.minecraft.world.item.Items.NETHERITE_HOE, net.minecraft.world.item.Items.NETHERITE_SWORD,
                com.trd.main.ResourceRegistry.getMainUnit("aluminum"),
                com.trd.main.ResourceRegistry.getSmallUnit("aluminum"),
                com.trd.main.ResourceRegistry.getBlock("aluminum"),
                com.trd.main.ResourceRegistry.getMainUnit("bronze"),
                com.trd.main.ResourceRegistry.getSmallUnit("bronze"),
                com.trd.main.ResourceRegistry.getBlock("bronze"),
                com.trd.main.ResourceRegistry.getMainUnit("tin"),
                com.trd.main.ResourceRegistry.getSmallUnit("tin"),
                com.trd.main.ResourceRegistry.getBlock("tin"),
                com.trd.main.ResourceRegistry.getMainUnit("zinc"),
                com.trd.main.ResourceRegistry.getSmallUnit("zinc"),
                com.trd.main.ResourceRegistry.getBlock("zinc"),
                com.trd.main.ResourceRegistry.getMainUnit("titanium"),
                com.trd.main.ResourceRegistry.getSmallUnit("titanium"),
                com.trd.main.ResourceRegistry.getBlock("titanium"),
                com.trd.main.ResourceRegistry.getMainUnit("industrial_copper"),
                com.trd.main.ResourceRegistry.getSmallUnit("industrial_copper"),
                com.trd.main.ResourceRegistry.getBlock("industrial_copper"),
                com.trd.main.ResourceRegistry.getMainUnit("lead"),
                com.trd.main.ResourceRegistry.getSmallUnit("lead"),
                com.trd.main.ResourceRegistry.getBlock("lead"),
                com.trd.main.ResourceRegistry.getMainUnit("beryllium"),
                com.trd.main.ResourceRegistry.getSmallUnit("beryllium"),
                com.trd.main.ResourceRegistry.getBlock("beryllium"),
                com.trd.main.ResourceRegistry.getMainUnit("tungsten"),
                com.trd.main.ResourceRegistry.getSmallUnit("tungsten"),
                com.trd.main.ResourceRegistry.getBlock("tungsten"),
                com.trd.main.ResourceRegistry.getMainUnit("neodymium"),
                com.trd.main.ResourceRegistry.getSmallUnit("neodymium"),
                com.trd.main.ResourceRegistry.getBlock("neodymium"),
                com.trd.item.ModItems.STEEL_PLATE.get(),
                com.trd.item.ModItems.TUNGSTEN_PLATE.get(),
                com.trd.item.ModItems.ALUMINUM_PLATE.get(),
                com.trd.item.ModItems.TITANIUM_PLATE.get(),
                com.trd.item.ModItems.INDUSTRIAL_COPPER_PLATE.get(),
                com.trd.item.ModItems.GOLD_PLATE.get(),
                com.trd.item.ModItems.LEAD_PLATE.get(),
                com.trd.item.ModItems.IRON_PLATE.get()
        );

        // Slag handler
        event.register((stack, tintIndex) -> com.trd.api.industiral.metallurgy.system.ItemHeatColorRegistry.getSlagHeatColor(stack, tintIndex),
                com.trd.item.ModItems.SLAG.get()
        );

        // Liquid metal handler
        event.register((stack, tintIndex) -> {
            if (tintIndex == 0) {
                net.minecraft.world.item.component.CustomData customData = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
                if (customData != null) {
                    net.minecraft.nbt.CompoundTag tag = customData.copyTag();
                    if (tag.contains("MetalColor")) {
                        return 0xFF000000 | tag.getInt("MetalColor");
                    }
                    if (tag.contains("MetalId")) {
                        try {
                            net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.parse(tag.getString("MetalId"));
                            return com.trd.api.industiral.metallurgy.system.MetallurgyRegistry.get(id)
                                    .map(m -> 0xFF000000 | m.getColor())
                                    .orElse(-1);
                        } catch (Exception ignored) {}
                    }
                }
            }
            return -1;
        }, com.trd.item.ModItems.LIQUID_METAL.get());

        // Кусок фракции: тинт по цвету фракции и состоянию
        event.register((stack, tintIndex) -> {
            if (tintIndex == 0 && stack.getItem() instanceof com.trd.item.nature.conglomerates.FractionChunkItem) {
                return com.trd.item.nature.conglomerates.FractionChunkItem.getDisplayColor(stack);
            }
            return -1;
        }, com.trd.item.ModItems.FRACTION_CHUNK.get());

        // Кусочек металла: тинт по цвету металла
        event.register((stack, tintIndex) -> {
            if (tintIndex == 0 && stack.getItem() instanceof com.trd.item.nature.conglomerates.MetalPieceItem) {
                return com.trd.item.nature.conglomerates.MetalPieceItem.getDisplayColor(stack);
            }
            return -1;
        }, com.trd.item.ModItems.METAL_PIECE.get());

        // Хвоя секвойи в инвентаре
        event.register((stack, tintIndex) -> {
            return 9219125;
        }, com.trd.block.basic.ModBlocks.SEQUOIA_LEAVES.get());
    }

    private static void registerItemHeatColor(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item event, Object... items) {
        java.util.List<net.minecraft.world.level.ItemLike> valid = new java.util.ArrayList<>();
        for (Object obj : items) {
            if (obj instanceof net.minecraft.world.level.ItemLike itemLike) {
                valid.add(itemLike);
            } else if (obj instanceof java.util.function.Supplier<?> sup) {
                Object val = sup.get();
                if (val instanceof net.minecraft.world.level.ItemLike itemLike) {
                    valid.add(itemLike);
                }
            }
        }
        if (!valid.isEmpty()) {
            event.register((stack, tintIndex) -> com.trd.api.industiral.metallurgy.system.ItemHeatColorRegistry.getHeatColor(stack, tintIndex), valid.toArray(new net.minecraft.world.level.ItemLike[0]));
        }
    }

    @SubscribeEvent
    public static void registerBlockColors(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block event) {
        event.register((state, level, pos, tintIndex) -> {
            if (tintIndex == 1 && level != null && pos != null) {
                if (level.getBlockEntity(pos) instanceof com.trd.block.entity.industrial.fluids.FluidPipeBlockEntity be) {
                    net.minecraft.world.level.material.Fluid fluid = be.getFilterFluid();
                    if (fluid != null && fluid != net.minecraft.world.level.material.Fluids.EMPTY) {
                        if (fluid == net.minecraft.world.level.material.Fluids.LAVA || fluid == net.minecraft.world.level.material.Fluids.FLOWING_LAVA) {
                            return 0xFFFF5500;
                        }
                        if (fluid == net.minecraft.world.level.material.Fluids.WATER || fluid == net.minecraft.world.level.material.Fluids.FLOWING_WATER) {
                            return 0xFF3F76E4;
                        }
                        int tint = net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions.of(fluid.getFluidType())
                                .getTintColor(new net.neoforged.neoforge.fluids.FluidStack(fluid, 1000));
                        return 0xFF000000 | tint;
                    }
                }
            }
            return -1;
        }, com.trd.block.basic.ModBlocks.BRONZE_FLUID_PIPE.get(), com.trd.block.basic.ModBlocks.STEEL_FLUID_PIPE.get(), com.trd.block.basic.ModBlocks.LEAD_FLUID_PIPE.get(), com.trd.block.basic.ModBlocks.TUNGSTEN_FLUID_PIPE.get(), com.trd.block.basic.ModBlocks.PAINTABLE_PIPE.get(), com.trd.block.basic.ModBlocks.PIPE_SPOTS.get());

        // Кратерные блоки с собственным свойством DARKNESS (мягкий базальт + выжженная трава):
        // тёмный уровень живёт в BlockState, а не в позиционной базе, поэтому красим здесь.
        // Их модели помечены tintindex, значит CraterTints.onModelBake их НЕ оборачивает —
        // без этого хендлера tint не применяется вовсе.
        event.register((state, level, pos, tintIndex) -> {
            int dark = state.getValue(CraterBasaltBlock.DARKNESS);
            float f = 1.0f - com.trd.client.render.CraterTints.MAX_DARKNESS_RATIO
                    * (dark / (float) CraterBasaltBlock.MAX_DARK);
            int c = (int) (255.0f * f);
            return 0xFF000000 | (c << 16) | (c << 8) | c;
        }, com.trd.block.basic.ModBlocks.BASALT_SOFT.get(), com.trd.block.basic.ModBlocks.BASALT_SOFT_2.get(),
                com.trd.block.basic.ModBlocks.BASALT_SOFT_3.get(), com.trd.block.basic.ModBlocks.BASALT_SOFT_4.get(),
                com.trd.block.basic.ModBlocks.WASTE_GRASS.get());

        // Запёкшийся базальт: у него обратная шкала — LIGHT=7 это нормальный свет,
        // LIGHT=0 это темно у центра воронки. Модели помечены tintindex, поэтому
        // CraterTints их не оборачивает и цвет обязан приходить отсюда.
        event.register((state, level, pos, tintIndex) -> {
            int light = state.getValue(ScorchedBasaltBlock.LIGHT);
            float f = 1.0f - com.trd.client.render.CraterTints.MAX_DARKNESS_RATIO
                    * ((ScorchedBasaltBlock.MAX_LIGHT - light)
                       / (float) ScorchedBasaltBlock.MAX_LIGHT);
            int c = (int) (255.0f * f);
            return 0xFF000000 | (c << 16) | (c << 8) | c;
        }, com.trd.block.basic.ModBlocks.BASALT_SCORCHED.get());

        // Дёрн: у него есть свой биомный тинт, поэтому CraterTints его не оборачивает.
        // Умножаем биомный цвет на позиционное затемнение — снаружи множитель == 1 и цвет
        // возвращается без изменений, то есть блок ведёт себя как обычно.
        // ВНИМАНИЕ: не добавлять сюда блоки с кастомным рендерером (как у дверей/жидкостных труб) —
        // рисуются через BlockEntityRenderer, квадов не отдают.
        event.register((state, level, pos, tintIndex) -> {
            int biome = level != null && pos != null
                    ? net.minecraft.client.renderer.BiomeColors.getAverageGrassColor(level, pos)
                    // В 1.20.1 здесь стоял FoliageColor.getDefaultColor() — он заметно темнее
                    // и в инвентаре дёрн выглядел не так, как у ваниллы. GrassColor — то,
                    // что использует сам BlockColors.createDefault() для Blocks.GRASS_BLOCK.
                    : net.minecraft.world.level.GrassColor.getDefaultColor();
            float f = com.trd.client.render.CraterTints.darknessMultiplier(level, pos);
            if (f >= 1.0f) return biome;
            int r = (int) ((biome >> 16 & 0xFF) * f);
            int g = (int) ((biome >> 8 & 0xFF) * f);
            int b = (int) ((biome & 0xFF) * f);
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }, net.minecraft.world.level.block.Blocks.GRASS_BLOCK);

        // Хвоя секвойи: красится в цвет листвы биома
        event.register((state, level, pos, tintIndex) -> {
            return level != null && pos != null
                    ? net.minecraft.client.renderer.BiomeColors.getAverageFoliageColor(level, pos)
                    : 9219125;
        }, com.trd.block.basic.ModBlocks.SEQUOIA_LEAVES.get());
    }

    @SubscribeEvent
    public static void onModifyBakingResult(net.neoforged.neoforge.client.event.ModelEvent.ModifyBakingResult event) {
        net.minecraft.world.level.block.Block[] pipes = {
                com.trd.block.basic.ModBlocks.BRONZE_FLUID_PIPE.get(),
                com.trd.block.basic.ModBlocks.STEEL_FLUID_PIPE.get(),
                com.trd.block.basic.ModBlocks.LEAD_FLUID_PIPE.get(),
                com.trd.block.basic.ModBlocks.TUNGSTEN_FLUID_PIPE.get(),
                com.trd.block.basic.ModBlocks.PAINTABLE_PIPE.get()
        };
        for (net.minecraft.world.level.block.Block pipe : pipes) {
            for (net.minecraft.world.level.block.state.BlockState state : pipe.getStateDefinition().getPossibleStates()) {
                net.minecraft.client.resources.model.ModelResourceLocation location = net.minecraft.client.renderer.block.BlockModelShaper.stateToModelLocation(state);
                net.minecraft.client.resources.model.BakedModel original = event.getModels().get(location);
                if (original != null) {
                    event.getModels().put(location, new com.trd.client.renderer.PipeBakedModel(original));
                }
            }
        }

        // Подмена модели для невидимых блоков коллизии балок
        net.minecraft.client.resources.model.ModelResourceLocation beamBaseLocation =
                net.minecraft.client.renderer.block.BlockModelShaper.stateToModelLocation(com.trd.block.basic.ModBlocks.BEAM_BLOCK.get().defaultBlockState());
        net.minecraft.client.resources.model.BakedModel beamBaseModel = event.getModels().get(beamBaseLocation);
        if (beamBaseModel != null) {
            for (net.minecraft.world.level.block.state.BlockState state : com.trd.block.basic.ModBlocks.BEAM_COLLISION.get().getStateDefinition().getPossibleStates()) {
                net.minecraft.client.resources.model.ModelResourceLocation location =
                        net.minecraft.client.renderer.block.BlockModelShaper.stateToModelLocation(state);
                event.getModels().put(location, new com.trd.client.renderer.DynamicBeamModel(beamBaseModel));
            }
        }

        // Chunk-baked 24-orientation dynamic models for 2-block Linear T8 Fixtures (0% per-frame BER CPU for static chassis & tubes)
        var models = event.getModels();
        net.minecraft.client.resources.model.BakedModel singleHousing = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/single_tube_fixture")));
        net.minecraft.client.resources.model.BakedModel doubleHousing = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/double_tube_fixture")));
        net.minecraft.client.resources.model.BakedModel fluoCaps = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_caps")));
        net.minecraft.client.resources.model.BakedModel fluoGlass = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass")));
        net.minecraft.client.resources.model.BakedModel fluoGlassLit = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass_lit")));
        net.minecraft.client.resources.model.BakedModel fluoGlassBroken = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass_broken")));
        net.minecraft.client.resources.model.BakedModel ledCaps = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_caps")));
        net.minecraft.client.resources.model.BakedModel ledDiffuser = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser")));
        net.minecraft.client.resources.model.BakedModel ledDiffuserLit = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser_lit")));
        net.minecraft.client.resources.model.BakedModel ledDiffuserBroken = models.get(
                net.minecraft.client.resources.model.ModelResourceLocation.standalone(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser_broken")));

        if (singleHousing != null) {
            var singleBaked = new com.trd.client.render.model.LinearFixtureBakedModel(
                    1, singleHousing, fluoCaps, fluoGlass, fluoGlassLit, fluoGlassBroken,
                    ledCaps, ledDiffuser, ledDiffuserLit, ledDiffuserBroken);
            for (net.minecraft.world.level.block.state.BlockState state : com.trd.block.basic.ModBlocks.SINGLE_TUBE_FIXTURE.get().getStateDefinition().getPossibleStates()) {
                models.put(net.minecraft.client.renderer.block.BlockModelShaper.stateToModelLocation(state), singleBaked);
            }
        }
        if (doubleHousing != null) {
            var doubleBaked = new com.trd.client.render.model.LinearFixtureBakedModel(
                    2, doubleHousing, fluoCaps, fluoGlass, fluoGlassLit, fluoGlassBroken,
                    ledCaps, ledDiffuser, ledDiffuserLit, ledDiffuserBroken);
            for (net.minecraft.world.level.block.state.BlockState state : com.trd.block.basic.ModBlocks.DOUBLE_TUBE_FIXTURE.get().getStateDefinition().getPossibleStates()) {
                models.put(net.minecraft.client.renderer.block.BlockModelShaper.stateToModelLocation(state), doubleBaked);
            }
        }
    }

    /**
     * Помеченные кадры и локатор дула разбираются из glTF и кэшируются, поэтому
     * после перезагрузки ресурсов кэш надо сбросить — иначе правка модели не
     * подхватится до перезапуска игры.
     */
    @SubscribeEvent
    public static void onAddReloadListener(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(new SimplePreparableReloadListener<Void>() {
            @Override
            protected Void prepare(ResourceManager resourceManager, ProfilerFiller profiler) {
                return null;
            }

            @Override
            protected void apply(Void object, ResourceManager resourceManager, ProfilerFiller profiler) {
                com.trd.client.gltf.item.guns.MachineGunModel.invalidate();
                com.trd.client.render.ber.SocketBlockEntityRenderer.invalidateMeshCache();
                // Разметка кадров тоже кэшируется, а лежит в json, который
                // правится руками в Blockbench. Без сброса новые времена
                // звуков подхватывались бы только после перезапуска игры.
                com.trd.item.weapons.guns.MachineGunAnimation.invalidate();
                // Ударные гранаты держат в том же файле разметку своих кадров
                // со звуком, и он правится руками в Blockbench — без сброса новые
                // времена щелчка чеки и броска подхватились бы только после
                // перезапуска игры.
                com.trd.item.weapons.grenades.GrenadeIfAnimation.invalidate();
            }
        });
    }


    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        ModModels.init();
        com.trd.client.render.IrisShadowBridge.init();
        event.enqueueWork(() -> {
            net.minecraft.client.renderer.ItemBlockRenderTypes.setRenderLayer(com.trd.block.basic.ModBlocks.EMPTY_SOCKET.get(), net.minecraft.client.renderer.RenderType.cutout());
            // CARBON_LAMP & TUNGSTEN_LAMP intentionally omit a block-level cutout override so NeoForge/Sodium/Iris
            // respect their composite model per-part render_types (cutout core/filament/socket + translucent glass).
            net.minecraft.client.renderer.ItemBlockRenderTypes.setRenderLayer(com.trd.block.basic.ModBlocks.FLUORESCENT_LAMP.get(), net.minecraft.client.renderer.RenderType.cutout());
            net.minecraft.client.renderer.ItemBlockRenderTypes.setRenderLayer(com.trd.block.basic.ModBlocks.LED_LAMP.get(), net.minecraft.client.renderer.RenderType.cutout());
            net.minecraft.client.renderer.ItemBlockRenderTypes.setRenderLayer(com.trd.block.basic.ModBlocks.SINGLE_TUBE_FIXTURE.get(), net.minecraft.client.renderer.RenderType.cutout());
            net.minecraft.client.renderer.ItemBlockRenderTypes.setRenderLayer(com.trd.block.basic.ModBlocks.DOUBLE_TUBE_FIXTURE.get(), net.minecraft.client.renderer.RenderType.cutout());
            net.minecraft.client.renderer.ItemBlockRenderTypes.setRenderLayer(com.trd.block.basic.ModBlocks.FLOODLIGHT.get(), net.minecraft.client.renderer.RenderType.cutout());
        });

        net.minecraft.client.renderer.item.ItemProperties.register(com.trd.item.ModItems.PIPETTE.get(),
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(com.trd.main.MainRegistry.MOD_ID, "filled"),
                (pStack, pLevel, pEntity, pSeed) ->
                        com.trd.item.industrial.fluids.FluidContainerItem.isFilled(pStack) ? 1.0f : 0.0f);
        net.minecraft.client.renderer.item.ItemProperties.register(com.trd.item.ModItems.PIPETTE_IDUSTRIAL.get(),
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(com.trd.main.MainRegistry.MOD_ID, "filled"),
                (pStack, pLevel, pEntity, pSeed) ->
                        com.trd.item.industrial.fluids.FluidContainerItem.isFilled(pStack) ? 1.0f : 0.0f);
        net.minecraft.client.renderer.item.ItemProperties.register(com.trd.item.ModItems.FLUID_TANK_IRON.get(),
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(com.trd.main.MainRegistry.MOD_ID, "filled"),
                (pStack, pLevel, pEntity, pSeed) ->
                        com.trd.item.industrial.fluids.FluidContainerItem.isFilled(pStack) ? 1.0f : 0.0f);

        // Катушка провода: модель переключается при наличии провода на катушке
        net.minecraft.client.renderer.item.ItemProperties.register(com.trd.item.ModItems.WIRE_COIL.get(),
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(com.trd.main.MainRegistry.MOD_ID, "wires"),
                (pStack, pLevel, pEntity, pSeed) ->
                        com.trd.item.industrial.energy.WireCoilItem.getWires(pStack) > 0 ? 1.0f : 0.0f);

        VisualizerRegistry.setVisualizer(ModBlockEntities.MILLSTONE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.rotation.MillstoneBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.rotation.MillstoneBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.rotation.MillstoneBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new MillstoneVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.rotation.MillstoneBlockEntity be) {
                return false;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.FUEL_TANK_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.fueltanks.FuelTankBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.fueltanks.FuelTankBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.fueltanks.FuelTankBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.FuelTankVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.fueltanks.FuelTankBlockEntity be) {
                return false;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.FUEL_TANK_SMALL_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.fueltanks.small.FuelTankSmallBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.fueltanks.small.FuelTankSmallBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.fueltanks.small.FuelTankSmallBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.FuelTankSmallVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.fueltanks.small.FuelTankSmallBlockEntity be) {
                return false;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.SHAFT_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.rotation.ShaftBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.rotation.ShaftBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.rotation.ShaftBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.ShaftVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.rotation.ShaftBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.BEARING_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.rotation.BearingBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.rotation.BearingBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.rotation.BearingBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.BearingVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.rotation.BearingBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.HAND_CRANK_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.rotation.HandCrankBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.rotation.HandCrankBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.rotation.HandCrankBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.HandCrankVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.rotation.HandCrankBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.CLUTCH_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.rotation.ClutchBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.rotation.ClutchBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.rotation.ClutchBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.ClutchVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.rotation.ClutchBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.MOTOR_ELECTRO_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.rotation.MotorElectroBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.rotation.MotorElectroBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.rotation.MotorElectroBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.MotorVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.rotation.MotorElectroBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.TACHOMETER_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.rotation.TachometerBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.rotation.TachometerBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.rotation.TachometerBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.TachometerVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.rotation.TachometerBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.WATER_PUMP_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.fluids.WaterPumpBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.fluids.WaterPumpBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.fluids.WaterPumpBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.WaterPumpVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.fluids.WaterPumpBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.BOILER_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.boiler.BoilerBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.boiler.BoilerBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.boiler.BoilerBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.BoilerVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.boiler.BoilerBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.THREE_PHASE_SEPARATOR_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.ThreePhaseSeparatorVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.STEAM_ENGINE_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.steam_engine.SteamEngineBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.steam_engine.SteamEngineBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.steam_engine.SteamEngineBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.SteamEngineVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.steam_engine.SteamEngineBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.STATOR_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.rotation.StatorBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.rotation.StatorBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.rotation.StatorBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.StatorVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.rotation.StatorBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.DROBITEL_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.drobitel.DrobitelBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.drobitel.DrobitelBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.drobitel.DrobitelBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.DrobitelVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.drobitel.DrobitelBlockEntity be) {
                return false;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.CENTRIFUGE_CYLINDER_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.centrifuge.cylinder.CentrifugeCylinderBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.centrifuge.cylinder.CentrifugeCylinderBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.centrifuge.cylinder.CentrifugeCylinderBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.CentrifugeCylinderVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.centrifuge.cylinder.CentrifugeCylinderBlockEntity be) {
                return false;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.VISHELASHIVATEL_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.vishelashivatel.VishelashivatelBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.vishelashivatel.VishelashivatelBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.vishelashivatel.VishelashivatelBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.VishelashivatelVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.vishelashivatel.VishelashivatelBlockEntity be) {
                return false;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.STANOK_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.stanok.StanokBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.stanok.StanokBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.stanok.StanokBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.StanokVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.stanok.StanokBlockEntity be) {
                return false;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.ROTARY_TABLE_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.drilling.RotaryTableBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.drilling.RotaryTableBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.drilling.RotaryTableBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.RotaryTableVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.drilling.RotaryTableBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return !be.isDerrickAssembled() && !be.shouldRenderStage2Hologram();
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.DRILL_PIPE_BE.get(), new BlockEntityVisualizer<com.trd.multiblock.industrial.drilling.DrillPipeBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.multiblock.industrial.drilling.DrillPipeBlockEntity> createVisual(VisualizationContext ctx, com.trd.multiblock.industrial.drilling.DrillPipeBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.DrillPipeVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.multiblock.industrial.drilling.DrillPipeBlockEntity be) {
                if (com.hex.hexrender.direct.HexIrisBridge.isShadowPassActive()) return false;
                return true;
            }
        });

        VisualizerRegistry.setVisualizer(ModBlockEntities.FLOODLIGHT_BE.get(), new BlockEntityVisualizer<com.trd.block.entity.industrial.lighting.FloodlightBlockEntity>() {
            @Override
            public BlockEntityVisual<? super com.trd.block.entity.industrial.lighting.FloodlightBlockEntity> createVisual(VisualizationContext ctx, com.trd.block.entity.industrial.lighting.FloodlightBlockEntity be, float partialTick) {
                com.trd.client.render.IrisShadowBridge.track(be);
                return new com.trd.client.render.visual.FloodlightVisual(ctx, be, partialTick);
            }

            @Override
            public boolean skipVanillaRender(com.trd.block.entity.industrial.lighting.FloodlightBlockEntity be) {
                // Keep BER active for electric arc, volumetric beam, and Iris shadow/fallback passes
                return false;
            }
        });
    }
}

