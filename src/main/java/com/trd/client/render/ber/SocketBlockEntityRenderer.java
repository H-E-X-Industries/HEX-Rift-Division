package com.trd.client.render.ber;

import com.hex.hexrender.direct.HexIrisBridge;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import com.trd.block.basic.industrial.lighting.CarbonLampBlock;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.FluorescentLampBlock;
import com.trd.block.basic.industrial.lighting.LedLampBlock;
import com.trd.block.basic.industrial.lighting.TungstenLampBlock;
import com.trd.block.entity.industrial.lighting.SocketBlockEntity;
import com.trd.main.MainRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Custom BlockEntityRenderer for industrial electric lamp sockets:
 *  1) All 4 bulb types (0.3..128 blocks, seamless zero-pop transition): renders ONE delicate
 *     black-background Gaussian radial glass aura using GL_ONE, GL_ONE ADDITIVE_TRANSPARENCY +
 *     RENDERTYPE_EYES_SHADER (gbuffers_spidereyes) with premultiplied vertex RGB and va = 255,
 *     eliminating hard alpha-discard rings in Photon/Iris and fog washout in vanilla.
 *  2) Incandescent bulbs (Carbon & Tungsten): drawn AFTER the aura so the blazing-hot 3D filament
 *     wire burns razor-sharp at full 1.0f brightness (white-hot gold for tungsten, hot golden-amber-white
 *     for carbon), scaled only by client-side thermal warmup/cooldown and subtle zero-alloc organic
 *     micro-shimmer (Carbon +-3.0%, Tungsten +-1.5%).
 */
public class SocketBlockEntityRenderer implements BlockEntityRenderer<SocketBlockEntity> {

    private static final float SOCKET_SEAT_SHIFT_Y = -0.118f;

    // Thermal inertia durations (seconds) for incandescent bulbs
    private static final float HEAT_UP_SECONDS = 0.25f;
    private static final float COOL_DOWN_SECONDS = 0.45f;

    // Close-range aura & seamless distant radiance thresholds (0.3 to 128 blocks, zero popping)
    private static final double NEAR_FADE_START_BLOCKS = 0.12;
    private static final double NEAR_FADE_FULL_BLOCKS = 0.28;
    private static final double NEAR_FADE_START_SQ = NEAR_FADE_START_BLOCKS * NEAR_FADE_START_BLOCKS;
    public static final double DISTANT_GLOW_START_BLOCKS = 5.0;
    public static final double DISTANT_GLOW_FULL_BLOCKS = 20.0;
    public static final int RENDER_VIEW_DISTANCE = 128;
    private static final long SHADER_CHECK_INTERVAL_NANOS = 250_000_000L;

    // Pre-allocated rotation quaternions for all 6 blockstate FACING orientations (0 allocs/frame)
    private static final Quaternionf ROT_X_NEG_90 = Axis.XP.rotationDegrees(-90.0f);
    private static final Quaternionf ROT_X_NEG_180 = Axis.XP.rotationDegrees(-180.0f);
    private static final Quaternionf ROT_Y_NEG_90 = Axis.YP.rotationDegrees(-90.0f);
    private static final Quaternionf ROT_Y_NEG_180 = Axis.YP.rotationDegrees(-180.0f);
    private static final Quaternionf ROT_Y_NEG_270 = Axis.YP.rotationDegrees(-270.0f);

    private static final ResourceLocation CARBON_FILAMENT_OBJ =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/carbon_bulb_filament.obj");
    private static final ResourceLocation TUNGSTEN_FILAMENT_OBJ =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/tungsten_bulb_filament.obj");
    private static final ResourceLocation CFL_TUBE_OBJ =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/fluorescent_lamp_tube.obj");
    private static final ResourceLocation LED_DOME_OBJ =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/led_lamp_dome.obj");
    // Pure-white 4x4 albedo paired with LabPBR 1.3 filament_emissive_s.png (A=254) for universal HDR bloom
    private static final ResourceLocation FILAMENT_EMISSIVE_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/filament_emissive.png");
    // Black-background 128x128 Gaussian RGB (exact 0 by d=0.96) + wider pow(glow, 0.35) Alpha for vanilla GL_ONE, GL_ONE
    private static final ResourceLocation RADIANCE_GLOW_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/linear_tube_glow.png");

    // Vanilla RenderTypes (100% untouched when !isShaderPackActive())
    private static final RenderType EMISSIVE_SOLID_TYPE = LampRenderTypes.createUnshadedSolid(
            "trd_filament_core", FILAMENT_EMISSIVE_TEXTURE);
    private static final RenderType EMISSIVE_ADDITIVE_TYPE = LampRenderTypes.createUnshadedAdditive(
            "trd_filament_sheath", RADIANCE_GLOW_TEXTURE);
    private static final RenderType DISTANT_RADIANCE_TYPE = LampRenderTypes.createDistantRadiance(
            "trd_distant_lamp_radiance", RADIANCE_GLOW_TEXTURE);

    // Iris/Photon shader-only RenderType (never invoked in vanilla):
    // BeaconBeam -> gbuffers_beaconbeam (opaque deferred G-buffer, flushed BEFORE deferred & gbuffers_water,
    // sets material_mask=32u for native 40x HDR bloom even with Photon defaults + samples LabPBR filament_emissive_s.png)
    private static final RenderType SHADER_EMISSIVE_SOLID_TYPE = LampRenderTypes.createShaderBeaconEmissive(
            "trd_shader_bulb_emissive", FILAMENT_EMISSIVE_TEXTURE);

    // Lazily cached runtime OBJ geometry (loaded directly from mod assets; zero model edits)
    private static volatile WireMesh carbonFilamentMesh;
    private static volatile WireMesh tungstenFilamentMesh;
    private static volatile EmissiveMesh cflTubeMesh;
    private static volatile EmissiveMesh ledDomeMesh;
    private static volatile boolean meshesLoaded = false;

    // Client-side per-socket thermal inertia tracker [0.0 .. 1.0]
    private static final Map<BlockPos, ThermalState> THERMAL_STATES = new HashMap<>();
    private static Level lastThermalLevel = null;

