package com.trd.client.render.ber;

import com.hex.hexrender.direct.HexIrisBridge;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.trd.main.MainRegistry;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

/**
 * Dual-path volumetric beam shader & RenderType registry for Floodlight 2.0,
 * following the exact {@code RegisterShadersEvent} + {@link HexIrisBridge#hasActiveShaders()} pattern
 * from {@code HexRenderTypes} in {@code hexrender-2.0.0.jar}.
 *
 * <ul>
 *   <li><b>Path A (Vanilla):</b> Custom per-pixel GLSL core shader {@code trd:floodlight_beam}
 *       ({@link DefaultVertexFormat#NEW_ENTITY}, {@code ADDITIVE_TRANSPARENCY} GL_ONE/GL_ONE, ZERO vanilla fog,
 *       per-pixel Fresnel {@code ndv^2.2}, analytical Gaussian discs, and IGN dithering).</li>
 *   <li><b>Path B (Iris / Photon Shaders):</b> Falls back cleanly when {@link HexIrisBridge#hasActiveShaders()}
 *       is active to Iris-safe {@code RENDERTYPE_EYES_SHADER} ({@code gbuffers_spidereyes}, zero {@code alpha < 0.1}
 *       discard) + {@code TRANSLUCENT_TRANSPARENCY} ({@code SRC_ALPHA, ONE_MINUS_SRC_ALPHA}) with procedural
 *       pure-white + Gaussian-alpha textures and explicit fog suppression.</li>
 * </ul>
 */
public final class FloodlightBeamShaders {

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-FloodlightBeamShaders");
    private static final long SHADER_CHECK_INTERVAL_NANOS = 250_000_000L;

    public static final ResourceLocation CONE_FALLBACK_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/floodlight_beam_cone.png");
    public static final ResourceLocation DISC_FALLBACK_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/floodlight_beam_disc.png");

    public static ShaderInstance BEAM_SHADER;

    private static final RenderType VANILLA_CONE_TYPE = BeamRenderTypes.createVanillaCone();
    private static final RenderType VANILLA_DISC_TYPE = BeamRenderTypes.createVanillaDisc();
    private static final RenderType VANILLA_ARC_TYPE = BeamRenderTypes.createVanillaArc();
    private static final RenderType SHADER_CONE_TYPE = BeamRenderTypes.createShaderCone(CONE_FALLBACK_TEXTURE);
    private static final RenderType SHADER_DISC_TYPE = BeamRenderTypes.createShaderDisc(DISC_FALLBACK_TEXTURE);

    // Cached 250ms Iris shaderpack status -> zero per-frame reflection overhead
    private static boolean shaderCheckInitialized = false;
    private static boolean cachedHasActiveShaders = false;
    private static long lastShaderCheckNanos = 0L;

    private FloodlightBeamShaders() {
    }

