package com.trd.client.render.ber;

import com.hex.hexrender.direct.HexIrisBridge;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.block.basic.industrial.lighting.LinearTubeType;
import com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity;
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
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Zero-allocation BlockEntityRenderer for 2-block T8 Linear Tube Light Fixtures (Single & Double).
 *
 * Static fixture chassis and all installed tube states (unlit, fullbright lit, broken) are baked
 * directly into static chunk meshes via {@link com.trd.client.render.model.LinearFixtureBakedModel},
 * so this BER renders ONLY the continuous distant axial capsule glow halo on lit MAIN fixtures:
 * - Immediate early exits for EXTENSION halves, unlit/broken fixtures, shader shadow passes, and
 *   out-of-range fixtures (fast squared-distance cutoff: <= 5 blocks or >= 64 blocks).
 * - Unsorted pure-additive RenderType (ADDITIVE_TRANSPARENCY, depth write disabled, sortOnUpload = false)
 *   eliminating per-frame CPU translucent polygon sorting spikes when hundreds of fixtures are visible.
 * - Reusable render-thread scratch vectors + cached BlockEntity geometry/AABB -> 0 heap allocations per fixture.
 */
public class LinearFixtureBlockEntityRenderer implements BlockEntityRenderer<LinearFixtureBlockEntity> {

    public static final int RENDER_VIEW_DISTANCE = 64;
    public static final double DISTANT_GLOW_START_BLOCKS = 5.0;
    public static final double DISTANT_GLOW_FULL_BLOCKS = 20.0;
    private static final double DISTANT_GLOW_START_SQ = DISTANT_GLOW_START_BLOCKS * DISTANT_GLOW_START_BLOCKS;
    private static final double MAX_HALO_DIST_SQ = (double) RENDER_VIEW_DISTANCE * RENDER_VIEW_DISTANCE;

    // Exact Blender slot coordinates (Z_seat = 0.095m; Single X = 0.0; Double X = +-0.105m)
    public static final float TUBE_HEIGHT_Y = 0.095f;
    public static final float DOUBLE_SLOT_OFFSET_X = 0.105f;
    // Half-length of the glowing T8 glass/diffuser along EXTEND_DIR (exact OBJ bounds: +-0.80m)
    public static final float TUBE_GLASS_HALF_LENGTH = 0.80f;
    // End-on viewing safeguard threshold: smoothly stabilize billboard side vector when |dot(A, viewDir)| > 0.96
    private static final double END_ON_DOT_THRESHOLD = 0.96;

    private static final ResourceLocation LINEAR_GLOW_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/misc/linear_tube_glow.png");

    // Iris-universal fullbright GL_ONE, GL_ONE additive RenderType (gbuffers_spidereyes, 0 CPU sorting, depth write disabled)
    private static final RenderType DISTANT_RADIANCE_TYPE = LinearRenderTypes.createDistantRadiance(
            "trd_linear_distant_radiance", LINEAR_GLOW_TEXTURE);

    // Reusable render-thread scratch vectors (strictly single-threaded on render thread -> 0 allocations/frame)
    private final Vector3f scratchView = new Vector3f();
    private final Vector3f scratchFallback = new Vector3f();
    private final Vector3f scratchSideR = new Vector3f();
    private final Vector3f scratchCapDir = new Vector3f();
    private final Vector3f scratchP0 = new Vector3f();
    private final Vector3f scratchP1 = new Vector3f();
    private final Vector3f scratchCap0 = new Vector3f();
    private final Vector3f scratchCap1 = new Vector3f();
    private final Vector3f scratchSideOff = new Vector3f();