    // Cached Iris shaderpack active state (refreshed every 250ms -> 0 allocations / reflection per frame)
    private static boolean shaderCheckInitialized = false;
    private static boolean cachedShaderPackActive = false;
    private static long lastShaderCheckNanos = 0L;

    public SocketBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    public static boolean isShaderPackActive() {
        long now = System.nanoTime();
        if (!shaderCheckInitialized || (now - lastShaderCheckNanos) >= SHADER_CHECK_INTERVAL_NANOS) {
            shaderCheckInitialized = true;
            lastShaderCheckNanos = now;
            cachedShaderPackActive = HexIrisBridge.isShaderPackInUse();
        }
        return cachedShaderPackActive;
    }

    public static void invalidateMeshCache() {
        meshesLoaded = false;
        carbonFilamentMesh = null;
        tungstenFilamentMesh = null;
        cflTubeMesh = null;
        ledDomeMesh = null;
        THERMAL_STATES.clear();
        lastThermalLevel = null;
        shaderCheckInitialized = false;
        lastShaderCheckNanos = 0L;
    }

    /**
     * Returns the live client-side incandescent thermal heat [0.0..1.0] for {@code pos},
     * or {@code -1.0f} if this socket has no tracked thermal state yet.
     */
    public static float getThermalHeat(BlockPos pos) {
        ThermalState ts = THERMAL_STATES.get(pos);
        return (ts != null) ? ts.heat : -1.0f;
    }

    @Override
    public void render(SocketBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        // Skip all emissive filament sheaths and additive glow halos during shader shadow passes
        if (HexIrisBridge.isShadowPassActive()) {
            return;
        }

        BlockState state = be.getBlockState();
        if (!(state.getBlock() instanceof ElectricLampBlock lampBlock)) {
            THERMAL_STATES.remove(be.getBlockPos());
            return;
        }

        Level level = be.getLevel();
        if (level == null) {
            return;
        }
        if (level != lastThermalLevel) {
            THERMAL_STATES.clear();
            lastThermalLevel = level;
        }

        boolean isBroken = state.hasProperty(ElectricLampBlock.BROKEN) && state.getValue(ElectricLampBlock.BROKEN);
        boolean isLit = !isBroken && state.hasProperty(ElectricLampBlock.LIT) && state.getValue(ElectricLampBlock.LIT);
        boolean isIncandescent = (lampBlock instanceof CarbonLampBlock || lampBlock instanceof TungstenLampBlock);

        BlockPos pos = be.getBlockPos();
        boolean shaderActive = isShaderPackActive();

        float heat;
        if (isIncandescent) {
            heat = updateThermalHeat(pos, isLit, isBroken);
            if (heat <= 0.004f) {
                return;
            }
        } else {
            THERMAL_STATES.remove(pos);
            if (!isLit) {
                return;
            }
            heat = 1.0f;
        }

        ensureMeshesLoaded();

        // Subtle deterministic organic thermal shimmer ONLY for incandescent bulbs (0 allocs)
        float shimmer = isIncandescent
                ? computeThermalShimmer(level, pos, partialTick, lampBlock instanceof TungstenLampBlock, heat)
                : 1.0f;

        if (!shaderActive) {
            // === VANILLA PATH (100% untouched) ===
            renderBulbAuraAndRadiance(lampBlock, pos, state, poseStack, bufferSource, heat, shimmer);
            if (isIncandescent) {
                renderIncandescentPasses(lampBlock, state, poseStack, bufferSource, heat, shimmer);
            }
        } else {
            // === IRIS / PHOTON SHADER PATH ===
            // 3D full-emissive opaque deferred pass (gbuffers_beaconbeam -> material_mask=32u -> 40x native
            // 6-octave HDR bloom + LabPBR specular sampling, rendered BEFORE deferred shading & translucent glass
            // with zero software billboards so Photon's a < 0.1 translucent discard can never create rings/circles).
            renderShaderEmissiveGeometry(lampBlock, pos, state, poseStack, bufferSource, heat, shimmer);
        }
    }

    /**
     * Deterministic zero-allocation thermal micro-shimmer for incandescent lamps:
     * - Carbon:   +-3.0% gentle slow warm breathing
     * - Tungsten: +-1.5% subtle crisp incandescent hum
     */
    private static float computeThermalShimmer(Level level, BlockPos pos, float partialTick,
                                               boolean isTungsten, float heat) {
        double phase = (pos.hashCode() & 0xFFFF) * 0.00009587379924285257; // 2*PI / 65536
        double timeSec = (level.getGameTime() + (double) partialTick) * 0.05;
        if (isTungsten) {
            double wave = 0.65 * Math.sin(timeSec * 3.7 + phase)
                    + 0.35 * Math.sin(timeSec * 7.9 + phase * 1.73);
            return 1.0f + (float) (0.015 * wave) * heat;
        } else {
            double wave = 0.70 * Math.sin(timeSec * 2.1 + phase)
                    + 0.30 * Math.sin(timeSec * 4.6 + phase * 2.17);
            return 1.0f + (float) (0.030 * wave) * heat;
        }
    }

    private static float updateThermalHeat(BlockPos pos, boolean isLit, boolean isBroken) {
        if (isBroken) {
            THERMAL_STATES.remove(pos);
            return 0.0f;
        }

        long now = System.nanoTime();
        ThermalState ts = THERMAL_STATES.get(pos);
        if (ts == null) {
            if (!isLit) {
                return 0.0f;
            }
            ts = new ThermalState(0.05f, now);
            THERMAL_STATES.put(pos.immutable(), ts);
            return ts.heat;
        }

        long elapsedNanos = now - ts.lastNanos;
        if (elapsedNanos > 1_000_000_000L) {
            if (!isLit) {
                THERMAL_STATES.remove(pos);
                return 0.0f;
            }
            ts.heat = 0.05f;
            ts.lastNanos = now;
            return ts.heat;
        }
        float dt = Mth.clamp(elapsedNanos * 1.0e-9f, 0.0f, 0.10f);
        ts.lastNanos = now;

        if (isLit) {
            ts.heat = Math.min(1.0f, ts.heat + dt / HEAT_UP_SECONDS);
        } else {
            ts.heat = Math.max(0.0f, ts.heat - dt / COOL_DOWN_SECONDS);
            if (ts.heat <= 0.004f) {
                THERMAL_STATES.remove(pos);
                return 0.0f;
            }
        }
        return ts.heat;
    }

