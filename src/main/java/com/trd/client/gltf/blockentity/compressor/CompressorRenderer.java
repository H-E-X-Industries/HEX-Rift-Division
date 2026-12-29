package com.trd.client.gltf.blockentity.compressor;

import com.hex.hexrender.core.ModelRegistry;
import com.hex.hexrender.gpu.GpuSkinningDispatcher;
import com.hex.hexrender.loader.GltfModelAsset;
import com.hex.hexrender.motion.SkeletalAnimation;
import com.hex.hexrender.skeleton.RigHierarchy;
import com.hex.hexrender.skeleton.SkeletonPose;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.trd.main.MainRegistry;
import com.trd.multiblock.industrial.compressor.CompressorBlockEntity;
import com.trd.multiblock.system.MultiblockStructureHelper;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/**
 * GLTF-рендерер мультиблока компрессора через HEX-Render (GPU Skinning).
 * Проигрывает одновременно:
 * - " piston animation" (цикл 2.0 сек) в лупе во время компрессии;
 * - "electromotor_propeller" (цикл 0.4 сек) во время работы с плавным затуханием оборотов после остановки.
 */
public class CompressorRenderer implements BlockEntityRenderer<CompressorBlockEntity> {

    public static final ResourceLocation COMPRESSOR_MODEL =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "models/block/compressor.gltf");

    private Matrix4f[] palette = new Matrix4f[24];
    @Nullable
    private SkeletonPose.NodeTransformState poseState;
    @Nullable
    private GltfModelAsset cachedAsset;
    private int cachedGen = -1;
    @Nullable
    private SkeletalAnimation pistonClip;
    @Nullable
    private SkeletalAnimation propellerClip;

    public CompressorRenderer(BlockEntityRendererProvider.Context context) {
        initPalette(palette);
    }

    private static void initPalette(Matrix4f[] arr) {
        for (int i = 0; i < arr.length; i++) {
            arr[i] = new Matrix4f();
        }
    }

    @Override
    public AABB getRenderBoundingBox(CompressorBlockEntity be) {
        BlockPos p = be.getBlockPos();
        return new AABB(
                p.getX() - 6.0, p.getY(), p.getZ() - 6.0,
                p.getX() + 7.0, p.getY() + 3.0, p.getZ() + 7.0
        );
    }

    @Override
    public boolean shouldRenderOffScreen(CompressorBlockEntity be) {
        return true;
    }

    @Override
    public int getViewDistance() {
        return 96;
    }

    @Override
    public void render(CompressorBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        GltfModelAsset asset = ModelRegistry.obtain(COMPRESSOR_MODEL);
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
            // В compressor.gltf клип поршней экспортирован с ведущим пробелом: " piston animation"
            pistonClip = asset.animation(" piston animation");
            if (pistonClip == null) {
                pistonClip = asset.animation("piston animation");
            }
            propellerClip = asset.animation("electromotor_propeller");
        }

        poseState.reset(skeleton);

        // 1. Луп анимации поршней и манометров (ровно 2.0 сек за цикл) во время компрессии
        if (pistonClip != null && be.isCompressing()) {
            float pistonSec = pistonClip.loopTime(be.getClientPistonTicks(partialTick) / 20.0f);
            pistonClip.apply(pistonSec, poseState);
        }

        // 2. Вращение пропеллера электромотора (с плавным выбегом/затуханием после окончания компрессии)
        if (propellerClip != null) {
            float propSec = be.getPropellerTimeSec(partialTick);
            if (be.isActivelyWorking() || be.getPropellerSpeed() > 0.0f || propSec > 0.0f) {
                propellerClip.apply(propellerClip.loopTime(propSec), poseState);
            }
        }

        SkeletonPose.computeJointPalette(skeleton, poseState, palette);

        Level level = be.getLevel();
        Direction facing = be.getFacing();
        int light = packedLight;
        if (level != null) {
            BlockPos centerPos = be.getBlockPos().offset(
                    MultiblockStructureHelper.rotate(new BlockPos(-2, 2, 0), facing)
            );
            light = Math.max(packedLight, LevelRenderer.getLightColor(level, centerPos));
        }

        // Выравнивание модели относительно контроллера @ (0, 0, 0):
        // В нативном glTF порты %, $, $ находятся на грани X=5.0 при Z=-3.5, -2.5, -1.5.
        // Поворот на +90° и сдвиг (0.5, 0, 3.5) вокруг центра контроллера (0.5, 0, 0.5)
        // совмещает все три порта и корпус электромотора с сеткой мультиблока для всех 4 направлений.
        float facingRotDeg = 180.0f - facing.toYRot();
        poseStack.pushPose();
        poseStack.translate(0.5f, 0.0f, 0.5f);
        poseStack.mulPose(Axis.YP.rotationDegrees(facingRotDeg));
        poseStack.translate(0.5f, 0.0f, 3.5f);
        poseStack.mulPose(Axis.YP.rotationDegrees(90.0f));
        GpuSkinningDispatcher.renderModel(asset, palette, poseStack, bufferSource, light, packedOverlay, 0xFFFFFFFF, null, true);
        poseStack.popPose();
    }
}
