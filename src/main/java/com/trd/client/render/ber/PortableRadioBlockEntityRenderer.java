package com.trd.client.render.ber;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.trd.block.basic.industrial.radio.PortableRadioBlock;
import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.NotNull;
import org.joml.Quaternionf;

/**
 * Lightweight zero-allocation BlockEntityRenderer that renders and smoothly rotates
 * the Portable Radio's two front 3D rotary knobs (Volume + Recent Station Tuner).
 */
public class PortableRadioBlockEntityRenderer implements BlockEntityRenderer<PortableRadioBlockEntity> {

    public static final ModelResourceLocation MRL_KNOB_VOL =
            ModelResourceLocation.standalone(ResourceLocation.fromNamespaceAndPath("trd", "block/portable_radio_knob_vol"));
    public static final ModelResourceLocation MRL_KNOB_TUNE =
            ModelResourceLocation.standalone(ResourceLocation.fromNamespaceAndPath("trd", "block/portable_radio_knob_tune"));

    // Exact block-local [0..1] knob rotation pivots in unrotated NORTH (-Z front) model space
    private static final float VOL_PIVOT_X = 0.389750f;
    private static final float VOL_PIVOT_Y = 0.187091f;
    private static final float VOL_PIVOT_Z = 0.289000f;

    private static final float TUNE_PIVOT_X = 0.258500f;
    private static final float TUNE_PIVOT_Y = 0.187091f;
    private static final float TUNE_PIVOT_Z = 0.290000f;

    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    private static final float SMOOTH_RATE = 18.0f;

    // Reusable quaternion to guarantee zero per-frame heap allocations
    private final Quaternionf scratchQuat = new Quaternionf();

    public PortableRadioBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(
            @NotNull PortableRadioBlockEntity radio,
            float partialTick,
            @NotNull PoseStack poseStack,
            @NotNull MultiBufferSource bufferSource,
            int packedLight,
            int packedOverlay
    ) {
        BlockState state = radio.getBlockState();
        if (!(state.getBlock() instanceof PortableRadioBlock)) {
            return;
        }

        // Compute target angles:
        // Volume knob: -135 deg (0%) to +135 deg (100%), clockwise when viewed from front (-Z)
        float targetVolDeg = -135.0f + Mth.clamp(radio.getVolume(), 0.0f, 1.0f) * 270.0f;
        // Recent tuner knob: 60 deg detent per station slot (0..5)
        int recentIdx = Math.max(0, radio.getActiveRecentIndex());
        float targetTuneDeg = (recentIdx % 6) * 60.0f;

        long nowNanos = System.nanoTime();
        if (!radio.clientAnglesInitialized) {
            radio.clientVolAngle = targetVolDeg;
            radio.clientTuneAngle = targetTuneDeg;
            radio.clientAnglesInitialized = true;
            radio.clientLastRenderNanos = nowNanos;
        } else {
            float dt = (nowNanos - radio.clientLastRenderNanos) * 1.0e-9f;
            radio.clientLastRenderNanos = nowNanos;
            if (dt > 0.0f) {
                if (dt > 0.1f) dt = 0.1f;
                float alpha = 1.0f - (float) Math.exp(-SMOOTH_RATE * dt);
                radio.clientVolAngle += (targetVolDeg - radio.clientVolAngle) * alpha;
                float tuneDelta = Mth.wrapDegrees(targetTuneDeg - radio.clientTuneAngle);
                radio.clientTuneAngle += tuneDelta * alpha;
            }
        }

        Minecraft mc = Minecraft.getInstance();
        BakedModel volModel = mc.getModelManager().getModel(MRL_KNOB_VOL);
        BakedModel tuneModel = mc.getModelManager().getModel(MRL_KNOB_TUNE);
        BlockRenderDispatcher dispatcher = mc.getBlockRenderer();
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.solid());

        Direction facing = state.getValue(PortableRadioBlock.FACING);
        float facingYDeg = switch (facing) {
            case EAST -> -90.0f;
            case SOUTH -> 180.0f;
            case WEST -> 90.0f;
            default -> 0.0f;
        };

        poseStack.pushPose();
        // Match blockstate horizontal facing rotation around block center (0.5, 0, 0.5)
        if (facingYDeg != 0.0f) {
            poseStack.translate(0.5f, 0.0f, 0.5f);
            scratchQuat.identity().rotateY(facingYDeg * DEG_TO_RAD);
            poseStack.mulPose(scratchQuat);
            poseStack.translate(-0.5f, 0.0f, -0.5f);
        }

        // 1. Viewer-left Volume knob (rotates clockwise around +Z as volume increases)
        poseStack.pushPose();
        poseStack.translate(VOL_PIVOT_X, VOL_PIVOT_Y, VOL_PIVOT_Z);
        scratchQuat.identity().rotateZ(radio.clientVolAngle * DEG_TO_RAD);
        poseStack.mulPose(scratchQuat);
        poseStack.translate(-VOL_PIVOT_X, -VOL_PIVOT_Y, -VOL_PIVOT_Z);
        dispatcher.getModelRenderer().renderModel(
                poseStack.last(), consumer, state, volModel,
                1.0f, 1.0f, 1.0f, packedLight, packedOverlay
        );
        poseStack.popPose();

        // 2. Viewer-right Recent Station Tuner knob (steps 60 deg per station)
        poseStack.pushPose();
        poseStack.translate(TUNE_PIVOT_X, TUNE_PIVOT_Y, TUNE_PIVOT_Z);
        scratchQuat.identity().rotateZ(radio.clientTuneAngle * DEG_TO_RAD);
        poseStack.mulPose(scratchQuat);
        poseStack.translate(-TUNE_PIVOT_X, -TUNE_PIVOT_Y, -TUNE_PIVOT_Z);
        dispatcher.getModelRenderer().renderModel(
                poseStack.last(), consumer, state, tuneModel,
                1.0f, 1.0f, 1.0f, packedLight, packedOverlay
        );
        poseStack.popPose();

        poseStack.popPose();
    }
}