    private static void renderIncandescentPasses(ElectricLampBlock lampBlock, BlockState state,
                                                 PoseStack poseStack, MultiBufferSource bufferSource,
                                                 float heat, float shimmer) {
        boolean isTungsten = lampBlock instanceof TungstenLampBlock;
        WireMesh wire = isTungsten ? tungstenFilamentMesh : carbonFilamentMesh;
        if (wire == null) {
            return;
        }

        Direction facing = state.hasProperty(ElectricLampBlock.FACING)
                ? state.getValue(ElectricLampBlock.FACING)
                : Direction.UP;

        poseStack.pushPose();
        applyBlockstateFacingTransform(poseStack, facing);
        poseStack.translate(0.0f, SOCKET_SEAT_SHIFT_Y, 0.0f);
        Matrix4f mat = poseStack.last().pose();

        // Blazing-hot blackbody filament color curve at full 1.0f brightness (never dimmed by halo intensity)
        int coreRgb = sampleBlackbodyCorePacked(isTungsten, heat);
        int innerRgb = sampleBlackbodySheathInnerPacked(isTungsten, heat);
        int outerRgb = sampleBlackbodySheathOuterPacked(isTungsten, heat);
        float glowPower = (float) Math.pow(heat, 1.35) * shimmer;

        // Pass A: Blazing fullbright 3D filament wire (1.08x micro-inflation prevents Z-fighting with baked wire).
        // Routed via RENDERTYPE_EYES_SHADER (gbuffers_spidereyes) at full 1.0f incandescent brightness so it burns
        // razor-sharp and triggers crisp HDR bloom in Photon while clearly outshining the soft outer glass aura.
        int coreAlpha = Mth.clamp(Math.round(Mth.clamp(heat * 1.45f, 0.0f, 1.0f) * 255.0f), 0, 255);
        if (coreAlpha > 4) {
            VertexConsumer coreConsumer = bufferSource.getBuffer(EMISSIVE_SOLID_TYPE);
            int cR = Mth.clamp(Math.round(((coreRgb >> 16) & 0xFF) * shimmer), 0, 255);
            int cG = Mth.clamp(Math.round(((coreRgb >> 8) & 0xFF) * shimmer), 0, 255);
            int cB = Mth.clamp(Math.round((coreRgb & 0xFF) * shimmer), 0, 255);
            wire.emitInflated(mat, coreConsumer, 1.08f, cR, cG, cB, coreAlpha);
        }

        // Pass B (Vanilla only): Crisp shape-conforming GL_ONE, GL_ONE additive wire sheaths hugging the 3D wire
        // (premultiplied vertex RGB, va = 255). Skipped under Iris shaderpacks where native HDR bloom handles it.
        if (!isShaderPackActive()) {
            VertexConsumer addConsumer = bufferSource.getBuffer(EMISSIVE_ADDITIVE_TYPE);

            float innerScale = isTungsten ? 1.38f : 1.44f;
            float innerGain = (isTungsten ? 0.34f : 0.38f) * glowPower;
            int inR = Mth.clamp(Math.round(((innerRgb >> 16) & 0xFF) * innerGain), 0, 255);
            int inG = Mth.clamp(Math.round(((innerRgb >> 8) & 0xFF) * innerGain), 0, 255);
            int inB = Mth.clamp(Math.round((innerRgb & 0xFF) * innerGain), 0, 255);
            if ((inR | inG | inB) > 2) {
                wire.emitInflated(mat, addConsumer, innerScale, inR, inG, inB, 255);
            }

            float outerScale = isTungsten ? 1.90f : 2.05f;
            float outerGain = (isTungsten ? 0.13f : 0.15f) * glowPower;
            int outR = Mth.clamp(Math.round(((outerRgb >> 16) & 0xFF) * outerGain), 0, 255);
            int outG = Mth.clamp(Math.round(((outerRgb >> 8) & 0xFF) * outerGain), 0, 255);
            int outB = Mth.clamp(Math.round((outerRgb & 0xFF) * outerGain), 0, 255);
            if ((outR | outG | outB) > 2) {
                wire.emitInflated(mat, addConsumer, outerScale, outR, outG, outB, 255);
            }
        }

        poseStack.popPose();
    }

