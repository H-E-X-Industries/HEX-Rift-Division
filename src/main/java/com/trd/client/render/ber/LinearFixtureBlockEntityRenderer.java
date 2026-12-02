package com.trd.client.render.ber;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.block.basic.industrial.lighting.LinearTubeType;
import com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity;
import com.trd.client.render.LampGlareHandler;
import com.trd.client.render.flywheel.ModModels;
import dev.engine_room.flywheel.lib.model.baked.PartialModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/**
 * BlockEntityRenderer for 2-block T8 Linear Tube Light Fixtures (Single & Double).
 * - Renders only from the MAIN block across all 24 exact ceiling/wall/floor 3D orientations.
 * - Renders fixture housing & tube end-caps/heatsink normally shaded.
 * - Renders lit tube phosphor/diffuser meshes completely unshaded at LightTexture.FULL_BRIGHT
 *   independently per slot (supports mixed Fluorescent + LED combos and per-slot starter flicker!).
 * - Zero translucent halo cubes, zero close-up circular halos, zero floating particles.
 * - Adds distance-only soft Gaussian radiance strictly 0.0 alpha below 5.0 blocks (fading 5..20+ blocks).
 */
public class LinearFixtureBlockEntityRenderer implements BlockEntityRenderer<LinearFixtureBlockEntity> {

    public static final int RENDER_VIEW_DISTANCE = 128;
    public static final double DISTANT_GLOW_START_BLOCKS = 5.0;
    public static final double DISTANT_GLOW_FULL_BLOCKS = 20.0;

    // Exact Blender slot coordinates (Z_seat = 0.095m; Single X = 0.0; Double X = +-0.105m)
    public static final float TUBE_HEIGHT_Y = 0.095f;
    public static final float DOUBLE_SLOT_OFFSET_X = 0.105f;

    private static final RenderType DISTANT_RADIANCE_TYPE = LinearRenderTypes.createDistantRadiance(
            "trd_linear_distant_radiance", LampGlareHandler.GLOW_SPRITE);

