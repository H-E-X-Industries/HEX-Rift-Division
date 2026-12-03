package com.trd.client.render.flywheel;

import dev.engine_room.flywheel.lib.model.baked.PartialModel;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

public class ModModels {
    public static final Map<String, PartialModel> GEAR_MODELS = new HashMap<>();
    public static final Map<String, PartialModel> SHAFT_MODELS = new HashMap<>();

    public static final PartialModel MOTOR_BASE = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/electro_motor"));
    public static final PartialModel HALF_SHAFT = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/half_shaft"));
    public static final PartialModel BEARING_INNER_RING = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/bearing_shaft"));
    public static final PartialModel BEARING = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/bearing"));
    public static final PartialModel BEVEL_GEAR = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/bevel_gear"));
    public static final PartialModel TACHOMETER = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/tachometr"));
    public static final PartialModel CLUTCH_BLOCK = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/clutch"));
    public static final Map<String, PartialModel> PULLEY_MODELS = new HashMap<>();
    public static final PartialModel BELT_SEGMENT = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/belt_segment"));

    public static final PartialModel COPPER_ROTOR = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/rotor"));
    public static final PartialModel FLYWHEEL = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/flywheel_light"));

    public static final PartialModel STATOR = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/stator"));
    public static final Map<String, PartialModel> STATOR_COILS = new HashMap<>();


    public static final PartialModel FUEL_TANK_BIG = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/fuel_tank_big"));
    public static final PartialModel FUEL_TANK_SMALL = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/fuel_tank_small"));
    public static final PartialModel BOILER = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/boiler"));

    public static final PartialModel STEAM_ENGINE_BASE = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/steam_engine_base"));
    public static final PartialModel STEAM_ENGINE_CRANKSHAFT = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/crankshaft"));
    public static final PartialModel STEAM_ENGINE_ROD = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/connecting_rod"));

    public static final PartialModel JERNOVA_BASE = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/jernova_2"));
    public static final PartialModel JERNOVA_TOP = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/jernova_1"));

    public static final PartialModel WATER_PUMP = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/water_pump"));
    public static final PartialModel HAND_CRANK = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/handle"));
    public static final PartialModel CRUSHER_BLADES = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/crusher_blades"));
    public static final PartialModel VISHELACHIVATEL_LOPASTI = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/ore_leacher_lopasti"));

    // Станок
    public static final PartialModel STANOK_BASE             = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/screw_lathe"));
    public static final PartialModel STANOK_PRESS_CARRIAGE   = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/press_carriage"));
    public static final PartialModel STANOK_PRESS_HEAD       = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/press_head"));
    public static final PartialModel STANOK_WIRE_CARRIAGE    = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/wire_carriage"));
    public static final PartialModel STANOK_WIRE_DRUM        = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/wire_drum"));
    public static final PartialModel STANOK_FREZA_CARRIAGE   = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/milling_carriage"));
    public static final PartialModel STANOK_FREZA_ATTACHMENT = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/freza_attachment"));
    public static final PartialModel STANOK_FREZA            = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/freza"));
    
    public static final PartialModel CENTRIFUGE_CYLINDER_LOPASTI = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/centrifuge_cylinder_lopasti"));

    // Нефтевышка
    public static final PartialModel ROTARY_TABLE_BASE = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/rotary_table_base_part"));
    public static final PartialModel ROTARY_DISK = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/rotary_disk_part"));
    public static final PartialModel DRILL_PIPE = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/drill_pipe_part"));

    // Floodlight partial models (BER / Flywheel)
    public static final PartialModel FLOODLIGHT_BASE     = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_base"));
    public static final PartialModel FLOODLIGHT_YOKE     = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_yoke"));
    public static final PartialModel FLOODLIGHT_DRUM     = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_drum"));
    public static final PartialModel FLOODLIGHT_DRUM_LIT = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/floodlight_drum_lit"));

    // Linear T8 Tube Light Fixtures & Replaceable Tubes (BER)
    public static final PartialModel SINGLE_TUBE_FIXTURE           = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/single_tube_fixture"));
    public static final PartialModel DOUBLE_TUBE_FIXTURE           = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/double_tube_fixture"));
    public static final PartialModel FLUORESCENT_TUBE_CAPS         = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_caps"));
    public static final PartialModel FLUORESCENT_TUBE_GLASS        = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass"));
    public static final PartialModel FLUORESCENT_TUBE_GLASS_LIT    = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass_lit"));
    public static final PartialModel FLUORESCENT_TUBE_GLASS_BROKEN = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/fluorescent_tube_glass_broken"));
    public static final PartialModel LED_TUBE_CAPS                 = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_caps"));
    public static final PartialModel LED_TUBE_DIFFUSER             = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser"));
    public static final PartialModel LED_TUBE_DIFFUSER_LIT         = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser_lit"));
    public static final PartialModel LED_TUBE_DIFFUSER_BROKEN      = PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/led_tube_diffuser_broken"));

    static {
        String[] materials = {"iron", "duralumin", "steel", "titanium", "tungsten_carbide"};
        // ВАЖНО: ключи карты — это РЕАЛЬНЫЕ registry-пути предметов GearItem,
        // именно так ищет модель ShaftVisual.rebuildGear() / ShaftRenderer.
        // Раньше тут были ключи "gear1_steel"/"gear2_steel" — они никогда не совпадали
        // с путями предметов ("steel_gear_small"/"steel_gear_medium"), поэтому шестерни
        // на вале не рендерились (lookup возвращал null и молча пропускался).
        GEAR_MODELS.put("steel_gear_small",  PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/steel_gear_small")));
        GEAR_MODELS.put("steel_gear_medium", PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/steel_gear_medium")));

        String[] diameters = {"light", "medium", "heavy"};
        for (String dia : diameters) {
            for (String mat : materials) {
                String name = "shaft_" + dia + "_" + mat; 
                SHAFT_MODELS.put(name, PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/" + name)));
            }
        }

        PULLEY_MODELS.put("pulley", PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/pulley")));
        STATOR_COILS.put("copper", PartialModel.of(ResourceLocation.fromNamespaceAndPath("trd", "block/stator_coil_copper")));
    }

    public static void init() {}
}