    /**
     * Renders ONE delicate radial glass aura centered on the bulb (0.3..128 blocks, seamless zero-pop
     * transition into distant visibility) using premultiplied vertex RGB (va = 255) and our black-background
     * Gaussian RGB + wider pow(glow, 0.35) alpha texture under GL_ONE, GL_ONE ADDITIVE_TRANSPARENCY.
     */
    private static void renderBulbAuraAndRadiance(ElectricLampBlock lampBlock, BlockPos pos, BlockState state,
                                                  PoseStack poseStack, MultiBufferSource bufferSource,
                                                  float heat, float shimmer) {
        float localHeight;
        if (lampBlock instanceof LedLampBlock) {
            localHeight = 0.333f;
        } else if (lampBlock instanceof FluorescentLampBlock) {
            localHeight = 0.327f;
        } else if (lampBlock instanceof TungstenLampBlock) {
            localHeight = 0.293f;
        } else {
            localHeight = 0.284f;
        }
        Direction facing = state.hasProperty(ElectricLampBlock.FACING)
                ? state.getValue(ElectricLampBlock.FACING)
                : Direction.UP;
        double dOff = localHeight - 0.5;
        double localX = 0.5 + facing.getStepX() * dOff;
        double localY = 0.5 + facing.getStepY() * dOff;
        double localZ = 0.5 + facing.getStepZ() * dOff;

        Vec3 camPos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double toCamX = camPos.x - (pos.getX() + localX);
        double toCamY = camPos.y - (pos.getY() + localY);
        double toCamZ = camPos.z - (pos.getZ() + localZ);
        double distSq = toCamX * toCamX + toCamY * toCamY + toCamZ * toCamZ;

        // Prevent full-screen flash if camera clips directly inside the bulb (< 0.12 blocks)
        if (distSq <= NEAR_FADE_START_SQ) {
            return;
        }

        double dist = Math.sqrt(distSq);

        // Smooth near-camera ramp (0.12..0.28 -> full 1.0 by 0.30 blocks)
        double nearT = Mth.clamp((dist - NEAR_FADE_START_BLOCKS) / (NEAR_FADE_FULL_BLOCKS - NEAR_FADE_START_BLOCKS), 0.0, 1.0);
        float nearFade = (float) (nearT * nearT * (3.0 - 2.0 * nearT));

        // Seamless ramp into distant visibility (5.0..20.0+ blocks, zero popping)
        double distT = Mth.clamp((dist - DISTANT_GLOW_START_BLOCKS) / (DISTANT_GLOW_FULL_BLOCKS - DISTANT_GLOW_START_BLOCKS), 0.0, 1.0);
        float distFade = (float) (distT * distT * (3.0 - 2.0 * distT));

        float heatFade = (float) Math.pow(heat, 1.25);
        float baseScale = nearFade * heatFade * shimmer;
        if (baseScale <= 0.004f) {
            return;
        }

        int baseR, baseG, baseB;
        float closeRadius;
        float closeIntensity, distIntensity;

        if (lampBlock instanceof LedLampBlock) {
            baseR = 240; baseG = 247; baseB = 255;       // Soft clean white [0.94, 0.97, 1.00]
            closeRadius = 0.24f;
            closeIntensity = 0.16f;
            distIntensity = 0.50f;
        } else if (lampBlock instanceof FluorescentLampBlock) {
            baseR = 235; baseG = 247; baseB = 255;       // Soft clean cool white [0.92, 0.97, 1.00]
            closeRadius = 0.24f;
            closeIntensity = 0.16f;
            distIntensity = 0.50f;
        } else if (lampBlock instanceof TungstenLampBlock) {
            // Warm golden-yellow [1.00, 0.76, 0.30] shifting deeper amber-red during warmup/cooldown
            int packed = sampleAuraColorPacked(true, heat);
            baseR = (packed >> 16) & 0xFF;
            baseG = (packed >> 8) & 0xFF;
            baseB = packed & 0xFF;
            closeRadius = 0.25f;
            closeIntensity = 0.18f;
            distIntensity = 0.46f;
        } else {
            // Warm amber-orange [1.00, 0.48, 0.14] shifting deeper cherry-ember during warmup/cooldown
            int packed = sampleAuraColorPacked(false, heat);
            baseR = (packed >> 16) & 0xFF;
            baseG = (packed >> 8) & 0xFF;
            baseB = packed & 0xFF;
            closeRadius = 0.25f;
            closeIntensity = 0.22f;
            distIntensity = 0.44f;
        }

        // Premultiply intensity strictly into vertex RGB, passing va = 255 (1.0f) for native GL_ONE, GL_ONE
        float intensity = Mth.lerp(distFade, closeIntensity, distIntensity) * baseScale;
        int vr = Mth.clamp(Math.round(baseR * intensity), 0, 255);
        int vg = Mth.clamp(Math.round(baseG * intensity), 0, 255);
        int vb = Mth.clamp(Math.round(baseB * intensity), 0, 255);
        if ((vr | vg | vb) == 0) {
            return;
        }

        // Tight close-range aura (~0.24-0.25 blocks), growing smoothly beyond 5 blocks for distant readability
        float distGrow = 0.013f * (float) Math.min(Math.max(dist - DISTANT_GLOW_START_BLOCKS, 0.0), 65.0);
        float radiusPulse = 1.0f + (shimmer - 1.0f) * 0.5f;
        float halfSize = (closeRadius + distGrow) * radiusPulse;

        // Subtle camera-ward bias (0.032 blocks up close -> 0.140 blocks far) so glass/socket never splits the aura
        float camBias = Mth.lerp(distFade, 0.032f, 0.140f);
        double invD = 1.0 / dist;
        double bx = localX + toCamX * invD * camBias;
        double by = localY + toCamY * invD * camBias;
        double bz = localZ + toCamZ * invD * camBias;

        Quaternionf camRot = Minecraft.getInstance().getEntityRenderDispatcher().cameraOrientation();

        poseStack.pushPose();
        poseStack.translate(bx, by, bz);
        poseStack.mulPose(camRot);

        Matrix4f mat = poseStack.last().pose();
        VertexConsumer consumer = bufferSource.getBuffer(DISTANT_RADIANCE_TYPE);
        emitBillboardQuad(mat, consumer, halfSize, vr, vg, vb, 255);

        poseStack.popPose();
    }

    /**
     * Shader-only 3D full-emissive deferred pass via RENDERTYPE_BEACON_BEAM_SHADER (gbuffers_beaconbeam):
     * flushed by Iris BEFORE deferred shading and BEFORE translucent glass (gbuffers_water), writing into
     * the opaque G-buffer with material_mask = 32u (40x native HDR bloom even with Photon default settings)
     * AND sampling LabPBR filament_emissive_s.png (A=254) when Specular Mapping is enabled.
     *
     * For thin incandescent filaments, wire thickness adapts smoothly with camera distance (staying cleanly
     * inside the glass bulb) to prevent sub-pixel aliasing so native multi-octave HDR bloom stays lush at
     * both close and far range without any translucent billboard quads.
     */
    private static void renderShaderEmissiveGeometry(ElectricLampBlock lampBlock, BlockPos pos, BlockState state,
                                                     PoseStack poseStack, MultiBufferSource bufferSource,
                                                     float heat, float shimmer) {
        Direction facing = state.hasProperty(ElectricLampBlock.FACING)
                ? state.getValue(ElectricLampBlock.FACING)
                : Direction.UP;

        poseStack.pushPose();
        applyBlockstateFacingTransform(poseStack, facing);
        poseStack.translate(0.0f, SOCKET_SEAT_SHIFT_Y, 0.0f);
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();

        VertexConsumer consumer = bufferSource.getBuffer(SHADER_EMISSIVE_SOLID_TYPE);

        if (lampBlock instanceof TungstenLampBlock || lampBlock instanceof CarbonLampBlock) {
            boolean isTungsten = lampBlock instanceof TungstenLampBlock;
            WireMesh wire = isTungsten ? tungstenFilamentMesh : carbonFilamentMesh;
            if (wire != null) {
                Vec3 camPos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
                double dx = camPos.x - (pos.getX() + 0.5);
                double dy = camPos.y - (pos.getY() + 0.5);
                double dz = camPos.z - (pos.getZ() + 0.5);
                float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                float distT = Mth.clamp((dist - 3.0f) / 25.0f, 0.0f, 1.0f);
                // Crisp recognizable filament up close; sub-pixel-safe thickness at distance (well inside glass)
                float wireScale = isTungsten
                        ? Mth.lerp(distT, 1.22f, 2.25f)
                        : Mth.lerp(distT, 1.15f, 1.75f);

                int coreRgb = sampleShaderFilamentCorePacked(isTungsten, heat);
                float intensity = Mth.clamp(heat * 1.25f, 0.0f, 1.0f) * shimmer;
                int r = Mth.clamp(Math.round(((coreRgb >> 16) & 0xFF) * intensity), 0, 255);
                int g = Mth.clamp(Math.round(((coreRgb >> 8) & 0xFF) * intensity), 0, 255);
                int b = Mth.clamp(Math.round((coreRgb & 0xFF) * intensity), 0, 255);
                if ((r | g | b) > 4) {
                    wire.emitInflatedBlock(pose, mat, consumer, wireScale, r, g, b);
                }
            }
        } else if (lampBlock instanceof FluorescentLampBlock) {
            if (cflTubeMesh != null) {
                cflTubeMesh.emitDisplacedBlock(pose, mat, consumer, 0.0012f, 236, 248, 255);
            }
        } else if (lampBlock instanceof LedLampBlock) {
            if (ledDomeMesh != null) {
                ledDomeMesh.emitDisplacedBlock(pose, mat, consumer, 0.0012f, 248, 252, 255);
            }
        }

        poseStack.popPose();
    }

