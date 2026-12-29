package com.trd.client.gltf.item.compressor;

import com.hex.hexrender.core.ModelRegistry;
import com.hex.hexrender.loader.GltfModelAsset;
import com.hex.hexrender.render.ModelSkinningRenderer;
import com.hex.hexrender.skeleton.RigHierarchy;
import com.hex.hexrender.skeleton.SkeletonPose;
import com.mojang.blaze3d.vertex.PoseStack;
import com.trd.client.gltf.blockentity.compressor.CompressorRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/**
 * Предметный BEWLR-рендерер компрессора на glTF (инвентарь, рука, дроп).
 */
public class CompressorItemRenderer extends BlockEntityWithoutLevelRenderer {

    private Matrix4f[] palette = new Matrix4f[24];
    @Nullable
    private SkeletonPose.NodeTransformState poseState;
    @Nullable
    private GltfModelAsset cachedAsset;
    private int cachedGen = -1;

    public CompressorItemRenderer() {
        super(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels());
        initPalette(palette);
    }

    private static void initPalette(Matrix4f[] arr) {
        for (int i = 0; i < arr.length; i++) {
            arr[i] = new Matrix4f();
        }
    }

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext displayContext, PoseStack poseStack,
                             MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        GltfModelAsset asset = ModelRegistry.obtain(CompressorRenderer.COMPRESSOR_MODEL);
        if (asset == null) return;

        RigHierarchy skeleton = asset.skeleton();
        int gen = ModelRegistry.generation();
        if (asset != cachedAsset || gen != cachedGen) {
            cachedAsset = asset;
            cachedGen = gen;
            if (palette.length < skeleton.jointCount()) {
                palette = new Matrix4f[skeleton.jointCount()];
                initPalette(palette);
            }
            if (poseState == null || poseState.translations.length < skeleton.nodeCount()) {
                poseState = new SkeletonPose.NodeTransformState(skeleton.nodeCount());
            }
        }

        poseState.reset(skeleton);
        SkeletonPose.computeJointPalette(skeleton, poseState, palette);

        poseStack.pushPose();
        // Центрируем модель (в нативном glTF X∈[0..5], Y∈[0..2], Z∈[-6..0]) в точку (0.5, 0.5, 0.5)
        poseStack.translate(0.5f - 2.5f, 0.5f - 1.0f, 0.5f + 3.0f);
        ModelSkinningRenderer.renderModel(asset, palette, poseStack, bufferSource, packedLight, packedOverlay, 0xFFFFFFFF, null);
        poseStack.popPose();
    }
}
