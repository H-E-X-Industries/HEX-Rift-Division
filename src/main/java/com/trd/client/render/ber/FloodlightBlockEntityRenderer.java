package com.trd.client.render.ber;

import com.hex.hexrender.direct.HexIrisBridge;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.trd.block.basic.industrial.lighting.FloodlightBlock;
import com.trd.block.entity.industrial.lighting.FloodlightBlockEntity;
import com.trd.client.render.FlywheelFallbackHelper;
import com.trd.client.render.flywheel.ModModels;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 3D Block Entity Renderer for industrial swiveling searchlights (Floodlight 2.0).
 * Uses the exact shared {@link FloodlightBlockEntity#composeMountQuaternion} and optical geometry constants
 * ({@link FloodlightBlockEntity#DRUM_PIVOT_Y}, {@link FloodlightBlockEntity#LENS_LOCAL_Z},
 * {@link FloodlightBlockEntity#LENS_VISUAL_RADIUS}, {@link FloodlightBlockEntity#CONE_DIVERGENCE_TAN})
 * so the visual volumetric cone, hard optical clipping, and ground light footprint stay 100% aligned.
 *
 * Volumetric beam visuals:
 *  - Natural 8.0° searchlight cone width matching the real ground light swath (never a thin laser needle)
 *  - Soft Gaussian cross-section (4 concentric Gaussian-weighted shells + 4-strip broad Gaussian ribbon)
 *  - Strict optical clipping per sector with sharp obstacle-cliff snapping (zero mesh leaking through walls/tinted_glass/packed_ice)
 *  - Airy ~0.18 peak center glow near lens, 0.08-block emergence, per-ring Fresnel (0.40 floor), < 0.60b-only proximity fade
 *  - Crisp airy secondary reflected volumetric cone + Gaussian ribbon off packed_ice, blue_ice, and polished metals
 *  - Zero per-frame heap allocations, sortOnUpload = false, NO_DEPTH_WRITE, HexIrisBridge shadow-pass guard.
 */
public class FloodlightBlockEntityRenderer implements BlockEntityRenderer<FloodlightBlockEntity> {

    // Warm industrial searchlight mist tint (~0.76 luminance so low per-vertex alphas stay silky without banding)
    private static final int MIST_R = 196;
    private static final int MIST_G = 190;
    private static final int MIST_B = 172;

    private static final int SIDES = 32;
    private static final int RINGS = 10; // 10 axial slices (no end-cap) -> smooth cubic ease-out, zero Mach banding
    private static final int SHELLS = 4;
    private static final float NEAR_FADE_BLOCKS = 0.08f;
    private static final float TAIL_ZERO_FRAC = 0.96f; // Reaches exact (0,0,0,0) with zero slope before far tip
    private static final float CONE_NORMAL_SLOPE = FloodlightBlockEntity.CONE_DIVERGENCE_TAN;

    // Camera proximity fade applies ONLY when camera sits directly inside the beam core (< 0.60 blocks from axis)
    private static final float CAM_PROX_MIN_DIST = 0.12f;
    private static final float CAM_PROX_MAX_DIST = 0.60f;

    // Soft Fresnel view-angle floor: never lets steep close-up angles crush cone walls to zero alpha
    private static final float FRESNEL_FLOOR = 0.40f;
    private static final float FRESNEL_RANGE = 1.0f - FRESNEL_FLOOR;

    // Sharp obstacle-edge threshold (blocks): snap across wall/pillar edges instead of smearing diagonal mesh through blockers
    private static final float SHARP_CLIFF_THRESHOLD = 3.5f;

    // 10 distance-anchored axial slices (11 ring stops) for crisp 0.08b emergence & seamless open-air far tail dissolution
    private static final float[] RING_DISTS = {
            0.00f, 0.08f, 0.50f, 1.80f, 5.00f, 12.00f, 20.00f, 28.00f, 36.00f, 43.00f, 50.00f
    };

    private static final int REFL_SIDES = 16;
    private static final int REFL_RINGS = 8; // 8 axial slices on secondary reflected cone (no end-cap)
    private static final int REFL_SHELLS = 3;
    private static final float MAX_REFL_RANGE = 28.0f;
    private static final float[] REFL_RING_DISTS = {
            0.00f, 0.08f, 0.60f, 2.20f, 5.50f, 10.50f, 16.50f, 22.50f, MAX_REFL_RANGE
    };

    private static final float[] COS_TABLE = new float[SIDES];
    private static final float[] SIN_TABLE = new float[SIDES];
    private static final float[] REFL_COS = new float[REFL_SIDES];
    private static final float[] REFL_SIN = new float[REFL_SIDES];

    // 4 Gaussian-weighted nested cone shells + broad 4-strip Gaussian axial ribbon (~0.18 peak center glow, wide soft shoulders)
    // All per-vertex alphas stay <= 11/255 (~0.043 < 0.10) so Photon's gbuffers_lightning never renders opaque cones
    private static final float[] SHELL_FACTORS = { 0.38f, 0.62f, 0.82f, 1.00f };
    private static final int[] BASE_ALPHAS     = { 8,     9,     7,     4     };
    private static final float RIBBON_CENTER_ALPHA = 11.0f;
    private static final float RIBBON_SHOULDER_FRAC = 0.45f; // Broad bell-curve shoulder at 45% radius
    private static final float RIBBON_SHOULDER_GAIN = 0.62f; // exp(-2.4 * 0.45^2) ~ 0.62 -> smooth Gaussian, no thin needle

    private static final float[] REFL_SHELL_FACTORS = { 0.45f, 0.74f, 1.00f };
    private static final int[] REFL_BASE_ALPHAS     = { 10,    8,     5     };
    private static final float REFL_RIBBON_ALPHA    = 12.0f;

    // Unsorted, NO_DEPTH_WRITE, NO_CULL additive beam RenderType (zero CPU sort spikes)
    private static final RenderType FLOODLIGHT_BEAM_TYPE = BeamRenderTypes.createVolumetricBeam();

    // Reusable per-renderer scratch state (single-threaded render thread -> zero heap allocations per frame)
    private final Quaternionf scratchMountQuat = new Quaternionf();
    private final Quaternionf scratchYawQuat = new Quaternionf();
    private final Quaternionf scratchPitchQuat = new Quaternionf();
    private final float[] scratchSideDistances = new float[SIDES];
    private final float[][] scratchRingFresnel = new float[RINGS + 1][SIDES];
    private final float[][] scratchReflFresnel = new float[REFL_RINGS + 1][REFL_SIDES];
    private final Vector3f scratchReflDir = new Vector3f();
    private final Vector3f scratchReflRight = new Vector3f();
    private final Vector3f scratchReflUp = new Vector3f();

    static {
        for (int i = 0; i < SIDES; i++) {
            double angle = (2.0 * Math.PI * i) / SIDES;
            COS_TABLE[i] = (float) Math.cos(angle);
            SIN_TABLE[i] = (float) Math.sin(angle);
        }
        for (int i = 0; i < REFL_SIDES; i++) {
            double angle = (2.0 * Math.PI * i) / REFL_SIDES;
            REFL_COS[i] = (float) Math.cos(angle);
            REFL_SIN[i] = (float) Math.sin(angle);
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

        poseStack.pushPose();

        // 1. Align with MOUNT_FACE using the exact shared quaternion from FloodlightBlockEntity (100% aligned with server optics)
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

        FlywheelFallbackHelper.renderBakedModel(ModModels.FLOODLIGHT_YOKE.get(), poseStack, bufferSource, state, packedLight, packedOverlay);

        // 3. Drum elevation (Pitch): Pivot around exact trunnion axis (0.5, DRUM_PIVOT_Y, 0.5)
        final float pivotY = FloodlightBlockEntity.DRUM_PIVOT_Y;
        poseStack.translate(0.5f, pivotY, 0.5f);
        scratchPitchQuat.identity().rotateX((float) Math.toRadians(renderPitch));
        poseStack.mulPose(scratchPitchQuat);
        poseStack.translate(-0.5f, -pivotY, -0.5f);

        BakedModel drumModel = isLit ? ModModels.FLOODLIGHT_DRUM_LIT.get() : ModModels.FLOODLIGHT_DRUM.get();
        FlywheelFallbackHelper.renderBakedModel(drumModel, poseStack, bufferSource, state, packedLight, packedOverlay);

        // Skip volumetric beam & arc during Iris shader shadow passes
        if (isLit && !shadowPass) {
            VertexConsumer beamConsumer = bufferSource.getBuffer(FLOODLIGHT_BEAM_TYPE);
            renderElectricArc(poseStack, beamConsumer, be);

            if (be.getBeamDistance() > 0.1f) {
                float intensityFactor = be.getEffectiveLightLevel() / 15.0f;
                renderVolumetricBeam(poseStack, beamConsumer, be, intensityFactor);
            }
        }

        poseStack.popPose();

        // Secondary attenuated specular reflected beam cone in world-aligned block space
        if (isLit && !shadowPass && be.hasReflectedBeam && be.reflDistance > 0.35f && be.reflIntensity > 0.05f) {
            float intensityFactor = (be.getEffectiveLightLevel() / 15.0f) * be.reflIntensity;
            if (intensityFactor > 0.03f) {
                VertexConsumer beamConsumer = bufferSource.getBuffer(FLOODLIGHT_BEAM_TYPE);
                renderReflectedBeam(poseStack, beamConsumer, be, intensityFactor);
            }
        }
    }

    /**
     * Compact, subtle incandescent arc inside the parabolic reflector (kept small so it never plugs the lens).
     */
    private void renderElectricArc(PoseStack poseStack, VertexConsumer consumer, FloodlightBlockEntity be) {
        float arcX = 0.5f;
        float arcY = FloodlightBlockEntity.DRUM_PIVOT_Y;
        float arcZ = 0.395f;

        long time = be.getLevel() != null ? be.getLevel().getGameTime() : 0L;
        float flicker = (float) Math.sin(time * 1.5) * 0.0025f;

        renderArcCube(poseStack, consumer,
                arcX - 0.010f + flicker, arcY - 0.010f, arcZ - 0.010f,
                arcX + 0.010f + flicker, arcY + 0.010f, arcZ + 0.010f,
                255, 252, 238, 175);

        renderArcCube(poseStack, consumer,
                arcX - 0.020f + flicker, arcY - 0.020f, arcZ - 0.020f,
                arcX + 0.020f + flicker, arcY + 0.020f, arcZ + 0.020f,
                255, 230, 118, 90);

        renderArcCube(poseStack, consumer,
                arcX - 0.032f, arcY - 0.032f, arcZ - 0.032f,
                arcX + 0.032f, arcY + 0.032f, arcZ + 0.032f,
                255, 176, 48, 36);
    }

    private void renderArcCube(PoseStack poseStack, VertexConsumer consumer,
                               float minX, float minY, float minZ,
                               float maxX, float maxY, float maxZ,
                               int r, int g, int b, int a) {
        Matrix4f mat = poseStack.last().pose();

        consumer.addVertex(mat, minX, minY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, minX, maxY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, maxY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, minY, minZ).setColor(r, g, b, a);

        consumer.addVertex(mat, maxX, minY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, maxY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, minX, maxY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, minX, minY, maxZ).setColor(r, g, b, a);

        consumer.addVertex(mat, maxX, minY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, maxY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, maxY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, minY, maxZ).setColor(r, g, b, a);

        consumer.addVertex(mat, minX, minY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, minX, maxY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, minX, maxY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, minX, minY, minZ).setColor(r, g, b, a);

        consumer.addVertex(mat, minX, maxY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, minX, maxY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, maxY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, maxY, minZ).setColor(r, g, b, a);

        consumer.addVertex(mat, minX, minY, maxZ).setColor(r, g, b, a);
        consumer.addVertex(mat, minX, minY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, minY, minZ).setColor(r, g, b, a);
        consumer.addVertex(mat, maxX, minY, maxZ).setColor(r, g, b, a);
    }

    /**
     * Renders an airy, see-through 8.0° volumetric light cone projecting along local -Z with:
     *  - Soft Gaussian radial cross-section (4 Gaussian shells + 4-strip broad Gaussian axial ribbon)
     *  - Immediate 0.08-block near-lens emergence right outside the protective grille (crisp at 1-5 blocks)
     *  - Exact per-ring local view-angle Fresnel with 0.40 floor (never collapses to zero alpha up close)
     *  - Camera proximity fade strictly when < 0.60 blocks from the beam centerline
     *  - Hard optical per-sector occlusion clipping driven by the exact shared optics solver
     *  - Quadratic far-range dissolution (zero allocations per frame).
     */
    private void renderVolumetricBeam(PoseStack poseStack, VertexConsumer consumer,
                                      FloodlightBlockEntity be, float intensity) {
        Matrix4f mat = poseStack.last().pose();

        final float originX = 0.5f;
        final float originY = FloodlightBlockEntity.DRUM_PIVOT_Y;
        final float originZ = FloodlightBlockEntity.LENS_LOCAL_Z;

        final float startRadius = FloodlightBlockEntity.LENS_VISUAL_RADIUS;
        final float coneTan = FloodlightBlockEntity.CONE_DIVERGENCE_TAN;
        final float maxRange = (float) FloodlightBlockEntity.MAX_DISTANCE;
        final float invMaxRange = 1.0f / maxRange;

        // 1. Exact local drum-space camera position via rigid ModelView transpose inverse: c_local = -R^T * t (0 allocs)
        float tx = mat.m30(), ty = mat.m31(), tz = mat.m32();
        float camLocalX = -(mat.m00() * tx + mat.m01() * ty + mat.m02() * tz);
        float camLocalY = -(mat.m10() * tx + mat.m11() * ty + mat.m12() * tz);
        float camLocalZ = -(mat.m20() * tx + mat.m21() * ty + mat.m22() * tz);

        float dxCam = camLocalX - originX;
        float dyCam = camLocalY - originY;
        float perpDist = Mth.sqrt(dxCam * dxCam + dyCam * dyCam);
        float camAxial = originZ - camLocalZ;
        float maxBeamDist = be.getBeamDistance();

        // Camera proximity fade ONLY when camera is physically inside the core beam (< 0.60 blocks from centerline)
        float proximityFade = 1.0f;
        if (camAxial > -0.35f && camAxial < maxBeamDist + 0.50f && perpDist < CAM_PROX_MAX_DIST) {
            float u = Mth.clamp((perpDist - CAM_PROX_MIN_DIST) / (CAM_PROX_MAX_DIST - CAM_PROX_MIN_DIST), 0.0f, 1.0f);
            proximityFade = u * u * (3.0f - 2.0f * u);
        }
        float effectiveIntensity = intensity * proximityFade;
        if (effectiveIntensity <= 0.01f) {
            return;
        }

        // 2. Hard optical per-side reach from the 8 symmetric optics sectors (snap across sharp obstacle cliffs!)
        float[] sectors = be.sectorDistances;
        float centerDist = be.getCenterDistance();
        for (int side = 0; side < SIDES; side++) {
            float sectorF = (side * (float) FloodlightBlockEntity.SECTOR_COUNT) / (float) SIDES;
            int s0 = ((int) sectorF) & 7;
            int s1 = (s0 + 1) & 7;
            float frac = sectorF - (int) sectorF;
            float d0 = sectors[s0];
            float d1 = sectors[s1];
            if (Math.abs(d0 - d1) > SHARP_CLIFF_THRESHOLD) {
                scratchSideDistances[side] = (frac < 0.5f) ? d0 : d1;
            } else {
                scratchSideDistances[side] = Mth.lerp(frac, d0, d1);
            }
        }

        // 3. Precompute exact per-ring local view-angle Fresnel with 0.40 floor (never zeroes close-range walls!)
        for (int ring = 0; ring <= RINGS; ring++) {
            float stopDist = RING_DISTS[ring];
            float[] row = scratchRingFresnel[ring];
            for (int side = 0; side < SIDES; side++) {
                float d = Math.min(stopDist, scratchSideDistances[side]);
                float rMid = (startRadius + d * coneTan) * 0.72f;
                float ca = COS_TABLE[side];
                float sa = SIN_TABLE[side];
                float vx = camLocalX - (originX + rMid * ca);
                float vy = camLocalY - (originY + rMid * sa);
                float vz = camLocalZ - (originZ - d);
                float vLen = Mth.sqrt(vx * vx + vy * vy + vz * vz);
                float ndotv = vLen > 1.0e-4f
                        ? Math.abs((ca * vx + sa * vy + CONE_NORMAL_SLOPE * vz) / vLen)
                        : 0.6f;
                float clamped = Mth.clamp(ndotv, 0.0f, 1.0f);
                row[side] = FRESNEL_FLOOR + FRESNEL_RANGE * (clamped * Mth.sqrt(clamped));
            }
        }

        // 4. Broad 4-strip Gaussian camera-aligned axial ribbon (0 -> shoulder -> center -> shoulder -> 0)
        //    Strictly clipped to centerDist so it NEVER pokes through tinted_glass, packed_ice, or solid walls!
        if (centerDist > 0.10f) {
            float ribX;
            float ribY;
            if (perpDist > 1.0e-4f) {
                float invPerp = 1.0f / perpDist;
                ribX = dyCam * invPerp;
                ribY = -dxCam * invPerp;
            } else {
                ribX = 1.0f;
                ribY = 0.0f;
            }
            float ribbonMaxAlpha = RIBBON_CENTER_ALPHA * effectiveIntensity;
            float shoulderMaxAlpha = ribbonMaxAlpha * RIBBON_SHOULDER_GAIN;

            for (int ring = 0; ring < RINGS; ring++) {
                float d0 = Math.min(RING_DISTS[ring], centerDist);
                float d1 = (ring == RINGS - 1) ? centerDist : Math.min(RING_DISTS[ring + 1], centerDist);
                if (d1 <= d0 + 1.0e-4f) {
                    continue;
                }

                float g0 = Math.min(1.0f, d0 * invMaxRange);
                float g1 = Math.min(1.0f, d1 * invMaxRange);
                float inv0 = calculateTailInv(g0);
                float inv1 = calculateTailInv(g1);
                int cA0 = calculateMistAlpha(d0, inv0, ribbonMaxAlpha);
                int cA1 = calculateMistAlpha(d1, inv1, ribbonMaxAlpha);
                int sA0 = calculateMistAlpha(d0, inv0, shoulderMaxAlpha);
                int sA1 = calculateMistAlpha(d1, inv1, shoulderMaxAlpha);
                if ((cA0 | cA1 | sA0 | sA1) == 0) {
                    continue;
                }

                // Modulate RGB by inv alongside alpha by inv^2 -> exact additive inv^3 cubic ease-out, zero quantization shelf
                int r0c = Math.round(MIST_R * inv0), g0c = Math.round(MIST_G * inv0), b0c = Math.round(MIST_B * inv0);
                int r1c = Math.round(MIST_R * inv1), g1c = Math.round(MIST_G * inv1), b1c = Math.round(MIST_B * inv1);

                float w0 = startRadius + d0 * coneTan;
                float w1 = startRadius + d1 * coneTan;
                float sw0 = w0 * RIBBON_SHOULDER_FRAC;
                float sw1 = w1 * RIBBON_SHOULDER_FRAC;
                float z0 = originZ - d0;
                float z1 = originZ - d1;

                // Strip 1: Left outer edge (0) -> Left shoulder (sA)
                consumer.addVertex(mat, originX - ribX * w0,  originY - ribY * w0,  z0).setColor(0,   0,   0,   0);
                consumer.addVertex(mat, originX - ribX * sw0, originY - ribY * sw0, z0).setColor(r0c, g0c, b0c, sA0);
                consumer.addVertex(mat, originX - ribX * sw1, originY - ribY * sw1, z1).setColor(r1c, g1c, b1c, sA1);
                consumer.addVertex(mat, originX - ribX * w1,  originY - ribY * w1,  z1).setColor(0,   0,   0,   0);

                // Strip 2: Left shoulder (sA) -> Center (cA)
                consumer.addVertex(mat, originX - ribX * sw0, originY - ribY * sw0, z0).setColor(r0c, g0c, b0c, sA0);
                consumer.addVertex(mat, originX,              originY,              z0).setColor(r0c, g0c, b0c, cA0);
                consumer.addVertex(mat, originX,              originY,              z1).setColor(r1c, g1c, b1c, cA1);
                consumer.addVertex(mat, originX - ribX * sw1, originY - ribY * sw1, z1).setColor(r1c, g1c, b1c, sA1);

                // Strip 3: Center (cA) -> Right shoulder (sA)
                consumer.addVertex(mat, originX,              originY,              z0).setColor(r0c, g0c, b0c, cA0);
                consumer.addVertex(mat, originX + ribX * sw0, originY + ribY * sw0, z0).setColor(r0c, g0c, b0c, sA0);
                consumer.addVertex(mat, originX + ribX * sw1, originY + ribY * sw1, z1).setColor(r1c, g1c, b1c, sA1);
                consumer.addVertex(mat, originX,              originY,              z1).setColor(r1c, g1c, b1c, cA1);

                // Strip 4: Right shoulder (sA) -> Right outer edge (0)
                consumer.addVertex(mat, originX + ribX * sw0, originY + ribY * sw0, z0).setColor(r0c, g0c, b0c, sA0);
                consumer.addVertex(mat, originX + ribX * w0,  originY + ribY * w0,  z0).setColor(0,   0,   0,   0);
                consumer.addVertex(mat, originX + ribX * w1,  originY + ribY * w1,  z1).setColor(0,   0,   0,   0);
                consumer.addVertex(mat, originX + ribX * sw1, originY + ribY * sw1, z1).setColor(r1c, g1c, b1c, sA1);
            }
        }

        // 5. Four Gaussian-weighted volumetric cone shells with strict hard optical clipping & 10-slice cubic tail fade
        for (int shell = 0; shell < SHELLS; shell++) {
            float shellRatio = SHELL_FACTORS[shell];
            float shellMaxAlpha = BASE_ALPHAS[shell] * effectiveIntensity;
            if (shellMaxAlpha < 0.35f) continue;

            float r0 = startRadius * (0.76f + 0.24f * shellRatio);
            boolean clipToCenter = (shell == 0);

            for (int ring = 0; ring < RINGS; ring++) {
                float stop0 = RING_DISTS[ring];
                float stop1 = RING_DISTS[ring + 1];
                boolean isLastRing = (ring == RINGS - 1);
                float[] fresnelRow0 = scratchRingFresnel[ring];
                float[] fresnelRow1 = scratchRingFresnel[ring + 1];

                for (int side = 0; side < SIDES; side++) {
                    int nextSide = (side + 1) % SIDES;

                    float distA = clipToCenter
                            ? Math.min(scratchSideDistances[side], centerDist)
                            : scratchSideDistances[side];
                    float distB = clipToCenter
                            ? Math.min(scratchSideDistances[nextSide], centerDist)
                            : scratchSideDistances[nextSide];
                    if (distA <= 0.08f && distB <= 0.08f) continue;

                    float d0A = Math.min(stop0, distA);
                    float d1A = isLastRing ? distA : Math.min(stop1, distA);
                    float d0B = Math.min(stop0, distB);
                    float d1B = isLastRing ? distB : Math.min(stop1, distB);
                    if (d1A <= d0A + 1.0e-4f && d1B <= d0B + 1.0e-4f) continue;

                    float inv0A = calculateTailInv(Math.min(1.0f, d0A * invMaxRange));
                    float inv1A = calculateTailInv(Math.min(1.0f, d1A * invMaxRange));
                    float inv0B = calculateTailInv(Math.min(1.0f, d0B * invMaxRange));
                    float inv1B = calculateTailInv(Math.min(1.0f, d1B * invMaxRange));

                    int a0A = calculateMistAlpha(d0A, inv0A, shellMaxAlpha * fresnelRow0[side]);
                    int a1A = calculateMistAlpha(d1A, inv1A, shellMaxAlpha * fresnelRow1[side]);
                    int a0B = calculateMistAlpha(d0B, inv0B, shellMaxAlpha * fresnelRow0[nextSide]);
                    int a1B = calculateMistAlpha(d1B, inv1B, shellMaxAlpha * fresnelRow1[nextSide]);
                    if ((a0A | a1A | a0B | a1B) == 0) continue;

                    int r0A = Math.round(MIST_R * inv0A), g0A = Math.round(MIST_G * inv0A), b0A = Math.round(MIST_B * inv0A);
                    int r1A = Math.round(MIST_R * inv1A), g1A = Math.round(MIST_G * inv1A), b1A = Math.round(MIST_B * inv1A);
                    int r0B = Math.round(MIST_R * inv0B), g0B = Math.round(MIST_G * inv0B), b0B = Math.round(MIST_B * inv0B);
                    int r1B = Math.round(MIST_R * inv1B), g1B = Math.round(MIST_G * inv1B), b1B = Math.round(MIST_B * inv1B);

                    float rad0A = r0 + d0A * coneTan * shellRatio;
                    float rad1A = r0 + d1A * coneTan * shellRatio;
                    float rad0B = r0 + d0B * coneTan * shellRatio;
                    float rad1B = r0 + d1B * coneTan * shellRatio;

                    float z0A = originZ - d0A;
                    float z1A = originZ - d1A;
                    float z0B = originZ - d0B;
                    float z1B = originZ - d1B;

                    float cosA = COS_TABLE[side];
                    float sinA = SIN_TABLE[side];
                    float cosB = COS_TABLE[nextSide];
                    float sinB = SIN_TABLE[nextSide];

                    consumer.addVertex(mat, originX + rad0A * cosA, originY + rad0A * sinA, z0A).setColor(r0A, g0A, b0A, a0A);
                    consumer.addVertex(mat, originX + rad0B * cosB, originY + rad0B * sinB, z0B).setColor(r0B, g0B, b0B, a0B);
                    consumer.addVertex(mat, originX + rad1B * cosB, originY + rad1B * sinB, z1B).setColor(r1B, g1B, b1B, a1B);
                    consumer.addVertex(mat, originX + rad1A * cosA, originY + rad1A * sinA, z1A).setColor(r1A, g1A, b1A, a1A);
                }
            }
        }
    }

    /**
     * Renders a crisp, airy secondary reflected volumetric cone + broad Gaussian ribbon starting at the
     * struck reflective surface (packed_ice, blue_ice, polished metals, smooth quartz, glazed terracotta)
     * along the exact specular reflection vector {@code r = d - 2*(d·n)*n}.
     */
    private void renderReflectedBeam(PoseStack poseStack, VertexConsumer consumer,
                                     FloodlightBlockEntity be, float intensity) {
        Matrix4f mat = poseStack.last().pose();

        float ox = be.reflOriginX;
        float oy = be.reflOriginY;
        float oz = be.reflOriginZ;
        float dist = be.reflDistance;
        if (dist <= 0.15f) {
            return;
        }

        scratchReflDir.set(be.reflDirX, be.reflDirY, be.reflDirZ);
        if (scratchReflDir.lengthSquared() < 1.0e-5f) {
            return;
        }
        scratchReflDir.normalize();

        if (Math.abs(scratchReflDir.y) < 0.92f) {
            scratchReflRight.set(0.0f, 1.0f, 0.0f);
        } else {
            scratchReflRight.set(1.0f, 0.0f, 0.0f);
        }
        scratchReflRight.cross(scratchReflDir).normalize();
        scratchReflUp.set(scratchReflDir).cross(scratchReflRight).normalize();

        float dx = scratchReflDir.x, dy = scratchReflDir.y, dz = scratchReflDir.z;
        float rx = scratchReflRight.x, ry = scratchReflRight.y, rz = scratchReflRight.z;
        float ux = scratchReflUp.x, uy = scratchReflUp.y, uz = scratchReflUp.z;

        // Exact block-space camera position via rigid ModelView transpose inverse (0 allocs)
        float tx = mat.m30(), ty = mat.m31(), tz = mat.m32();
        float camLocalX = -(mat.m00() * tx + mat.m01() * ty + mat.m02() * tz);
        float camLocalY = -(mat.m10() * tx + mat.m11() * ty + mat.m12() * tz);
        float camLocalZ = -(mat.m20() * tx + mat.m21() * ty + mat.m22() * tz);

        float relCamX = camLocalX - ox;
        float relCamY = camLocalY - oy;
        float relCamZ = camLocalZ - oz;
        float camAlong = relCamX * dx + relCamY * dy + relCamZ * dz;
        float pxOff = relCamX - dx * camAlong;
        float pyOff = relCamY - dy * camAlong;
        float pzOff = relCamZ - dz * camAlong;
        float perpDist = Mth.sqrt(pxOff * pxOff + pyOff * pyOff + pzOff * pzOff);

        float proximityFade = 1.0f;
        if (camAlong > -0.35f && camAlong < dist + 0.50f && perpDist < CAM_PROX_MAX_DIST) {
            float u = Mth.clamp((perpDist - CAM_PROX_MIN_DIST) / (CAM_PROX_MAX_DIST - CAM_PROX_MIN_DIST), 0.0f, 1.0f);
            proximityFade = u * u * (3.0f - 2.0f * u);
        }
        float effectiveIntensity = intensity * proximityFade;
        if (effectiveIntensity <= 0.01f) {
            return;
        }

        // Reflected beam starts at the incident cone's natural footprint width on the mirror surface
        float coneTan = FloodlightBlockEntity.CONE_DIVERGENCE_TAN;
        float startRadius = Mth.clamp(
                FloodlightBlockEntity.LENS_VISUAL_RADIUS + be.reflIncidentDistance * coneTan * 0.55f,
                0.28f, 1.25f
        );
        final float invMaxReflRange = 1.0f / MAX_REFL_RANGE;

        // 1. Precompute exact per-ring local view-angle Fresnel with 0.40 floor (0 allocs)
        for (int ring = 0; ring <= REFL_RINGS; ring++) {
            float dRing = (ring == REFL_RINGS) ? dist : Math.min(REFL_RING_DISTS[ring], dist);
            float cx = ox + dx * dRing, cy = oy + dy * dRing, cz = oz + dz * dRing;
            float rMid = (startRadius + dRing * coneTan * 0.85f) * 0.72f;
            float[] row = scratchReflFresnel[ring];
            for (int side = 0; side < REFL_SIDES; side++) {
                float ca = REFL_COS[side], sa = REFL_SIN[side];
                float lnx = rx * ca + ux * sa, lny = ry * ca + uy * sa, lnz = rz * ca + uz * sa;
                float vx = camLocalX - (cx + rMid * lnx);
                float vy = camLocalY - (cy + rMid * lny);
                float vz = camLocalZ - (cz + rMid * lnz);
                float vLen = Mth.sqrt(vx * vx + vy * vy + vz * vz);
                float ndotv = vLen > 1.0e-4f
                        ? Math.abs((lnx * vx + lny * vy + lnz * vz) / vLen)
                        : 0.6f;
                float clamped = Mth.clamp(ndotv, 0.0f, 1.0f);
                row[side] = FRESNEL_FLOOR + FRESNEL_RANGE * (clamped * Mth.sqrt(clamped));
            }
        }

        // 2. Camera-aligned broad Gaussian ribbon along reflected vector r (clearly visible off packed_ice / blue_ice / metal)
        float ribX, ribY, ribZ;
        if (perpDist > 1.0e-4f) {
            float invPerp = 1.0f / perpDist;
            ribX = (dy * pzOff - dz * pyOff) * invPerp;
            ribY = (dz * pxOff - dx * pzOff) * invPerp;
            ribZ = (dx * pyOff - dy * pxOff) * invPerp;
        } else {
            ribX = rx; ribY = ry; ribZ = rz;
        }
        float ribbonMaxAlpha = REFL_RIBBON_ALPHA * effectiveIntensity;
        float shoulderMaxAlpha = ribbonMaxAlpha * RIBBON_SHOULDER_GAIN;

        for (int ring = 0; ring < REFL_RINGS; ring++) {
            float d0 = Math.min(REFL_RING_DISTS[ring], dist);
            float d1 = (ring == REFL_RINGS - 1) ? dist : Math.min(REFL_RING_DISTS[ring + 1], dist);
            if (d1 <= d0 + 1.0e-4f) continue;

            float inv0 = calculateTailInv(Math.min(1.0f, d0 * invMaxReflRange));
            float inv1 = calculateTailInv(Math.min(1.0f, d1 * invMaxReflRange));
            int cA0 = calculateMistAlpha(d0, inv0, ribbonMaxAlpha);
            int cA1 = calculateMistAlpha(d1, inv1, ribbonMaxAlpha);
            int sA0 = calculateMistAlpha(d0, inv0, shoulderMaxAlpha);
            int sA1 = calculateMistAlpha(d1, inv1, shoulderMaxAlpha);
            if ((cA0 | cA1 | sA0 | sA1) == 0) continue;

            int r0c = Math.round(MIST_R * inv0), g0c = Math.round(MIST_G * inv0), b0c = Math.round(MIST_B * inv0);
            int r1c = Math.round(MIST_R * inv1), g1c = Math.round(MIST_G * inv1), b1c = Math.round(MIST_B * inv1);

            float c0x = ox + dx * d0, c0y = oy + dy * d0, c0z = oz + dz * d0;
            float c1x = ox + dx * d1, c1y = oy + dy * d1, c1z = oz + dz * d1;
            float w0 = startRadius + d0 * coneTan * 0.85f;
            float w1 = startRadius + d1 * coneTan * 0.85f;
            float sw0 = w0 * RIBBON_SHOULDER_FRAC;
            float sw1 = w1 * RIBBON_SHOULDER_FRAC;

            consumer.addVertex(mat, c0x - ribX * w0,  c0y - ribY * w0,  c0z - ribZ * w0).setColor(0,   0,   0,   0);
            consumer.addVertex(mat, c0x - ribX * sw0, c0y - ribY * sw0, c0z - ribZ * sw0).setColor(r0c, g0c, b0c, sA0);
            consumer.addVertex(mat, c1x - ribX * sw1, c1y - ribY * sw1, c1z - ribZ * sw1).setColor(r1c, g1c, b1c, sA1);
            consumer.addVertex(mat, c1x - ribX * w1,  c1y - ribY * w1,  c1z - ribZ * w1).setColor(0,   0,   0,   0);

            consumer.addVertex(mat, c0x - ribX * sw0, c0y - ribY * sw0, c0z - ribZ * sw0).setColor(r0c, g0c, b0c, sA0);
            consumer.addVertex(mat, c0x,              c0y,              c0z).setColor(r0c, g0c, b0c, cA0);
            consumer.addVertex(mat, c1x,              c1y,              c1z).setColor(r1c, g1c, b1c, cA1);
            consumer.addVertex(mat, c1x - ribX * sw1, c1y - ribY * sw1, c1z - ribZ * sw1).setColor(r1c, g1c, b1c, sA1);

            consumer.addVertex(mat, c0x,              c0y,              c0z).setColor(r0c, g0c, b0c, cA0);
            consumer.addVertex(mat, c0x + ribX * sw0, c0y + ribY * sw0, c0z + ribZ * sw0).setColor(r0c, g0c, b0c, sA0);
            consumer.addVertex(mat, c1x + ribX * sw1, c1y + ribY * sw1, c1z + ribZ * sw1).setColor(r1c, g1c, b1c, sA1);
            consumer.addVertex(mat, c1x,              c1y,              c1z).setColor(r1c, g1c, b1c, cA1);

            consumer.addVertex(mat, c0x + ribX * sw0, c0y + ribY * sw0, c0z + ribZ * sw0).setColor(r0c, g0c, b0c, sA0);
            consumer.addVertex(mat, c0x + ribX * w0,  c0y + ribY * w0,  c0z + ribZ * w0).setColor(0,   0,   0,   0);
            consumer.addVertex(mat, c1x + ribX * w1,  c1y + ribY * w1,  c1z + ribZ * w1).setColor(0,   0,   0,   0);
            consumer.addVertex(mat, c1x + ribX * sw1, c1y + ribY * sw1, c1z + ribZ * sw1).setColor(r1c, g1c, b1c, sA1);
        }

        // 3. Three concentric Gaussian reflected cone shells (8 slices, cubic zero-slope tail fade)
        for (int shell = 0; shell < REFL_SHELLS; shell++) {
            float shellRatio = REFL_SHELL_FACTORS[shell];
            float shellMaxAlpha = REFL_BASE_ALPHAS[shell] * effectiveIntensity;
            if (shellMaxAlpha < 0.35f) continue;

            float r0 = startRadius * (0.72f + 0.28f * shellRatio);

            for (int ring = 0; ring < REFL_RINGS; ring++) {
                float d0 = Math.min(REFL_RING_DISTS[ring], dist);
                float d1 = (ring == REFL_RINGS - 1) ? dist : Math.min(REFL_RING_DISTS[ring + 1], dist);
                if (d1 <= d0 + 1.0e-4f) continue;

                float inv0 = calculateTailInv(Math.min(1.0f, d0 * invMaxReflRange));
                float inv1 = calculateTailInv(Math.min(1.0f, d1 * invMaxReflRange));
                int r0c = Math.round(MIST_R * inv0), g0c = Math.round(MIST_G * inv0), b0c = Math.round(MIST_B * inv0);
                int r1c = Math.round(MIST_R * inv1), g1c = Math.round(MIST_G * inv1), b1c = Math.round(MIST_B * inv1);

                float c0x = ox + dx * d0, c0y = oy + dy * d0, c0z = oz + dz * d0;
                float c1x = ox + dx * d1, c1y = oy + dy * d1, c1z = oz + dz * d1;

                float rad0 = r0 + d0 * coneTan * 0.85f * shellRatio;
                float rad1 = r0 + d1 * coneTan * 0.85f * shellRatio;
                float[] fresnelRow0 = scratchReflFresnel[ring];
                float[] fresnelRow1 = scratchReflFresnel[ring + 1];

                for (int side = 0; side < REFL_SIDES; side++) {
                    int nextSide = (side + 1) % REFL_SIDES;
                    float cosA = REFL_COS[side], sinA = REFL_SIN[side];
                    float cosB = REFL_COS[nextSide], sinB = REFL_SIN[nextSide];

                    int a0A = calculateMistAlpha(d0, inv0, shellMaxAlpha * fresnelRow0[side]);
                    int a1A = calculateMistAlpha(d1, inv1, shellMaxAlpha * fresnelRow1[side]);
                    int a0B = calculateMistAlpha(d0, inv0, shellMaxAlpha * fresnelRow0[nextSide]);
                    int a1B = calculateMistAlpha(d1, inv1, shellMaxAlpha * fresnelRow1[nextSide]);
                    if ((a0A | a1A | a0B | a1B) == 0) continue;

                    float ax = rx * cosA + ux * sinA, ay = ry * cosA + uy * sinA, az = rz * cosA + uz * sinA;
                    float bx = rx * cosB + ux * sinB, by = ry * cosB + uy * sinB, bz = rz * cosB + uz * sinB;

                    consumer.addVertex(mat, c0x + rad0 * ax, c0y + rad0 * ay, c0z + rad0 * az).setColor(r0c, g0c, b0c, a0A);
                    consumer.addVertex(mat, c0x + rad0 * bx, c0y + rad0 * by, c0z + rad0 * bz).setColor(r0c, g0c, b0c, a0B);
                    consumer.addVertex(mat, c1x + rad1 * bx, c1y + rad1 * by, c1z + rad1 * bz).setColor(r1c, g1c, b1c, a1B);
                    consumer.addVertex(mat, c1x + rad1 * ax, c1y + rad1 * ay, c1z + rad1 * az).setColor(r1c, g1c, b1c, a1A);
                }
            }
        }
    }

    /**
     * Normalized inverse distance reaching exact {@code 0.0f} by {@link #TAIL_ZERO_FRAC} (0.96)
     * so RGB ({@code inv}) * Alpha ({@code inv^2}) produces an exact {@code (1 - u)^3} zero-slope cubic ease-out.
     */
    private static float calculateTailInv(float globalT) {
        if (globalT >= TAIL_ZERO_FRAC) {
            return 0.0f;
        }
        return 1.0f - Mth.clamp(globalT / TAIL_ZERO_FRAC, 0.0f, 1.0f);
    }

    /**
     * Computes delicate mist alpha combining crisp 0.08-block near-lens smoothstep emergence
     * and {@code inv^2} falloff (paired with RGB scaled by {@code inv} for exact additive {@code inv^3}).
     */
    private static int calculateMistAlpha(float localDist, float tailInv, float maxAlpha) {
        if (tailInv <= 0.001f || maxAlpha <= 0.1f) {
            return 0;
        }
        float nearFade;
        if (localDist < NEAR_FADE_BLOCKS) {
            float u = Mth.clamp(localDist / NEAR_FADE_BLOCKS, 0.0f, 1.0f);
            nearFade = u * u * (3.0f - 2.0f * u);
        } else {
            nearFade = 1.0f;
        }
        float farFadeSq = tailInv * tailInv;
        return Mth.clamp(Math.round(maxAlpha * nearFade * farFadeSq), 0, 255);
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

    private static final class BeamRenderTypes extends RenderType {
        private BeamRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                                boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
            super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
        }

        private static RenderType createVolumetricBeam() {
            return RenderType.create(
                    "trd_floodlight_beam",
                    DefaultVertexFormat.POSITION_COLOR,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false,
                    false, // Unsorted: additive shells are order-independent -> zero CPU translucent sort overhead
                    CompositeState.builder()
                            .setShaderState(RENDERTYPE_LIGHTNING_SHADER)
                            .setTransparencyState(LIGHTNING_TRANSPARENCY) // GL_SRC_ALPHA, GL_ONE
                            .setWriteMaskState(COLOR_WRITE)               // NO_DEPTH_WRITE (color=true, depth=false)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .createCompositeState(false)
            );
        }
    }
}