    private static void emitBillboardQuad(Matrix4f mat, VertexConsumer consumer, float halfSize,
                                          int r, int g, int b, int a) {
        consumer.addVertex(mat, -halfSize, -halfSize, 0.0f).setColor(r, g, b, a).setUv(0.0f, 1.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(0.0f, 1.0f, 0.0f);
        consumer.addVertex(mat,  halfSize, -halfSize, 0.0f).setColor(r, g, b, a).setUv(1.0f, 1.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(0.0f, 1.0f, 0.0f);
        consumer.addVertex(mat,  halfSize,  halfSize, 0.0f).setColor(r, g, b, a).setUv(1.0f, 0.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(0.0f, 1.0f, 0.0f);
        consumer.addVertex(mat, -halfSize,  halfSize, 0.0f).setColor(r, g, b, a).setUv(0.0f, 0.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(0.0f, 1.0f, 0.0f);
    }

    /**
     * Applies exact Minecraft BlockModelRotation matching blockstates/*.json across all 6 FACING directions
     * using pre-allocated constant quaternions (zero heap allocations per frame).
     */
    private static void applyBlockstateFacingTransform(PoseStack poseStack, Direction facing) {
        if (facing == Direction.UP) {
            return;
        }
        poseStack.translate(0.5f, 0.5f, 0.5f);
        switch (facing) {
            case DOWN -> poseStack.mulPose(ROT_X_NEG_180);
            case NORTH -> poseStack.mulPose(ROT_X_NEG_90);
            case SOUTH -> {
                poseStack.mulPose(ROT_Y_NEG_180);
                poseStack.mulPose(ROT_X_NEG_90);
            }
            case WEST -> {
                poseStack.mulPose(ROT_Y_NEG_270);
                poseStack.mulPose(ROT_X_NEG_90);
            }
            case EAST -> {
                poseStack.mulPose(ROT_Y_NEG_90);
                poseStack.mulPose(ROT_X_NEG_90);
            }
            default -> {}
        }
        poseStack.translate(-0.5f, -0.5f, -0.5f);
    }

    // ==================== BLACKBODY THERMAL COLOR CURVES (ZERO-ALLOC PACKED RGB) ====================

    /**
     * Packed 24-bit RGB warm incandescent tint for glass scatter, pinpoint halo, and close-range glare:
     * - Carbon (~1900-2100K):   cherry-ember (255, 61, 10) -> cozy amber-orange (255, 128, 36) [1.00, 0.50, 0.14]
     * - Tungsten (~2600-2800K): glowing red-amber (255, 92, 18) -> soft warm ivory-gold (255, 184, 71) [1.00, 0.72, 0.28]
     */
    public static int sampleIncandescentTintPacked(boolean isTungsten, float heat) {
        float t = Mth.clamp(heat / 0.55f, 0.0f, 1.0f);
        float smooth = t * t * (3.0f - 2.0f * t);
        if (isTungsten) {
            return lerpRgbPacked(255, 92, 18, 255, 184, 71, smooth);
        } else {
            return lerpRgbPacked(255, 61, 10, 255, 128, 36, smooth);
        }
    }

    /**
     * Packed 24-bit RGB for the delicate incandescent glass aura, warming through ember tones during warmup/cooldown:
     * - Tungsten: red-amber    (255, 96, 18) -> warm golden-yellow (255, 194, 77) [1.00, 0.76, 0.30]
     * - Carbon:   cherry-ember (255, 61, 10) -> warm amber-orange  (255, 122, 36) [1.00, 0.48, 0.14]
     */
    private static int sampleAuraColorPacked(boolean isTungsten, float heat) {
        float t = Mth.clamp(heat / 0.55f, 0.0f, 1.0f);
        float smooth = t * t * (3.0f - 2.0f * t);
        if (isTungsten) {
            return lerpRgbPacked(255, 96, 18, 255, 194, 77, smooth);
        } else {
            return lerpRgbPacked(255, 61, 10, 255, 122, 36, smooth);
        }
    }

    /**
     * Packed 24-bit RGB for shader-only incandescent filaments under Photon/Iris gbuffers_beaconbeam
     * (material_mask = 32u scales emission by 0.1 + 0.9 * cube(hsl.z), so slightly hotter core lightness
     * drives strong native 6-octave HDR bloom while preserving clear Carbon amber vs Tungsten gold contrast).
     */
    private static int sampleShaderFilamentCorePacked(boolean isTungsten, float heat) {
        if (heat < 0.45f) {
            float t = Mth.clamp(heat / 0.45f, 0.0f, 1.0f);
            return isTungsten
                    ? lerpRgbPacked(205, 44, 10, 255, 148, 38, t)
                    : lerpRgbPacked(192, 34, 8, 255, 118, 28, t);
        } else {
            float t = Mth.clamp((heat - 0.45f) / 0.55f, 0.0f, 1.0f);
            if (isTungsten) {
                // Blazing white-hot gold tungsten coil (hsl.z ~ 0.94 -> ~10.7 linear HDR)
                return lerpRgbPacked(255, 148, 38, 255, 248, 224, t);
            } else {
                // Blazing warm amber-gold M-shaped carbon coil (hsl.z ~ 0.78 -> strong warm amber HDR bloom)
                return lerpRgbPacked(255, 118, 28, 255, 224, 142, t);
            }
        }
    }

    private static int sampleBlackbodyCorePacked(boolean isTungsten, float heat) {
        if (heat < 0.45f) {
            float t = Mth.clamp(heat / 0.45f, 0.0f, 1.0f);
            // Deep cherry-red -> fiery orange-yellow
            return isTungsten
                    ? lerpRgbPacked(180, 32, 8, 248, 128, 28, t)
                    : lerpRgbPacked(172, 26, 6, 245, 96, 20, t);
        } else {
            float t = Mth.clamp((heat - 0.45f) / 0.55f, 0.0f, 1.0f);
            if (isTungsten) {
                // Fiery orange-yellow -> blazing white-hot gold tungsten wire [1.00, 0.97, 0.85]
                return lerpRgbPacked(248, 128, 28, 255, 247, 217, t);
            } else {
                // Fiery orange -> blazing hot golden-amber-white M-shaped carbon wire [1.00, 0.82, 0.38]
                return lerpRgbPacked(245, 96, 20, 255, 209, 97, t);
            }
        }
    }

    private static int sampleBlackbodySheathInnerPacked(boolean isTungsten, float heat) {
        if (isTungsten) {
            // Cherry-red -> soft warm ivory-gold (#FFB847)
            return lerpRgbPacked(205, 42, 8, 255, 184, 71, heat);
        } else {
            // Deep cherry-red -> rich cozy amber-orange (#FF7218)
            return lerpRgbPacked(175, 22, 4, 255, 114, 24, heat);
        }
    }

    private static int sampleBlackbodySheathOuterPacked(boolean isTungsten, float heat) {
        if (isTungsten) {
            // Deep red -> warm golden-amber (#FF8E26)
            return lerpRgbPacked(162, 24, 4, 255, 142, 38, heat);
        } else {
            // Dark cherry -> deep amber-orange (#E4400C)
            return lerpRgbPacked(128, 12, 2, 228, 64, 12, heat);
        }
    }

    private static int lerpRgbPacked(int r0, int g0, int b0, int r1, int g1, int b1, float t) {
        int r = Math.round(Mth.lerp(t, r0, r1));
        int g = Math.round(Mth.lerp(t, g0, g1));
        int b = Math.round(Mth.lerp(t, b0, b1));
        return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    // ==================== RUNTIME OBJ MESH LOADER (ZERO DUPLICATION) ====================

    private static void ensureMeshesLoaded() {
        if (meshesLoaded) {
            return;
        }
        synchronized (SocketBlockEntityRenderer.class) {
            if (meshesLoaded) {
                return;
            }
            carbonFilamentMesh = loadWireMesh(CARBON_FILAMENT_OBJ);
            tungstenFilamentMesh = loadWireMesh(TUNGSTEN_FILAMENT_OBJ);
            cflTubeMesh = loadEmissiveMesh(CFL_TUBE_OBJ);
            ledDomeMesh = loadEmissiveMesh(LED_DOME_OBJ);
            meshesLoaded = true;
        }
    }

    private static EmissiveMesh loadEmissiveMesh(ResourceLocation loc) {
        ParsedObj obj = parseObj(loc);
        if (obj == null || obj.verts.isEmpty()) {
            return null;
        }
        int count = obj.verts.size();
        float[] vx = new float[count];
        float[] vy = new float[count];
        float[] vz = new float[count];
        float[] nx = new float[count];
        float[] ny = new float[count];
        float[] nz = new float[count];
        for (int i = 0; i < count; i++) {
            float[] v = obj.verts.get(i);
            vx[i] = v[0];
            vy[i] = v[1];
            vz[i] = v[2];
        }
        // Accumulate smooth outward vertex normals from face cross products once at load time
        int[][] quads = obj.quads.toArray(new int[0][]);
        for (int[] q : quads) {
            int i0 = q[0], i1 = q[1], i2 = q[2];
            float e1x = vx[i1] - vx[i0], e1y = vy[i1] - vy[i0], e1z = vz[i1] - vz[i0];
            float e2x = vx[i2] - vx[i0], e2y = vy[i2] - vy[i0], e2z = vz[i2] - vz[i0];
            float fnx = e1y * e2z - e1z * e2y;
            float fny = e1z * e2x - e1x * e2z;
            float fnz = e1x * e2y - e1y * e2x;
            for (int k = 0; k < 4; k++) {
                int idx = q[k];
                if (k == 3 && idx == q[2]) {
                    continue;
                }
                nx[idx] += fnx;
                ny[idx] += fny;
                nz[idx] += fnz;
            }
        }
        for (int i = 0; i < count; i++) {
            float len = (float) Math.sqrt(nx[i] * nx[i] + ny[i] * ny[i] + nz[i] * nz[i]);
            if (len > 1.0e-5f) {
                float inv = 1.0f / len;
                nx[i] *= inv;
                ny[i] *= inv;
                nz[i] *= inv;
            } else {
                ny[i] = 1.0f;
            }
        }
        return new EmissiveMesh(vx, vy, vz, nx, ny, nz, quads);
    }

    private static WireMesh loadWireMesh(ResourceLocation loc) {
        ParsedObj obj = parseObj(loc);
        if (obj == null || obj.verts.isEmpty()) {
            return null;
        }

        int count = obj.verts.size();
        float[] vx = new float[count];
        float[] vy = new float[count];
        float[] vz = new float[count];
        float[] dx = new float[count];
        float[] dy = new float[count];
        float[] dz = new float[count];
        for (int i = 0; i < count; i++) {
            float[] v = obj.verts.get(i);
            vx[i] = v[0];
            vy[i] = v[1];
            vz[i] = v[2];
        }

        // Recover exact 4-vertex cross-section rings topologically via BFS from an end-cap quad,
        // so non-sequential vertex indices (such as carbon_bulb_filament's end rings) inflate cleanly.
        int[] deg = new int[count];
        List<Set<Integer>> adj = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            adj.add(new HashSet<>());
        }
        for (int[] q : obj.quads) {
            for (int k = 0; k < 4; k++) {
                int a = q[k];
                int b = q[(k + 1) & 3];
                deg[a]++;
                if (a != b) {
                    adj.get(a).add(b);
                    adj.get(b).add(a);
                }
            }
        }

        int[] startCap = null;
        for (int[] q : obj.quads) {
            if (deg[q[0]] == 3 && deg[q[1]] == 3 && deg[q[2]] == 3 && deg[q[3]] == 3) {
                startCap = q;
                break;
            }
        }

        List<List<Integer>> rings = new ArrayList<>();
        if (startCap != null) {
            boolean[] visited = new boolean[count];
            List<Integer> first = new ArrayList<>(4);
            for (int idx : startCap) {
                if (!visited[idx]) {
                    visited[idx] = true;
                    first.add(idx);
                }
            }
            rings.add(first);
            int visitedCount = first.size();
            while (visitedCount < count) {
                List<Integer> prev = rings.get(rings.size() - 1);
                List<Integer> next = new ArrayList<>(4);
                for (int u : prev) {
                    for (int nb : adj.get(u)) {
                        if (!visited[nb]) {
                            visited[nb] = true;
                            next.add(nb);
                            visitedCount++;
                        }
                    }
                }
                if (next.isEmpty()) {
                    break;
                }
                rings.add(next);
            }
        }

        // Fallback if a custom mesh has no end caps
        if (rings.isEmpty()) {
            int numRings = count / 4;
            for (int r = 0; r < numRings; r++) {
                List<Integer> ring = new ArrayList<>(4);
                for (int k = 0; k < 4; k++) {
                    ring.add(r * 4 + k);
                }
                rings.add(ring);
            }
        }

        int numRings = rings.size();
        float[][] centers = new float[numRings][3];
        float[] meanRadii = new float[numRings];

        for (int r = 0; r < numRings; r++) {
            List<Integer> ring = rings.get(r);
            float mx = 0.0f, my = 0.0f, mz = 0.0f;
            for (int idx : ring) {
                mx += vx[idx];
                my += vy[idx];
                mz += vz[idx];
            }
            float inv = 1.0f / ring.size();
            mx *= inv;
            my *= inv;
            mz *= inv;
            centers[r][0] = mx;
            centers[r][1] = my;
            centers[r][2] = mz;

            float radSum = 0.0f;
            for (int idx : ring) {
                float ox = vx[idx] - mx;
                float oy = vy[idx] - my;
                float oz = vz[idx] - mz;
                dx[idx] = ox;
                dy[idx] = oy;
                dz[idx] = oz;
                radSum += (float) Math.sqrt(ox * ox + oy * oy + oz * oz);
            }
            meanRadii[r] = radSum * inv;
        }

        // Gently extend the two end-cap rings along the wire tip tangent so sheaths wrap the wire ends with zero Z-fighting
        if (numRings >= 2) {
            addEndCapAxialExtension(rings.get(0), centers[0], centers[1], meanRadii[0] * 0.45f, dx, dy, dz);
            addEndCapAxialExtension(rings.get(numRings - 1), centers[numRings - 1], centers[numRings - 2],
                    meanRadii[numRings - 1] * 0.45f, dx, dy, dz);
        }

        return new WireMesh(vx, vy, vz, dx, dy, dz, obj.quads.toArray(new int[0][]));
    }

    private static void addEndCapAxialExtension(List<Integer> capRing, float[] capCenter, float[] neighborCenter,
                                                float extent, float[] dx, float[] dy, float[] dz) {
        float tx = capCenter[0] - neighborCenter[0];
        float ty = capCenter[1] - neighborCenter[1];
        float tz = capCenter[2] - neighborCenter[2];
        float len = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (len < 1.0e-5f) {
            return;
        }
        float scale = extent / len;
        tx *= scale;
        ty *= scale;
        tz *= scale;
        for (int idx : capRing) {
            dx[idx] += tx;
            dy[idx] += ty;
            dz[idx] += tz;
        }
    }

    private static ParsedObj parseObj(ResourceLocation loc) {
        Optional<Resource> res = Minecraft.getInstance().getResourceManager().getResource(loc);
        if (res.isEmpty()) {
            return null;
        }
        List<float[]> verts = new ArrayList<>();
        List<int[]> quads = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(res.get().open(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("v ")) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length >= 4) {
                        verts.add(new float[]{Float.parseFloat(p[1]), Float.parseFloat(p[2]), Float.parseFloat(p[3])});
                    }
                } else if (line.startsWith("f ")) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length == 5) {
                        quads.add(new int[]{
                                parseIdx(p[1]), parseIdx(p[2]), parseIdx(p[3]), parseIdx(p[4])
                        });
                    } else if (p.length == 4) {
                        int i0 = parseIdx(p[1]), i1 = parseIdx(p[2]), i2 = parseIdx(p[3]);
                        quads.add(new int[]{i0, i1, i2, i2});
                    }
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return new ParsedObj(verts, quads);
    }

    private static int parseIdx(String token) {
        int slash = token.indexOf('/');
        String num = (slash >= 0) ? token.substring(0, slash) : token;
        return Integer.parseInt(num) - 1;
    }

    @Override
    public int getViewDistance() {
        return RENDER_VIEW_DISTANCE;
    }

    @Override
    public AABB getRenderBoundingBox(SocketBlockEntity be) {
        return be.getCachedRenderBoundingBox();
    }

    private static final class ThermalState {
        float heat;
        long lastNanos;

        ThermalState(float heat, long lastNanos) {
            this.heat = heat;
            this.lastNanos = lastNanos;
        }
    }

    private record ParsedObj(List<float[]> verts, List<int[]> quads) {
    }

    /**
     * Exact filament wire mesh supporting clean radial thickness inflation along the 3D wire centerline
     * with zero per-frame allocations (primitive array iteration).
     */
    private record WireMesh(float[] vx, float[] vy, float[] vz,
                            float[] dx, float[] dy, float[] dz,
                            int[][] quads) {
        void emitInflated(Matrix4f mat, VertexConsumer consumer, float thicknessScale, int r, int g, int b, int a) {
            float expand = thicknessScale - 1.0f;
            for (int qi = 0, qn = quads.length; qi < qn; qi++) {
                int[] q = quads[qi];
                for (int k = 0; k < 4; k++) {
                    int i = q[k];
                    float x = vx[i] + dx[i] * expand;
                    float y = vy[i] + dy[i] * expand;
                    float z = vz[i] + dz[i] * expand;
                    consumer.addVertex(mat, x, y, z)
                            .setColor(r, g, b, a)
                            .setUv(0.5f, 0.5f)
                            .setOverlay(OverlayTexture.NO_OVERLAY)
                            .setLight(LightTexture.FULL_BRIGHT)
                            .setNormal(0.0f, 1.0f, 0.0f);
                }
            }
        }

        /** Emits DefaultVertexFormat.BLOCK vertices for shader-only RENDERTYPE_BEACON_BEAM_SHADER (0 allocs). */
        void emitInflatedBlock(PoseStack.Pose pose, Matrix4f mat, VertexConsumer consumer,
                               float thicknessScale, int r, int g, int b) {
            float expand = thicknessScale - 1.0f;
            for (int qi = 0, qn = quads.length; qi < qn; qi++) {
                int[] q = quads[qi];
                for (int k = 0; k < 4; k++) {
                    int i = q[k];
                    float x = vx[i] + dx[i] * expand;
                    float y = vy[i] + dy[i] * expand;
                    float z = vz[i] + dz[i] * expand;
                    consumer.addVertex(mat, x, y, z)
                            .setColor(r, g, b, 255)
                            .setUv(0.5f, 0.5f)
                            .setLight(LightTexture.FULL_BRIGHT)
                            .setNormal(pose, 0.0f, 1.0f, 0.0f);
                }
            }
        }
    }

    /**
     * Smooth-normal displaced 3D emissive mesh (CFL spiral tube & LED diffuser dome) emitting
     * DefaultVertexFormat.BLOCK vertices for shader-only RENDERTYPE_BEACON_BEAM_SHADER (0 allocs).
     */
    private record EmissiveMesh(float[] vx, float[] vy, float[] vz,
                                float[] nx, float[] ny, float[] nz,
                                int[][] quads) {
        void emitDisplacedBlock(PoseStack.Pose pose, Matrix4f mat, VertexConsumer consumer,
                                float normalOffset, int r, int g, int b) {
            for (int qi = 0, qn = quads.length; qi < qn; qi++) {
                int[] q = quads[qi];
                for (int k = 0; k < 4; k++) {
                    int i = q[k];
                    float x = vx[i] + nx[i] * normalOffset;
                    float y = vy[i] + ny[i] * normalOffset;
                    float z = vz[i] + nz[i] * normalOffset;
                    consumer.addVertex(mat, x, y, z)
                            .setColor(r, g, b, 255)
                            .setUv(0.5f, 0.5f)
                            .setLight(LightTexture.FULL_BRIGHT)
                            .setNormal(pose, nx[i], ny[i], nz[i]);
                }
            }
        }
    }

    /**
     * Custom RenderTypes using Iris-universal RENDERTYPE_EYES_SHADER (gbuffers_spidereyes) + NEW_ENTITY format
     * so filament cores, additive glow sheaths, and delicate glass auras render strictly fullbright in both
     * vanilla and Iris shaderpacks (Photon, BSL, Complementary) with zero CPU sorting.
     */
    private static final class LampRenderTypes extends RenderType {
        private LampRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                                boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
            super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
        }

        private static RenderType createUnshadedSolid(String name, ResourceLocation texture) {
            return RenderType.create(
                    name,
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    512,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_EYES_SHADER)
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_DEPTH_WRITE)
                            .setLightmapState(LIGHTMAP)
                            .setOverlayState(OVERLAY)
                            .createCompositeState(false)
            );
        }

