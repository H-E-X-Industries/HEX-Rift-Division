package com.trd.client.render.ber;

import com.hex.hexrender.direct.HexIrisBridge;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.trd.main.MainRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Dual-path volumetric beam shader & RenderType registry for Floodlight 2.0,
 * following the exact {@code RegisterShadersEvent} + {@link HexIrisBridge#hasActiveShaders()} pattern
 * from {@code HexRenderTypes} in {@code hexrender-2.0.0.jar}.
 *
 * <ul>
 *   <li><b>Path A (Vanilla — shaders OFF):</b> Custom per-pixel GLSL core shader {@code trd:floodlight_beam}
 *       ({@link DefaultVertexFormat#NEW_ENTITY}, {@code ADDITIVE_TRANSPARENCY} GL_ONE/GL_ONE, ZERO vanilla fog,
 *       per-pixel {@code sinTheta}-compensated Fresnel, analytical Gaussian discs, and IGN dithering) rendered
 *       directly during the BlockEntity pass.</li>
 *   <li><b>Path B (Iris / Shaderpacks — shaders ON):</b> Deferred to {@code RenderLevelStageEvent.Stage.AFTER_LEVEL}
 *       after Iris {@code finalizeLevelRendering()} sets {@code isRenderingWorld = false} (preserving scene depth
 *       in {@code mainRenderTarget} while bypassing shaderpack {@code gbuffers_spidereyes} blend-off / {@code a < 0.1}
 *       discard). Runs {@code trd:floodlight_beam} directly onto the final frame (or falls back to pure-additive
 *       {@code RENDERTYPE_EYES_SHADER} + {@code LIGHTNING_TRANSPARENCY} if {@code BEAM_SHADER == null}).</li>
 * </ul>
 */
public final class FloodlightBeamShaders {

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-FloodlightBeamShaders");
    private static final long SHADER_CHECK_INTERVAL_NANOS = 250_000_000L;

    public static final ResourceLocation CONE_FALLBACK_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/floodlight_beam_cone.png");
    public static final ResourceLocation DISC_FALLBACK_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/floodlight_beam_disc.png");
    private static final ResourceLocation NOISE_LUT_LOCATION =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "dynamic/floodlight_beam_noise_lut");
    private static final int NOISE_LUT_SIZE = 128;
    private static final int UNIT_FRUSTUM_SIDES = 16;

    public static ShaderInstance BEAM_SHADER;

    // Cached optional shader uniforms (populated once on shader reload -> zero per-frame allocations)
    private static Uniform UNIFORM_SHADER_MODE;
    private static Uniform UNIFORM_BEAM_TIME;
    private static Uniform UNIFORM_ATMOSPHERE_FACTOR;
    private static Uniform UNIFORM_DEPTH_SOFT_ENABLED;
    private static Uniform UNIFORM_DEPTH_SCREEN_SIZE;
    private static Uniform UNIFORM_CAMERA_WORLD_POS;
    private static Uniform UNIFORM_BEAM_APEX;
    private static Uniform UNIFORM_BEAM_AXIS;
    private static Uniform UNIFORM_BEAM_BASIS_R;
    private static Uniform UNIFORM_BEAM_BASIS_U;
    private static Uniform UNIFORM_BEAM_PARAMS;
    private static Uniform UNIFORM_BEAM_COLOR;
    private static Uniform UNIFORM_BEAM_META;
    private static Uniform UNIFORM_MESH_BOUNDS;

    // Pre-baked seamless 128x128 RGBA noise LUT (generated once on client render thread -> zero per-frame allocations)
    private static DynamicTexture noiseLutTexture;
    private static int noiseLutTexId = 0;

    // Static GPU unit-frustum VBOs (built once on render thread -> 0 CPU vertices & 0 glBufferData uploads per frame)
    private static VertexBuffer outsideUnitFrustumVbo;
    private static VertexBuffer insideUnitFrustumVbo;

    // Format-matched scratch depth FBO/texture for scissored hardware DMA depth blit (primitive ints -> 0 allocs)
    private static int depthCopyFbo = 0;
    private static int depthCopyTex = 0;
    private static int depthCopyWidth = 0;
    private static int depthCopyHeight = 0;
    private static int depthCopyFormat = 0;
    private static int depthCopySrcTexId = 0;

    private static final RenderType VANILLA_CONE_TYPE = BeamRenderTypes.createVanillaCone();
    private static final RenderType VANILLA_DISC_TYPE = BeamRenderTypes.createVanillaDisc();
    private static final RenderType VANILLA_ARC_TYPE = BeamRenderTypes.createVanillaArc();
    private static final RenderType SHADER_POST_CONE_OUTSIDE_TYPE = BeamRenderTypes.createShaderPostConeOutside();
    private static final RenderType SHADER_POST_CONE_INSIDE_TYPE = BeamRenderTypes.createShaderPostConeInside();
    private static final RenderType SHADER_POST_HALATION_TYPE = BeamRenderTypes.createShaderPostHalation();
    private static final RenderType SHADER_POST_CONE_TYPE = BeamRenderTypes.createShaderPostCone();
    private static final RenderType SHADER_POST_DISC_TYPE = BeamRenderTypes.createShaderPostDisc();
    private static final RenderType SHADER_POST_ARC_TYPE = BeamRenderTypes.createShaderPostArc();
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
                    shader -> {
                        BEAM_SHADER = shader;
                        UNIFORM_SHADER_MODE = shader.getUniform("ShaderMode");
                        UNIFORM_BEAM_TIME = shader.getUniform("BeamTime");
                        UNIFORM_ATMOSPHERE_FACTOR = shader.getUniform("AtmosphereFactor");
                        UNIFORM_DEPTH_SOFT_ENABLED = shader.getUniform("DepthSoftEnabled");
                        UNIFORM_DEPTH_SCREEN_SIZE = shader.getUniform("DepthScreenSize");
                        UNIFORM_CAMERA_WORLD_POS = shader.getUniform("CameraWorldPos");
                        UNIFORM_BEAM_APEX = shader.getUniform("BeamApex");
                        UNIFORM_BEAM_AXIS = shader.getUniform("BeamAxis");
                        UNIFORM_BEAM_BASIS_R = shader.getUniform("BeamBasisR");
                        UNIFORM_BEAM_BASIS_U = shader.getUniform("BeamBasisU");
                        UNIFORM_BEAM_PARAMS = shader.getUniform("BeamParams");
                        UNIFORM_BEAM_COLOR = shader.getUniform("BeamColor");
                        UNIFORM_BEAM_META = shader.getUniform("BeamMeta");
                        UNIFORM_MESH_BOUNDS = shader.getUniform("MeshBounds");
                        destroyDepthCopyResources();
                        resetPostLevelUniforms();
                    }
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

    /**
     * Post-tonemap Screen-blended RenderTypes for the deferred {@code AFTER_LEVEL} shaderpack pass.
     * Leaves vanilla {@code VANILLA_CONE_TYPE} / {@code VANILLA_DISC_TYPE} / {@code VANILLA_ARC_TYPE} untouched.
     */
    public static RenderType postConeType(boolean useCustomShader) {
        return useCustomShader ? SHADER_POST_CONE_TYPE : SHADER_CONE_TYPE;
    }

    public static RenderType postDiscType(boolean useCustomShader) {
        return useCustomShader ? SHADER_POST_DISC_TYPE : SHADER_DISC_TYPE;
    }

    public static RenderType postArcType(boolean useCustomShader) {
        return useCustomShader ? SHADER_POST_ARC_TYPE : SHADER_DISC_TYPE;
    }

    /**
     * Single-pass outside-cone bounding-frustum RenderType for {@code AFTER_LEVEL}:
     * outward CCW front faces + hardware {@code CULL} + {@code LEQUAL_DEPTH_TEST} (hardware Early-Z
     * discards 100% of occluded pixels behind walls/drum before running the fragment shader).
     */
    public static RenderType postConeOutsideType() {
        return SHADER_POST_CONE_OUTSIDE_TYPE;
    }

    /**
     * Single-pass inside/near-cone bounding-frustum RenderType for {@code AFTER_LEVEL}:
     * reversed inward CCW back faces + hardware {@code CULL} + {@code NO_DEPTH_TEST} (when scene depth copy is
     * active; exact occlusion runs per-pixel via single-tap {@code texelFetch} on {@code Sampler0}).
     */
    public static RenderType postConeInsideType(boolean depthSoftEnabled) {
        return depthSoftEnabled ? SHADER_POST_CONE_INSIDE_TYPE : SHADER_POST_CONE_OUTSIDE_TYPE;
    }

    /**
     * Single-quad analytical Lens Halation RenderType for {@code AFTER_LEVEL} ({@code ShaderMode = 2.0}):
     * rendered directly onto {@code MainRenderTarget} with Screen blend + hardware {@code LEQUAL_DEPTH_TEST}.
     */
    public static RenderType postHalationType() {
        return SHADER_POST_HALATION_TYPE;
    }

    public static void setShaderMode(float shaderMode) {
        if (UNIFORM_SHADER_MODE != null) {
            UNIFORM_SHADER_MODE.set(shaderMode);
        }
    }

    /**
     * Configures cached per-frame {@code trd:floodlight_beam} shaderpack uniforms (zero per-frame allocations).
     */
    public static void setPostLevelFrameUniforms(float shaderMode, float beamTime, float atmosphereFactor,
                                                 boolean depthSoftEnabled, int screenWidth, int screenHeight,
                                                 float camModX, float camModY, float camModZ) {
        if (UNIFORM_SHADER_MODE != null) {
            UNIFORM_SHADER_MODE.set(shaderMode);
        }
        if (UNIFORM_BEAM_TIME != null) {
            UNIFORM_BEAM_TIME.set(beamTime);
        }
        if (UNIFORM_ATMOSPHERE_FACTOR != null) {
            UNIFORM_ATMOSPHERE_FACTOR.set(atmosphereFactor);
        }
        if (UNIFORM_DEPTH_SOFT_ENABLED != null) {
            UNIFORM_DEPTH_SOFT_ENABLED.set(depthSoftEnabled ? 1.0f : 0.0f);
        }
        if (UNIFORM_DEPTH_SCREEN_SIZE != null) {
            UNIFORM_DEPTH_SCREEN_SIZE.set((float) Math.max(1, screenWidth), (float) Math.max(1, screenHeight));
        }
        if (UNIFORM_CAMERA_WORLD_POS != null) {
            UNIFORM_CAMERA_WORLD_POS.set(camModX, camModY, camModZ);
        }
    }

    /**
     * Uploads ONLY the per-segment canonical unit-cone &amp; unit-frustum uniforms directly into the
     * already-bound {@link #BEAM_SHADER} program (zero {@code glUseProgram}, zero texture rebinding, zero allocs).
     */
    public static void uploadAnalyticalSegmentUniforms(float apexX, float apexY, float apexZ,
                                                       float axisX, float axisY, float axisZ,
                                                       float basisRX, float basisRY, float basisRZ,
                                                       float basisUX, float basisUY, float basisUZ,
                                                       float tanHalfAngle, float startDist, float endDist, float hitSurfaceFlag,
                                                       float colR, float colG, float colB,
                                                       float startMode, float endMode, float intensity, float isNeutralFlag,
                                                       float z0FromApex, float z1FromApex, float r0, float r1) {
        if (UNIFORM_BEAM_APEX != null) {
            UNIFORM_BEAM_APEX.set(apexX, apexY, apexZ);
            UNIFORM_BEAM_APEX.upload();
        }
        if (UNIFORM_BEAM_AXIS != null) {
            UNIFORM_BEAM_AXIS.set(axisX, axisY, axisZ);
            UNIFORM_BEAM_AXIS.upload();
        }
        if (UNIFORM_BEAM_BASIS_R != null) {
            UNIFORM_BEAM_BASIS_R.set(basisRX, basisRY, basisRZ);
            UNIFORM_BEAM_BASIS_R.upload();
        }
        if (UNIFORM_BEAM_BASIS_U != null) {
            UNIFORM_BEAM_BASIS_U.set(basisUX, basisUY, basisUZ);
            UNIFORM_BEAM_BASIS_U.upload();
        }
        if (UNIFORM_BEAM_PARAMS != null) {
            UNIFORM_BEAM_PARAMS.set(tanHalfAngle, startDist, endDist, hitSurfaceFlag);
            UNIFORM_BEAM_PARAMS.upload();
        }
        if (UNIFORM_BEAM_COLOR != null) {
            UNIFORM_BEAM_COLOR.set(colR, colG, colB);
            UNIFORM_BEAM_COLOR.upload();
        }
        if (UNIFORM_BEAM_META != null) {
            UNIFORM_BEAM_META.set(startMode, endMode, intensity, isNeutralFlag);
            UNIFORM_BEAM_META.upload();
        }
        if (UNIFORM_MESH_BOUNDS != null) {
            UNIFORM_MESH_BOUNDS.set(z0FromApex, z1FromApex, r0, r1);
            UNIFORM_MESH_BOUNDS.upload();
        }
    }

    /**
     * Returns the static GPU {@link VertexBuffer} for an outward CCW 16-sided closed unit frustum
     * (built once on the render thread -> zero per-frame CPU vertex writes or VBO uploads).
     */
    public static VertexBuffer getOutsideUnitFrustumVbo() {
        if (outsideUnitFrustumVbo == null || outsideUnitFrustumVbo.isInvalid()) {
            outsideUnitFrustumVbo = buildUnitFrustumVbo(true);
        }
        return outsideUnitFrustumVbo;
    }

    /**
     * Returns the static GPU {@link VertexBuffer} for a reversed inward CCW 16-sided closed unit frustum
     * (built once on the render thread -> zero per-frame CPU vertex writes or VBO uploads).
     */
    public static VertexBuffer getInsideUnitFrustumVbo() {
        if (insideUnitFrustumVbo == null || insideUnitFrustumVbo.isInvalid()) {
            insideUnitFrustumVbo = buildUnitFrustumVbo(false);
        }
        return insideUnitFrustumVbo;
    }

    private static VertexBuffer buildUnitFrustumVbo(boolean outwardWinding) {
        try (ByteBufferBuilder byteBuffer = new ByteBufferBuilder(16384)) {
            BufferBuilder builder = new BufferBuilder(byteBuffer, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
            for (int side = 0; side < UNIT_FRUSTUM_SIDES; side++) {
                double angA = (2.0 * Math.PI * side) / UNIT_FRUSTUM_SIDES;
                double angB = (2.0 * Math.PI * ((side + 1) % UNIT_FRUSTUM_SIDES)) / UNIT_FRUSTUM_SIDES;
                float cosA = (float) Math.cos(angA), sinA = (float) Math.sin(angA);
                float cosB = (float) Math.cos(angB), sinB = (float) Math.sin(angB);

                if (outwardWinding) {
                    // Outward CCW side wall
                    emitUnitFrustumVertex(builder, cosA, sinA, 0.0f);
                    emitUnitFrustumVertex(builder, cosB, sinB, 0.0f);
                    emitUnitFrustumVertex(builder, cosB, sinB, 1.0f);
                    emitUnitFrustumVertex(builder, cosA, sinA, 1.0f);

                    // Outward CCW start cap (-D normal)
                    emitUnitFrustumVertex(builder, 0.0f, 0.0f, 0.0f);
                    emitUnitFrustumVertex(builder, cosB, sinB, 0.0f);
                    emitUnitFrustumVertex(builder, cosA, sinA, 0.0f);
                    emitUnitFrustumVertex(builder, 0.0f, 0.0f, 0.0f);

                    // Outward CCW end cap (+D normal)
                    emitUnitFrustumVertex(builder, 0.0f, 0.0f, 1.0f);
                    emitUnitFrustumVertex(builder, cosA, sinA, 1.0f);
                    emitUnitFrustumVertex(builder, cosB, sinB, 1.0f);
                    emitUnitFrustumVertex(builder, 0.0f, 0.0f, 1.0f);
                } else {
                    // Reversed inward CCW side wall
                    emitUnitFrustumVertex(builder, cosA, sinA, 0.0f);
                    emitUnitFrustumVertex(builder, cosA, sinA, 1.0f);
                    emitUnitFrustumVertex(builder, cosB, sinB, 1.0f);
                    emitUnitFrustumVertex(builder, cosB, sinB, 0.0f);

                    // Reversed inward CCW start cap (+D normal)
                    emitUnitFrustumVertex(builder, 0.0f, 0.0f, 0.0f);
                    emitUnitFrustumVertex(builder, cosA, sinA, 0.0f);
                    emitUnitFrustumVertex(builder, cosB, sinB, 0.0f);
                    emitUnitFrustumVertex(builder, 0.0f, 0.0f, 0.0f);

                    // Reversed inward CCW end cap (-D normal)
                    emitUnitFrustumVertex(builder, 0.0f, 0.0f, 1.0f);
                    emitUnitFrustumVertex(builder, cosB, sinB, 1.0f);
                    emitUnitFrustumVertex(builder, cosA, sinA, 1.0f);
                    emitUnitFrustumVertex(builder, 0.0f, 0.0f, 1.0f);
                }
            }
            MeshData mesh = builder.buildOrThrow();
            VertexBuffer vbo = new VertexBuffer(VertexBuffer.Usage.STATIC);
            vbo.bind();
            vbo.upload(mesh);
            VertexBuffer.unbind();
            return vbo;
        }
    }

    private static void emitUnitFrustumVertex(BufferBuilder builder, float x, float y, float z) {
        builder.addVertex(x, y, z)
                .setColor(255, 255, 255, 255)
                .setUv(0.0f, 0.0f)
                .setUv1(0, 0)
                .setUv2(16383, 16383)
                .setNormal(0.0f, 1.0f, 0.0f);
    }

    /**
     * Resets optional shaderpack uniforms back to their vanilla defaults ({@code ShaderMode = 0.0}).
     */
    public static void resetPostLevelUniforms() {
        setPostLevelFrameUniforms(0.0f, 0.0f, 1.0f, false, 1, 1, 0.0f, 0.0f, 0.0f);
    }

    /**
     * Lazily creates and caches the seamless tileable {@code 128x128} RGBA atmospheric noise LUT once on the
     * client render thread ({@code GL_LINEAR}, {@code GL_REPEAT}, zero per-frame allocations):
     * <ul>
     *   <li>{@code R}: low-frequency seamless air-wisp noise (period 8)</li>
     *   <li>{@code G}: medium-frequency seamless air-wisp noise (period 16)</li>
     *   <li>{@code B, A}: two independent sparse crisp dust-mote peak fields (period 32, power 5)</li>
     * </ul>
     */
    public static int getNoiseLutTextureId() {
        if (noiseLutTexId != 0 && noiseLutTexture != null) {
            return noiseLutTexId;
        }
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, NOISE_LUT_SIZE, NOISE_LUT_SIZE, false);
        for (int y = 0; y < NOISE_LUT_SIZE; y++) {
            for (int x = 0; x < NOISE_LUT_SIZE; x++) {
                float r = samplePeriodicNoise2D(x, y, NOISE_LUT_SIZE, 8, 0x1A2B3C4D);
                float g = samplePeriodicNoise2D(x, y, NOISE_LUT_SIZE, 16, 0x5E6F7A8B);
                float bRaw = samplePeriodicNoise2D(x, y, NOISE_LUT_SIZE, 32, 0x2C4E6A81);
                float aRaw = samplePeriodicNoise2D(x, y, NOISE_LUT_SIZE, 32, 0x9D7B531F);
                float b2 = bRaw * bRaw;
                float b = b2 * b2 * bRaw; // pow(bRaw, 5)
                float a2 = aRaw * aRaw;
                float a = a2 * a2 * aRaw; // pow(aRaw, 5)

                int rByte = clampByte(r);
                int gByte = clampByte(g);
                int bByte = clampByte(b);
                int aByte = clampByte(a);
                // NativeImage.setPixelRGBA uses little-endian ABGR -> OpenGL GL_RGBA (R, G, B, A)
                int abgr = (aByte << 24) | (bByte << 16) | (gByte << 8) | rByte;
                image.setPixelRGBA(x, y, abgr);
            }
        }

        DynamicTexture texture = new DynamicTexture(image);
        texture.setFilter(true, false);
        int id = texture.getId();
        int prevTex0 = RenderSystem.getShaderTexture(0);
        GlStateManager._bindTexture(id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        GlStateManager._bindTexture(prevTex0);

        Minecraft.getInstance().getTextureManager().register(NOISE_LUT_LOCATION, texture);
        noiseLutTexture = texture;
        noiseLutTexId = id;
        return noiseLutTexId;
    }

    private static float samplePeriodicNoise2D(int x, int y, int size, int period, int seed) {
        float fx = ((float) x / (float) size) * period;
        float fy = ((float) y / (float) size) * period;
        int ix0 = (int) fx;
        int iy0 = (int) fy;
        float tx = fx - ix0;
        float ty = fy - iy0;
        float sx = tx * tx * (3.0f - 2.0f * tx);
        float sy = ty * ty * (3.0f - 2.0f * ty);

        int x0 = ix0 % period;
        int x1 = (x0 + 1) % period;
        int y0 = iy0 % period;
        int y1 = (y0 + 1) % period;

        float n00 = hashGrid2D(x0, y0, seed);
        float n10 = hashGrid2D(x1, y0, seed);
        float n01 = hashGrid2D(x0, y1, seed);
        float n11 = hashGrid2D(x1, y1, seed);

        float nx0 = n00 + (n10 - n00) * sx;
        float nx1 = n01 + (n11 - n01) * sx;
        return nx0 + (nx1 - nx0) * sy;
    }

    private static float hashGrid2D(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed * 1442695041;
        h = (h ^ (h >>> 13)) * 1274126177;
        h ^= (h >>> 16);
        return (h & 0x00FFFFFF) * (1.0f / 16777216.0f);
    }

    private static int clampByte(float v) {
        int n = Math.round(v * 255.0f);
        return n < 0 ? 0 : Math.min(255, n);
    }

    public static int getDepthCopyTexId() {
        return depthCopyTex;
    }

    /**
     * Copies ONLY the screen-space bounding rect {@code [x0, y0, x1, y1]} of {@code mainTarget}'s depth buffer
     * into a private exact-format-matched depth texture so {@code glBlitFramebuffer} executes on the GPU hardware
     * DMA fast-path with zero format-conversion stall and zero FBO feedback loop.
     * <p>
     * Steady-state frames execute <b>ZERO {@code glGet*} queries</b> and ZERO texture binds; format querying and
     * allocation run ONLY on first use, viewport resize, or when {@code mainTarget}'s depth texture ID changes.
     */
    public static boolean copyMainDepthBuffer(RenderTarget mainTarget, int x0, int y0, int x1, int y1) {
        if (mainTarget == null || mainTarget.width <= 0 || mainTarget.height <= 0 || x1 <= x0 || y1 <= y0) {
            return false;
        }
        int srcDepthTex = mainTarget.getDepthTextureId();
        if (srcDepthTex <= 0) {
            return false;
        }

        int width = mainTarget.width;
        int height = mainTarget.height;
        if (depthCopyFbo == 0 || depthCopyTex == 0
                || depthCopyWidth != width || depthCopyHeight != height || depthCopySrcTexId != srcDepthTex) {
            if (!allocateDepthCopyResources(mainTarget, srcDepthTex, width, height)) {
                return false;
            }
        }

        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainTarget.frameBufferId);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, depthCopyFbo);
        GL30.glBlitFramebuffer(x0, y0, x1, y1, x0, y0, x1, y1, GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainTarget.frameBufferId);
        mainTarget.bindWrite(false);
        return true;
    }

    private static boolean allocateDepthCopyResources(RenderTarget mainTarget, int srcDepthTex, int width, int height) {
        int prevTex0 = RenderSystem.getShaderTexture(0);
        try {
            GlStateManager._bindTexture(srcDepthTex);
            int srcFormat = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
            if (srcFormat <= 0) {
                srcFormat = GL14.GL_DEPTH_COMPONENT24;
            }

            if (depthCopyFbo == 0) {
                depthCopyFbo = GL30.glGenFramebuffers();
            }
            if (depthCopyTex == 0) {
                depthCopyTex = GL11.glGenTextures();
            }

            int pixelFormat;
            int pixelType;
            int attachment;
            if (srcFormat == GL30.GL_DEPTH24_STENCIL8) {
                pixelFormat = GL30.GL_DEPTH_STENCIL;
                pixelType = GL30.GL_UNSIGNED_INT_24_8;
                attachment = GL30.GL_DEPTH_STENCIL_ATTACHMENT;
            } else if (srcFormat == GL30.GL_DEPTH32F_STENCIL8) {
                pixelFormat = GL30.GL_DEPTH_STENCIL;
                pixelType = GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV;
                attachment = GL30.GL_DEPTH_STENCIL_ATTACHMENT;
            } else if (srcFormat == GL30.GL_DEPTH_COMPONENT32F) {
                pixelFormat = GL11.GL_DEPTH_COMPONENT;
                pixelType = GL11.GL_FLOAT;
                attachment = GL30.GL_DEPTH_ATTACHMENT;
            } else if (srcFormat == GL14.GL_DEPTH_COMPONENT16) {
                pixelFormat = GL11.GL_DEPTH_COMPONENT;
                pixelType = GL11.GL_UNSIGNED_SHORT;
                attachment = GL30.GL_DEPTH_ATTACHMENT;
            } else {
                pixelFormat = GL11.GL_DEPTH_COMPONENT;
                pixelType = GL11.GL_UNSIGNED_INT;
                attachment = GL30.GL_DEPTH_ATTACHMENT;
            }

            GlStateManager._bindTexture(depthCopyTex);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, srcFormat, width, height, 0, pixelFormat, pixelType, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);

            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, depthCopyFbo);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL11.GL_TEXTURE_2D, 0, 0);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, depthCopyTex, 0);
            GL11.glDrawBuffer(GL11.GL_NONE);
            GL11.glReadBuffer(GL11.GL_NONE);

            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                destroyDepthCopyResources();
                return false;
            }
            depthCopyWidth = width;
            depthCopyHeight = height;
            depthCopyFormat = srcFormat;
            depthCopySrcTexId = srcDepthTex;
            return true;
        } finally {
            GlStateManager._bindTexture(prevTex0);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainTarget.frameBufferId);
            mainTarget.bindWrite(false);
        }
    }

    public static void destroyDepthCopyResources() {
        if (RenderSystem.isOnRenderThread()) {
            if (depthCopyFbo != 0) {
                GL30.glDeleteFramebuffers(depthCopyFbo);
                depthCopyFbo = 0;
            }
            if (depthCopyTex != 0) {
                GL11.glDeleteTextures(depthCopyTex);
                depthCopyTex = 0;
            }
        }
        depthCopyWidth = 0;
        depthCopyHeight = 0;
        depthCopyFormat = 0;
        depthCopySrcTexId = 0;
    }

    private static final class BeamRenderTypes extends RenderType {

        private static float savedFogStart = 0.0f;
        private static float savedFogEnd = 1.0f;

        private static final ShaderStateShard CUSTOM_BEAM_SHADER =
                new ShaderStateShard(() -> BEAM_SHADER);

        // Screen blending (1 - (1 - src) * (1 - dst)) for post-tonemap shaderpack pass:
        // full volumetric lift against dark night sky with smooth HDR compression over already-lit grass/glass
        private static final TransparencyStateShard SCREEN_TRANSPARENCY = new TransparencyStateShard(
                "trd_floodlight_beam_screen",
                () -> {
                    RenderSystem.enableBlend();
                    RenderSystem.blendFunc(
                            GlStateManager.SourceFactor.ONE_MINUS_DST_COLOR,
                            GlStateManager.DestFactor.ONE
                    );
                },
                () -> {
                    RenderSystem.disableBlend();
                    RenderSystem.defaultBlendFunc();
                }
        );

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

        private static RenderType createShaderPostConeOutside() {
            return RenderType.create(
                    "trd_floodlight_beam_analytical_outside",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false, // Single-pass front-face analytical integration with Screen blend -> order-independent
                    CompositeState.builder()
                            .setShaderState(CUSTOM_BEAM_SHADER)
                            .setTransparencyState(SCREEN_TRANSPARENCY)
                            .setWriteMaskState(COLOR_WRITE)
                            .setCullState(CULL)                   // Outward CCW front faces only -> 1 pass/pixel
                            .setDepthTestState(LEQUAL_DEPTH_TEST) // Hardware Early-Z discards occluded pixels behind walls/drum
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createShaderPostConeInside() {
            return RenderType.create(
                    "trd_floodlight_beam_analytical_inside",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(CUSTOM_BEAM_SHADER)
                            .setTransparencyState(SCREEN_TRANSPARENCY)
                            .setWriteMaskState(COLOR_WRITE)
                            .setCullState(CULL)               // Reversed inward CCW back faces only -> 1 pass/pixel
                            .setDepthTestState(NO_DEPTH_TEST) // Exact occlusion handled per-pixel via single-tap texelFetch
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createShaderPostHalation() {
            return RenderType.create(
                    "trd_floodlight_halation_analytical",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    512,
                    false,
                    false, // Rendered directly on MainRenderTarget with hardware LEQUAL_DEPTH_TEST (1 batched draw call)
                    CompositeState.builder()
                            .setShaderState(CUSTOM_BEAM_SHADER)
                            .setTransparencyState(SCREEN_TRANSPARENCY)
                            .setWriteMaskState(COLOR_WRITE)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createShaderPostCone() {
            return RenderType.create(
                    "trd_floodlight_beam_shader_post_cone",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false, // Screen blending is associative and commutative -> order-independent (zero CPU sort)
                    CompositeState.builder()
                            .setShaderState(CUSTOM_BEAM_SHADER)
                            .setTransparencyState(SCREEN_TRANSPARENCY)
                            .setWriteMaskState(COLOR_WRITE)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createShaderPostDisc() {
            return RenderType.create(
                    "trd_floodlight_beam_shader_post_disc",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(CUSTOM_BEAM_SHADER)
                            .setTransparencyState(SCREEN_TRANSPARENCY)
                            .setWriteMaskState(COLOR_WRITE)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setLayeringState(NO_FOG_STATE)
                            .createCompositeState(false)
            );
        }

        private static RenderType createShaderPostArc() {
            return RenderType.create(
                    "trd_floodlight_arc_shader_post",
                    DefaultVertexFormat.POSITION_COLOR,
                    VertexFormat.Mode.QUADS,
                    512,
                    false,
                    false,
                    CompositeState.builder()
                            .setShaderState(POSITION_COLOR_SHADER)
                            .setTransparencyState(SCREEN_TRANSPARENCY)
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
                            .setShaderState(RENDERTYPE_EYES_SHADER)       // Vanilla eyes shader (no alpha<0.1 discard at AFTER_LEVEL)
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(LIGHTNING_TRANSPARENCY)   // GL_SRC_ALPHA, GL_ONE: additive with texture alpha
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
                            .setShaderState(RENDERTYPE_EYES_SHADER)       // Vanilla eyes shader (no alpha<0.1 discard at AFTER_LEVEL)
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(LIGHTNING_TRANSPARENCY)   // GL_SRC_ALPHA, GL_ONE: additive with texture alpha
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