    public LinearFixtureBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(LinearFixtureBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        BlockState state = be.getBlockState();
        if (!(state.getBlock() instanceof LinearFixtureBlock fixture)) {
            return;
        }
        // Only the MAIN block renders the unified 2-block housing and installed tubes
        if (state.getValue(LinearFixtureBlock.PART) != LinearFixtureBlock.FixturePart.MAIN) {
            return;
        }

        Level level = be.getLevel();
        Direction mountFace = state.getValue(LinearFixtureBlock.MOUNT_FACE);
        Direction extendDir = state.getValue(LinearFixtureBlock.EXTEND_DIR);
        BlockPos mainPos = be.getBlockPos();
        BlockPos extPos = mainPos.relative(extendDir);

        // Combine block/sky lighting across both halves so the 2-block chassis never darkens at chunk/block seams
        int combinedLight = packedLight;
        if (level != null) {
            int lightA = LevelRenderer.getLightColor(level, mainPos);
            int lightB = LevelRenderer.getLightColor(level, extPos);
            int blockL = Math.max(LightTexture.block(lightA), LightTexture.block(lightB));
            int skyL = Math.max(LightTexture.sky(lightA), LightTexture.sky(lightB));
            combinedLight = LightTexture.pack(blockL, skyL);
        }

        Quaternionf basisRot = buildOrientationQuaternion(mountFace, extendDir);
        int slotCount = fixture.getSlotCount();

        poseStack.pushPose();
        poseStack.translate(0.5f, 0.5f, 0.5f);
        poseStack.mulPose(basisRot);
        poseStack.translate(-0.5f, -0.5f, -0.5f);

        // 1. Render fixture chassis housing (normally shaded)
        PartialModel housingModel = (slotCount >= 2) ? ModModels.DOUBLE_TUBE_FIXTURE : ModModels.SINGLE_TUBE_FIXTURE;
        renderModel(housingModel.get(), poseStack, bufferSource, state, combinedLight, packedOverlay);

        // 2. Render each installed tube independently in its exact slot position
        for (int slot = 0; slot < slotCount; slot++) {
            LinearTubeType type = be.getSlotType(slot);
            if (type.isEmpty()) {
                continue;
            }
            float slotX = (slotCount == 1) ? 0.0f : (slot == 0 ? -DOUBLE_SLOT_OFFSET_X : DOUBLE_SLOT_OFFSET_X);
            boolean lit = be.isSlotLit(slot);

            poseStack.pushPose();
            // Tubes are exported centered at (0.5, 0.5, 0.5); shift to exact slot center (0.5 + slotX, 0.095, 0.0)
            poseStack.translate(slotX, TUBE_HEIGHT_Y - 0.5f, -0.5f);

            if (type == LinearTubeType.FLUORESCENT) {
                renderModel(ModModels.FLUORESCENT_TUBE_CAPS.get(), poseStack, bufferSource, state, combinedLight, packedOverlay);
                if (lit) {
                    renderModel(ModModels.FLUORESCENT_TUBE_GLASS_LIT.get(), poseStack, bufferSource, state,
                            LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
                } else {
                    renderModel(ModModels.FLUORESCENT_TUBE_GLASS.get(), poseStack, bufferSource, state, combinedLight, packedOverlay);
                }
            } else if (type == LinearTubeType.LED) {
                renderModel(ModModels.LED_TUBE_CAPS.get(), poseStack, bufferSource, state, combinedLight, packedOverlay);
                if (lit) {
                    renderModel(ModModels.LED_TUBE_DIFFUSER_LIT.get(), poseStack, bufferSource, state,
                            LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
                } else {
                    renderModel(ModModels.LED_TUBE_DIFFUSER.get(), poseStack, bufferSource, state, combinedLight, packedOverlay);
                }
            }

            poseStack.popPose();
        }

        poseStack.popPose();

        // 3. Distant-only soft radiance bar (STRICTLY 0.0 alpha below 5.0 blocks!)
        if (be.hasAnyLitSlot()) {
            renderDistantLinearRadiance(be, mainPos, mountFace, extendDir, slotCount, poseStack, bufferSource);
        }
    }

    private static void renderModel(BakedModel model, PoseStack poseStack, MultiBufferSource bufferSource,
                                    BlockState state, int packedLight, int packedOverlay) {
        if (model == null) {
            return;
        }
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.cutout());
        Minecraft.getInstance().getBlockRenderer().getModelRenderer().renderModel(
                poseStack.last(),
                consumer,
                state,
                model,
                1.0f, 1.0f, 1.0f,
                packedLight,
                packedOverlay
        );
    }

    /**
     * Renders 2 gentle distant-only Gaussian glow sprites spaced along the 2-block glowing bar
     * (at Main center & Extension center) so distant linear fixtures read clearly across large rooms/yards.
     * STRICTLY DISABLED (alpha = 0.0) when camera distance to the fixture segment is <= 5.0 blocks!
     */
    private static void renderDistantLinearRadiance(LinearFixtureBlockEntity be, BlockPos mainPos,
                                                    Direction mountFace, Direction extendDir, int slotCount,
                                                    PoseStack poseStack, MultiBufferSource bufferSource) {
        Vec3 localA = LinearFixtureBlock.transformLocalPoint(0.5, TUBE_HEIGHT_Y, 0.42, mountFace, extendDir);
        Vec3 localB = LinearFixtureBlock.transformLocalPoint(0.5, TUBE_HEIGHT_Y, -0.42, mountFace, extendDir);
        Vec3 worldA = new Vec3(mainPos.getX() + localA.x, mainPos.getY() + localA.y, mainPos.getZ() + localA.z);
        Vec3 worldB = new Vec3(mainPos.getX() + localB.x, mainPos.getY() + localB.y, mainPos.getZ() + localB.z);

        Vec3 camPos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        // Distance from camera to closest point along the 2-block fixture segment
        Vec3 closest = closestPointOnSegment(camPos, worldA, worldB);
        double minDist = camPos.distanceTo(closest);

        // STRICT ZERO CUTOFF below 5.0 blocks — never visible up close!
        if (minDist <= DISTANT_GLOW_START_BLOCKS) {
            return;
        }

        double t = Mth.clamp((minDist - DISTANT_GLOW_START_BLOCKS) / (DISTANT_GLOW_FULL_BLOCKS - DISTANT_GLOW_START_BLOCKS), 0.0, 1.0);
        float distFade = (float) (t * t * (3.0 - 2.0 * t));
        if (distFade <= 0.005f) {
            return;
        }

        // Compute blended tint & intensity across all currently lit tubes in this fixture
        int litLed = 0;
        int litFluo = 0;
        for (int i = 0; i < slotCount; i++) {
            if (!be.isSlotLit(i)) continue;
            if (be.getSlotType(i) == LinearTubeType.LED) litLed++;
            else if (be.getSlotType(i) == LinearTubeType.FLUORESCENT) litFluo++;
        }
        int totalLit = litLed + litFluo;
        if (totalLit <= 0) {
            return;
        }

        float ledRatio = (float) litLed / totalLit;
        int r = Math.round(Mth.lerp(ledRatio, 226.0f, 252.0f));
        int g = Math.round(Mth.lerp(ledRatio, 247.0f, 254.0f));
        int b = 255;

        float peakAlpha = (totalLit >= 2) ? 0.84f : (litLed > 0 ? 0.78f : 0.72f);
        int a = Mth.clamp(Math.round(peakAlpha * distFade * 255.0f), 0, 255);
        if (a <= 2) {
            return;
        }

        float baseRadius = (totalLit >= 2) ? 0.44f : 0.36f;
        float halfSize = baseRadius + 0.013f * (float) Math.min(minDist - DISTANT_GLOW_START_BLOCKS, 65.0);

        Quaternionf camRot = Minecraft.getInstance().getEntityRenderDispatcher().cameraOrientation();
        VertexConsumer consumer = bufferSource.getBuffer(DISTANT_RADIANCE_TYPE);

        emitDistantSprite(poseStack, consumer, camRot, camPos, mainPos, localA, worldA, halfSize, r, g, b, a);
        emitDistantSprite(poseStack, consumer, camRot, camPos, mainPos, localB, worldB, halfSize, r, g, b, a);
    }

    private static void emitDistantSprite(PoseStack poseStack, VertexConsumer consumer, Quaternionf camRot,
                                          Vec3 camPos, BlockPos mainPos, Vec3 localPt, Vec3 worldPt,
                                          float halfSize, int r, int g, int b, int a) {
        Vec3 toCam = camPos.subtract(worldPt);
        double dist = toCam.length();
        if (dist < 0.1) return;
        double invD = 1.0 / dist;

        // Slight bias toward camera (0.14m) so the fixture chassis doesn't split the distant sprite while walls still occlude cleanly
        double bx = localPt.x + toCam.x * invD * 0.14;
        double by = localPt.y + toCam.y * invD * 0.14;
        double bz = localPt.z + toCam.z * invD * 0.14;

        poseStack.pushPose();
        poseStack.translate(bx, by, bz);
        poseStack.mulPose(camRot);

        Matrix4f mat = poseStack.last().pose();
        consumer.addVertex(mat, -halfSize, -halfSize, 0.0f).setUv(0.0f, 1.0f).setColor(r, g, b, a);
        consumer.addVertex(mat,  halfSize, -halfSize, 0.0f).setUv(1.0f, 1.0f).setColor(r, g, b, a);
        consumer.addVertex(mat,  halfSize,  halfSize, 0.0f).setUv(1.0f, 0.0f).setColor(r, g, b, a);
        consumer.addVertex(mat, -halfSize,  halfSize, 0.0f).setUv(0.0f, 0.0f).setColor(r, g, b, a);

        poseStack.popPose();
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
    public AABB getRenderBoundingBox(LinearFixtureBlockEntity be) {
        BlockPos mainPos = be.getBlockPos();
        BlockState state = be.getBlockState();
        if (state.getBlock() instanceof LinearFixtureBlock) {
            BlockPos partner = LinearFixtureBlock.getPartnerPos(mainPos, state);
            return new AABB(mainPos).minmax(new AABB(partner)).inflate(1.5);
        }
        return new AABB(mainPos).inflate(2.0);
    }

    private static final class LinearRenderTypes extends RenderType {
        private LinearRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                                  boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
            super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
        }

        private static RenderType createDistantRadiance(String name, ResourceLocation texture) {
            return RenderType.create(
                    name,
                    DefaultVertexFormat.POSITION_TEX_COLOR,
                    VertexFormat.Mode.QUADS,
                    256,
                    false,
                    true,
                    CompositeState.builder()
                            .setShaderState(new ShaderStateShard(GameRenderer::getPositionTexColorShader))
                            .setTextureState(new TextureStateShard(texture, true, false))
                            .setTransparencyState(LIGHTNING_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_WRITE)
                            .createCompositeState(false)
            );
        }
    }
}