        private static RenderType createUnshadedAdditive(String name, ResourceLocation texture) {
            return RenderType.create(
                    name,
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    512,
                    false,
                    false, // Unsorted: pure additive blending is order-independent -> zero CPU translucent sorting
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_EYES_SHADER)
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(ADDITIVE_TRANSPARENCY) // GL_ONE, GL_ONE: premultiplied vertex RGB
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_WRITE) // Depth write disabled (color=true, depth=false)
                            .setLightmapState(LIGHTMAP)
                            .setOverlayState(OVERLAY)
                            .createCompositeState(false)
            );
        }

        private static RenderType createDistantRadiance(String name, ResourceLocation texture) {
            return RenderType.create(
                    name,
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    512,
                    false,
                    false, // Unsorted: pure additive blending is order-independent -> zero CPU translucent sorting
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_EYES_SHADER)
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(ADDITIVE_TRANSPARENCY) // GL_ONE, GL_ONE: matches black-bg Gaussian RGB natively
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_WRITE) // Depth write disabled (color=true, depth=false)
                            .setLightmapState(LIGHTMAP)
                            .setOverlayState(OVERLAY)
                            .createCompositeState(false)
            );
        }

        /**
         * Shader-only full-emissive opaque pass mapping to Iris gbuffers_beaconbeam (material_mask = 32u ->
         * 40x native HDR bloom + LabPBR specular sampling in Photon/Complementary/BSL, flushed before deferred
         * shading and translucent glass).
         */
        private static RenderType createShaderBeaconEmissive(String name, ResourceLocation texture) {
            return RenderType.create(
                    name,
                    DefaultVertexFormat.BLOCK,
                    VertexFormat.Mode.QUADS,
                    512,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_BEACON_BEAM_SHADER)
                            .setTextureState(new TextureStateShard(texture, false, false))
                            .setTransparencyState(NO_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_DEPTH_WRITE)
                            .setLightmapState(LIGHTMAP)
                            .createCompositeState(false)
            );
        }
    }
}