    public LinearFixtureBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(LinearFixtureBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        // 1. Skip software additive capsule halo during shader shadow passes or when an Iris shaderpack is active
        //    (chunk-baked lit T8 tubes still render fullbright emissive and drive native shader HDR bloom).
        if (HexIrisBridge.isShadowPassActive() || SocketBlockEntityRenderer.isShaderPackActive()) {
            return;
        }
        // 2. Immediate early exit for EXTENSION halves or fixtures with no active lit non-broken slot
        if (!be.isMain() || !be.hasAnyLitSlot()) {
            return;
        }

        BlockState state = be.getBlockState();
        if (!(state.getBlock() instanceof LinearFixtureBlock fixture)) {
            return;
        }

        int slotCount = fixture.getSlotCount();
        int litLed = 0;
        int litFluo = 0;
        int singleLitSlot = -1;
        for (int i = 0; i < slotCount; i++) {
            if (!be.isSlotLit(i) || be.isSlotBroken(i)) {
                continue;
            }
            LinearTubeType t = be.getSlotType(i);
            if (t == LinearTubeType.LED) {
                litLed++;
                singleLitSlot = i;
            } else if (t == LinearTubeType.FLUORESCENT) {
                litFluo++;
                singleLitSlot = i;
            }
        }
        int totalLit = litLed + litFluo;
        if (totalLit <= 0) {
            return;
        }

        // 3. Read cached orientation/midpoint vectors directly from BE (0 allocations)
        be.ensureGeometryCache(state);
        float lateralX = (slotCount >= 2 && totalLit == 1)
                ? (singleLitSlot == 0 ? -DOUBLE_SLOT_OFFSET_X : DOUBLE_SLOT_OFFSET_X)
                : 0.0f;

        float midX = be.getCachedMidX() + be.getCachedLatX() * lateralX;
        float midY = be.getCachedMidY() + be.getCachedLatY() * lateralX;
        float midZ = be.getCachedMidZ() + be.getCachedLatZ() * lateralX;

        float ax = be.getCachedAxisX();
        float ay = be.getCachedAxisY();
        float az = be.getCachedAxisZ();

        float endAX = midX - ax * TUBE_GLASS_HALF_LENGTH;
        float endAY = midY - ay * TUBE_GLASS_HALF_LENGTH;
        float endAZ = midZ - az * TUBE_GLASS_HALF_LENGTH;
        float endBX = midX + ax * TUBE_GLASS_HALF_LENGTH;
        float endBY = midY + ay * TUBE_GLASS_HALF_LENGTH;
        float endBZ = midZ + az * TUBE_GLASS_HALF_LENGTH;

        BlockPos mainPos = be.getBlockPos();
        Vec3 camPos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double camRelX = camPos.x - mainPos.getX();
        double camRelY = camPos.y - mainPos.getY();
        double camRelZ = camPos.z - mainPos.getZ();

        // 4. Fast squared-distance check to closest point on the lit tube segment BEFORE billboard math
        double minDistSq = distanceSqPointToSegment(camRelX, camRelY, camRelZ, endAX, endAY, endAZ, endBX, endBY, endBZ);
        if (minDistSq <= DISTANT_GLOW_START_SQ || minDistSq >= MAX_HALO_DIST_SQ) {
            return;
        }

        double minDist = Math.sqrt(minDistSq);
        double tFade = Mth.clamp(
                (minDist - DISTANT_GLOW_START_BLOCKS) / (DISTANT_GLOW_FULL_BLOCKS - DISTANT_GLOW_START_BLOCKS),
                0.0, 1.0);
        float distFade = (float) (tFade * tFade * (3.0 - 2.0 * tFade));
        if (distFade <= 0.005f) {
            return;
        }

        double toCamX = camRelX - midX;
        double toCamY = camRelY - midY;
        double toCamZ = camRelZ - midZ;
        double midDistSq = toCamX * toCamX + toCamY * toCamY + toCamZ * toCamZ;
        if (midDistSq < 0.01) {
            return;
        }
        float invMidDist = (float) (1.0 / Math.sqrt(midDistSq));
        scratchView.set((float) toCamX * invMidDist, (float) toCamY * invMidDist, (float) toCamZ * invMidDist);

        // 5. Stable perpendicular fallback orthogonal to both tube axis (extendDir) and camera viewDir
        float mx = be.getCachedMountX();
        float my = be.getCachedMountY();
        float mz = be.getCachedMountZ();
        float mountDotV = mx * scratchView.x + my * scratchView.y + mz * scratchView.z;
        scratchFallback.set(
                mx - scratchView.x * mountDotV,
                my - scratchView.y * mountDotV,
                mz - scratchView.z * mountDotV
        );
        if (scratchFallback.lengthSquared() < 1.0e-6f) {
            float lx = be.getCachedLatX();
            float ly = be.getCachedLatY();
            float lz = be.getCachedLatZ();
            float latDotV = lx * scratchView.x + ly * scratchView.y + lz * scratchView.z;
            scratchFallback.set(
                    lx - scratchView.x * latDotV,
                    ly - scratchView.y * latDotV,
                    lz - scratchView.z * latDotV
            );
        }
        scratchFallback.normalize();

        // 6. Axial cylindrical side vector R = normalize(A x viewDir) with smooth end-on safeguard (|dot| > 0.96)
        double absDot = Math.abs(ax * scratchView.x + ay * scratchView.y + az * scratchView.z);
        scratchSideR.set(
                ay * scratchView.z - az * scratchView.y,
                az * scratchView.x - ax * scratchView.z,
                ax * scratchView.y - ay * scratchView.x
        );
        float rLenSq = scratchSideR.lengthSquared();
        if (rLenSq < 1.0e-10f) {
            scratchSideR.set(scratchFallback);
        } else {
            scratchSideR.mul((float) (1.0 / Math.sqrt(rLenSq)));
            if (absDot > END_ON_DOT_THRESHOLD) {
                if (scratchSideR.dot(scratchFallback) < 0.0f) {
                    scratchFallback.negate();
                }
                double tBlend = Mth.clamp((1.0 - absDot) / (1.0 - END_ON_DOT_THRESHOLD), 0.0, 1.0);
                float smooth = (float) (tBlend * tBlend * (3.0 - 2.0 * tBlend));
                scratchSideR.set(
                        Mth.lerp(smooth, scratchFallback.x, scratchSideR.x),
                        Mth.lerp(smooth, scratchFallback.y, scratchSideR.y),
                        Mth.lerp(smooth, scratchFallback.z, scratchSideR.z)
                ).normalize();
            }
        }

        // Camera-plane lengthwise cap axis (always orthogonal to viewDir & sideR, aligned with projected A)
        scratchCapDir.set(
                scratchView.y * scratchSideR.z - scratchView.z * scratchSideR.y,
                scratchView.z * scratchSideR.x - scratchView.x * scratchSideR.z,
                scratchView.x * scratchSideR.y - scratchView.y * scratchSideR.x
        ).normalize();

        // Premultiply intensity into vertex RGB with va = 255 (1.0f) for native GL_ONE, GL_ONE ADDITIVE_TRANSPARENCY
        // paired with our black-background Gaussian RGB + wider pow(glow, 0.35) alpha texture.
        float ledRatio = (float) litLed / totalLit;
        float baseR = Mth.lerp(ledRatio, 226.0f, 252.0f);
        float baseG = Mth.lerp(ledRatio, 247.0f, 254.0f);
        float baseB = 255.0f;

        float peakIntensity = (totalLit >= 2) ? 0.26f : (litLed > 0 ? 0.23f : 0.21f);
        float intensity = peakIntensity * distFade;
        int r = Mth.clamp(Math.round(baseR * intensity), 0, 255);
        int g = Mth.clamp(Math.round(baseG * intensity), 0, 255);
        int b = Mth.clamp(Math.round(baseB * intensity), 0, 255);
        if ((r | g | b) == 0) {
            return;
        }

        float baseHalfWidth = (totalLit >= 2) ? 0.44f : 0.34f;
        float halfWidth = baseHalfWidth + 0.012f * (float) Math.min(minDist - DISTANT_GLOW_START_BLOCKS, 65.0);

        float biasX = scratchView.x * 0.14f;
        float biasY = scratchView.y * 0.14f;
        float biasZ = scratchView.z * 0.14f;

        scratchP0.set(endAX + biasX, endAY + biasY, endAZ + biasZ);
        scratchP1.set(endBX + biasX, endBY + biasY, endBZ + biasZ);
        scratchCap0.set(
                scratchP0.x - scratchCapDir.x * halfWidth,
                scratchP0.y - scratchCapDir.y * halfWidth,
                scratchP0.z - scratchCapDir.z * halfWidth
        );
        scratchCap1.set(
                scratchP1.x + scratchCapDir.x * halfWidth,
                scratchP1.y + scratchCapDir.y * halfWidth,
                scratchP1.z + scratchCapDir.z * halfWidth
        );
        scratchSideOff.set(scratchSideR.x * halfWidth, scratchSideR.y * halfWidth, scratchSideR.z * halfWidth);

        Matrix4f mat = poseStack.last().pose();
        VertexConsumer consumer = bufferSource.getBuffer(DISTANT_RADIANCE_TYPE);

        // 3 seamlessly joined quads forming an exact C1-smooth analytical Gaussian capsule:
        // Left rounded cap [0.0..0.5] + Uniform full-length glass core [0.5..0.5] + Right rounded cap [0.5..1.0]
        emitCapsuleSegment(mat, consumer, scratchCap0, scratchP0, scratchSideOff, 0.0f, 0.5f, r, g, b);
        emitCapsuleSegment(mat, consumer, scratchP0,   scratchP1, scratchSideOff, 0.5f, 0.5f, r, g, b);
        emitCapsuleSegment(mat, consumer, scratchP1, scratchCap1, scratchSideOff, 0.5f, 1.0f, r, g, b);
    }

