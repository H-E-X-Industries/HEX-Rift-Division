package com.trd.block.entity.industrial.lighting;

import com.trd.api.industiral.redstone.IPaintableConduit;
import com.trd.block.basic.industrial.energy.PaintableWireBlock;
import com.trd.block.basic.industrial.energy.WireBlock;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.EmptySocketBlock;
import com.trd.block.basic.industrial.lighting.LampLightBlock;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.main.MainRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BeaconBeamBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChainBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.common.Tags;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Shared deterministic geometric-optics utility used by Floodlights, E27 Sockets, and Linear T8 Fixtures
 * so every industrial light source in {@code trd} obeys identical optical physics:
 * <ol>
 *   <li><b>Priority 1 — Hard Absorbers ({@code Blocks.TINTED_GLASS}):</b> 0% transmit, 0% reflect, STOP IMMEDIATELY.</li>
 *   <li><b>Priority 2 — Solid Opaque Blocks ({@code PACKED_ICE}, {@code BLUE_ICE}, metals, stone, etc.):</b>
 *       0% transmit, diagonal corner-seal check, STOP forward ray + Law of Reflection ({@code r = d - 2(d·n)n}) if {@code R >= 0.45}.</li>
 *   <li><b>Priority 3 — True Transparent/Translucent Media:</b> Snell's Law refraction + Beer-Lambert attenuation in
 *       {@code WATER} / clear {@code ICE} only; forward transmission through clear/stained glass, panes, bars, fences, cables, lamps.</li>
 * </ol>
 */
public final class LampOpticsHelper {

