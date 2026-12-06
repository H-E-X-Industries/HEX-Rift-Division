package com.trd.client.render.model;

import com.mojang.math.Transformation;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.block.basic.industrial.lighting.LinearTubeType;
import com.trd.block.entity.industrial.lighting.LinearFixtureBlockEntity;
import com.trd.client.render.ber.LinearFixtureBlockEntityRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.ChunkRenderTypeSet;
import net.neoforged.neoforge.client.model.IDynamicBakedModel;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import net.neoforged.neoforge.client.model.QuadTransformers;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Chunk-baked dynamic model for 2-block Linear T8 Fixtures (Single & Double).
 * Pre-bakes all 24 valid (MOUNT_FACE, EXTEND_DIR) orientations for the fixture chassis and
 * every per-slot tube visual state (Fluorescent/LED x Unlit/Fullbright Lit/Broken) once during
 * resource baking, eliminating per-frame BER geometry submission for static T8 fixtures and tubes.
 */
public final class LinearFixtureBakedModel implements IDynamicBakedModel {

    private static final int VARIANT_FLUO_UNLIT  = 0;
    private static final int VARIANT_FLUO_LIT    = 1;
    private static final int VARIANT_FLUO_BROKEN = 2;
    private static final int VARIANT_LED_UNLIT   = 3;
    private static final int VARIANT_LED_LIT     = 4;
    private static final int VARIANT_LED_BROKEN  = 5;
    private static final int VARIANT_COUNT       = 6;

    private static final ChunkRenderTypeSet CUTOUT_ONLY = ChunkRenderTypeSet.of(RenderType.cutout());

    private final BakedModel housingBase;
    private final int slotCount;

    // Pre-transformed immutable quad lists indexed by [mountFace][extendDir] and [mountFace][extendDir][slot][variant]
    private final List<BakedQuad>[][] housingQuads;
    private final List<BakedQuad>[][][][] slotQuads;

