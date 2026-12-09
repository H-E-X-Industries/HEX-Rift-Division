package com.trd.client.render.ber;

import com.hex.hexrender.direct.HexIrisBridge;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.trd.block.basic.industrial.lighting.FloodlightBlock;
import com.trd.block.entity.industrial.lighting.FloodlightBlockEntity;
import com.trd.client.render.FlywheelFallbackHelper;
import com.trd.client.render.flywheel.ModModels;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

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

    // 24 radial segments x 1 straight axial span (per-pixel GLSL / texture handles axial smoothness)
    private static final int SIDES = 24;
    private static final int DISC_COUNT = 44;
    private static final float DISC_SPACING_POWER = 1.28f;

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
    private static final float REFL_CONE_TAN = CONE_TAN * 0.65f;
    private static final float MAX_PRIMARY_RADIUS = 100.0f;
    private static final float REFL_MAX_RADIUS = 1.55f;
    private static final float MAX_REFL_RANGE = 28.0f;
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
    }

    @Override
    public void render(FloodlightBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        BlockState state = be.getBlockState();
        Direction mountFace = state.hasProperty(FloodlightBlock.MOUNT_FACE)
                ? state.getValue(FloodlightBlock.MOUNT_FACE)
                : Direction.UP;

        float renderYaw = Mth.rotLerp(partialTick, be.prevYaw, be.yaw);
        float renderPitch = Mth.lerp(partialTick, be.prevPitch, be.pitch);
        boolean isLit = state.hasProperty(FloodlightBlock.LIT) && state.getValue(FloodlightBlock.LIT);
        boolean shadowPass = HexIrisBridge.isShadowPassActive();
        boolean flywheelActive = FlywheelFallbackHelper.isFlywheelActive(be.getLevel());

        boolean useCustomShader = false;
        if (!flywheelActive || (isLit && !shadowPass)) {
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

            if (isLit && !shadowPass) {
                useCustomShader = FloodlightBeamShaders.useVanillaCustomShader();
                renderElectricArc(poseStack, bufferSource, be, useCustomShader);
            }

            // Return PoseStack to pure unrotated block-local space: (0, 0, 0) = be.getBlockPos()
            poseStack.popPose();
        }

        if (!isLit || shadowPass) {
            return;
        }

        float baseIntensity = be.getEffectiveLightLevel() / 15.0f;
        if (baseIntensity <= 0.01f) {
            return;
        }

        // Rain atmospheric scatter boost: 1.0 + 0.35 * rain
        float rain = (be.getLevel() != null) ? Mth.clamp(be.getLevel().getRainLevel(partialTick), 0.0f, 1.0f) : 0.0f;
        float weatherBoost = 1.0f + 0.35f * rain;

        // Exact camera position in unrotated block-local space: camLocal = cameraPos - blockOrigin (0 allocations)
        Vec3 camWorld = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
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
                        useCustomShader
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
                    useCustomShader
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
                                           float intensity, boolean useCustomShader) {
        if (segLen <= 0.05f || intensity <= 0.005f) {
            return;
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
            VertexConsumer coneConsumer = bufferSource.getBuffer(FloodlightBeamShaders.coneType(useCustomShader));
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
                    discConsumer = bufferSource.getBuffer(FloodlightBeamShaders.discType(useCustomShader));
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
     * Compact, subtle incandescent arc inside the parabolic reflector (kept small so it never plugs the lens).
     */
    private void renderElectricArc(PoseStack poseStack, MultiBufferSource bufferSource,
                                   FloodlightBlockEntity be, boolean useCustomShader) {
        VertexConsumer consumer = bufferSource.getBuffer(FloodlightBeamShaders.arcType(useCustomShader));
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
}