    public static void onRegisterShaders(RegisterShadersEvent event) {
        try {
            event.registerShader(
                    new ShaderInstance(
                            event.getResourceProvider(),
                            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "floodlight_beam"),
                            DefaultVertexFormat.NEW_ENTITY
                    ),
                    shader -> BEAM_SHADER = shader
            );
        } catch (IOException e) {
            LOGGER.error("Failed to load TRD floodlight volumetric beam shader (trd:floodlight_beam)", e);
        }
    }

    /**
     * Returns {@code true} when an Iris/Oculus shaderpack is active (cached every 250ms -> 0 allocs/frame).
     */
    public static boolean hasActiveShaderPack() {
        long now = System.nanoTime();
        if (!shaderCheckInitialized || (now - lastShaderCheckNanos) >= SHADER_CHECK_INTERVAL_NANOS) {
            shaderCheckInitialized = true;
            lastShaderCheckNanos = now;
            cachedHasActiveShaders = HexIrisBridge.hasActiveShaders();
        }
        return cachedHasActiveShaders;
    }

    /**
     * Returns {@code true} when Path A (vanilla custom per-pixel GLSL {@code trd:floodlight_beam}) should run.
     */
    public static boolean useVanillaCustomShader() {
        return !hasActiveShaderPack() && BEAM_SHADER != null;
    }

    public static RenderType coneType(boolean useCustomShader) {
        return useCustomShader ? VANILLA_CONE_TYPE : SHADER_CONE_TYPE;
    }

    public static RenderType discType(boolean useCustomShader) {
        return useCustomShader ? VANILLA_DISC_TYPE : SHADER_DISC_TYPE;
    }

    public static RenderType arcType(boolean useCustomShader) {
        return useCustomShader ? VANILLA_ARC_TYPE : SHADER_DISC_TYPE;
    }

    private static final class BeamRenderTypes extends RenderType {

        private static float savedFogStart = 0.0f;
        private static float savedFogEnd = 1.0f;

        private static final ShaderStateShard CUSTOM_BEAM_SHADER =
                new ShaderStateShard(() -> BEAM_SHADER);

        // Push shader fog far beyond render distance with positive span (fogEnd > fogStart avoids GLSL smoothstep NaN)
        private static final LayeringStateShard NO_FOG_STATE = new LayeringStateShard(
                "trd_floodlight_beam_no_fog",
                () -> {
                    savedFogStart = RenderSystem.getShaderFogStart();
                    savedFogEnd = RenderSystem.getShaderFogEnd();
                    RenderSystem.setShaderFogStart(1.0e8f);
                    RenderSystem.setShaderFogEnd(2.0e8f);
                },
                () -> {
                    RenderSystem.setShaderFogStart(savedFogStart);
                    RenderSystem.setShaderFogEnd(savedFogEnd);
                }
        );

        private BeamRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                                boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
            super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
        }

        private static RenderType createVanillaCone() {
            return RenderType.create(
                    "trd_floodlight_beam_glsl_cone",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false, // Unsorted: pure GL_ONE/GL_ONE additive is order-independent (zero CPU sort overhead)
                    CompositeState.builder()
                            .setShaderState(CUSTOM_BEAM_SHADER)
                            .setTransparencyState(ADDITIVE_TRANSPARENCY) // GL_ONE, GL_ONE
                            .setWriteMaskState(COLOR_WRITE)              // NO_DEPTH_WRITE
                            .setCullState(NO_CULL)                       // Both faces visible so stepping inside cone never culls walls
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createVanillaDisc() {
            return RenderType.create(
                    "trd_floodlight_beam_glsl_disc",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(CUSTOM_BEAM_SHADER)
                            .setTransparencyState(ADDITIVE_TRANSPARENCY) // GL_ONE, GL_ONE
                            .setWriteMaskState(COLOR_WRITE)              // NO_DEPTH_WRITE
                            .setCullState(NO_CULL)                       // Perpendicular discs visible from front & behind
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createVanillaArc() {
            return RenderType.create(
                    "trd_floodlight_arc_additive",
                    DefaultVertexFormat.POSITION_COLOR,
                    VertexFormat.Mode.QUADS,
                    256,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(POSITION_COLOR_SHADER)
                            .setTransparencyState(ADDITIVE_TRANSPARENCY)
                            .setWriteMaskState(COLOR_WRITE)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createShaderCone(ResourceLocation texture) {
            return RenderType.create(
                    "trd_floodlight_beam_iris_cone",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_EYES_SHADER)       // Iris gbuffers_spidereyes: zero alpha<0.1 discard
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(TRANSLUCENT_TRANSPARENCY) // GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA
                            .setWriteMaskState(COLOR_WRITE)                 // NO_DEPTH_WRITE
                            .setCullState(NO_CULL)                          // Both faces visible so stepping inside cone never culls walls
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setLightmapState(LIGHTMAP)
                            .setOverlayState(OVERLAY)
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createShaderDisc(ResourceLocation texture) {
            return RenderType.create(
                    "trd_floodlight_beam_iris_disc",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_EYES_SHADER)       // Iris gbuffers_spidereyes: zero alpha<0.1 discard
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(TRANSLUCENT_TRANSPARENCY) // GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA
                            .setWriteMaskState(COLOR_WRITE)                 // NO_DEPTH_WRITE
                            .setCullState(NO_CULL)                          // Visible from front & behind
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setLightmapState(LIGHTMAP)
                            .setOverlayState(OVERLAY)
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }
    }
}
