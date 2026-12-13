package com.trd.client.render.ber;

import com.hex.hexrender.direct.HexIrisBridge;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.trd.block.basic.industrial.lighting.FloodlightBlock;
import com.trd.block.entity.industrial.lighting.FloodlightBlockEntity;
import com.trd.client.render.FlywheelFallbackHelper;
import com.trd.client.render.flywheel.ModModels;
import com.trd.main.MainRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;

/**
 * 3D Block Entity Renderer for industrial swiveling searchlights (Floodlight 2.0).
 * Uses the exact shared {@link FloodlightBlockEntity#getBeamOrigin} and
 * {@link FloodlightBlockEntity#computeBeamBasis} helpers so the visual volumetric beam,
 * hard optical clipping, and ground light footprint stay 100% aligned.
 *
 * Dual-path volumetric beam architecture (zero per-frame heap allocations):
 *  - Path A (Vanilla): Custom per-pixel GLSL core shader {@code trd:floodlight_beam} with
 *    ZERO vanilla fog, per-pixel Fresnel ({@code ndv^2.2}), analytical Gaussian discs, IGN dithering,
 *    and {@code (1 - c^2)} 3-shell straight frustums + {@code c^2} 18 geometrically spaced axial discs.
 *  - Path B (Iris / Photon Shaders): Same straight {@code (1 - c^2)} cones (5 concentric translucent shells,
 *    zero vertex Fresnel) + {@code c^2} 18 geometric axial discs using pure noise-free procedural textures
 *    on Iris-safe {@code RENDERTYPE_EYES_SHADER} ({@code gbuffers_spidereyes}) + {@code TRANSLUCENT_TRANSPARENCY}.
 *  - All beam geometry and {@code camLocal} share one consistent unrotated block-local coordinate space.
 *  - {@code sortOnUpload = false}, {@code NO_DEPTH_WRITE}, and {@link HexIrisBridge#isShadowPassActive()} guards.
 */
public class FloodlightBlockEntityRenderer implements BlockEntityRenderer<FloodlightBlockEntity> {

    // Warm-white halogen searchlight tint: RGB(1.00, 0.96, 0.85)
    private static final float HALOGEN_R = 1.00f;
    private static final float HALOGEN_G = 0.96f;
    private static final float HALOGEN_B = 0.85f;
    private static final int HALOGEN_R_BYTE = 255;
    private static final int HALOGEN_G_BYTE = 245;
    private static final int HALOGEN_B_BYTE = 217;

    // Subtle warm halogen grading multiplier applied ONLY to neutral beams in the AFTER_LEVEL shaderpack pass
    private static final float SHADER_HALOGEN_MULT_R = 1.00f;
    private static final float SHADER_HALOGEN_MULT_G = 0.93f;
    private static final float SHADER_HALOGEN_MULT_B = 0.78f;

    // 24 radial segments for untouched vanilla (ShaderMode == 0.0); static 16-sided GPU VBO handles analytical volumes
    private static final int SIDES = 24;
    private static final int DISC_COUNT = 44;
    private static final float DISC_SPACING_POWER = 1.28f;
    private static final float MIN_REFLECTED_VOLUME_ENERGY = 0.03f;

    // Path A (Vanilla GLSL): 3 concentric straight hollow frustums (NO_CULL -> halved per-face weight preserves exact 1x outside brightness)
    private static final float[] VANILLA_SHELL_RADII   = { 0.45f, 0.75f, 1.00f };
    private static final float[] VANILLA_SHELL_WEIGHTS = { 0.055f, 0.038f, 0.024f };

    // Path B (Iris / Photon fallback): 5 concentric straight hollow frustums (NO_CULL -> halved per-face weight preserves exact 1x outside brightness)
    private static final float[] SHADER_SHELL_RADII    = { 0.30f, 0.50f, 0.70f, 0.86f, 1.00f };
    private static final float[] SHADER_SHELL_WEIGHTS  = { 0.033f, 0.029f, 0.023f, 0.016f, 0.010f };

    // Normalized integrated axial disc intensity (~0.28 total volume across 44 tightly overlapping slices,
    // clearly legible over illuminated green grass when looking straight down the shaft from behind/above the drum)
    private static final float DISC_TOTAL_VANILLA_CLIPPED = 0.28f;
    private static final float DISC_TOTAL_VANILLA_OPEN    = 0.30f;
    private static final float DISC_TOTAL_SHADER_CLIPPED  = 0.28f;
    private static final float DISC_TOTAL_SHADER_OPEN     = 0.30f;

    private static final float CONE_TAN = FloodlightBlockEntity.CONE_DIVERGENCE_TAN;
    private static final float REFL_CONE_TAN = CONE_TAN * 0.75f;
    private static final float MAX_PRIMARY_RADIUS = 100.0f;
    private static final float REFL_MAX_RADIUS = 4.50f;
    private static final float MAX_REFL_RANGE = (float) FloodlightBlockEntity.MAX_DISTANCE;
    private static final float HIT_PLANE_BIAS = 0.04f;

    // Camera proximity fade applies ONLY when camera sits directly inside the tight beam core (< 0.50 blocks from axis)
    private static final float CAM_PROX_MIN_DIST = 0.10f;
    private static final float CAM_PROX_MAX_DIST = 0.50f;

    // Segment boundary modes packed into UV1.y bitmask (mirroring floodlight_beam.fsh)
    private static final int START_LENS = 0;
    private static final int START_MIRROR = 1;
    private static final int START_GLASS = 2;
    private static final int END_OPEN_AIR = 0;
    private static final int END_WALL = 1;
    private static final int END_GLASS = 2;

    // Open-air vs. obstacle-clipped shader constants (mirroring floodlight_beam.fsh)
    private static final float NEAR_FADE_T = 0.045f;
    private static final float MIRROR_NEAR_FADE_T = 0.025f;
    private static final float NEAR_ATTEN_MIN = 0.70f;
    private static final float NEAR_ATTEN_SPAN = 0.30f;
    private static final float NEAR_ATTEN_END_T = 0.28f;
    private static final float OPEN_AIR_ZERO_T = 0.88f;
    private static final float CLIPPED_END_FEATHER_T = 0.84f;
    private static final float CLIPPED_FALLBACK_MAX_V = 0.36f;
    private static final float GLASS_SPLICE_FALLBACK_V_START = 0.06f;
    private static final float ARC_FALLBACK_UV = 0.50f;

    // Precomputed lookup tables (zero trig / pow allocations per frame)
    private static final float[] COS_TABLE = new float[SIDES];
    private static final float[] SIN_TABLE = new float[SIDES];
    private static final float[] DISC_FRACS = new float[DISC_COUNT];
    private static final float[] DISC_DELTAS = new float[DISC_COUNT];