    private static void emitCapsuleSegment(Matrix4f mat, VertexConsumer consumer,
                                           Vector3f start, Vector3f end, Vector3f sideOffset,
                                           float uStart, float uEnd,
                                           int r, int g, int b) {
        float sx0 = start.x - sideOffset.x;
        float sy0 = start.y - sideOffset.y;
        float sz0 = start.z - sideOffset.z;

        float ex0 = end.x - sideOffset.x;
        float ey0 = end.y - sideOffset.y;
        float ez0 = end.z - sideOffset.z;

        float ex1 = end.x + sideOffset.x;
        float ey1 = end.y + sideOffset.y;
        float ez1 = end.z + sideOffset.z;

        float sx1 = start.x + sideOffset.x;
        float sy1 = start.y + sideOffset.y;
        float sz1 = start.z + sideOffset.z;

        consumer.addVertex(mat, sx0, sy0, sz0).setColor(r, g, b, 255).setUv(uStart, 1.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(0.0f, 1.0f, 0.0f);
        consumer.addVertex(mat, ex0, ey0, ez0).setColor(r, g, b, 255).setUv(uEnd, 1.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(0.0f, 1.0f, 0.0f);
        consumer.addVertex(mat, ex1, ey1, ez1).setColor(r, g, b, 255).setUv(uEnd, 0.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(0.0f, 1.0f, 0.0f);
        consumer.addVertex(mat, sx1, sy1, sz1).setColor(r, g, b, 255).setUv(uStart, 0.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT).setNormal(0.0f, 1.0f, 0.0f);
    }

    private static double distanceSqPointToSegment(double px, double py, double pz,
                                                   double ax, double ay, double az,
                                                   double bx, double by, double bz) {
        double abx = bx - ax;
        double aby = by - ay;
        double abz = bz - az;
        double lenSq = abx * abx + aby * aby + abz * abz;
        double t = 0.0;
        if (lenSq > 1.0e-8) {
            t = Mth.clamp(((px - ax) * abx + (py - ay) * aby + (pz - az) * abz) / lenSq, 0.0, 1.0);
        }
        double cx = ax + abx * t - px;
        double cy = ay + aby * t - py;
        double cz = az + abz * t - pz;
        return cx * cx + cy * cy + cz * cz;
    }

    public static Vec3 closestPointOnSegment(Vec3 p, Vec3 a, Vec3 b) {
        Vec3 ab = b.subtract(a);
        double lenSq = ab.lengthSqr();
        if (lenSq < 1.0e-8) {
            return a;
        }
        double t = Mth.clamp(p.subtract(a).dot(ab) / lenSq, 0.0, 1.0);
        return a.add(ab.scale(t));
    }

    /**
     * Builds the exact right-handed 3D rotation quaternion mapping default model axes
     * (+X right, +Y mountFace=UP, -Z extendDir=NORTH) to any valid (mountFace, extendDir) pair.
     */
    public static Quaternionf buildOrientationQuaternion(Direction mountFace, Direction extendDir) {
        Vec3 u = LinearFixtureBlock.getLateralAxis(mountFace, extendDir);
        float vx = mountFace.getStepX(), vy = mountFace.getStepY(), vz = mountFace.getStepZ();
        float wx = -extendDir.getStepX(), wy = -extendDir.getStepY(), wz = -extendDir.getStepZ();

        Matrix3f rot = new Matrix3f()
                .setColumn(0, (float) u.x, (float) u.y, (float) u.z)
                .setColumn(1, vx, vy, vz)
                .setColumn(2, wx, wy, wz);
        return new Quaternionf().setFromNormalized(rot);
    }

    @Override
    public int getViewDistance() {
        return RENDER_VIEW_DISTANCE;
    }

    @Override
    public boolean shouldRenderOffScreen(LinearFixtureBlockEntity be) {
        return false;
    }

    @Override
    public AABB getRenderBoundingBox(LinearFixtureBlockEntity be) {
        return be.getCachedRenderBoundingBox();
    }

    private static final class LinearRenderTypes extends RenderType {
        private LinearRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                                  boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
            super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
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
    }
}