    // Data-driven reflective block tags (NeoForge 1.21.1 singular data/trd/tags/block/*.json)
    public static final TagKey<Block> MIRRORS =
            TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "mirrors"));
    public static final TagKey<Block> SEMI_REFLECTIVE =
            TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "semi_reflective"));

    public static final float MIRROR_REFLECTIVITY = 0.92f;
    public static final float SEMI_REFLECTIVE_REFLECTIVITY = 0.65f;
    public static final float MIN_SPECULAR_REFLECTIVITY = 0.45f;
    public static final float REFRACTIVE_INDEX_AIR = 1.00f;
    public static final float REFRACTIVE_INDEX_WATER = 1.33f;
    public static final float REFRACTIVE_INDEX_ICE = 1.31f;
    public static final double WATER_ABSORPTION_COEFF = 0.085;
    public static final double ICE_ABSORPTION_COEFF = 0.140;

    // E27 & T8 indoor optical solver constants
    public static final int E27_RAY_COUNT = 24;
    public static final int T8_RAYS_PER_HALF = 16;
    private static final float INDOOR_SAMPLE_STEP = 2.0f;
    private static final float INDOOR_MIN_REFLECTED_ENERGY = 0.25f;
    private static final double CORNER_TIE_EPS = 1.0e-4;
    private static final double GOLDEN_ANGLE = Math.PI * (3.0 - Math.sqrt(5.0));

    // Precomputed unit ray direction tables indexed by Direction.ordinal() -> flat [x0,y0,z0, x1,y1,z1, ...] (0 runtime trig)
    private static final float[][] E27_RAY_TABLES = new float[6][E27_RAY_COUNT * 3];
    private static final float[][] T8_HEMI_TABLES = new float[6][T8_RAYS_PER_HALF * 3];

    static {
        for (Direction dir : Direction.values()) {
            // Build deterministic orthonormal frame (right, up, forward = dir)
            float fx = dir.getStepX(), fy = dir.getStepY(), fz = dir.getStepZ();
            float rx, ry, rz;
            if (Math.abs(fy) < 0.9f) {
                // cross(worldUp(0,1,0), fwd) -> (fz, 0, -fx)
                rx = fz; ry = 0.0f; rz = -fx;
            } else {
                rx = 1.0f; ry = 0.0f; rz = 0.0f;
            }
            float rLen = Mth.sqrt(rx * rx + ry * ry + rz * rz);
            rx /= rLen; ry /= rLen; rz /= rLen;
            // up = cross(fwd, right)
            float ux = fy * rz - fz * ry;
            float uy = fz * rx - fx * rz;
            float uz = fx * ry - fy * rx;

            // 1. E27 24-ray Fibonacci wide-dome: cosTheta from +1.0 down to -0.16 (~100° open dome, shadowed behind base)
            float[] e27 = E27_RAY_TABLES[dir.ordinal()];
            e27[0] = fx; e27[1] = fy; e27[2] = fz;
            for (int i = 1; i < E27_RAY_COUNT; i++) {
                double u = (i - 0.5) / (E27_RAY_COUNT - 1.0);
                double cosT = 1.0 - u * 1.16; // +0.975 -> -0.160 (full hemisphere + gentle ~9° wrap past ceramic rim)
                double sinT = Math.sqrt(Math.max(0.0, 1.0 - cosT * cosT));
                double phi = i * GOLDEN_ANGLE;
                double lx = sinT * Math.cos(phi);
                double ly = sinT * Math.sin(phi);
                double lz = cosT;
                float dx = (float) (rx * lx + ux * ly + fx * lz);
                float dy = (float) (ry * lx + uy * ly + fy * lz);
                float dz = (float) (rz * lx + uz * ly + fz * lz);
                float inv = 1.0f / Mth.sqrt(dx * dx + dy * dy + dz * dz);
                e27[i * 3] = dx * inv;
                e27[i * 3 + 1] = dy * inv;
                e27[i * 3 + 2] = dz * inv;
            }

            // 2. T8 16-ray per half Fibonacci strict open hemisphere: cosTheta strictly in [+0.06 .. +1.00]
            //    (0°..86.5° away from opaque metal reflector housing -> zero rays aimed into/behind wall or ceiling!)
            float[] t8 = T8_HEMI_TABLES[dir.ordinal()];
            t8[0] = fx; t8[1] = fy; t8[2] = fz;
            for (int i = 1; i < T8_RAYS_PER_HALF; i++) {
                double u = (i - 0.5) / (T8_RAYS_PER_HALF - 1.0);
                double cosT = 0.96 - u * 0.90; // +0.93 -> +0.06 strictly in open hemisphere
                double sinT = Math.sqrt(Math.max(0.0, 1.0 - cosT * cosT));
                double phi = i * GOLDEN_ANGLE;
                double lx = sinT * Math.cos(phi);
                double ly = sinT * Math.sin(phi);
                double lz = cosT;
                float dx = (float) (rx * lx + ux * ly + fx * lz);
                float dy = (float) (ry * lx + uy * ly + fy * lz);
                float dz = (float) (rz * lx + uz * ly + fz * lz);
                float inv = 1.0f / Mth.sqrt(dx * dx + dy * dy + dz * dz);
                t8[i * 3] = dx * inv;
                t8[i * 3 + 1] = dy * inv;
                t8[i * 3 + 2] = dz * inv;
            }
        }
    }

    private LampOpticsHelper() {
    }

    /**
     * Strict deterministic optical material classification shared across Floodlight, E27, and T8 lamps.
     */
    public enum OpticalClass {
        /** Open air, light blocks, or empty-shape foliage — unobstructed passage. */
        OPEN_AIR,
        /** Priority 1: Hard light-absorbing blockers (minecraft:tinted_glass) — 0% transmit, 0% reflect, STOP IMMEDIATELY. */
        HARD_BLOCKER,
        /** Priority 2: Solid opaque blocks (packed_ice, blue_ice, metals, stone, etc.) — 0% transmit, STOP + specular bounce if R >= 0.45. */
        SOLID_OPAQUE,
        /** Priority 3A: Refractive water (n = 1.33) — Snell refraction + Beer-Lambert absorption. */
        REFRACTIVE_WATER,
        /** Priority 3A: Clear refractive ice (Blocks.ICE / FROSTED_ICE only, n = 1.31) — NEVER packed_ice or blue_ice. */
        REFRACTIVE_CLEAR_ICE,
        /** Priority 3B: Clear transparent / perforated blocks (clear/stained glass, panes, bars, fences, cables, lamps). */
        TRANSPARENT
    }

    /**
     * Pre-allocated per-BlockEntity scratch holder for zero-allocation ray tracing.
     */
    public static final class RayScratch {
        public final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        public final BlockPos.MutableBlockPos cornerCheck = new BlockPos.MutableBlockPos();
        public final BlockPos.MutableBlockPos placePos = new BlockPos.MutableBlockPos();
    }

    // ==================== SHARED OPTICAL MATERIAL CLASSIFIER (PRIORITY 1 -> 2 -> 3) ====================

    /**
     * Resolves the effective optical {@link BlockState} for camouflaged conduits ({@link PaintableWireBlock}):
     * returns the painted camouflage {@link BlockState} from {@link IPaintableConduit#getMimicState()} when present
     * so solid facades block light, {@code tinted_glass} absorbs, clear {@code glass} transmits, and polished
     * metals / {@code packed_ice} / {@code blue_ice} reflect via the law of reflection.
     */
    public static BlockState resolveOpticalState(Level level, BlockPos pos, BlockState state) {
        if (state.getBlock() instanceof PaintableWireBlock) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof IPaintableConduit conduit) {
                BlockState mimic = conduit.getMimicState();
                if (mimic != null && !mimic.isAir() && !(mimic.getBlock() instanceof PaintableWireBlock)) {
                    return mimic;
                }
            }
        }
        return state;
    }

    public static OpticalClass classifyOpticalBlock(Level level, BlockPos pos, BlockState rawState) {
        BlockState state = resolveOpticalState(level, pos, rawState);
        Block block = state.getBlock();

        // Air & light blocks pass completely unobstructed — preserve water optics on waterlogged light nodes
        // so underwater rays never trigger false Water -> Air Snell exit / TIR oscillation on their own light blocks!
        if (state.isAir() || state.is(Blocks.LIGHT) || block instanceof LampLightBlock) {
            FluidState lightFluid = state.getFluidState();
            if (lightFluid.is(Fluids.WATER) || lightFluid.is(Fluids.FLOWING_WATER)) {
                return OpticalClass.REFRACTIVE_WATER;
            }
            return OpticalClass.OPEN_AIR;
        }

        // PRIORITY 1: Hard Light-Absorbing Blockers (checked BEFORE ANY glass/transparency/canOcclude check!)
        if (state.is(Blocks.TINTED_GLASS)) {
            return OpticalClass.HARD_BLOCKER;
        }

        // PRIORITY 1B: Colored Stained Glass Blocks & Thin Stained Glass Panes (checked BEFORE SOLID_OPAQUE and thin-obstacle bypass!)
        if (block instanceof StainedGlassBlock
                || block instanceof StainedGlassPaneBlock
                || getGlassTintArgb(level, pos, pos, state) != null) {
            return OpticalClass.TRANSPARENT;
        }

        // PRIORITY 2: Solid Opaque Blocks (mirrors, semi-reflective metals, packed/blue ice, and unpainted solid PaintableWireBlock!)
        if (state.is(MIRRORS)
                || state.is(SEMI_REFLECTIVE)
                || state.is(Blocks.PACKED_ICE)
                || state.is(Blocks.BLUE_ICE)
                || block instanceof PaintableWireBlock
                || state.isSolidRender(level, pos)
                || state.getLightBlock(level, pos) >= 15) {
            return OpticalClass.SOLID_OPAQUE;
        }

        // PRIORITY 3A: True Refractive Transparent Media (Water & Clear Ice ONLY — NEVER packed_ice or blue_ice!)
        FluidState fs = state.getFluidState();
        if (fs.is(Fluids.WATER) || fs.is(Fluids.FLOWING_WATER)) {
            return OpticalClass.REFRACTIVE_WATER;
        }
        if (state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE)) {
            return OpticalClass.REFRACTIVE_CLEAR_ICE;
        }

        // PRIORITY 3B: Clear Transparent / Perforated Blocks
        if (getTransparentTransmittance(state) > 0.0f) {
            return OpticalClass.TRANSPARENT;
        }

        // Non-solid decorative foliage / empty-shape blocks (short grass, flowers, torches) pass cleanly
        if (state.getShape(level, pos).isEmpty()) {
            return OpticalClass.OPEN_AIR;
        }

        // Remaining partial-shape solid blocks (slabs, stairs, walls, closed doors, trapdoors) block where solid
        return OpticalClass.SOLID_OPAQUE;
    }

    public static float getTransparentTransmittance(BlockState state) {
        Block block = state.getBlock();

        if (state.is(Blocks.TINTED_GLASS) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.BLUE_ICE)
                || block instanceof PaintableWireBlock) {
            return 0.0f;
        }

        if (state.is(Blocks.GLASS) || state.is(Blocks.GLASS_PANE)
                || state.is(Tags.Blocks.GLASS_BLOCKS_COLORLESS)
                || state.is(Tags.Blocks.GLASS_PANES_COLORLESS)
                || block instanceof ElectricLampBlock
                || block instanceof EmptySocketBlock
                || block instanceof LinearFixtureBlock) {
            return 0.90f;
        }

        if (block instanceof WireBlock
                || block instanceof IronBarsBlock
                || block instanceof ChainBlock
                || block instanceof FenceBlock) {
            return 0.80f;
        }

        if (block instanceof StainedGlassBlock
                || block instanceof StainedGlassPaneBlock
                || block instanceof LeavesBlock
                || state.is(Tags.Blocks.GLASS_BLOCKS)
                || state.is(Tags.Blocks.GLASS_PANES)) {
            return 0.75f;
        }

        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(block);
        if (id != null) {
            String path = id.getPath();
            if (path.contains("grate") || path.contains("fence") || path.contains("wire") || path.contains("cable")) {
                return 0.80f;
            }
            if (path.contains("glass") && !path.contains("tinted")) {
                return 0.88f;
            }
        }

        if (block instanceof TransparentBlock) {
            return 0.75f;
        }

        return 0.0f;
    }

    /**
     * Universal stained-glass &amp; stained-glass-pane color extractor (vanilla + modded + camouflaged {@code paintable_wire}):
     * queries NeoForge's {@link BlockState#getBeaconColorMultiplier} with a {@link BeaconBeamBlock} fallback.
     * Returns {@code null} for {@code tinted_glass} (hard blocker), clear {@code glass}/{@code glass_pane}, and non-glass blocks.
     */
    @Nullable
    public static Integer getGlassTintArgb(Level level, BlockPos pos, BlockPos originPos, BlockState resolvedState) {
        if (resolvedState.is(Blocks.TINTED_GLASS)) {
            return null;
        }
        Integer argb = resolvedState.getBeaconColorMultiplier(level, pos, originPos);
        if (argb != null) {
            return argb;
        }
        if (resolvedState.getBlock() instanceof BeaconBeamBlock beaconBlock) {
            return beaconBlock.getColor().getTextureDiffuseColor();
        }
        return null;
    }

    /**
     * Returns {@code true} if the resolved optical glass state is a thin glass pane (e.g. {@link StainedGlassPaneBlock})
     * rather than a full-cube stained glass block.
     */
    public static boolean isThinGlassPane(Level level, BlockPos pos, BlockState resolvedState) {
        Block block = resolvedState.getBlock();
        if (block instanceof StainedGlassPaneBlock
                || block instanceof IronBarsBlock
                || resolvedState.is(Tags.Blocks.GLASS_PANES)) {
            return true;
        }
        return !resolvedState.isCollisionShapeFullBlock(level, pos);
    }

    /**
     * Computes vibrant optical RGB tinting and dark-ND attenuation when a floodlight beam passes through a
     * stained glass block or thin stained glass pane, writing {@code [r, g, b]} into {@code outRgb}
     * (pre-allocated {@code float[3]} -&gt; zero heap allocations) and returning the extra ND attenuation
     * factor ({@code 0.45f} for dark neutral glass such as {@code black_stained_glass}, else {@code 1.0f}).
     *
     * <ul>
     *   <li>First colored glass replaces initial warm-white with the lifted glass tint.</li>
     *   <li>Subsequent colored glass blends {@code 0.30 * cur + 0.70 * next} so contrasting filters
     *       (e.g., orange -&gt; blue) shift unmistakably toward the new color instead of cancelling to grey.</li>
     *   <li>Chromatic filters gently lower the minimum RGB channel and lift the peak channel toward
     *       {@code 0.95f} so stacked stained glass stays vivid against lit green grass and night sky.</li>
     * </ul>
     */
    public static float applyStainedGlassTint(int glassArgb,
                                              float curR, float curG, float curB,
                                              boolean alreadyTinted,
                                              float[] outRgb) {
        float rawR = ((glassArgb >> 16) & 0xFF) * (1.0f / 255.0f);
        float rawG = ((glassArgb >> 8) & 0xFF) * (1.0f / 255.0f);
        float rawB = (glassArgb & 0xFF) * (1.0f / 255.0f);
        float maxCh = Math.max(rawR, Math.max(rawG, rawB));
        float minCh = Math.min(rawR, Math.min(rawG, rawB));
        float chroma = maxCh - minCh;

        float tintR, tintG, tintB;
        float ndAtten;
        if (maxCh < 0.22f) {
            // Dark neutral ND glass (e.g., black_stained_glass): attenuate energy strongly with cool dim tint
            tintR = 0.42f;
            tintG = 0.46f;
            tintB = 0.56f;
            ndAtten = 0.45f;
        } else {
            float lift = Math.min(2.4f, 0.95f / maxCh);
            float vividR = Mth.clamp(rawR * lift, 0.0f, 1.0f);
            float vividG = Mth.clamp(rawG * lift, 0.0f, 1.0f);
            float vividB = Mth.clamp(rawB * lift, 0.0f, 1.0f);
            tintR = 0.88f * vividR + 0.12f * rawR;
            tintG = 0.88f * vividG + 0.12f * rawG;
            tintB = 0.88f * vividB + 0.12f * rawB;
            ndAtten = 1.0f;
        }

        float outR, outG, outB;
        if (!alreadyTinted) {
            outR = tintR;
            outG = tintG;
            outB = tintB;
        } else {
            outR = 0.30f * curR + 0.70f * tintR;
            outG = 0.30f * curG + 0.70f * tintG;
            outB = 0.30f * curB + 0.70f * tintB;
        }

        // For chromatic glass (non-neutral), gently suppress the washed-out floor channel and lift peak to ~0.95
        if (maxCh >= 0.22f && chroma > 0.08f) {
            float mMin = Math.min(outR, Math.min(outG, outB));
            float floorSub = mMin * 0.45f;
            float sR = Math.max(0.0f, outR - floorSub);
            float sG = Math.max(0.0f, outG - floorSub);
            float sB = Math.max(0.0f, outB - floorSub);
            float sMax = Math.max(sR, Math.max(sG, sB));
            if (sMax > 0.05f) {
                float scale = 0.95f / sMax;
                outR = Mth.clamp(sR * scale, 0.0f, 1.0f);
                outG = Mth.clamp(sG * scale, 0.0f, 1.0f);
                outB = Mth.clamp(sB * scale, 0.0f, 1.0f);
            }
        }

        outRgb[0] = outR;
        outRgb[1] = outG;
        outRgb[2] = outB;
        return ndAtten;
    }

    /**
     * Data-driven specular reflectivity driven by {@code trd:mirrors} ({@code 0.92f}) and
     * {@code trd:semi_reflective} ({@code 0.65f}) block tags. Always checks {@code MIRRORS} first.
     */
    public static float getSurfaceReflectivity(BlockState state) {
        if (state.is(Blocks.TINTED_GLASS)) {
            return 0.0f;
        }
        if (state.is(MIRRORS)) {
            return MIRROR_REFLECTIVITY;
        }
        if (state.is(SEMI_REFLECTIVE)) {
            return SEMI_REFLECTIVE_REFLECTIVITY;
        }
        return 0.0f;
    }

    /**
     * Level-aware specular reflectivity lookup that resolves camouflaged {@link PaintableWireBlock} facades
     * before querying {@code trd:mirrors} and {@code trd:semi_reflective}.
     */
    public static float getSurfaceReflectivity(Level level, BlockPos pos, BlockState rawState) {
        return getSurfaceReflectivity(resolveOpticalState(level, pos, rawState));
    }

    public static boolean isMirrorSurface(BlockState resolvedState) {
        return !resolvedState.is(Blocks.TINTED_GLASS) && resolvedState.is(MIRRORS);
    }

    public static float getFloodlightBounceReflectivity(BlockState resolvedState) {
        return getSurfaceReflectivity(resolvedState);
    }

    // ==================== E27 & T8 PHYSICS RAY BUNDLE SOLVERS ====================

    /**
     * Casts the 24-ray Fibonacci wide-dome bundle for an E27 socket bulb oriented along {@code facing}.
     */
    public static void traceE27LampRays(ServerLevel level, BlockPos socketPos, Direction facing,
                                        float maxRange, int maxLevel, float initialEnergy,
                                        Map<BlockPos, Integer> outDesiredLights, RayScratch scratch) {
        if (maxRange <= 1.0f || maxLevel <= 0 || initialEnergy <= 0.05f) {
            return;
        }
        // Start slightly forward from socket center toward bulb glass (clear of mounting wall/ceiling base)
        double ox = socketPos.getX() + 0.5 + facing.getStepX() * 0.14;
        double oy = socketPos.getY() + 0.5 + facing.getStepY() * 0.14;
        double oz = socketPos.getZ() + 0.5 + facing.getStepZ() * 0.14;

        FluidState startFluid = level.getFluidState(socketPos);
        float startN = (startFluid.is(Fluids.WATER) || startFluid.is(Fluids.FLOWING_WATER))
                ? REFRACTIVE_INDEX_WATER : REFRACTIVE_INDEX_AIR;

        float[] dirs = E27_RAY_TABLES[facing.ordinal()];
        for (int i = 0; i < E27_RAY_COUNT; i++) {
            traceFixtureRay(
                    level, socketPos, socketPos, null,
                    ox, oy, oz,
                    dirs[i * 3], dirs[i * 3 + 1], dirs[i * 3 + 2],
                    maxRange, maxRange, maxLevel, initialEnergy,
                    0.0f, 0, startN, outDesiredLights, scratch
            );
        }
    }

    /**
     * Casts the 32-ray (16 per half) strict open-hemisphere bundle for a 2-block T8 linear fixture
     * away from its opaque metal reflector housing ({@code mountFace} direction).
     */
    public static void traceLinearT8Rays(ServerLevel level, BlockPos mainPos, BlockPos extPos,
                                         Direction mountFace, float maxRange, int maxLevel, float initialEnergy,
                                         Map<BlockPos, Integer> outDesiredLights, RayScratch scratch) {
        if (maxRange <= 1.0f || maxLevel <= 0 || initialEnergy <= 0.05f) {
            return;
        }
        // Emit right from the glowing tube plane (0.25b away from mounting backplate, facing strictly into open room)
        double backOffX = -mountFace.getStepX() * 0.25;
        double backOffY = -mountFace.getStepY() * 0.25;
        double backOffZ = -mountFace.getStepZ() * 0.25;

        double mOx = mainPos.getX() + 0.5 + backOffX;
        double mOy = mainPos.getY() + 0.5 + backOffY;
        double mOz = mainPos.getZ() + 0.5 + backOffZ;

        double eOx = extPos.getX() + 0.5 + backOffX;
        double eOy = extPos.getY() + 0.5 + backOffY;
        double eOz = extPos.getZ() + 0.5 + backOffZ;

        FluidState mainFluid = level.getFluidState(mainPos);
        float mainN = (mainFluid.is(Fluids.WATER) || mainFluid.is(Fluids.FLOWING_WATER))
                ? REFRACTIVE_INDEX_WATER : REFRACTIVE_INDEX_AIR;
        FluidState extFluid = level.getFluidState(extPos);
        float extN = (extFluid.is(Fluids.WATER) || extFluid.is(Fluids.FLOWING_WATER))
                ? REFRACTIVE_INDEX_WATER : REFRACTIVE_INDEX_AIR;

        float[] dirs = T8_HEMI_TABLES[mountFace.ordinal()];
        for (int i = 0; i < T8_RAYS_PER_HALF; i++) {
            float dx = dirs[i * 3];
            float dy = dirs[i * 3 + 1];
            float dz = dirs[i * 3 + 2];

            // Half 1: MAIN block tube segment
            traceFixtureRay(
                    level, mainPos, mainPos, extPos,
                    mOx, mOy, mOz, dx, dy, dz,
                    maxRange, maxRange, maxLevel, initialEnergy,
                    0.0f, 0, mainN, outDesiredLights, scratch
            );
            // Half 2: EXTENSION block tube segment (owned cleanly by mainPos for ref-counted LampLightBlock cleanup)
            traceFixtureRay(
                    level, mainPos, mainPos, extPos,
                    eOx, eOy, eOz, dx, dy, dz,
                    maxRange, maxRange, maxLevel, initialEnergy,
                    0.0f, 0, extN, outDesiredLights, scratch
            );
        }
    }

    /**
     * Exact 3D Amanatides-Woo DDA ray tracer with diagonal corner-seal checks, strict Priority 1 -> 2 -> 3
     * material handling, Snell refraction + Beer-Lambert water/clear-ice absorption, 1 short specular bounce
     * on high-reflectivity surfaces (R >= 0.45), and 2.0-block open-air light sampling merged via Math.max.
     */
    private static void traceFixtureRay(ServerLevel level, BlockPos ownerPos,
                                        BlockPos ignorePos1, @Nullable BlockPos ignorePos2,
                                        double ox, double oy, double oz,
                                        double dx, double dy, double dz,
                                        float totalMaxRange, float maxSegDist,
                                        int maxLevel, float energy,
                                        float traveledDist, int bounce, float currentN,
                                        Map<BlockPos, Integer> outDesiredLights, RayScratch scratch) {
        if (energy < 0.15f || maxSegDist <= 0.10f) {
            return;
        }

        int vx = Mth.floor(ox);
        int vy = Mth.floor(oy);
        int vz = Mth.floor(oz);

        int stepX = dx > 1.0e-7 ? 1 : (dx < -1.0e-7 ? -1 : 0);
        int stepY = dy > 1.0e-7 ? 1 : (dy < -1.0e-7 ? -1 : 0);
        int stepZ = dz > 1.0e-7 ? 1 : (dz < -1.0e-7 ? -1 : 0);

        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : 1.0e30;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : 1.0e30;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : 1.0e30;

        double tMaxX = stepX > 0 ? ((vx + 1.0) - ox) * tDeltaX : (stepX < 0 ? (ox - vx) * tDeltaX : 1.0e30);
        double tMaxY = stepY > 0 ? ((vy + 1.0) - oy) * tDeltaY : (stepY < 0 ? (oy - vy) * tDeltaY : 1.0e30);
        double tMaxZ = stepZ > 0 ? ((vz + 1.0) - oz) * tDeltaZ : (stepZ < 0 ? (oz - vz) * tDeltaZ : 1.0e30);

        double tCur = 0.0;
        // Start first node at 1.9b outside fixture block (0.75b on reflected/refracted child rays)
        double nextSampleT = (bounce == 0 && traveledDist < 0.1f) ? 1.9 : 1.0;
        double lastPlacedT = 0.0;
        int enterNx = 0, enterNy = 0, enterNz = 0;

        boolean hasPrevSafeAir = false;
        int prevAirX = 0, prevAirY = 0, prevAirZ = 0;

        int ig1X = ignorePos1.getX(), ig1Y = ignorePos1.getY(), ig1Z = ignorePos1.getZ();
        int ig2X = ignorePos2 != null ? ignorePos2.getX() : Integer.MIN_VALUE;
        int ig2Y = ignorePos2 != null ? ignorePos2.getY() : Integer.MIN_VALUE;
        int ig2Z = ignorePos2 != null ? ignorePos2.getZ() : Integer.MIN_VALUE;

        BlockPos.MutableBlockPos cursor = scratch.cursor;

        for (int step = 0; step < 36 && tCur < maxSegDist && energy >= 0.15f; step++) {
            double minT = Math.min(tMaxX, Math.min(tMaxY, tMaxZ));
            double tNext = Math.min(minT, maxSegDist);
            double segLen = Math.max(0.0, tNext - tCur);

            boolean isSelf = (vx == ig1X && vy == ig1Y && vz == ig1Z)
                    || (ignorePos2 != null && vx == ig2X && vy == ig2Y && vz == ig2Z);

            if (!isSelf) {
                cursor.set(vx, vy, vz);
                if (!level.isLoaded(cursor)) {
                    return;
                }

                BlockState rawBs = level.getBlockState(cursor);
                BlockState bs = resolveOpticalState(level, cursor, rawBs);
                OpticalClass matClass = classifyOpticalBlock(level, cursor, bs);

                // ==================== PRIORITY 1: HARD ABSORBING BLOCKER (TINTED GLASS) ====================
                if (matClass == OpticalClass.HARD_BLOCKER) {
                    if (tCur - lastPlacedT >= 1.1 && traveledDist + tCur >= 1.4) {
                        double nx = enterNx, ny = enterNy, nz = enterNz;
                        if (nx != 0.0 || ny != 0.0 || nz != 0.0) {
                            double hitX = ox + dx * tCur, hitY = oy + dy * tCur, hitZ = oz + dz * tCur;
                            int lvl = computeIndoorRayLevel(traveledDist + (float) tCur, totalMaxRange, maxLevel, energy);
                            tryPlaceSafeAirNode(level, ownerPos, ignorePos1, ignorePos2,
                                    Mth.floor(hitX + nx * 0.15), Mth.floor(hitY + ny * 0.15), Mth.floor(hitZ + nz * 0.15),
                                    lvl, outDesiredLights, scratch.placePos);
                        }
                    }
                    return;
                }

                // ==================== PRIORITY 2: SOLID OPAQUE BLOCKS (WALLS, CEILINGS, PACKED/BLUE ICE, METALS) ====================
                if (matClass == OpticalClass.SOLID_OPAQUE) {
                    boolean fullCube = bs.is(Blocks.PACKED_ICE)
                            || bs.is(Blocks.BLUE_ICE)
                            || bs.isCollisionShapeFullBlock(level, cursor);

                    boolean hitSolid = false;
                    double hitDist = tCur;
                    double hitX = ox + dx * tCur, hitY = oy + dy * tCur, hitZ = oz + dz * tCur;
                    double nx = enterNx, ny = enterNy, nz = enterNz;

                    if (fullCube) {
                        hitSolid = true;
                        if (nx == 0.0 && ny == 0.0 && nz == 0.0) {
                            if (Math.abs(dx) >= Math.abs(dy) && Math.abs(dx) >= Math.abs(dz)) nx = -Math.signum(dx);
                            else if (Math.abs(dy) >= Math.abs(dz)) ny = -Math.signum(dy);
                            else nz = -Math.signum(dz);
                        }
                    } else {
                        VoxelShape shape = bs.getShape(level, cursor);
                        if (!shape.isEmpty()) {
                            double cStart = Math.max(0.0, tCur - 0.005);
                            double cEnd = Math.min(maxSegDist, tNext + 0.005);
                            BlockHitResult hit = shape.clip(
                                    new Vec3(ox + dx * cStart, oy + dy * cStart, oz + dz * cStart),
                                    new Vec3(ox + dx * cEnd, oy + dy * cEnd, oz + dz * cEnd),
                                    cursor
                            );
                            if (hit != null) {
                                hitSolid = true;
                                Vec3 loc = hit.getLocation();
                                hitX = loc.x; hitY = loc.y; hitZ = loc.z;
                                hitDist = Math.sqrt((hitX - ox) * (hitX - ox) + (hitY - oy) * (hitY - oy) + (hitZ - oz) * (hitZ - oz));
                                Direction face = hit.getDirection();
                                nx = face.getStepX(); ny = face.getStepY(); nz = face.getStepZ();
                            }
                        }
                    }

                    if (hitSolid) {
                        // Deposit soft interior light strictly on the incident room side before stopping
                        if (hitDist - lastPlacedT >= 1.1 && traveledDist + hitDist >= 1.4) {
                            int lvl = computeIndoorRayLevel(traveledDist + (float) hitDist, totalMaxRange, maxLevel, energy);
                            tryPlaceSafeAirNode(level, ownerPos, ignorePos1, ignorePos2,
                                    Mth.floor(hitX + nx * 0.15), Mth.floor(hitY + ny * 0.15), Mth.floor(hitZ + nz * 0.15),
                                    lvl, outDesiredLights, scratch.placePos);
                        }

                        // 1 short attenuated specular bounce off high-reflectivity surfaces (R >= 0.45, energy >= 0.25)
                        if (bounce < 1) {
                            float refl = getSurfaceReflectivity(bs);
                            float reflEnergy = energy * refl;
                            if (refl >= MIN_SPECULAR_REFLECTIVITY && reflEnergy >= INDOOR_MIN_REFLECTED_ENERGY) {
                                double dot = dx * nx + dy * ny + dz * nz;
                                double rdx = dx - 2.0 * dot * nx;
                                double rdy = dy - 2.0 * dot * ny;
                                double rdz = dz - 2.0 * dot * nz;
                                double rLen = Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                                if (rLen > 1.0e-6) {
                                    float remDist = Math.min(maxSegDist - (float) hitDist, totalMaxRange * 0.60f);
                                    if (remDist > 0.75f) {
                                        traceFixtureRay(
                                                level, ownerPos, ignorePos1, ignorePos2,
                                                hitX + nx * 0.03, hitY + ny * 0.03, hitZ + nz * 0.03,
                                                rdx / rLen, rdy / rLen, rdz / rLen,
                                                totalMaxRange, remDist, maxLevel, reflEnergy,
                                                traveledDist + (float) hitDist, bounce + 1, currentN,
                                                outDesiredLights, scratch
                                        );
                                    }
                                }
                            }
                        }
                        return;
                    }
                    // Passed cleanly through open half of partial opaque block (e.g., open half of stair/slab)
                } else if (matClass == OpticalClass.REFRACTIVE_WATER || matClass == OpticalClass.REFRACTIVE_CLEAR_ICE) {
                    // ==================== PRIORITY 3A: SNELL REFRACTION + BEER-LAMBERT ABSORPTION ====================
                    boolean isWater = (matClass == OpticalClass.REFRACTIVE_WATER);
                    float mediumN = isWater ? REFRACTIVE_INDEX_WATER : REFRACTIVE_INDEX_ICE;
                    if (step > 0 && Math.abs(mediumN - currentN) > 0.01f && (enterNx != 0 || enterNy != 0 || enterNz != 0)) {
                        double hitX = ox + dx * tCur, hitY = oy + dy * tCur, hitZ = oz + dz * tCur;
                        double eta = currentN / mediumN;
                        double cosI = -(dx * enterNx + dy * enterNy + dz * enterNz);
                        int enx = enterNx, eny = enterNy, enz = enterNz;
                        if (cosI < 0.0) {
                            enx = -enx; eny = -eny; enz = -enz;
                            cosI = -cosI;
                        }
                        double kSnell = 1.0 - eta * eta * (1.0 - cosI * cosI);
                        double newDx, newDy, newDz;
                        float nextN;
                        double nudge;
                        if (kSnell >= 0.0) {
                            double coeff = eta * cosI - Math.sqrt(kSnell);
                            newDx = eta * dx + coeff * enx;
                            newDy = eta * dy + coeff * eny;
                            newDz = eta * dz + coeff * enz;
                            nextN = mediumN;
                            nudge = -0.02;
                        } else {
                            double dot = dx * enx + dy * eny + dz * enz;
                            newDx = dx - 2.0 * dot * enx;
                            newDy = dy - 2.0 * dot * eny;
                            newDz = dz - 2.0 * dot * enz;
                            nextN = currentN;
                            nudge = 0.02;
                        }
                        double nLen = Math.sqrt(newDx * newDx + newDy * newDy + newDz * newDz);
                        if (nLen > 1.0e-6) {
                            float txEnergy = isWater ? energy * 0.95f : energy * 0.86f;
                            traceFixtureRay(
                                    level, ownerPos, ignorePos1, ignorePos2,
                                    hitX + enx * nudge, hitY + eny * nudge, hitZ + enz * nudge,
                                    newDx / nLen, newDy / nLen, newDz / nLen,
                                    totalMaxRange, maxSegDist - (float) tCur, maxLevel, txEnergy,
                                    traveledDist + (float) tCur, bounce, nextN,
                                    outDesiredLights, scratch
                            );
                        }
                        return;
                    }
                    if (segLen > 0.0) {
                        energy *= (float) Math.exp(-(isWater ? WATER_ABSORPTION_COEFF : ICE_ABSORPTION_COEFF) * segLen);
                    }
                } else if (matClass == OpticalClass.TRANSPARENT) {
                    // ==================== PRIORITY 3B: TRANSPARENT / PERFORATED (WINDOWS, BARS, FENCES, CABLES) ====================
                    VoxelShape shape = bs.getShape(level, cursor);
                    if (!shape.isEmpty()) {
                        double cStart = Math.max(0.0, tCur - 0.005);
                        double cEnd = Math.min(maxSegDist, tNext + 0.005);
                        BlockHitResult hit = shape.clip(
                                new Vec3(ox + dx * cStart, oy + dy * cStart, oz + dz * cStart),
                                new Vec3(ox + dx * cEnd, oy + dy * cEnd, oz + dz * cEnd),
                                cursor
                        );
                        if (hit != null) {
                            energy *= getTransparentTransmittance(bs);
                        }
                    }
                } else {
                    // ==================== OPEN AIR (OR EMPTY-SHAPE FOLIAGE) ====================
                    // Leaving water/clear-ice back into air -> Snell exit refraction
                    if (step > 0 && currentN > 1.05f && (enterNx != 0 || enterNy != 0 || enterNz != 0)) {
                        double hitX = ox + dx * tCur, hitY = oy + dy * tCur, hitZ = oz + dz * tCur;
                        double eta = currentN / REFRACTIVE_INDEX_AIR;
                        double cosI = -(dx * enterNx + dy * enterNy + dz * enterNz);
                        int enx = enterNx, eny = enterNy, enz = enterNz;
                        if (cosI < 0.0) {
                            enx = -enx; eny = -eny; enz = -enz;
                            cosI = -cosI;
                        }
                        double kSnell = 1.0 - eta * eta * (1.0 - cosI * cosI);
                        if (kSnell >= 0.0) {
                            double coeff = eta * cosI - Math.sqrt(kSnell);
                            double newDx = eta * dx + coeff * enx;
                            double newDy = eta * dy + coeff * eny;
                            double newDz = eta * dz + coeff * enz;
                            double nLen = Math.sqrt(newDx * newDx + newDy * newDy + newDz * newDz);
                            if (nLen > 1.0e-6) {
                                traceFixtureRay(
                                        level, ownerPos, ignorePos1, ignorePos2,
                                        hitX - enx * 0.02, hitY - eny * 0.02, hitZ - enz * 0.02,
                                        newDx / nLen, newDy / nLen, newDz / nLen,
                                        totalMaxRange, maxSegDist - (float) tCur, maxLevel, energy,
                                        traveledDist + (float) tCur, bounce, REFRACTIVE_INDEX_AIR,
                                        outDesiredLights, scratch
                                );
                            }
                            return;
                        }
                    }

                    boolean isSafeAir = LampLightBlock.isSafeAirSlot(bs);
                    if (isSafeAir) {
                        hasPrevSafeAir = true;
                        prevAirX = vx; prevAirY = vy; prevAirZ = vz;
                    }

                    // Sample light nodes every 2.0 blocks along unobstructed air (plus end of ray)
                    boolean placedInVoxel = false;
                    while (nextSampleT <= tNext) {
                        if (nextSampleT >= tCur) {
                            int lvl = computeIndoorRayLevel(traveledDist + (float) nextSampleT, totalMaxRange, maxLevel, energy);
                            if (isSafeAir) {
                                if (tryPlaceSafeAirNode(level, ownerPos, ignorePos1, ignorePos2,
                                        vx, vy, vz, lvl, outDesiredLights, scratch.placePos)) {
                                    lastPlacedT = nextSampleT;
                                    placedInVoxel = true;
                                }
                            } else {
                                // Non-air empty-shape foliage (grass/flower): stay strictly on same side of any wall
                                if (tryPlaceSafeAirNode(level, ownerPos, ignorePos1, ignorePos2,
                                        vx, vy + 1, vz, lvl, outDesiredLights, scratch.placePos)
                                        || (hasPrevSafeAir && tryPlaceSafeAirNode(level, ownerPos, ignorePos1, ignorePos2,
                                        prevAirX, prevAirY, prevAirZ, lvl, outDesiredLights, scratch.placePos))) {
                                    lastPlacedT = nextSampleT;
                                    placedInVoxel = true;
                                }
                            }
                        }
                        nextSampleT += INDOOR_SAMPLE_STEP;
                    }
                    // Ensure smooth reach right to the ray's terminal open-air cell
                    if (!placedInVoxel && tNext >= maxSegDist - 0.05 && tNext - lastPlacedT >= 1.2 && isSafeAir) {
                        int lvl = computeIndoorRayLevel(traveledDist + (float) tNext, totalMaxRange, maxLevel, energy);
                        tryPlaceSafeAirNode(level, ownerPos, ignorePos1, ignorePos2,
                                vx, vy, vz, lvl, outDesiredLights, scratch.placePos);
                    }
                }
            }

            if (tNext >= maxSegDist) {
                return;
            }

            // ==================== AIRTIGHT DIAGONAL CORNER-SEAL DDA ADVANCE ====================
            // When two or three axis boundaries coincide within epsilon, check orthogonal corner blocks:
            // if a closed solid/tinted-glass corner seals the diagonal, terminate immediately so light NEVER leaks!
            boolean stepOnX = (stepX != 0) && (tMaxX <= minT + CORNER_TIE_EPS);
            boolean stepOnY = (stepY != 0) && (tMaxY <= minT + CORNER_TIE_EPS);
            boolean stepOnZ = (stepZ != 0) && (tMaxZ <= minT + CORNER_TIE_EPS);
            int axesStepped = (stepOnX ? 1 : 0) + (stepOnY ? 1 : 0) + (stepOnZ ? 1 : 0);

            if (axesStepped >= 2) {
                boolean blockX = stepOnX && isCornerSealingBlock(level, vx + stepX, vy, vz, scratch.cornerCheck);
                boolean blockY = stepOnY && isCornerSealingBlock(level, vx, vy + stepY, vz, scratch.cornerCheck);
                boolean blockZ = stepOnZ && isCornerSealingBlock(level, vx, vy, vz + stepZ, scratch.cornerCheck);
                if ((stepOnX && stepOnZ && blockX && blockZ)
                        || (stepOnX && stepOnY && blockX && blockY)
                        || (stepOnY && stepOnZ && blockY && blockZ)) {
                    return;
                }
            }

            tCur = minT;
            enterNx = 0; enterNy = 0; enterNz = 0;
            if (stepOnX) {
                vx += stepX;
                tMaxX += tDeltaX;
                enterNx = -stepX;
            }
            if (stepOnY) {
                vy += stepY;
                tMaxY += tDeltaY;
                enterNy = -stepY;
            }
            if (stepOnZ) {
                vz += stepZ;
                tMaxZ += tDeltaZ;
                enterNz = -stepZ;
            }
        }
    }

    /**
     * Returns true if the orthogonal corner-forming block is a hard absorber ({@code TINTED_GLASS}) or
     * full solid opaque block ({@code PACKED_ICE}, {@code BLUE_ICE}, walls, ceilings, floors).
     */
    private static boolean isCornerSealingBlock(ServerLevel level, int x, int y, int z, BlockPos.MutableBlockPos scratchPos) {
        scratchPos.set(x, y, z);
        if (!level.isLoaded(scratchPos)) {
            return true;
        }
        BlockState bs = resolveOpticalState(level, scratchPos, level.getBlockState(scratchPos));
        OpticalClass cls = classifyOpticalBlock(level, scratchPos, bs);
        if (cls == OpticalClass.HARD_BLOCKER) {
            return true;
        }
        if (cls == OpticalClass.SOLID_OPAQUE) {
            return bs.is(MIRRORS)
                    || bs.is(SEMI_REFLECTIVE)
                    || bs.is(Blocks.PACKED_ICE) || bs.is(Blocks.BLUE_ICE)
                    || bs.getBlock() instanceof PaintableWireBlock
                    || bs.isCollisionShapeFullBlock(level, scratchPos);
        }
        return false;
    }

    /**
     * Smooth inverse-square-inspired indoor attenuation curve combining distance and transmitted/reflected energy.
     */
    private static int computeIndoorRayLevel(float dist, float maxRange, int maxLevel, float energy) {
        if (energy <= 0.10f || maxRange <= 0.1f) {
            return 0;
        }
        float u = Mth.clamp(dist / maxRange, 0.0f, 1.0f);
        float distAtten = (1.0f / (1.0f + 0.24f * u * u)) * (1.0f - 0.16f * u * u * u);
        float energyAtten = (float) Math.pow(Mth.clamp(energy, 0.0f, 1.0f), 0.60);
        int lvl = Math.round(maxLevel * distAtten * energyAtten);
        return Mth.clamp(lvl, 1, maxLevel);
    }

    /**
     * Places a candidate {@link LampLightBlock} node strictly into an unobstructed safe air slot within
     * {@link LampLightBlock#MAX_VERIFY_RADIUS} of the owning fixture, merging via {@code Math.max}.
     */
    private static boolean tryPlaceSafeAirNode(ServerLevel level, BlockPos ownerPos,
                                               BlockPos ignorePos1, @Nullable BlockPos ignorePos2,
                                               int x, int y, int z, int levelVal,
                                               Map<BlockPos, Integer> outDesiredLights,
                                               BlockPos.MutableBlockPos scratchPos) {
        if (levelVal <= 0) {
            return false;
        }
        if ((x == ignorePos1.getX() && y == ignorePos1.getY() && z == ignorePos1.getZ())
                || (ignorePos2 != null && x == ignorePos2.getX() && y == ignorePos2.getY() && z == ignorePos2.getZ())) {
            return false;
        }
        // Keep every claimed node cleanly inside LampLightBlock's orphan-verification radius
        int maxVerify = LampLightBlock.MAX_VERIFY_RADIUS - 1;
        if (Math.abs(x - ownerPos.getX()) > maxVerify
                || Math.abs(y - ownerPos.getY()) > maxVerify
                || Math.abs(z - ownerPos.getZ()) > maxVerify) {
            return false;
        }
        scratchPos.set(x, y, z);
        if (!level.isLoaded(scratchPos)) {
            return false;
        }
        BlockState bs = level.getBlockState(scratchPos);
        if (!LampLightBlock.isSafeAirSlot(bs)) {
            return false;
        }
        Integer existing = outDesiredLights.get(scratchPos);
        if (existing == null || levelVal > existing) {
            outDesiredLights.put(scratchPos.immutable(), levelVal);
        }
        return true;
    }
}