    @SuppressWarnings("unchecked")
    public LinearFixtureBakedModel(
            int slotCount,
            BakedModel housingBase,
            @Nullable BakedModel fluoCaps,
            @Nullable BakedModel fluoGlassUnlit,
            @Nullable BakedModel fluoGlassLit,
            @Nullable BakedModel fluoGlassBroken,
            @Nullable BakedModel ledCaps,
            @Nullable BakedModel ledDiffuserUnlit,
            @Nullable BakedModel ledDiffuserLit,
            @Nullable BakedModel ledDiffuserBroken
    ) {
        this.slotCount = slotCount;
        this.housingBase = housingBase;
        this.housingQuads = new List[6][6];
        this.slotQuads = new List[6][6][slotCount][VARIANT_COUNT];

        RandomSource bakeRand = RandomSource.create(42L);
        List<BakedQuad> rawHousing     = collectAllQuads(housingBase, bakeRand);
        List<BakedQuad> rawFluoCaps    = collectAllQuads(fluoCaps, bakeRand);
        List<BakedQuad> rawFluoUnlit   = collectAllQuads(fluoGlassUnlit, bakeRand);
        List<BakedQuad> rawFluoLit     = collectAllQuads(fluoGlassLit, bakeRand);
        List<BakedQuad> rawFluoBroken  = collectAllQuads(fluoGlassBroken, bakeRand);
        List<BakedQuad> rawLedCaps     = collectAllQuads(ledCaps, bakeRand);
        List<BakedQuad> rawLedUnlit    = collectAllQuads(ledDiffuserUnlit, bakeRand);
        List<BakedQuad> rawLedLit      = collectAllQuads(ledDiffuserLit, bakeRand);
        List<BakedQuad> rawLedBroken   = collectAllQuads(ledDiffuserBroken, bakeRand);

        float tubeShiftY = LinearFixtureBlockEntityRenderer.TUBE_HEIGHT_Y - 0.5f;

        for (Direction mount : Direction.values()) {
            for (Direction ext : Direction.values()) {
                if (mount.getAxis() == ext.getAxis()) {
                    continue;
                }
                int m = mount.ordinal();
                int e = ext.ordinal();

                Quaternionf basisRot = LinearFixtureBlockEntityRenderer.buildOrientationQuaternion(mount, ext);
                Matrix4f housingMat = new Matrix4f()
                        .translate(0.5f, 0.5f, 0.5f)
                        .rotate(basisRot)
                        .translate(-0.5f, -0.5f, -0.5f);

                housingQuads[m][e] = transformQuads(rawHousing, housingMat, basisRot, false);

                for (int slot = 0; slot < slotCount; slot++) {
                    float slotX = (slotCount == 1)
                            ? 0.0f
                            : (slot == 0
                            ? -LinearFixtureBlockEntityRenderer.DOUBLE_SLOT_OFFSET_X
                            : LinearFixtureBlockEntityRenderer.DOUBLE_SLOT_OFFSET_X);

                    Matrix4f tubeMat = new Matrix4f(housingMat)
                            .translate(slotX, tubeShiftY, -0.5f);

                    List<BakedQuad> tFluoCaps   = transformQuads(rawFluoCaps, tubeMat, basisRot, false);
                    List<BakedQuad> tFluoUnlit  = transformQuads(rawFluoUnlit, tubeMat, basisRot, false);
                    List<BakedQuad> tFluoLit    = transformQuads(rawFluoLit, tubeMat, basisRot, true);
                    List<BakedQuad> tFluoBroken = transformQuads(rawFluoBroken, tubeMat, basisRot, false);

                    List<BakedQuad> tLedCaps    = transformQuads(rawLedCaps, tubeMat, basisRot, false);
                    List<BakedQuad> tLedUnlit   = transformQuads(rawLedUnlit, tubeMat, basisRot, false);
                    List<BakedQuad> tLedLit     = transformQuads(rawLedLit, tubeMat, basisRot, true);
                    List<BakedQuad> tLedBroken  = transformQuads(rawLedBroken, tubeMat, basisRot, false);

                    slotQuads[m][e][slot][VARIANT_FLUO_UNLIT]  = concatImmutable(tFluoCaps, tFluoUnlit);
                    slotQuads[m][e][slot][VARIANT_FLUO_LIT]    = concatImmutable(tFluoCaps, tFluoLit);
                    slotQuads[m][e][slot][VARIANT_FLUO_BROKEN] = concatImmutable(tFluoCaps, tFluoBroken);
                    slotQuads[m][e][slot][VARIANT_LED_UNLIT]   = concatImmutable(tLedCaps, tLedUnlit);
                    slotQuads[m][e][slot][VARIANT_LED_LIT]     = concatImmutable(tLedCaps, tLedLit);
                    slotQuads[m][e][slot][VARIANT_LED_BROKEN]  = concatImmutable(tLedCaps, tLedBroken);
                }
            }
        }
    }

    private static List<BakedQuad> collectAllQuads(@Nullable BakedModel model, RandomSource rand) {
        if (model == null) {
            return Collections.emptyList();
        }
        List<BakedQuad> out = new ArrayList<>();
        out.addAll(model.getQuads(null, null, rand, ModelData.EMPTY, null));
        for (Direction dir : Direction.values()) {
            out.addAll(model.getQuads(null, dir, rand, ModelData.EMPTY, null));
        }
        return out;
    }

    private static List<BakedQuad> transformQuads(List<BakedQuad> source, Matrix4f mat, Quaternionf rot, boolean fullbrightUnshaded) {
        if (source.isEmpty()) {
            return Collections.emptyList();
        }
        IQuadTransformer transformer = QuadTransformers.applying(new Transformation(mat));
        if (fullbrightUnshaded) {
            transformer = transformer.andThen(QuadTransformers.settingMaxEmissivity());
        }

        List<BakedQuad> transformed = transformer.process(source);
        List<BakedQuad> result = new ArrayList<>(transformed.size());
        Vector3f dirVec = new Vector3f();
        for (BakedQuad quad : transformed) {
            Direction origDir = quad.getDirection();
            dirVec.set(origDir.getStepX(), origDir.getStepY(), origDir.getStepZ());
            rot.transform(dirVec);
            Direction rotatedDir = Direction.getNearest(dirVec.x, dirVec.y, dirVec.z);
            boolean shade = !fullbrightUnshaded && quad.isShade();
            result.add(new BakedQuad(
                    quad.getVertices(),
                    quad.getTintIndex(),
                    rotatedDir,
                    quad.getSprite(),
                    shade,
                    false
            ));
        }
        return List.copyOf(result);
    }