    // Reusable per-frame queue & scratch math objects for shaderpack-active AFTER_LEVEL beam pass (0 heap allocs/frame)
    private static final int MAX_QUEUED_SHADER_FLOODLIGHTS = 256;
    private static final int MAX_VISIBLE_SEGMENTS = 128;
    private static final ArrayList<FloodlightBlockEntity> QUEUED_SHADER_FLOODLIGHTS = new ArrayList<>(32);
    private static final boolean[] QUEUED_HOUSING_VISIBLE = new boolean[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final BlockPos.MutableBlockPos SCRATCH_CAM_BLOCK_POS = new BlockPos.MutableBlockPos();
    private static final Matrix4f SCRATCH_VIEW_PROJ = new Matrix4f();
    // 5 normalized camera-relative frustum planes (Left, Right, Bottom, Top, Near) x 4 floats (nx, ny, nz, d)
    private static final float[] FRUSTUM_PLANES = new float[20];
    // Pre-allocated Structure-of-Arrays for visible analytical volume segments collected in visibility pre-pass (0 allocs)
    private static final float[] VIS_APEX_X = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_APEX_Y = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_APEX_Z = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_AXIS_X = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_AXIS_Y = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_AXIS_Z = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_BASIS_RX = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_BASIS_RY = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_BASIS_RZ = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_BASIS_UX = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_BASIS_UY = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_BASIS_UZ = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_TAN = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_START_DIST = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_END_DIST = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_HIT_FLAG = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_COL_R = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_COL_G = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_COL_B = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_START_MODE = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_END_MODE = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_INTENSITY = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_NEUTRAL_FLAG = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_Z0_APEX = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_Z1_APEX = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_R0 = new float[MAX_VISIBLE_SEGMENTS];
    private static final float[] VIS_R1 = new float[MAX_VISIBLE_SEGMENTS];
    private static final boolean[] VIS_OUTSIDE = new boolean[MAX_VISIBLE_SEGMENTS];
    private static int visibleSegCount;
    private static int visibleOutsideCount;
    private static int visibleInsideCount;
    // Pre-allocated Structure-of-Arrays for visible Lens Halation quads collected in Step 0 pre-pass (0 allocs)
    private static final float[] VIS_HAL_CX = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final float[] VIS_HAL_CY = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final float[] VIS_HAL_CZ = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final float[] VIS_HAL_BRX = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final float[] VIS_HAL_BRY = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final float[] VIS_HAL_BRZ = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final float[] VIS_HAL_BUX = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final float[] VIS_HAL_BUY = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final float[] VIS_HAL_BUZ = new float[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final int[] VIS_HAL_R = new int[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final int[] VIS_HAL_G = new int[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final int[] VIS_HAL_B = new int[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static final int[] VIS_HAL_A = new int[MAX_QUEUED_SHADER_FLOODLIGHTS];
    private static int visibleHalCount;
    private static float blitMinX;
    private static float blitMinY;
    private static float blitMaxX;
    private static float blitMaxY;
    private static boolean blitFullScreen;
    // Cached boxed sampler texture IDs -> zero per-frame Integer autoboxing in ShaderInstance.setSampler
    private static int lastBoundDepthTexId = -1;
    private static Integer cachedDepthTexBox;
    private static int lastBoundLutTexId = -1;
    private static Integer cachedLutTexBox;
    private static FloodlightBlockEntityRenderer activeRenderer;

    // Reusable per-renderer scratch objects (single-threaded render thread -> zero heap allocations per frame)
    private final Quaternionf scratchMountQuat = new Quaternionf();
    private final Quaternionf scratchYawQuat = new Quaternionf();
    private final Quaternionf scratchPitchQuat = new Quaternionf();
    private final Vector3f scratchOrigin = new Vector3f();
    private final Vector3f scratchDir = new Vector3f();
    private final Vector3f scratchRight = new Vector3f();
    private final Vector3f scratchUp = new Vector3f();
    private final Vector3f scratchAxis = new Vector3f();

    static {
        for (int i = 0; i < SIDES; i++) {
            double angle = (2.0 * Math.PI * i) / SIDES;
            COS_TABLE[i] = (float) Math.cos(angle);
            SIN_TABLE[i] = (float) Math.sin(angle);
        }
        for (int i = 0; i < DISC_COUNT; i++) {
            float f0 = (float) Math.pow(i / (float) DISC_COUNT, DISC_SPACING_POWER);
            float f1 = (float) Math.pow((i + 1) / (float) DISC_COUNT, DISC_SPACING_POWER);
            DISC_FRACS[i] = (float) Math.pow((i + 0.5f) / (float) DISC_COUNT, DISC_SPACING_POWER);
            DISC_DELTAS[i] = f1 - f0;
        }
    }

    public FloodlightBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
        activeRenderer = this;
    }

    @Override
    public void render(FloodlightBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        BlockState state = be.getBlockState();
        boolean isLit = state.hasProperty(FloodlightBlock.LIT) && state.getValue(FloodlightBlock.LIT);
        boolean flywheelActive = FlywheelFallbackHelper.isFlywheelActive(be.getLevel());
        if (!isLit && flywheelActive) {
            return;
        }

        Direction mountFace = state.hasProperty(FloodlightBlock.MOUNT_FACE)
                ? state.getValue(FloodlightBlock.MOUNT_FACE)
                : Direction.UP;

        float renderYaw = Mth.rotLerp(partialTick, be.prevYaw, be.yaw);
        float renderPitch = Mth.lerp(partialTick, be.prevPitch, be.pitch);
        boolean shadowPass = HexIrisBridge.isShadowPassActive();
        boolean shaderPackActive = !shadowPass && FloodlightBeamShaders.hasActiveShaderPack();

        boolean renderArcNow = isLit && !shadowPass && !shaderPackActive;
        boolean useCustomShader = false;
        if (!flywheelActive || renderArcNow) {
            poseStack.pushPose();

            // 1. Align with MOUNT_FACE using the exact shared quaternion from FloodlightBlockEntity
            if (mountFace != Direction.UP) {
                poseStack.translate(0.5f, 0.5f, 0.5f);
                FloodlightBlockEntity.composeMountQuaternion(mountFace, scratchMountQuat);
                poseStack.mulPose(scratchMountQuat);
                poseStack.translate(-0.5f, -0.5f, -0.5f);
            }

            // 2. Yoke rotation (Yaw): Pivot around block center vertical axis (0.5, 0.0, 0.5)
            poseStack.translate(0.5f, 0.0f, 0.5f);
            scratchYawQuat.identity().rotateY((float) Math.toRadians(180.0f - renderYaw));
            poseStack.mulPose(scratchYawQuat);
            poseStack.translate(-0.5f, 0.0f, -0.5f);

            if (!flywheelActive) {
                FlywheelFallbackHelper.renderBakedModel(ModModels.FLOODLIGHT_YOKE.get(), poseStack, bufferSource, state, packedLight, packedOverlay);
            }

            // 3. Drum elevation (Pitch): Pivot around exact trunnion axis (0.5, DRUM_PIVOT_Y, 0.5)
            final float pivotY = FloodlightBlockEntity.DRUM_PIVOT_Y;
            poseStack.translate(0.5f, pivotY, 0.5f);
            scratchPitchQuat.identity().rotateX((float) Math.toRadians(renderPitch));
            poseStack.mulPose(scratchPitchQuat);
            poseStack.translate(-0.5f, -pivotY, -0.5f);

            if (!flywheelActive) {
                BakedModel drumModel = isLit ? ModModels.FLOODLIGHT_DRUM_LIT.get() : ModModels.FLOODLIGHT_DRUM.get();
                FlywheelFallbackHelper.renderBakedModel(drumModel, poseStack, bufferSource, state, packedLight, packedOverlay);
            }

            if (renderArcNow) {
                useCustomShader = FloodlightBeamShaders.useVanillaCustomShader();
                renderElectricArc(poseStack, bufferSource, be, useCustomShader, false);
            }

            // Return PoseStack to pure unrotated block-local space: (0, 0, 0) = be.getBlockPos()
            poseStack.popPose();
        }

        if (!isLit || shadowPass) {
            return;
        }

        // When an Iris shaderpack is active, defer electric arc & volumetric beam to Stage.AFTER_LEVEL
        // (after finalizeLevelRendering() restores mainRenderTarget with preserved scene depth and disables
        // shaderpack gbuffer overrides, bypassing gbuffers_spidereyes blend-off and a < 0.1 alpha discard).
        if (shaderPackActive) {
            activeRenderer = this;
            if (QUEUED_SHADER_FLOODLIGHTS.size() < MAX_QUEUED_SHADER_FLOODLIGHTS && !QUEUED_SHADER_FLOODLIGHTS.contains(be)) {
                QUEUED_SHADER_FLOODLIGHTS.add(be);
            }
            return;
        }

        Vec3 camWorld = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        renderBeamSegments(be, mountFace, renderYaw, renderPitch, partialTick, camWorld, poseStack, bufferSource, useCustomShader, false);
    }

    /**
     * Renders ONLY the electric arc inside the parabolic reflector during Pass 1 of {@code AFTER_LEVEL}
     * (batched across all front-facing visible floodlights; skips arcs completely occluded behind the metal drum).
     */
    private boolean renderPostLevelArcOnly(FloodlightBlockEntity be, float partialTick, Vec3 camWorld,
                                           PoseStack poseStack, MultiBufferSource.BufferSource buffers,
                                           boolean useCustomShader) {
        BlockState state = be.getBlockState();
        if (!state.hasProperty(FloodlightBlock.LIT) || !state.getValue(FloodlightBlock.LIT)) {
            return false;
        }
        Direction mountFace = state.hasProperty(FloodlightBlock.MOUNT_FACE)
                ? state.getValue(FloodlightBlock.MOUNT_FACE)
                : Direction.UP;
        float renderYaw = Mth.rotLerp(partialTick, be.prevYaw, be.yaw);
        float renderPitch = Mth.lerp(partialTick, be.prevPitch, be.pitch);

        BlockPos bp = be.getBlockPos();
        double relBaseX = bp.getX() - camWorld.x;
        double relBaseY = bp.getY() - camWorld.y;
        double relBaseZ = bp.getZ() - camWorld.z;

        // Skip recessed internal arc when camera is strictly behind the opaque metal reflector drum
        FloodlightBlockEntity.getBeamOrigin(BlockPos.ZERO, mountFace, renderYaw, renderPitch, scratchMountQuat, scratchOrigin);
        FloodlightBlockEntity.computeBeamBasis(mountFace, renderYaw, renderPitch, scratchMountQuat, scratchDir, scratchRight, scratchUp);
        float toCamX = (float) (-relBaseX) - scratchOrigin.x;
        float toCamY = (float) (-relBaseY) - scratchOrigin.y;
        float toCamZ = (float) (-relBaseZ) - scratchOrigin.z;
        float camDistSq = toCamX * toCamX + toCamY * toCamY + toCamZ * toCamZ;
        if (camDistSq > 1.0e-6f) {
            float cosView = (toCamX * scratchDir.x + toCamY * scratchDir.y + toCamZ * scratchDir.z) / Mth.sqrt(camDistSq);
            if (cosView <= -0.05f) {
                return false;
            }
        }

        poseStack.pushPose();
        poseStack.translate(relBaseX, relBaseY, relBaseZ);
        if (mountFace != Direction.UP) {
            poseStack.translate(0.5f, 0.5f, 0.5f);
            FloodlightBlockEntity.composeMountQuaternion(mountFace, scratchMountQuat);
            poseStack.mulPose(scratchMountQuat);
            poseStack.translate(-0.5f, -0.5f, -0.5f);
        }
        poseStack.translate(0.5f, 0.0f, 0.5f);
        scratchYawQuat.identity().rotateY((float) Math.toRadians(180.0f - renderYaw));
        poseStack.mulPose(scratchYawQuat);
        poseStack.translate(-0.5f, 0.0f, -0.5f);
        final float pivotY = FloodlightBlockEntity.DRUM_PIVOT_Y;
        poseStack.translate(0.5f, pivotY, 0.5f);
        scratchPitchQuat.identity().rotateX((float) Math.toRadians(renderPitch));
        poseStack.mulPose(scratchPitchQuat);
        poseStack.translate(-0.5f, -pivotY, -0.5f);
        renderElectricArc(poseStack, buffers, be, useCustomShader, true);
        poseStack.popPose();
        return true;
    }

    /**
     * Fallback post-level beam path used ONLY if {@code BEAM_SHADER == null}.
     */
    private void renderPostLevelFallbackBeam(FloodlightBlockEntity be, float partialTick, Vec3 camWorld,
                                             PoseStack poseStack, MultiBufferSource.BufferSource buffers) {
        BlockState state = be.getBlockState();
        if (!state.hasProperty(FloodlightBlock.LIT) || !state.getValue(FloodlightBlock.LIT)) {
            return;
        }
        Direction mountFace = state.hasProperty(FloodlightBlock.MOUNT_FACE)
                ? state.getValue(FloodlightBlock.MOUNT_FACE)
                : Direction.UP;
        float renderYaw = Mth.rotLerp(partialTick, be.prevYaw, be.yaw);
        float renderPitch = Mth.lerp(partialTick, be.prevPitch, be.pitch);
        BlockPos bp = be.getBlockPos();
        poseStack.pushPose();
        poseStack.translate(bp.getX() - camWorld.x, bp.getY() - camWorld.y, bp.getZ() - camWorld.z);
        renderBeamSegments(be, mountFace, renderYaw, renderPitch, partialTick, camWorld, poseStack, buffers, false, true);
        poseStack.popPose();
    }

    /**
     * Pure-CPU zero-allocation visibility pre-pass: frustum-culls segments, determines outside/inside
     * culling mode, records segment parameters into flat scratch arrays, and accumulates the tight 2D
     * screen-space bounding rect for scissored depth blitting — BEFORE touching any GL state.
     */
    private void collectVisibleAnalyticalSegments(FloodlightBlockEntity be, float partialTick, Vec3 camWorld,
                                                  int screenWidth, int screenHeight) {
        BlockState state = be.getBlockState();
        if (!state.hasProperty(FloodlightBlock.LIT) || !state.getValue(FloodlightBlock.LIT)) {
            return;
        }
        float baseIntensity = be.getEffectiveLightLevel() / 15.0f;
        if (baseIntensity <= 0.01f) {
            return;
        }
        Direction mountFace = state.hasProperty(FloodlightBlock.MOUNT_FACE)
                ? state.getValue(FloodlightBlock.MOUNT_FACE)
                : Direction.UP;
        float renderYaw = Mth.rotLerp(partialTick, be.prevYaw, be.yaw);
        float renderPitch = Mth.lerp(partialTick, be.prevPitch, be.pitch);

        BlockPos bp = be.getBlockPos();
        double relBaseX = bp.getX() - camWorld.x;
        double relBaseY = bp.getY() - camWorld.y;
        double relBaseZ = bp.getZ() - camWorld.z;

        float primaryMaxRange = (float) FloodlightBlockEntity.MAX_DISTANCE;
        int segCount = Math.min(be.beamSegmentCount, FloodlightBlockEntity.MAX_BEAM_SEGMENTS);
        boolean isRotating = Math.abs(be.yaw - be.prevYaw) > 0.01f || Math.abs(be.pitch - be.prevPitch) > 0.01f;

        if (segCount <= 0) {
            float hitDist = be.getCenterDistance();
            if (hitDist > 0.12f) {
                int endMode = be.centerHitWall ? END_WALL : END_OPEN_AIR;
                float segLen = be.centerHitWall ? hitDist : Math.min(hitDist, primaryMaxRange);
                FloodlightBlockEntity.getBeamOrigin(BlockPos.ZERO, mountFace, renderYaw, renderPitch, scratchMountQuat, scratchOrigin);
                FloodlightBlockEntity.computeBeamBasis(mountFace, renderYaw, renderPitch, scratchMountQuat, scratchDir, scratchRight, scratchUp);
                recordVisibleAnalyticalSegment(
                        relBaseX, relBaseY, relBaseZ,
                        scratchOrigin.x, scratchOrigin.y, scratchOrigin.z,
                        scratchDir.x, scratchDir.y, scratchDir.z,
                        FloodlightBlockEntity.LENS_VISUAL_RADIUS,
                        CONE_TAN,
                        MAX_PRIMARY_RADIUS,
                        segLen,
                        START_LENS,
                        endMode,
                        HALOGEN_R, HALOGEN_G, HALOGEN_B,
                        baseIntensity,
                        screenWidth, screenHeight
                );
            }
            return;
        }

        for (int i = 0; i < segCount; i++) {
            if (visibleSegCount >= MAX_VISIBLE_SEGMENTS) {
                return;
            }
            FloodlightBlockEntity.BeamSegment seg = be.beamSegments[i];
            if (seg == null || seg.distance <= 0.05f || seg.intensity <= 0.02f) {
                continue;
            }
            float segIntensity = baseIntensity * seg.intensity;
            if (seg.isReflected && segIntensity < MIN_REFLECTED_VOLUME_ENERGY) {
                continue;
            }
            if (segIntensity <= 0.015f) {
                continue;
            }

            float ox, oy, oz;
            if (seg.startsAtLens && !seg.endsAtGlass && isRotating) {
                FloodlightBlockEntity.getBeamOrigin(BlockPos.ZERO, mountFace, renderYaw, renderPitch, scratchMountQuat, scratchOrigin);
                FloodlightBlockEntity.computeBeamBasis(mountFace, renderYaw, renderPitch, scratchMountQuat, scratchDir, scratchRight, scratchUp);
                ox = scratchOrigin.x;
                oy = scratchOrigin.y;
                oz = scratchOrigin.z;
            } else {
                scratchDir.set(seg.dirX, seg.dirY, seg.dirZ);
                if (scratchDir.lengthSquared() < 1.0e-5f) {
                    continue;
                }
                scratchDir.normalize();
                ox = seg.originX;
                oy = seg.originY;
                oz = seg.originZ;
            }

            int startMode = seg.startsAtLens ? START_LENS : (seg.startsAtGlass ? START_GLASS : START_MIRROR);
            int endMode = seg.endsAtGlass ? END_GLASS : (seg.hitWall ? END_WALL : END_OPEN_AIR);
            float segMaxRange = seg.isReflected ? MAX_REFL_RANGE : primaryMaxRange;
            float segLen = Math.min(seg.distance, segMaxRange);

            recordVisibleAnalyticalSegment(
                    relBaseX, relBaseY, relBaseZ,
                    ox, oy, oz,
                    scratchDir.x, scratchDir.y, scratchDir.z,
                    seg.startRadius,
                    seg.coneTan,
                    seg.maxVisualRadius,
                    segLen,
                    startMode,
                    endMode,
                    seg.r, seg.g, seg.b,
                    segIntensity,
                    screenWidth, screenHeight
            );
        }
    }

    private void recordVisibleAnalyticalSegment(double relBaseX, double relBaseY, double relBaseZ,
                                                float ox, float oy, float oz,
                                                float dx, float dy, float dz,
                                                float rStart, float coneTan, float maxVisualRadius,
                                                float segLen, int startMode, int endMode,
                                                float beamR, float beamG, float beamB,
                                                float intensity, int screenWidth, int screenHeight) {
        if (visibleSegCount >= MAX_VISIBLE_SEGMENTS || segLen <= 0.05f || intensity <= 0.005f) {
            return;
        }

        // Expand analytical outer cone slightly (1.25x) so core sits at exact coneTan and outer penumbra reaches 0 cleanly
        float clampedStartR = Math.min(rStart, maxVisualRadius);
        float analyticalTan = Math.max(0.02f, coneTan * 1.25f);
        float invTan = 1.0f / analyticalTan;
        float startDist = Math.max(0.15f, clampedStartR * invTan);
        float endDist = startDist + segLen;

        // Compact convex 16-sided bounding frustum strictly enclosing the circular analytical cone
        // z0 = -0.04f keeps >= 0.10f clearance from the startDist - 0.14f OUTSIDE trigger (> 0.05f MC near plane)
        float z0 = -0.04f;
        float z1 = segLen + 0.12f;
        float r0 = Math.max(0.26f, clampedStartR * 1.08f + 0.06f);
        float r1 = (clampedStartR + segLen * analyticalTan) * 1.06f + 0.12f;

        float wC0x = (float) (relBaseX + ox + dx * z0);
        float wC0y = (float) (relBaseY + oy + dy * z0);
        float wC0z = (float) (relBaseZ + oz + dz * z0);
        float wC1x = (float) (relBaseX + ox + dx * z1);
        float wC1y = (float) (relBaseY + oy + dy * z1);
        float wC1z = (float) (relBaseZ + oz + dz * z1);

        // Zero-allocation view-frustum / behind-camera rejection in camera-relative world space
        if (!isFrustumSegmentVisible(wC0x, wC0y, wC0z, r0, wC1x, wC1y, wC1z, r1)) {
            return;
        }

        // Exact camera-relative virtual cone apex computed in 64-bit double to prevent jitter at large world coords
        float apexX = (float) (relBaseX + ox - dx * startDist);
        float apexY = (float) (relBaseY + oy - dy * startDist);
        float apexZ = (float) (relBaseZ + oz - dz * startDist);

        // Strictly right-handed orthonormal basis (R, U, D) with cross(R, U) == +D
        scratchDir.set(dx, dy, dz);
        if (Math.abs(dy) < 0.92f) {
            scratchUp.set(0.0f, 1.0f, 0.0f);
        } else {
            scratchUp.set(1.0f, 0.0f, 0.0f);
        }
        scratchRight.set(scratchUp).cross(scratchDir).normalize();
        scratchUp.set(scratchDir).cross(scratchRight).normalize();
        float rx = scratchRight.x, ry = scratchRight.y, rz = scratchRight.z;
        float ux = scratchUp.x, uy = scratchUp.y, uz = scratchUp.z;

        // Keep camera strictly in OUTSIDE mode (hardware Early-Z LEQUAL) whenever standing behind the solid metal drum
        // (startDist - 0.14f gives 0.10b clearance to z0 = -0.04f), with modest 0.25f radial & far-cap margins
        float camAxial = -(apexX * dx + apexY * dy + apexZ * dz);
        float camProjR = -(apexX * rx + apexY * ry + apexZ * rz);
        float camProjU = -(apexX * ux + apexY * uy + apexZ * uz);
        float camRadialSq = camProjR * camProjR + camProjU * camProjU;
        float coneRadiusAtProj = Math.max(clampedStartR, camAxial * analyticalTan);
        float tMesh = Mth.clamp((camAxial - startDist - z0) / Math.max(0.01f, z1 - z0), 0.0f, 1.0f);
        float meshRadiusAtProj = r0 + (r1 - r0) * tMesh;
        float safeRadius = Math.max(coneRadiusAtProj, meshRadiusAtProj) + 0.25f;
        boolean cameraOutside = (camAxial < startDist - 0.14f)
                || (camAxial > endDist + 0.25f)
                || (camRadialSq > safeRadius * safeRadius);

        // Accumulate tight 2D screen-space bounding rect for scissored depth blit
        if (!cameraOutside) {
            blitFullScreen = true;
        } else if (!blitFullScreen) {
            accumulateProjectedFrustumBounds(wC0x, wC0y, wC0z, r0, wC1x, wC1y, wC1z, r1,
                    rx, ry, rz, ux, uy, uz, screenWidth, screenHeight);
        }

        int idx = visibleSegCount++;
        VIS_APEX_X[idx] = apexX;
        VIS_APEX_Y[idx] = apexY;
        VIS_APEX_Z[idx] = apexZ;
        VIS_AXIS_X[idx] = dx;
        VIS_AXIS_Y[idx] = dy;
        VIS_AXIS_Z[idx] = dz;
        VIS_BASIS_RX[idx] = rx * invTan;
        VIS_BASIS_RY[idx] = ry * invTan;
        VIS_BASIS_RZ[idx] = rz * invTan;
        VIS_BASIS_UX[idx] = ux * invTan;
        VIS_BASIS_UY[idx] = uy * invTan;
        VIS_BASIS_UZ[idx] = uz * invTan;
        VIS_TAN[idx] = analyticalTan;
        VIS_START_DIST[idx] = startDist;
        VIS_END_DIST[idx] = endDist;
        VIS_HIT_FLAG[idx] = (endMode == END_WALL) ? 1.0f : 0.0f;
        VIS_COL_R[idx] = beamR;
        VIS_COL_G[idx] = beamG;
        VIS_COL_B[idx] = beamB;
        VIS_START_MODE[idx] = (float) startMode;
        VIS_END_MODE[idx] = (float) endMode;
        VIS_INTENSITY[idx] = intensity;
        VIS_NEUTRAL_FLAG[idx] = isNeutralBeamColor(beamR, beamG, beamB) ? 1.0f : 0.0f;
        VIS_Z0_APEX[idx] = startDist + z0;
        VIS_Z1_APEX[idx] = startDist + z1;
        VIS_R0[idx] = r0;
        VIS_R1[idx] = r1;
        VIS_OUTSIDE[idx] = cameraOutside;
        if (cameraOutside) {
            visibleOutsideCount++;
        } else {
            visibleInsideCount++;
        }
    }

    private static void accumulateProjectedFrustumBounds(float c0x, float c0y, float c0z, float r0,
                                                         float c1x, float c1y, float c1z, float r1,
                                                         float rx, float ry, float rz,
                                                         float ux, float uy, float uz,
                                                         int screenWidth, int screenHeight) {
        // Project the 8 bounding box corners enclosing both end discs (c0 +/- r0*R +/- r0*U, c1 +/- r1*R +/- r1*U)
        float rx0 = rx * r0, ry0 = ry * r0, rz0 = rz * r0;
        float ux0 = ux * r0, uy0 = uy * r0, uz0 = uz * r0;
        if (!projectPointToBlitRect(c0x - rx0 - ux0, c0y - ry0 - uy0, c0z - rz0 - uz0, screenWidth, screenHeight)
                || !projectPointToBlitRect(c0x + rx0 - ux0, c0y + ry0 - uy0, c0z + rz0 - uz0, screenWidth, screenHeight)
                || !projectPointToBlitRect(c0x + rx0 + ux0, c0y + ry0 + uy0, c0z + rz0 + uz0, screenWidth, screenHeight)
                || !projectPointToBlitRect(c0x - rx0 + ux0, c0y - ry0 + uy0, c0z - rz0 + uz0, screenWidth, screenHeight)) {
            blitFullScreen = true;
            return;
        }
        float rx1 = rx * r1, ry1 = ry * r1, rz1 = rz * r1;
        float ux1 = ux * r1, uy1 = uy * r1, uz1 = uz * r1;
        if (!projectPointToBlitRect(c1x - rx1 - ux1, c1y - ry1 - uy1, c1z - rz1 - uz1, screenWidth, screenHeight)
                || !projectPointToBlitRect(c1x + rx1 - ux1, c1y + ry1 - uy1, c1z + rz1 - uz1, screenWidth, screenHeight)
                || !projectPointToBlitRect(c1x + rx1 + ux1, c1y + ry1 + uy1, c1z + rz1 + uz1, screenWidth, screenHeight)
                || !projectPointToBlitRect(c1x - rx1 + ux1, c1y - ry1 + uy1, c1z - rz1 + uz1, screenWidth, screenHeight)) {
            blitFullScreen = true;
        }
    }

    private static boolean projectPointToBlitRect(float px, float py, float pz, int screenWidth, int screenHeight) {
        Matrix4f m = SCRATCH_VIEW_PROJ;
        float clipW = m.m03() * px + m.m13() * py + m.m23() * pz + m.m33();
        if (clipW <= 0.08f) {
            return false; // Crosses near plane -> fall back conservatively to full-screen depth blit
        }
        float invW = 1.0f / clipW;
        float clipX = m.m00() * px + m.m10() * py + m.m20() * pz + m.m30();
        float clipY = m.m01() * px + m.m11() * py + m.m21() * pz + m.m31();
        float sx = (clipX * invW * 0.5f + 0.5f) * screenWidth;
        float sy = (clipY * invW * 0.5f + 0.5f) * screenHeight;
        if (sx < blitMinX) blitMinX = sx;
        if (sx > blitMaxX) blitMaxX = sx;
        if (sy < blitMinY) blitMinY = sy;
        if (sy > blitMaxY) blitMaxY = sy;
        return true;
    }

    private static void uploadVisibleSegment(int idx) {
        FloodlightBeamShaders.uploadAnalyticalSegmentUniforms(
                VIS_APEX_X[idx], VIS_APEX_Y[idx], VIS_APEX_Z[idx],
                VIS_AXIS_X[idx], VIS_AXIS_Y[idx], VIS_AXIS_Z[idx],
                VIS_BASIS_RX[idx], VIS_BASIS_RY[idx], VIS_BASIS_RZ[idx],
                VIS_BASIS_UX[idx], VIS_BASIS_UY[idx], VIS_BASIS_UZ[idx],
                VIS_TAN[idx], VIS_START_DIST[idx], VIS_END_DIST[idx], VIS_HIT_FLAG[idx],
                VIS_COL_R[idx], VIS_COL_G[idx], VIS_COL_B[idx],
                VIS_START_MODE[idx], VIS_END_MODE[idx], VIS_INTENSITY[idx], VIS_NEUTRAL_FLAG[idx],
                VIS_Z0_APEX[idx], VIS_Z1_APEX[idx], VIS_R0[idx], VIS_R1[idx]
        );
    }

    private void renderBeamSegments(FloodlightBlockEntity be, Direction mountFace,
                                    float renderYaw, float renderPitch, float partialTick, Vec3 camWorld,
                                    PoseStack poseStack, MultiBufferSource bufferSource,
                                    boolean useCustomShader, boolean postLevelShaderPass) {
        float baseIntensity = be.getEffectiveLightLevel() / 15.0f;
        if (baseIntensity <= 0.01f) {
            return;
        }

        // Rain atmospheric scatter boost: vanilla scales here (1.0 + 0.35 * rain);
        // shaderpack AFTER_LEVEL custom shader handles night + rain/thunder via AtmosphereFactor uniform
        float weatherBoost;
        if (postLevelShaderPass && useCustomShader) {
            weatherBoost = 1.0f;
        } else {
            float rain = (be.getLevel() != null) ? Mth.clamp(be.getLevel().getRainLevel(partialTick), 0.0f, 1.0f) : 0.0f;
            weatherBoost = 1.0f + 0.35f * rain;
        }

        // Exact camera position in unrotated block-local space: camLocal = cameraPos - blockOrigin (0 allocations)
        BlockPos bp = be.getBlockPos();
        float camLocalX = (float) (camWorld.x - bp.getX());
        float camLocalY = (float) (camWorld.y - bp.getY());
        float camLocalZ = (float) (camWorld.z - bp.getZ());

        // 4. Unified multi-segment volumetric beam rendering (primary + stained-glass color splits + up to 3 bounces)
        float primaryMaxRange = (float) FloodlightBlockEntity.MAX_DISTANCE;
        int segCount = Math.min(be.beamSegmentCount, FloodlightBlockEntity.MAX_BEAM_SEGMENTS);
        boolean isRotating = Math.abs(be.yaw - be.prevYaw) > 0.01f || Math.abs(be.pitch - be.prevPitch) > 0.01f;

        if (segCount <= 0) {
            // Instant fallback on newly loaded chunks before the first client optics tick populates beamSegments
            float hitDist = be.getCenterDistance();
            if (hitDist > 0.12f) {
                int endMode = be.centerHitWall ? END_WALL : END_OPEN_AIR;
                float segLen = be.centerHitWall ? hitDist : Math.min(hitDist, primaryMaxRange);
                FloodlightBlockEntity.getBeamOrigin(BlockPos.ZERO, mountFace, renderYaw, renderPitch, scratchMountQuat, scratchOrigin);
                FloodlightBlockEntity.computeBeamBasis(mountFace, renderYaw, renderPitch, scratchMountQuat, scratchDir, scratchRight, scratchUp);
                renderDualPathBeamSegment(
                        poseStack, bufferSource,
                        scratchOrigin.x, scratchOrigin.y, scratchOrigin.z,
                        scratchDir.x, scratchDir.y, scratchDir.z,
                        scratchRight.x, scratchRight.y, scratchRight.z,
                        scratchUp.x, scratchUp.y, scratchUp.z,
                        camLocalX, camLocalY, camLocalZ,
                        FloodlightBlockEntity.LENS_VISUAL_RADIUS,
                        CONE_TAN,
                        MAX_PRIMARY_RADIUS,
                        segLen,
                        primaryMaxRange,
                        START_LENS,
                        endMode,
                        be.centerHitWall,
                        be.centerHitNx, be.centerHitNy, be.centerHitNz,
                        HALOGEN_R, HALOGEN_G, HALOGEN_B,
                        baseIntensity * weatherBoost,
                        useCustomShader,
                        postLevelShaderPass
                );
            }
            return;
        }

        for (int i = 0; i < segCount; i++) {
            FloodlightBlockEntity.BeamSegment seg = be.beamSegments[i];
            if (seg == null || seg.distance <= 0.05f || seg.intensity <= 0.02f) {
                continue;
            }
            float segIntensity = baseIntensity * seg.intensity * weatherBoost;
            if (segIntensity <= 0.015f) {
                continue;
            }

            float ox, oy, oz;
            if (seg.startsAtLens && !seg.endsAtGlass && isRotating) {
                // Smooth 60+ FPS gimbal interpolation while actively rotating
                FloodlightBlockEntity.getBeamOrigin(BlockPos.ZERO, mountFace, renderYaw, renderPitch, scratchMountQuat, scratchOrigin);
                FloodlightBlockEntity.computeBeamBasis(mountFace, renderYaw, renderPitch, scratchMountQuat, scratchDir, scratchRight, scratchUp);
                ox = scratchOrigin.x;
                oy = scratchOrigin.y;
                oz = scratchOrigin.z;
            } else {
                scratchDir.set(seg.dirX, seg.dirY, seg.dirZ);
                if (scratchDir.lengthSquared() < 1.0e-5f) {
                    continue;
                }
                scratchDir.normalize();
                // Build orthonormal (right, up) with exact handedness (right x up = -dir)
                if (Math.abs(scratchDir.y) < 0.92f) {
                    scratchUp.set(0.0f, 1.0f, 0.0f);
                } else {
                    scratchUp.set(1.0f, 0.0f, 0.0f);
                }
                scratchRight.set(scratchDir).cross(scratchUp).normalize();
                scratchUp.set(scratchRight).cross(scratchDir).normalize();
                ox = seg.originX;
                oy = seg.originY;
                oz = seg.originZ;
            }

            int startMode = seg.startsAtLens ? START_LENS : (seg.startsAtGlass ? START_GLASS : START_MIRROR);
            int endMode = seg.endsAtGlass ? END_GLASS : (seg.hitWall ? END_WALL : END_OPEN_AIR);
            float segMaxRange = seg.isReflected ? MAX_REFL_RANGE : primaryMaxRange;
            float segLen = Math.min(seg.distance, segMaxRange);

            renderDualPathBeamSegment(
                    poseStack, bufferSource,
                    ox, oy, oz,
                    scratchDir.x, scratchDir.y, scratchDir.z,
                    scratchRight.x, scratchRight.y, scratchRight.z,
                    scratchUp.x, scratchUp.y, scratchUp.z,
                    camLocalX, camLocalY, camLocalZ,
                    seg.startRadius,
                    seg.coneTan,
                    seg.maxVisualRadius,
                    segLen,
                    segMaxRange,
                    startMode,
                    endMode,
                    seg.hitWall && endMode == END_WALL,
                    seg.hitNx, seg.hitNy, seg.hitNz,
                    seg.r, seg.g, seg.b,
                    segIntensity,
                    useCustomShader,
                    postLevelShaderPass
            );
        }
    }

    /**
     * Renders one perfectly straight volumetric beam segment using view-angle crossfaded dual primitives:
     * concentric straight hollow frustums + 44 tightly overlapping perpendicular Gaussian discs ({@code NO_CULL}).
     * Supports arbitrary per-segment RGB tints, seamless stained-glass splices ({@code START_GLASS}/{@code END_GLASS}),
     * and strict solid-wall hit-plane cone/disc clipping ({@code END_WALL}).
     */
    private void renderDualPathBeamSegment(PoseStack poseStack, MultiBufferSource bufferSource,
                                           float ox, float oy, float oz,
                                           float dx, float dy, float dz,
                                           float rx, float ry, float rz,
                                           float ux, float uy, float uz,
                                           float camX, float camY, float camZ,
                                           float rStart, float coneTan, float maxVisualRadius,
                                           float segLen, float maxRange,
                                           int startMode, int endMode, boolean hitWall,
                                           float hitNx, float hitNy, float hitNz,
                                           float beamR, float beamG, float beamB,
                                           float intensity, boolean useCustomShader,
                                           boolean postLevelShaderPass) {
        if (segLen <= 0.05f || intensity <= 0.005f) {
            return;
        }

        // Shaderpack AFTER_LEVEL pass ONLY: warm neutral halogen beams to match Photon/Complementary blocklight
        // while keeping stained-glass tinted beams purely colored
        if (postLevelShaderPass && isNeutralBeamColor(beamR, beamG, beamB)) {
            beamR *= SHADER_HALOGEN_MULT_R;
            beamG *= SHADER_HALOGEN_MULT_G;
            beamB *= SHADER_HALOGEN_MULT_B;
        }

        // Camera position relative to beam axis
        float relCamX = camX - ox;
        float relCamY = camY - oy;
        float relCamZ = camZ - oz;
        float camAlong = relCamX * dx + relCamY * dy + relCamZ * dz;
        float pxOff = relCamX - dx * camAlong;
        float pyOff = relCamY - dy * camAlong;
        float pzOff = relCamZ - dz * camAlong;
        float perpDist = Mth.sqrt(pxOff * pxOff + pyOff * pyOff + pzOff * pzOff);

        // Cone wall proximity fade ONLY when physically inside the lit air shaft (camAlong > 0.15) —
        // NEVER behind/over the drum (camAlong <= 0.15), and NEVER suppressing axial discs!
        float coneProximityFade = 1.0f;
        if (camAlong > 0.15f && camAlong < segLen + 0.20f && perpDist < CAM_PROX_MAX_DIST) {
            float u = Mth.clamp((perpDist - CAM_PROX_MIN_DIST) / (CAM_PROX_MAX_DIST - CAM_PROX_MIN_DIST), 0.0f, 1.0f);
            coneProximityFade = u * u * (3.0f - 2.0f * u);
        }
        float coneEffectiveIntensity = intensity * coneProximityFade;

        // Validate solid-obstacle hit plane ONLY for solid wall terminations (NEVER for glass splices!)
        boolean hasHitPlane = false;
        float pnx = 0.0f, pny = 0.0f, pnz = 0.0f;
        float dClipMax = segLen;
        float planePtX = 0.0f, planePtY = 0.0f, planePtZ = 0.0f;
        float dDotN = 0.0f;
        if (hitWall && endMode == END_WALL) {
            float nLenSq = hitNx * hitNx + hitNy * hitNy + hitNz * hitNz;
            if (nLenSq > 0.25f) {
                float invNLen = 1.0f / Mth.sqrt(nLenSq);
                pnx = hitNx * invNLen;
                pny = hitNy * invNLen;
                pnz = hitNz * invNLen;
                dDotN = dx * pnx + dy * pny + dz * pnz;
                if (dDotN > 0.0f) {
                    pnx = -pnx;
                    pny = -pny;
                    pnz = -pnz;
                    dDotN = -dDotN;
                }
                if (dDotN < -1.0e-3f) {
                    hasHitPlane = true;
                    dClipMax = Math.max(0.05f, segLen - HIT_PLANE_BIAS);
                    planePtX = ox + dx * dClipMax;
                    planePtY = oy + dy * dClipMax;
                    planePtZ = oz + dz * dClipMax;
                }
            }
        }

        // Smooth axial alignment for cone weight (per-disc viewing angle is computed individually per disc below!)
        float nearRefSpan = Math.min(segLen * 0.35f, 6.0f);
        float dAlong;
        if (camAlong < 0.0f) {
            dAlong = nearRefSpan - camAlong;
        } else if (camAlong > segLen) {
            dAlong = (camAlong - segLen) + nearRefSpan;
        } else {
            dAlong = nearRefSpan;
        }
        float cLen = Mth.sqrt(dAlong * dAlong + perpDist * perpDist);
        float cCone = cLen > 1.0e-4f ? Mth.clamp(dAlong / cLen, 0.0f, 1.0f) : 1.0f;

        float coneWeight = 0.55f + 0.45f * smoothstep(0.998f, 0.95f, cCone);

        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        int modeY = (startMode & 3) | ((endMode & 3) << 2);

        // Pack pose-space unit beam axis into unused UV2 ([0, 32766] octahedral) for Path A oblique Fresnel compensation
        int axisOctU = 16383;
        int axisOctV = 16383;
        if (useCustomShader) {
            scratchAxis.set(dx, dy, dz);
            pose.normal().transform(scratchAxis);
            float axisLenSq = scratchAxis.lengthSquared();
            if (axisLenSq > 1.0e-6f) {
                scratchAxis.mul(1.0f / Mth.sqrt(axisLenSq));
            } else {
                scratchAxis.set(0.0f, 0.0f, 1.0f);
            }
            float invL1 = 1.0f / (Math.abs(scratchAxis.x) + Math.abs(scratchAxis.y) + Math.abs(scratchAxis.z));
            float oxOct = scratchAxis.x * invL1;
            float oyOct = scratchAxis.y * invL1;
            if (scratchAxis.z < 0.0f) {
                float tmpX = (1.0f - Math.abs(oyOct)) * (oxOct >= 0.0f ? 1.0f : -1.0f);
                float tmpY = (1.0f - Math.abs(oxOct)) * (oyOct >= 0.0f ? 1.0f : -1.0f);
                oxOct = tmpX;
                oyOct = tmpY;
            }
            axisOctU = Mth.clamp(Math.round((oxOct * 0.5f + 0.5f) * 32766.0f), 0, 32766);
            axisOctV = Mth.clamp(Math.round((oyOct * 0.5f + 0.5f) * 32766.0f), 0, 32766);
        }
        float clampedStartR = Math.min(rStart, maxVisualRadius);
        int beamRByte = Mth.clamp(Math.round(beamR * 255.0f), 0, 255);
        int beamGByte = Mth.clamp(Math.round(beamG * 255.0f), 0, 255);
        int beamBByte = Mth.clamp(Math.round(beamB * 255.0f), 0, 255);

        // =========================================================================
        // 1. CONCENTRIC STRAIGHT HOLLOW FRUSTUMS (NO_CULL both faces, hit-plane clipped)
        // =========================================================================
        if (coneWeight > 0.01f && coneEffectiveIntensity > 0.005f) {
            VertexConsumer coneConsumer = bufferSource.getBuffer(
                    postLevelShaderPass
                            ? FloodlightBeamShaders.postConeType(useCustomShader)
                            : FloodlightBeamShaders.coneType(useCustomShader)
            );
            float[] shellRadii = useCustomShader ? VANILLA_SHELL_RADII : SHADER_SHELL_RADII;
            float[] shellWeights = useCustomShader ? VANILLA_SHELL_WEIGHTS : SHADER_SHELL_WEIGHTS;

            // Path B fallback texture UV range: start past the 0..0.04 lens ramp on glass splices so seams never appear
            float vStart = (!useCustomShader && startMode == START_GLASS) ? GLASS_SPLICE_FALLBACK_V_START : 0.0f;
            float vEnd;
            if (useCustomShader) {
                vEnd = 1.0f;
            } else if (endMode == END_OPEN_AIR) {
                vEnd = 1.0f;
            } else if (endMode == END_GLASS) {
                vEnd = Math.max(vStart + 0.02f, Math.min(CLIPPED_FALLBACK_MAX_V, vStart + 0.30f * (segLen / Math.max(1.0f, maxRange))));
            } else {
                vEnd = Math.max(vStart + 0.02f, Math.min(CLIPPED_FALLBACK_MAX_V, 0.50f * (segLen / Math.max(1.0f, maxRange))));
            }
            float vNear = Mth.lerp(NEAR_ATTEN_END_T, vStart, vEnd);
            float vFeather = Mth.lerp(CLIPPED_END_FEATHER_T, vStart, vEnd);
            boolean softNearStart = (startMode == START_LENS);
            boolean featherWallEnd = (endMode == END_WALL);

            for (int shell = 0; shell < shellRadii.length; shell++) {
                float shellScale = shellRadii[shell];
                float shellIntensity = coneEffectiveIntensity * coneWeight * shellWeights[shell];
                if (shellIntensity <= 0.001f) {
                    continue;
                }

                int cr, cg, cb, ca;
                if (useCustomShader) {
                    // Split intensity evenly across RGB and A via sqrt -> ~15-bit precision with exact RGB tint!
                    float root = Mth.sqrt(Mth.clamp(shellIntensity, 0.0f, 1.0f));
                    cr = Mth.clamp(Math.round(beamR * root * 255.0f), 0, 255);
                    cg = Mth.clamp(Math.round(beamG * root * 255.0f), 0, 255);
                    cb = Mth.clamp(Math.round(beamB * root * 255.0f), 0, 255);
                    ca = Mth.clamp(Math.round(root * 255.0f), 0, 255);
                } else {
                    // Path B (Iris/Photon translucent): pure tinted RGB + low translucent alpha (zero vertex Fresnel)
                    cr = beamRByte;
                    cg = beamGByte;
                    cb = beamBByte;
                    ca = Mth.clamp(Math.round(shellIntensity * 255.0f), 0, 255);
                }
                if (ca == 0) {
                    continue;
                }

                float r0 = clampedStartR * shellScale;
                float rMaxShell = maxVisualRadius * shellScale;
                float shellSlope = coneTan * shellScale;

                for (int side = 0; side < SIDES; side++) {
                    int nextSide = (side + 1) % SIDES;
                    float cosA = COS_TABLE[side], sinA = SIN_TABLE[side];
                    float cosB = COS_TABLE[nextSide], sinB = SIN_TABLE[nextSide];

                    float ax = rx * cosA + ux * sinA;
                    float ay = ry * cosA + uy * sinA;
                    float az = rz * cosA + uz * sinA;
                    float bx = rx * cosB + ux * sinB;
                    float by = ry * cosB + uy * sinB;
                    float bz = rz * cosB + uz * sinB;

                    float dEndA = hasHitPlane
                            ? projectConeRayToHitPlane(dClipMax, dDotN, r0, rMaxShell, shellSlope, ax * pnx + ay * pny + az * pnz)
                            : segLen;
                    float dEndB = hasHitPlane
                            ? projectConeRayToHitPlane(dClipMax, dDotN, r0, rMaxShell, shellSlope, bx * pnx + by * pny + bz * pnz)
                            : segLen;

                    float r1A = Math.min(r0 + dEndA * shellSlope, rMaxShell);
                    float r1B = Math.min(r0 + dEndB * shellSlope, rMaxShell);

                    float slopeA = (r1A - r0) / dEndA;
                    float slopeB = (r1B - r0) / dEndB;
                    float invNormLenA = 1.0f / Mth.sqrt(1.0f + slopeA * slopeA);
                    float invNormLenB = 1.0f / Mth.sqrt(1.0f + slopeB * slopeB);

                    // Exact outward radial unit normals per frustum edge (zero wobble/noise)
                    float nAx = (ax - slopeA * dx) * invNormLenA;
                    float nAy = (ay - slopeA * dy) * invNormLenA;
                    float nAz = (az - slopeA * dz) * invNormLenA;
                    float nBx = (bx - slopeB * dx) * invNormLenB;
                    float nBy = (by - slopeB * dy) * invNormLenB;
                    float nBz = (bz - slopeB * dz) * invNormLenB;

                    float uA = side / (float) SIDES;
                    float uB = (side + 1) / (float) SIDES;

                    float startAx = ox + r0 * ax;
                    float startAy = oy + r0 * ay;
                    float startAz = oz + r0 * az;
                    float startBx = ox + r0 * bx;
                    float startBy = oy + r0 * by;
                    float startBz = oz + r0 * bz;

                    float endAx = ox + dx * dEndA + r1A * ax;
                    float endAy = oy + dy * dEndA + r1A * ay;
                    float endAz = oz + dz * dEndA + r1A * az;
                    float endBx = ox + dx * dEndB + r1B * bx;
                    float endBy = oy + dy * dEndB + r1B * by;
                    float endBz = oz + dz * dEndB + r1B * bz;

                    if (useCustomShader || (!softNearStart && !featherWallEnd)) {
                        // Path A (analytical per-pixel GLSL) OR Path B glass continuation into open air/glass
                        emitBeamVertex(coneConsumer, pose, mat,
                                startAx, startAy, startAz,
                                cr, cg, cb, ca, uA, vStart, 0, modeY, axisOctU, axisOctV, nAx, nAy, nAz, useCustomShader);
                        emitBeamVertex(coneConsumer, pose, mat,
                                endAx, endAy, endAz,
                                cr, cg, cb, ca, uA, vEnd, 0, modeY, axisOctU, axisOctV, nAx, nAy, nAz, useCustomShader);
                        emitBeamVertex(coneConsumer, pose, mat,
                                endBx, endBy, endBz,
                                cr, cg, cb, ca, uB, vEnd, 0, modeY, axisOctU, axisOctV, nBx, nBy, nBz, useCustomShader);
                        emitBeamVertex(coneConsumer, pose, mat,
                                startBx, startBy, startBz,
                                cr, cg, cb, ca, uB, vStart, 0, modeY, axisOctU, axisOctV, nBx, nBy, nBz, useCustomShader);
                    } else {
                        // Path B (Iris/Photon): optional 30% near-lens start softening (t = 0..0.28) and/or wall end-feather (0.84..1.0)
                        float curAx = startAx, curAy = startAy, curAz = startAz;
                        float curBx = startBx, curBy = startBy, curBz = startBz;
                        float curV = vStart;

                        if (softNearStart) {
                            int caNear = Math.round(ca * NEAR_ATTEN_MIN);
                            float dNearA = dEndA * NEAR_ATTEN_END_T;
                            float dNearB = dEndB * NEAR_ATTEN_END_T;
                            float rNearA = Math.min(r0 + dNearA * shellSlope, rMaxShell);
                            float rNearB = Math.min(r0 + dNearB * shellSlope, rMaxShell);

                            float nearAx = ox + dx * dNearA + rNearA * ax;
                            float nearAy = oy + dy * dNearA + rNearA * ay;
                            float nearAz = oz + dz * dNearA + rNearA * az;
                            float nearBx = ox + dx * dNearB + rNearB * bx;
                            float nearBy = oy + dy * dNearB + rNearB * by;
                            float nearBz = oz + dz * dNearB + rNearB * bz;

                            emitBeamVertex(coneConsumer, pose, mat,
                                    curAx, curAy, curAz,
                                    cr, cg, cb, caNear, uA, curV, 0, modeY, nAx, nAy, nAz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    nearAx, nearAy, nearAz,
                                    cr, cg, cb, ca, uA, vNear, 0, modeY, nAx, nAy, nAz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    nearBx, nearBy, nearBz,
                                    cr, cg, cb, ca, uB, vNear, 0, modeY, nBx, nBy, nBz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    curBx, curBy, curBz,
                                    cr, cg, cb, caNear, uB, curV, 0, modeY, nBx, nBy, nBz, false);

                            curAx = nearAx; curAy = nearAy; curAz = nearAz;
                            curBx = nearBx; curBy = nearBy; curBz = nearBz;
                            curV = vNear;
                        }

                        if (!featherWallEnd) {
                            emitBeamVertex(coneConsumer, pose, mat,
                                    curAx, curAy, curAz,
                                    cr, cg, cb, ca, uA, curV, 0, modeY, nAx, nAy, nAz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    endAx, endAy, endAz,
                                    cr, cg, cb, ca, uA, vEnd, 0, modeY, nAx, nAy, nAz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    endBx, endBy, endBz,
                                    cr, cg, cb, ca, uB, vEnd, 0, modeY, nBx, nBy, nBz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    curBx, curBy, curBz,
                                    cr, cg, cb, ca, uB, curV, 0, modeY, nBx, nBy, nBz, false);
                        } else {
                            float dMidA = dEndA * CLIPPED_END_FEATHER_T;
                            float dMidB = dEndB * CLIPPED_END_FEATHER_T;
                            float rMidA = Math.min(r0 + dMidA * shellSlope, rMaxShell);
                            float rMidB = Math.min(r0 + dMidB * shellSlope, rMaxShell);

                            float midAx = ox + dx * dMidA + rMidA * ax;
                            float midAy = oy + dy * dMidA + rMidA * ay;
                            float midAz = oz + dz * dMidA + rMidA * az;
                            float midBx = ox + dx * dMidB + rMidB * bx;
                            float midBy = oy + dy * dMidB + rMidB * by;
                            float midBz = oz + dz * dMidB + rMidB * bz;

                            emitBeamVertex(coneConsumer, pose, mat,
                                    curAx, curAy, curAz,
                                    cr, cg, cb, ca, uA, curV, 0, modeY, nAx, nAy, nAz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    midAx, midAy, midAz,
                                    cr, cg, cb, ca, uA, vFeather, 0, modeY, nAx, nAy, nAz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    midBx, midBy, midBz,
                                    cr, cg, cb, ca, uB, vFeather, 0, modeY, nBx, nBy, nBz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    curBx, curBy, curBz,
                                    cr, cg, cb, ca, uB, curV, 0, modeY, nBx, nBy, nBz, false);

                            emitBeamVertex(coneConsumer, pose, mat,
                                    midAx, midAy, midAz,
                                    cr, cg, cb, ca, uA, vFeather, 0, modeY, nAx, nAy, nAz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    endAx, endAy, endAz,
                                    cr, cg, cb, 0, uA, vEnd, 0, modeY, nAx, nAy, nAz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    endBx, endBy, endBz,
                                    cr, cg, cb, 0, uB, vEnd, 0, modeY, nBx, nBy, nBz, false);
                            emitBeamVertex(coneConsumer, pose, mat,
                                    midBx, midBy, midBz,
                                    cr, cg, cb, ca, uB, vFeather, 0, modeY, nBx, nBy, nBz, false);
                        }
                    }
                }
            }
        }

        // =========================================================================
        // 2. 44 DENSE GEOMETRIC AXIAL DISCS (per-disc cosAngle + Mie forward boost, NO_CULL)
        // =========================================================================
        {
            VertexConsumer discConsumer = null;
            boolean isOpenEnd = (endMode == END_OPEN_AIR);
            float discTotal = useCustomShader
                    ? (isOpenEnd ? DISC_TOTAL_VANILLA_OPEN : DISC_TOTAL_VANILLA_CLIPPED)
                    : (isOpenEnd ? DISC_TOTAL_SHADER_OPEN : DISC_TOTAL_SHADER_CLIPPED);
            // Keep axial disc density uniform across short glass-split segments (prevents bright stub before glass gel)
            float glassLenScale = (startMode == START_GLASS || endMode == END_GLASS)
                    ? Mth.clamp(segLen / 6.0f, 0.25f, 1.0f)
                    : 1.0f;
            float discScaleBase = intensity * discTotal * glassLenScale;

            for (int i = 0; i < DISC_COUNT; i++) {
                float frac = DISC_FRACS[i];
                float axial = calculateAxialFactor(frac, startMode, endMode);
                if (axial <= 0.001f) {
                    continue;
                }

                float d = segLen * frac;
                float cx = ox + dx * d;
                float cy = oy + dy * d;
                float cz = oz + dz * d;
                float rad = Math.min(clampedStartR + d * coneTan, maxVisualRadius);

                // Strictly keep every axial disc on the front side of any struck solid wall so quads never bleed through
                if (hasHitPlane) {
                    float distToPlane = (cx - planePtX) * pnx + (cy - planePtY) * pny + (cz - planePtZ) * pnz;
                    if (distToPlane < Math.max(0.08f, rad * 0.85f)) {
                        continue;
                    }
                }

                // Exact per-disc viewing angle (zero heap allocations): eliminates dead zones when standing anywhere
                // ON the beam trajectory (behind drum, midway inside beam, or downrange looking back into the light)
                // while keeping side views at perDiscWeight == 0 (zero rings/circles from the side!)
                float toDiscX = cx - camX;
                float toDiscY = cy - camY;
                float toDiscZ = cz - camZ;
                float dCam = Mth.sqrt(toDiscX * toDiscX + toDiscY * toDiscY + toDiscZ * toDiscZ);
                if (dCam < 0.20f) {
                    continue;
                }
                float signedCos = (toDiscX * dx + toDiscY * dy + toDiscZ * dz) / dCam;
                float cosAngle = Math.abs(signedCos);
                float perDiscWeight = smoothstep(0.68f, 0.88f, cosAngle);
                if (perDiscWeight <= 0.005f) {
                    continue;
                }

                // Mie-like forward-scattering boost when facing directly INTO the oncoming searchlight beam
                float facingIntoLight = -signedCos;
                float forwardBoost = 1.0f + 0.55f * smoothstep(0.75f, 0.98f, facingIntoLight);

                float camDiscFade = smoothstep(0.20f, 0.85f, dCam);
                if (camDiscFade <= 0.001f) {
                    continue;
                }

                // Apply 30% near-lens softening ONLY at the lens (never creating a dip at a glass splice)
                float nearAtten = (startMode == START_LENS)
                        ? (NEAR_ATTEN_MIN + NEAR_ATTEN_SPAN * smoothstep(0.0f, NEAR_ATTEN_END_T, frac))
                        : 1.0f;
                float sliceIntensity = discScaleBase * perDiscWeight * forwardBoost * DISC_DELTAS[i] * axial * nearAtten * camDiscFade;
                if (sliceIntensity <= 0.0004f) {
                    continue;
                }

                int cr, cg, cb, ca;
                if (useCustomShader) {
                    // Split intensity evenly across RGB and A via sqrt -> smooth high-precision IGN dithering with exact RGB
                    float root = Mth.sqrt(Mth.clamp(sliceIntensity, 0.0f, 1.0f));
                    cr = Mth.clamp(Math.round(beamR * root * 255.0f), 0, 255);
                    cg = Mth.clamp(Math.round(beamG * root * 255.0f), 0, 255);
                    cb = Mth.clamp(Math.round(beamB * root * 255.0f), 0, 255);
                    ca = Mth.clamp(Math.round(root * 255.0f), 0, 255);
                } else {
                    cr = beamRByte;
                    cg = beamGByte;
                    cb = beamBByte;
                    ca = Mth.clamp(Math.round(sliceIntensity * 255.0f), 0, 255);
                }
                if (ca == 0) {
                    continue;
                }

                if (discConsumer == null) {
                    discConsumer = bufferSource.getBuffer(
                            postLevelShaderPass
                                    ? FloodlightBeamShaders.postDiscType(useCustomShader)
                                    : FloodlightBeamShaders.discType(useCustomShader)
                    );
                }

                float rrx = rx * rad, rry = ry * rad, rrz = rz * rad;
                float uux = ux * rad, uuy = uy * rad, uuz = uz * rad;

                emitBeamVertex(discConsumer, pose, mat,
                        cx - rrx - uux, cy - rry - uuy, cz - rrz - uuz,
                        cr, cg, cb, ca, 0.0f, 0.0f, 1, modeY, axisOctU, axisOctV, dx, dy, dz, useCustomShader);
                emitBeamVertex(discConsumer, pose, mat,
                        cx + rrx - uux, cy + rry - uuy, cz + rrz - uuz,
                        cr, cg, cb, ca, 1.0f, 0.0f, 1, modeY, axisOctU, axisOctV, dx, dy, dz, useCustomShader);
                emitBeamVertex(discConsumer, pose, mat,
                        cx + rrx + uux, cy + rry + uuy, cz + rrz + uuz,
                        cr, cg, cb, ca, 1.0f, 1.0f, 1, modeY, axisOctU, axisOctV, dx, dy, dz, useCustomShader);
                emitBeamVertex(discConsumer, pose, mat,
                        cx - rrx + uux, cy - rry + uuy, cz - rrz + uuz,
                        cr, cg, cb, ca, 0.0f, 1.0f, 1, modeY, axisOctU, axisOctV, dx, dy, dz, useCustomShader);
            }
        }
    }

    /**
     * Intersects one radial cone generator (with optional {@code rMaxShell} cylindrical cap) against the
     * struck wall plane {@code (planePt, N)} and clamps cleanly to {@code [0.05, dClipMax]} so zero far
     * vertices can ever protrude behind an angled solid wall.
     */
    private static float projectConeRayToHitPlane(float dClipMax, float dDotN,
                                                  float r0, float rMaxShell, float shellSlope, float rDotN) {
        float dEnd = dClipMax;
        float denom = dDotN + shellSlope * rDotN;
        if (denom < -1.0e-4f) {
            float dHit = (dClipMax * dDotN - r0 * rDotN) / denom;
            dEnd = Mth.clamp(dHit, 0.05f, dClipMax);
        }
        if (r0 + dEnd * shellSlope > rMaxShell) {
            float dHitCyl = dClipMax - (rMaxShell * rDotN) / dDotN;
            dEnd = Mth.clamp(dHitCyl, 0.05f, dClipMax);
        }
        return dEnd;
    }

    /**
     * GLSL-equivalent Hermite smoothstep supporting both ascending ({@code edge0 < edge1})
     * and descending ({@code edge0 > edge1}) transitions.
     */
    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Mth.clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * Exact axial falloff matching {@code floodlight_beam.fsh} (Mode 0 & Mode 1) for lens, mirror, and glass splices.
     */
    private static float calculateAxialFactor(float t, int startMode, int endMode) {
        float clampedT = Mth.clamp(t, 0.0f, 1.0f);
        float nearFade;
        if (startMode == START_LENS) {
            nearFade = smoothstep(0.0f, NEAR_FADE_T, clampedT);
        } else if (startMode == START_MIRROR) {
            nearFade = smoothstep(0.0f, MIRROR_NEAR_FADE_T, clampedT);
        } else {
            nearFade = 1.0f;
        }
        if (endMode == END_WALL) {
            float endSoft = smoothstep(1.0f, CLIPPED_END_FEATHER_T, clampedT);
            return nearFade * (1.0f - 0.35f * clampedT) * endSoft;
        }
        if (endMode == END_GLASS) {
            return nearFade * (1.0f - 0.12f * clampedT);
        }
        if (clampedT >= OPEN_AIR_ZERO_T) {
            return 0.0f;
        }
        float u = Mth.clamp(clampedT / OPEN_AIR_ZERO_T, 0.0f, 1.0f);
        float inv = 1.0f - u;
        return nearFade * inv * inv * inv;
    }

    private static void emitBeamVertex(VertexConsumer consumer, PoseStack.Pose pose, Matrix4f mat,
                                       float x, float y, float z,
                                       int r, int g, int b, int a,
                                       float u, float v, int modeX, int modeY,
                                       float nx, float ny, float nz, boolean useCustomShader) {
        emitBeamVertex(consumer, pose, mat, x, y, z, r, g, b, a, u, v, modeX, modeY, 16383, 16383, nx, ny, nz, useCustomShader);
    }

    private static void emitBeamVertex(VertexConsumer consumer, PoseStack.Pose pose, Matrix4f mat,
                                       float x, float y, float z,
                                       int r, int g, int b, int a,
                                       float u, float v, int modeX, int modeY,
                                       int uv2U, int uv2V,
                                       float nx, float ny, float nz, boolean useCustomShader) {
        if (useCustomShader) {
            // Path A (trd:floodlight_beam): UV1 carries flat ivec2 vMode = (modeX, modeY); UV2 carries octahedral beam axis
            consumer.addVertex(mat, x, y, z)
                    .setColor(r, g, b, a)
                    .setUv(u, v)
                    .setUv1(modeX, modeY)
                    .setUv2(uv2U, uv2V)
                    .setNormal(pose, nx, ny, nz);
        } else {
            // Path B (Iris/Photon fallback): standard NO_OVERLAY + FULL_BRIGHT
            consumer.addVertex(mat, x, y, z)
                    .setColor(r, g, b, a)
                    .setUv(u, v)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(LightTexture.FULL_BRIGHT)
                    .setNormal(pose, nx, ny, nz);
        }
    }

    /**
     * Pure-CPU Step 0 pre-pass for Lens Halation: culls rear-facing lenses ({@code cosView <= 0.02f}) and
     * off-screen lenses, storing camera-relative quad parameters in flat scratch arrays for Pass 3 direct
     * {@code LEQUAL_DEPTH_TEST} rendering on {@code MainRenderTarget} (0 allocs).
     */
    private void collectVisibleHalation(FloodlightBlockEntity be, float partialTick, Vec3 camWorld,
                                        float atmosphereFactor, boolean useCustomShader) {
        if (visibleHalCount >= MAX_QUEUED_SHADER_FLOODLIGHTS) {
            return;
        }
        BlockState state = be.getBlockState();
        if (!state.hasProperty(FloodlightBlock.LIT) || !state.getValue(FloodlightBlock.LIT)) {
            return;
        }
        float baseIntensity = be.getEffectiveLightLevel() / 15.0f;
        if (baseIntensity <= 0.01f) {
            return;
        }

        Direction mountFace = state.hasProperty(FloodlightBlock.MOUNT_FACE)
                ? state.getValue(FloodlightBlock.MOUNT_FACE)
                : Direction.UP;
        float renderYaw = Mth.rotLerp(partialTick, be.prevYaw, be.yaw);
        float renderPitch = Mth.lerp(partialTick, be.prevPitch, be.pitch);

        BlockPos bp = be.getBlockPos();
        double relBaseX = bp.getX() - camWorld.x;
        double relBaseY = bp.getY() - camWorld.y;
        double relBaseZ = bp.getZ() - camWorld.z;
        float camLocalX = (float) (-relBaseX);
        float camLocalY = (float) (-relBaseY);
        float camLocalZ = (float) (-relBaseZ);

        // Exact lens aperture origin & forward direction (smoothly interpolated when rotating)
        FloodlightBlockEntity.getBeamOrigin(BlockPos.ZERO, mountFace, renderYaw, renderPitch, scratchMountQuat, scratchOrigin);
        FloodlightBlockEntity.computeBeamBasis(mountFace, renderYaw, renderPitch, scratchMountQuat, scratchDir, scratchRight, scratchUp);
        float ox = scratchOrigin.x;
        float oy = scratchOrigin.y;
        float oz = scratchOrigin.z;
        float dx = scratchDir.x;
        float dy = scratchDir.y;
        float dz = scratchDir.z;

        float toCamX = camLocalX - ox;
        float toCamY = camLocalY - oy;
        float toCamZ = camLocalZ - oz;
        float camDist = Mth.sqrt(toCamX * toCamX + toCamY * toCamY + toCamZ * toCamZ);
        if (camDist < 0.20f) {
            return;
        }
        float invDist = 1.0f / camDist;
        float vx = toCamX * invDist;
        float vy = toCamY * invDist;
        float vz = toCamZ * invDist;

        // Strictly cull Lens Halation when camera is behind or flush with the rear of the lens drum (cosView <= 0.02)
        float cosView = vx * dx + vy * dy + vz * dz;
        if (cosView <= 0.02f) {
            return;
        }
        float angleFade = smoothstep(0.02f, 0.48f, cosView);
        float onAxisLift = 0.72f + 0.28f * smoothstep(0.35f, 0.96f, cosView);
        float nearFade = smoothstep(0.20f, 0.85f, camDist);
        float atmoScale = Mth.clamp(atmosphereFactor, 0.65f, 1.25f);
        float halationStrength = baseIntensity * angleFade * onAxisLift * nearFade * atmoScale;
        if (halationStrength <= 0.005f) {
            return;
        }

        // Pull slightly toward camera (avoids bezel z-fighting while remaining occluded by 2x2 min-depth in Sampler0)
        float pull = Math.min(0.18f, camDist * 0.10f);
        float wCx = (float) (relBaseX + ox + vx * pull);
        float wCy = (float) (relBaseY + oy + vy * pull);
        float wCz = (float) (relBaseZ + oz + vz * pull);
        float outerRadius = Mth.clamp(0.42f + camDist * 0.025f, 0.42f, 1.15f);

        // Zero-allocation view-frustum rejection
        if (!isSphereVisible(wCx, wCy, wCz, outerRadius)) {
            return;
        }

        // Pick seg0 tint (so stained glass touching the lens tints halation too) and warm neutral beams
        float halR = HALOGEN_R;
        float halG = HALOGEN_G;
        float halB = HALOGEN_B;
        if (be.beamSegmentCount > 0 && be.beamSegments[0] != null) {
            FloodlightBlockEntity.BeamSegment seg0 = be.beamSegments[0];
            halR = seg0.r;
            halG = seg0.g;
            halB = seg0.b;
        }
        if (isNeutralBeamColor(halR, halG, halB)) {
            halR *= SHADER_HALOGEN_MULT_R;
            halG *= SHADER_HALOGEN_MULT_G;
            halB *= SHADER_HALOGEN_MULT_B;
        }

        // Camera-facing orthonormal billboard basis scaled by outerRadius (zero heap allocations)
        scratchDir.set(vx, vy, vz);
        if (Math.abs(vy) < 0.95f) {
            scratchUp.set(0.0f, 1.0f, 0.0f);
        } else {
            scratchUp.set(1.0f, 0.0f, 0.0f);
        }
        scratchRight.set(scratchUp).cross(scratchDir).normalize();
        scratchUp.set(scratchDir).cross(scratchRight).normalize();
        float brx = scratchRight.x * outerRadius, bry = scratchRight.y * outerRadius, brz = scratchRight.z * outerRadius;
        float bux = scratchUp.x * outerRadius, buy = scratchUp.y * outerRadius, buz = scratchUp.z * outerRadius;

        int idx = visibleHalCount++;
        VIS_HAL_CX[idx] = wCx;
        VIS_HAL_CY[idx] = wCy;
        VIS_HAL_CZ[idx] = wCz;
        VIS_HAL_BRX[idx] = brx;
        VIS_HAL_BRY[idx] = bry;
        VIS_HAL_BRZ[idx] = brz;
        VIS_HAL_BUX[idx] = bux;
        VIS_HAL_BUY[idx] = buy;
        VIS_HAL_BUZ[idx] = buz;
        VIS_HAL_R[idx] = Mth.clamp(Math.round(halR * 255.0f), 0, 255);
        VIS_HAL_G[idx] = Mth.clamp(Math.round(halG * 255.0f), 0, 255);
        VIS_HAL_B[idx] = Mth.clamp(Math.round(halB * 255.0f), 0, 255);
        // Pack halationStrength / 1.5f so rain/thunderstorm strengths up to 1.25 never saturate at 255
        VIS_HAL_A[idx] = useCustomShader
                ? Mth.clamp(Math.round((halationStrength / 1.5f) * 255.0f), 0, 255)
                : Mth.clamp(Math.round(0.36f * halationStrength * 255.0f), 0, 255);
    }

    private static void emitCollectedHalations(PoseStack poseStack, MultiBufferSource.BufferSource buffers,
                                               boolean useCustomShader) {
        if (visibleHalCount <= 0) {
            return;
        }
        poseStack.pushPose();
        poseStack.setIdentity();
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        VertexConsumer consumer = buffers.getBuffer(
                useCustomShader ? FloodlightBeamShaders.postHalationType() : FloodlightBeamShaders.postDiscType(false)
        );
        for (int i = 0; i < visibleHalCount; i++) {
            float cx = VIS_HAL_CX[i], cy = VIS_HAL_CY[i], cz = VIS_HAL_CZ[i];
            float brx = VIS_HAL_BRX[i], bry = VIS_HAL_BRY[i], brz = VIS_HAL_BRZ[i];
            float bux = VIS_HAL_BUX[i], buy = VIS_HAL_BUY[i], buz = VIS_HAL_BUZ[i];
            int rByte = VIS_HAL_R[i], gByte = VIS_HAL_G[i], bByte = VIS_HAL_B[i], aByte = VIS_HAL_A[i];

            emitBeamVertex(consumer, pose, mat, cx - brx - bux, cy - bry - buy, cz - brz - buz,
                    rByte, gByte, bByte, aByte, 0.0f, 0.0f, 0, 0, 0.0f, 1.0f, 0.0f, useCustomShader);
            emitBeamVertex(consumer, pose, mat, cx + brx - bux, cy + bry - buy, cz + brz - buz,
                    rByte, gByte, bByte, aByte, 1.0f, 0.0f, 0, 0, 0.0f, 1.0f, 0.0f, useCustomShader);
            emitBeamVertex(consumer, pose, mat, cx + brx + bux, cy + bry + buy, cz + brz + buz,
                    rByte, gByte, bByte, aByte, 1.0f, 1.0f, 0, 0, 0.0f, 1.0f, 0.0f, useCustomShader);
            emitBeamVertex(consumer, pose, mat, cx - brx + bux, cy - bry + buy, cz - brz + buz,
                    rByte, gByte, bByte, aByte, 0.0f, 1.0f, 0, 0, 0.0f, 1.0f, 0.0f, useCustomShader);
        }
        poseStack.popPose();
    }

    private static void extractFrustumPlanes(Matrix4f proj, Matrix4f modelView) {
        SCRATCH_VIEW_PROJ.set(proj).mul(modelView);
        Matrix4f m = SCRATCH_VIEW_PROJ;
        // Left: w + x >= 0
        setNormalizedPlane(0, m.m03() + m.m00(), m.m13() + m.m10(), m.m23() + m.m20(), m.m33() + m.m30());
        // Right: w - x >= 0
        setNormalizedPlane(1, m.m03() - m.m00(), m.m13() - m.m10(), m.m23() - m.m20(), m.m33() - m.m30());
        // Bottom: w + y >= 0
        setNormalizedPlane(2, m.m03() + m.m01(), m.m13() + m.m11(), m.m23() + m.m21(), m.m33() + m.m31());
        // Top: w - y >= 0
        setNormalizedPlane(3, m.m03() - m.m01(), m.m13() - m.m11(), m.m23() - m.m21(), m.m33() - m.m31());
        // Near: w + z >= 0
        setNormalizedPlane(4, m.m03() + m.m02(), m.m13() + m.m12(), m.m23() + m.m22(), m.m33() + m.m32());
    }

    private static void setNormalizedPlane(int idx, float nx, float ny, float nz, float d) {
        float lenSq = nx * nx + ny * ny + nz * nz;
        float invLen = lenSq > 1.0e-12f ? (1.0f / Mth.sqrt(lenSq)) : 0.0f;
        int o = idx * 4;
        FRUSTUM_PLANES[o]     = nx * invLen;
        FRUSTUM_PLANES[o + 1] = ny * invLen;
        FRUSTUM_PLANES[o + 2] = nz * invLen;
        FRUSTUM_PLANES[o + 3] = d * invLen;
    }

    private static boolean isFrustumSegmentVisible(float c0x, float c0y, float c0z, float r0,
                                                   float c1x, float c1y, float c1z, float r1) {
        final float margin = 0.50f;
        float rad0 = r0 + margin;
        float rad1 = r1 + margin;
        for (int i = 0; i < 20; i += 4) {
            float nx = FRUSTUM_PLANES[i];
            float ny = FRUSTUM_PLANES[i + 1];
            float nz = FRUSTUM_PLANES[i + 2];
            float d  = FRUSTUM_PLANES[i + 3];
            float dist0 = nx * c0x + ny * c0y + nz * c0z + d;
            float dist1 = nx * c1x + ny * c1y + nz * c1z + d;
            if (dist0 < -rad0 && dist1 < -rad1) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSphereVisible(float cx, float cy, float cz, float radius) {
        final float rad = radius + 0.25f;
        for (int i = 0; i < 20; i += 4) {
            float dist = FRUSTUM_PLANES[i] * cx
                    + FRUSTUM_PLANES[i + 1] * cy
                    + FRUSTUM_PLANES[i + 2] * cz
                    + FRUSTUM_PLANES[i + 3];
            if (dist < -rad) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNeutralBeamColor(float r, float g, float b) {
        return Math.abs(r - HALOGEN_R) < 0.015f
                && Math.abs(g - HALOGEN_G) < 0.015f
                && Math.abs(b - HALOGEN_B) < 0.015f;
    }

    /**
     * Compact, subtle incandescent arc inside the parabolic reflector (kept small so it never plugs the lens).
     */
    private void renderElectricArc(PoseStack poseStack, MultiBufferSource bufferSource,
                                   FloodlightBlockEntity be, boolean useCustomShader,
                                   boolean postLevelShaderPass) {
        VertexConsumer consumer = bufferSource.getBuffer(
                postLevelShaderPass
                        ? FloodlightBeamShaders.postArcType(useCustomShader)
                        : FloodlightBeamShaders.arcType(useCustomShader)
        );
        float arcX = 0.5f;
        float arcY = FloodlightBlockEntity.DRUM_PIVOT_Y;
        float arcZ = 0.395f;

        long time = be.getLevel() != null ? be.getLevel().getGameTime() : 0L;
        float flicker = (float) Math.sin(time * 1.5) * 0.0025f;

        renderArcCube(poseStack, consumer, useCustomShader,
                arcX - 0.010f + flicker, arcY - 0.010f, arcZ - 0.010f,
                arcX + 0.010f + flicker, arcY + 0.010f, arcZ + 0.010f,
                255, 252, 238, 175);

        renderArcCube(poseStack, consumer, useCustomShader,
                arcX - 0.020f + flicker, arcY - 0.020f, arcZ - 0.020f,
                arcX + 0.020f + flicker, arcY + 0.020f, arcZ + 0.020f,
                255, 230, 118, 90);

        renderArcCube(poseStack, consumer, useCustomShader,
                arcX - 0.032f, arcY - 0.032f, arcZ - 0.032f,
                arcX + 0.032f, arcY + 0.032f, arcZ + 0.032f,
                255, 176, 48, 36);
    }

    private void renderArcCube(PoseStack poseStack, VertexConsumer consumer, boolean useCustomShader,
                               float minX, float minY, float minZ,
                               float maxX, float maxY, float maxZ,
                               int r, int g, int b, int a) {
        PoseStack.Pose pose = poseStack.last();
        Matrix4f mat = pose.pose();
        int cr, cg, cb, ca;
        if (useCustomShader) {
            float scale = a * (1.0f / 255.0f);
            cr = Math.round(r * scale);
            cg = Math.round(g * scale);
            cb = Math.round(b * scale);
            ca = 255;
        } else {
            cr = r;
            cg = g;
            cb = b;
            ca = a;
        }

        emitArcVertex(consumer, pose, mat, minX, minY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, minX, maxY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, maxY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, minY, minZ, cr, cg, cb, ca, useCustomShader);

        emitArcVertex(consumer, pose, mat, maxX, minY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, maxY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, minX, maxY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, minX, minY, maxZ, cr, cg, cb, ca, useCustomShader);

        emitArcVertex(consumer, pose, mat, maxX, minY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, maxY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, maxY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, minY, maxZ, cr, cg, cb, ca, useCustomShader);

        emitArcVertex(consumer, pose, mat, minX, minY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, minX, maxY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, minX, maxY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, minX, minY, minZ, cr, cg, cb, ca, useCustomShader);

        emitArcVertex(consumer, pose, mat, minX, maxY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, minX, maxY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, maxY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, maxY, minZ, cr, cg, cb, ca, useCustomShader);

        emitArcVertex(consumer, pose, mat, minX, minY, maxZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, minX, minY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, minY, minZ, cr, cg, cb, ca, useCustomShader);
        emitArcVertex(consumer, pose, mat, maxX, minY, maxZ, cr, cg, cb, ca, useCustomShader);
    }

    private static void emitArcVertex(VertexConsumer consumer, PoseStack.Pose pose, Matrix4f mat,
                                      float x, float y, float z,
                                      int r, int g, int b, int a, boolean useCustomShader) {
        if (useCustomShader) {
            consumer.addVertex(mat, x, y, z).setColor(r, g, b, a);
        } else {
            consumer.addVertex(mat, x, y, z)
                    .setColor(r, g, b, a)
                    .setUv(ARC_FALLBACK_UV, ARC_FALLBACK_UV)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(LightTexture.FULL_BRIGHT)
                    .setNormal(pose, 0.0f, 1.0f, 0.0f);
        }
    }

    @Override
    public boolean shouldRenderOffScreen(FloodlightBlockEntity be) {
        return true;
    }

    @Override
    public int getViewDistance() {
        return 160;
    }

    @Override
    public AABB getRenderBoundingBox(FloodlightBlockEntity be) {
        return be.getRenderBoundingBox();
    }

    /**
     * Post-level volumetric beam renderer for active Iris/shaderpack sessions.
     * Runs at {@link RenderLevelStageEvent.Stage#AFTER_LEVEL} after Iris {@code finalizeLevelRendering()}
     * finishes all deferred/composite/final passes and preserves the 3D scene depth buffer in
     * {@code mainRenderTarget}, allowing our per-pixel GLSL {@code trd:floodlight_beam} shader to blend
     * additively with full depth occlusion and zero shaderpack {@code a < 0.1} discard.
     */
    @EventBusSubscriber(modid = MainRegistry.MOD_ID, value = Dist.CLIENT)
    public static final class PostLevelBeamPass {

        private PostLevelBeamPass() {
        }

        @SubscribeEvent
        public static void onLevelUnload(LevelEvent.Unload event) {
            if (event.getLevel().isClientSide()) {
                QUEUED_SHADER_FLOODLIGHTS.clear();
            }
        }

        @SubscribeEvent
        public static void onRenderLevelStage(RenderLevelStageEvent event) {
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
                return;
            }
            if (QUEUED_SHADER_FLOODLIGHTS.isEmpty()) {
                return;
            }

            try {
                Minecraft mc = Minecraft.getInstance();
                Level level = mc.level;
                PoseStack poseStack = event.getPoseStack();
                FloodlightBlockEntityRenderer renderer = activeRenderer;
                if (level == null || poseStack == null || renderer == null) {
                    return;
                }

                float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
                Vec3 camWorld = event.getCamera().getPosition();
                RenderTarget mainTarget = mc.getMainRenderTarget();
                int mainW = Math.max(1, mainTarget.width);
                int mainH = Math.max(1, mainTarget.height);
                boolean useCustomShader = (FloodlightBeamShaders.BEAM_SHADER != null);
                float atmosphereFactor = computeAtmosphereFactor(level, camWorld, partialTick);

                // Step 0 (PURE CPU, ZERO GL): Extract frustum planes & collect visible segments, halations, and housings
                extractFrustumPlanes(event.getProjectionMatrix(), event.getModelViewMatrix());
                visibleSegCount = 0;
                visibleOutsideCount = 0;
                visibleInsideCount = 0;
                visibleHalCount = 0;
                blitMinX = Float.POSITIVE_INFINITY;
                blitMinY = Float.POSITIVE_INFINITY;
                blitMaxX = Float.NEGATIVE_INFINITY;
                blitMaxY = Float.NEGATIVE_INFINITY;
                blitFullScreen = false;
                int visibleHousingCount = 0;
                int queuedCount = QUEUED_SHADER_FLOODLIGHTS.size();

                for (int i = 0; i < queuedCount; i++) {
                    QUEUED_HOUSING_VISIBLE[i] = false;
                    FloodlightBlockEntity be = QUEUED_SHADER_FLOODLIGHTS.get(i);
                    if (be == null || be.isRemoved() || be.getLevel() != level) {
                        continue;
                    }
                    BlockPos bp = be.getBlockPos();
                    // Sphere r=1.35 around block center strictly encloses both internal electric arc and max Lens Halation
                    if (isSphereVisible(
                            (float) (bp.getX() + 0.5 - camWorld.x),
                            (float) (bp.getY() + 0.5 - camWorld.y),
                            (float) (bp.getZ() + 0.5 - camWorld.z),
                            1.35f)) {
                        QUEUED_HOUSING_VISIBLE[i] = true;
                        visibleHousingCount++;
                        renderer.collectVisibleHalation(be, partialTick, camWorld, atmosphereFactor, useCustomShader);
                    }
                    if (useCustomShader) {
                        renderer.collectVisibleAnalyticalSegments(be, partialTick, camWorld, mainW, mainH);
                    }
                }

                // Skip ALL GL state, FBO binds, depth blits, and shader setups when every floodlight & beam is off-screen
                if (useCustomShader && visibleSegCount == 0 && visibleHousingCount == 0) {
                    return;
                }

                MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
                float beamTime = (float) (((level.getGameTime() % 240000L) + partialTick) * 0.05);

                mainTarget.bindWrite(false);

                // Scissored exact-format-matched depth blit ONLY when >= 1 analytical volume segment is visible on screen
                boolean depthCopied = false;
                if (useCustomShader && visibleSegCount > 0) {
                    int bx0, by0, bx1, by1;
                    if (blitFullScreen) {
                        bx0 = 0;
                        by0 = 0;
                        bx1 = mainW;
                        by1 = mainH;
                    } else {
                        bx0 = Mth.clamp(Mth.floor(blitMinX) - 16, 0, mainW);
                        by0 = Mth.clamp(Mth.floor(blitMinY) - 16, 0, mainH);
                        bx1 = Mth.clamp(Mth.ceil(blitMaxX) + 16, 0, mainW);
                        by1 = Mth.clamp(Mth.ceil(blitMaxY) + 16, 0, mainH);
                    }
                    if (bx1 > bx0 && by1 > by0) {
                        depthCopied = FloodlightBeamShaders.copyMainDepthBuffer(mainTarget, bx0, by0, bx1, by1);
                    }
                }

                int prevTex0 = RenderSystem.getShaderTexture(0);
                int prevTex2 = RenderSystem.getShaderTexture(2);
                RenderSystem.backupProjectionMatrix();
                RenderSystem.setProjectionMatrix(event.getProjectionMatrix(), VertexSorting.DISTANCE_TO_ORIGIN);
                Matrix4fStack modelViewStack = RenderSystem.getModelViewStack();
                modelViewStack.pushMatrix();
                modelViewStack.identity();
                modelViewStack.mul(event.getModelViewMatrix());
                RenderSystem.applyModelViewMatrix();
                RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);

                try {
                    // Pass 1: Batched electric arcs directly on MainRenderTarget (LEQUAL, culled behind drum)
                    if (visibleHousingCount > 0) {
                        boolean emittedAnyArc = false;
                        for (int i = 0; i < queuedCount; i++) {
                            if (!QUEUED_HOUSING_VISIBLE[i]) {
                                continue;
                            }
                            FloodlightBlockEntity be = QUEUED_SHADER_FLOODLIGHTS.get(i);
                            if (renderer.renderPostLevelArcOnly(be, partialTick, camWorld, poseStack, buffers, useCustomShader)) {
                                emittedAnyArc = true;
                            }
                        }
                        if (useCustomShader && emittedAnyArc) {
                            buffers.endBatch(FloodlightBeamShaders.postArcType(true));
                        }
                    }

                    // Pass 2: Direct single-pass analytical volumes on MainRenderTarget (hardware Early-Z outside / NO_DEPTH_TEST inside)
                    if (useCustomShader && visibleSegCount > 0) {
                        float camModX = (float) (camWorld.x - Math.floor(camWorld.x / 256.0) * 256.0);
                        float camModY = (float) (camWorld.y - Math.floor(camWorld.y / 256.0) * 256.0);
                        float camModZ = (float) (camWorld.z - Math.floor(camWorld.z / 256.0) * 256.0);
                        int lutTexId = FloodlightBeamShaders.getNoiseLutTextureId();
                        if (depthCopied) {
                            RenderSystem.setShaderTexture(0, FloodlightBeamShaders.getDepthCopyTexId());
                        }
                        RenderSystem.setShaderTexture(2, lutTexId);
                        FloodlightBeamShaders.setPostLevelFrameUniforms(
                                1.0f, beamTime, atmosphereFactor,
                                depthCopied, mainW, mainH,
                                camModX, camModY, camModZ
                        );

                        ShaderInstance shader = FloodlightBeamShaders.BEAM_SHADER;
                        if (depthCopied) {
                            int depthId = FloodlightBeamShaders.getDepthCopyTexId();
                            if (depthId != lastBoundDepthTexId) {
                                lastBoundDepthTexId = depthId;
                                cachedDepthTexBox = depthId;
                            }
                            shader.setSampler("Sampler0", cachedDepthTexBox);
                        }
                        if (lutTexId != lastBoundLutTexId) {
                            lastBoundLutTexId = lutTexId;
                            cachedLutTexBox = lutTexId;
                        }
                        shader.setSampler("Sampler2", cachedLutTexBox);
                        if (shader.MODEL_VIEW_MATRIX != null) {
                            shader.MODEL_VIEW_MATRIX.set(event.getModelViewMatrix());
                        }
                        if (shader.PROJECTION_MATRIX != null) {
                            shader.PROJECTION_MATRIX.set(event.getProjectionMatrix());
                        }
                        if (shader.COLOR_MODULATOR != null) {
                            shader.COLOR_MODULATOR.set(1.0f, 1.0f, 1.0f, 1.0f);
                        }

                        float savedFogStart = RenderSystem.getShaderFogStart();
                        float savedFogEnd = RenderSystem.getShaderFogEnd();
                        RenderSystem.setShaderFogStart(1.0e8f);
                        RenderSystem.setShaderFogEnd(2.0e8f);
                        RenderSystem.enableBlend();
                        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE_MINUS_DST_COLOR, GlStateManager.DestFactor.ONE);
                        RenderSystem.colorMask(true, true, true, true);
                        RenderSystem.depthMask(false);
                        RenderSystem.enableCull();
                        shader.apply();
                        try {
                            // 2a. Camera-outside segments: outward CCW front faces + LEQUAL hardware Early-Z
                            if (visibleOutsideCount > 0) {
                                RenderSystem.enableDepthTest();
                                RenderSystem.depthFunc(GL11.GL_LEQUAL);
                                VertexBuffer outsideVbo = FloodlightBeamShaders.getOutsideUnitFrustumVbo();
                                outsideVbo.bind();
                                for (int s = 0; s < visibleSegCount; s++) {
                                    if (!VIS_OUTSIDE[s]) {
                                        continue;
                                    }
                                    uploadVisibleSegment(s);
                                    outsideVbo.draw();
                                }
                            }
                            // 2b. Camera-inside/near segments: reversed inward CCW back faces + NO_DEPTH_TEST (Sampler0 occludes)
                            if (visibleInsideCount > 0) {
                                if (depthCopied) {
                                    RenderSystem.disableDepthTest();
                                } else {
                                    RenderSystem.enableDepthTest();
                                    RenderSystem.depthFunc(GL11.GL_LEQUAL);
                                }
                                VertexBuffer insideVbo = FloodlightBeamShaders.getInsideUnitFrustumVbo();
                                insideVbo.bind();
                                for (int s = 0; s < visibleSegCount; s++) {
                                    if (VIS_OUTSIDE[s]) {
                                        continue;
                                    }
                                    uploadVisibleSegment(s);
                                    insideVbo.draw();
                                }
                            }
                        } finally {
                            VertexBuffer.unbind();
                            shader.clear();
                            RenderSystem.enableDepthTest();
                            RenderSystem.depthFunc(GL11.GL_LEQUAL);
                            RenderSystem.depthMask(true);
                            RenderSystem.disableBlend();
                            RenderSystem.defaultBlendFunc();
                            RenderSystem.setShaderFogStart(savedFogStart);
                            RenderSystem.setShaderFogEnd(savedFogEnd);
                        }
                    } else if (!useCustomShader) {
                        for (int i = 0; i < queuedCount; i++) {
                            FloodlightBlockEntity be = QUEUED_SHADER_FLOODLIGHTS.get(i);
                            if (be == null || be.isRemoved() || be.getLevel() != level) {
                                continue;
                            }
                            renderer.renderPostLevelFallbackBeam(be, partialTick, camWorld, poseStack, buffers);
                        }
                    }

                    // Pass 3: Batched single-quad analytical Lens Halation directly on MainRenderTarget (LEQUAL, front-facing only)
                    if (visibleHalCount > 0) {
                        emitCollectedHalations(poseStack, buffers, useCustomShader);
                        if (useCustomShader) {
                            FloodlightBeamShaders.setShaderMode(2.0f);
                            buffers.endBatch(FloodlightBeamShaders.postHalationType());
                        }
                    }

                    if (!useCustomShader) {
                        buffers.endBatch(FloodlightBeamShaders.postArcType(false));
                        buffers.endBatch(FloodlightBeamShaders.postConeType(false));
                        buffers.endBatch(FloodlightBeamShaders.postDiscType(false));
                    }
                } finally {
                    if (depthCopied) {
                        RenderSystem.setShaderTexture(0, prevTex0);
                    }
                    if (useCustomShader) {
                        RenderSystem.setShaderTexture(2, prevTex2);
                        FloodlightBeamShaders.resetPostLevelUniforms();
                    }
                    modelViewStack.popMatrix();
                    RenderSystem.applyModelViewMatrix();
                    RenderSystem.restoreProjectionMatrix();
                }
            } finally {
                QUEUED_SHADER_FLOODLIGHTS.clear();
            }
        }

        /**
         * Computes atmospheric volumetric scatter factor from night darkness, sky exposure, and weather:
         * ~0.55 at bright sunny noon outdoors, ~1.05 at clear night or in caves, up to ~1.35 in rain/thunderstorms.
         */
        private static float computeAtmosphereFactor(Level level, Vec3 camWorld, float partialTick) {
            float rain = Mth.clamp(level.getRainLevel(partialTick), 0.0f, 1.0f);
            float thunder = Mth.clamp(level.getThunderLevel(partialTick), 0.0f, 1.0f);
            float daylight = 0.0f;
            if (level.dimensionType().hasSkyLight()) {
                float sunCos = Mth.cos(level.getTimeOfDay(partialTick) * ((float) Math.PI * 2.0f));
                float nightFactor = Mth.clamp(0.5f - sunCos * 0.65f, 0.0f, 1.0f);
                SCRATCH_CAM_BLOCK_POS.set(Mth.floor(camWorld.x), Mth.floor(camWorld.y), Mth.floor(camWorld.z));
                float skyAccess = level.getBrightness(LightLayer.SKY, SCRATCH_CAM_BLOCK_POS) / 15.0f;
                daylight = (1.0f - nightFactor) * skyAccess * (1.0f - 0.45f * rain);
            }
            float baseAtmo = Mth.lerp(daylight, 1.05f, 0.55f);
            return Mth.clamp(baseAtmo + 0.22f * rain + 0.10f * thunder, 0.55f, 1.35f);
        }
    }
}