    private static List<BakedQuad> concatImmutable(List<BakedQuad> a, List<BakedQuad> b) {
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        List<BakedQuad> combined = new ArrayList<>(a.size() + b.size());
        combined.addAll(a);
        combined.addAll(b);
        return List.copyOf(combined);
    }

    private static int decodeVariant(int nibble) {
        int typeId = nibble & 0x3;
        boolean lit = (nibble & 0x4) != 0;
        boolean broken = (nibble & 0x8) != 0;
        if (typeId == LinearTubeType.FLUORESCENT.getId()) {
            if (broken) return VARIANT_FLUO_BROKEN;
            return lit ? VARIANT_FLUO_LIT : VARIANT_FLUO_UNLIT;
        }
        if (typeId == LinearTubeType.LED.getId()) {
            if (broken) return VARIANT_LED_BROKEN;
            return lit ? VARIANT_LED_LIT : VARIANT_LED_UNLIT;
        }
        return -1;
    }

    @Override
    public @NotNull ModelData getModelData(@NotNull BlockAndTintGetter level, @NotNull BlockPos pos,
                                           @NotNull BlockState state, @NotNull ModelData modelData) {
        if (modelData.has(LinearFixtureBlockEntity.PACKED_SLOTS_PROPERTY)) {
            return modelData;
        }
        if (state.getBlock() instanceof LinearFixtureBlock
                && state.getValue(LinearFixtureBlock.PART) == LinearFixtureBlock.FixturePart.MAIN) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof LinearFixtureBlockEntity linearBE) {
                return linearBE.getModelData();
            }
        }
        return modelData;
    }

    @Override
    public @NotNull List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side,
                                             @NotNull RandomSource rand, @NotNull ModelData extraData,
                                             @Nullable RenderType renderType) {
        if (side != null || state == null || !(state.getBlock() instanceof LinearFixtureBlock)) {
            return Collections.emptyList();
        }
        if (state.getValue(LinearFixtureBlock.PART) != LinearFixtureBlock.FixturePart.MAIN) {
            return Collections.emptyList();
        }
        if (renderType != null && renderType != RenderType.cutout()) {
            return Collections.emptyList();
        }

        int m = state.getValue(LinearFixtureBlock.MOUNT_FACE).ordinal();
        int e = state.getValue(LinearFixtureBlock.EXTEND_DIR).ordinal();
        List<BakedQuad> chassis = housingQuads[m][e];
        if (chassis == null) {
            return Collections.emptyList();
        }

        Integer packedObj = extraData.get(LinearFixtureBlockEntity.PACKED_SLOTS_PROPERTY);
        int packed = (packedObj != null) ? packedObj : 0;
        if (packed == 0) {
            return chassis;
        }

        int v0 = decodeVariant(packed & 0xF);
        int v1 = (slotCount >= 2) ? decodeVariant((packed >>> 4) & 0xF) : -1;

        List<BakedQuad> q0 = (v0 >= 0) ? slotQuads[m][e][0][v0] : Collections.emptyList();
        List<BakedQuad> q1 = (v1 >= 0) ? slotQuads[m][e][1][v1] : Collections.emptyList();

        if (q0.isEmpty() && q1.isEmpty()) {
            return chassis;
        }

        List<BakedQuad> out = new ArrayList<>(chassis.size() + q0.size() + q1.size());
        out.addAll(chassis);
        if (!q0.isEmpty()) {
            out.addAll(q0);
        }
        if (!q1.isEmpty()) {
            out.addAll(q1);
        }
        return out;
    }

    @Override
    public @NotNull ChunkRenderTypeSet getRenderTypes(@NotNull BlockState state, @NotNull RandomSource rand, @NotNull ModelData data) {
        return CUTOUT_ONLY;
    }

    @Override
    public boolean useAmbientOcclusion() {
        return false;
    }

    @Override
    public boolean isGui3d() {
        return housingBase.isGui3d();
    }

    @Override
    public boolean usesBlockLight() {
        return housingBase.usesBlockLight();
    }

    @Override
    public boolean isCustomRenderer() {
        return false;
    }

    @Override
    public @NotNull TextureAtlasSprite getParticleIcon() {
        return housingBase.getParticleIcon();
    }

    @Override
    public @NotNull ItemOverrides getOverrides() {
        return ItemOverrides.EMPTY;
    }
}
