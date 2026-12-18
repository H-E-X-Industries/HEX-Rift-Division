package com.trd.block.entity.industrial.lighting;

import com.trd.api.industiral.redstone.IPaintableConduit;
import com.trd.block.basic.industrial.energy.PaintableWireBlock;
import com.trd.block.basic.industrial.energy.WireBlock;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.EmptySocketBlock;
import com.trd.block.basic.industrial.lighting.LampLightBlock;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.main.MainRegistry;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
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
import net.minecraft.world.level.chunk.LevelChunk;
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
    public static final float SEMI_REFLECTIVE_REFLECTIVITY = 0.62f;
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

    // Local 3D flat byte[] opacity grid cell codes (zero-allocation solver)
    public static final byte CELL_AIR = 0;
    public static final byte CELL_TRANSPARENT = 1;
    public static final byte CELL_OPAQUE = 2;
    public static final byte CELL_UNLOADED = 3;

    // Pre-allocated thread-local scratch for zero-allocation smooth E27 & T8 lighting solver
    private static final int CIRCULAR_MAX_RADIUS = 24;
    private static final int CIRCULAR_MAX_SIZE = CIRCULAR_MAX_RADIUS * 2 + 1;
    private static final int CIRCULAR_MAX_AREA = CIRCULAR_MAX_SIZE * CIRCULAR_MAX_SIZE;
    private static final int CIRCULAR_MAX_HEIGHT = 7; // dy in [-5 .. +1]
    private static final int CIRCULAR_MAX_VOXELS = CIRCULAR_MAX_AREA * CIRCULAR_MAX_HEIGHT;
    private static final int CIRCULAR_MAX_NODES_PER_SLICE = 160;
    private static final int HIGH_CEILING_MIN_DROP = 4;
    private static final int HIGH_CEILING_SCAN_LIMIT = 8;

    private static final ThreadLocal<CircularLightScratch> CIRCULAR_SCRATCH =
            ThreadLocal.withInitial(CircularLightScratch::new);

    private static final class CircularLightScratch {
        // Flat 3D opacity grid indexed as [yIdx * area + gx * size + gz]
        final byte[] grid3d = new byte[CIRCULAR_MAX_VOXELS];
        // Active 2D slice working arrays
        final boolean[] sliceOpaque = new boolean[CIRCULAR_MAX_AREA];
        final boolean[] los = new boolean[CIRCULAR_MAX_AREA];
        final byte[] target = new byte[CIRCULAR_MAX_AREA];
        final byte[] req = new byte[CIRCULAR_MAX_AREA];
        final byte[] sim = new byte[CIRCULAR_MAX_AREA];
        final byte[] primarySim = new byte[CIRCULAR_MAX_AREA];
        final float[] dist = new float[CIRCULAR_MAX_AREA];
        final byte[] placeYIdx = new byte[CIRCULAR_MAX_AREA];
        final byte[] placeYOff = new byte[CIRCULAR_MAX_AREA];
        final int[] bfsQueue = new int[CIRCULAR_MAX_AREA * 4];
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    }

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
     * {@code trd:semi_reflective} ({@code 0.62f}) block tags. Always checks {@code MIRRORS} first.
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

    // ==================== ZERO-ALLOCATION FLAT-GRID SMOOTH LAMP SOLVER (E27 & T8) ====================

    /**
     * Computes a smooth, circular, strictly wall-occluded set of phantom {@link LampLightBlock} nodes
     * for omni-directional E27 lamps (Carbon, Tungsten, Fluorescent, LED) using a single-pass flat 3D
     * {@code byte[]} opacity snapshot (zero per-cell heap allocations, never force-loads chunks).
     *
     * @return the horizontal solve radius {@code rGrid} used to index this lamp's bounding volume
     */
    public static int solveCircularOmniLight(ServerLevel level, BlockPos origin, Direction facing,
                                             float coreRadius, int peakLevel,
                                             int maxNodeCoord, int minReqLevel,
                                             Long2ByteOpenHashMap outDesiredLights) {
        if (peakLevel <= 0 || maxNodeCoord <= 0) {
            return 0;
        }
        int clampedPeak = Math.min(15, peakLevel);
        int clampedMaxCoord = Math.min(maxNodeCoord, LampLightBlock.MAX_VERIFY_RADIUS - 2);
        int rGrid = Math.min(CIRCULAR_MAX_RADIUS, Mth.ceil(coreRadius) + clampedPeak + 1);

        CircularLightScratch scratch = CIRCULAR_SCRATCH.get();
        int openDrop = (facing == Direction.DOWN) ? measureOpenDrop(level, origin, scratch.cursor) : 0;
        boolean doTallBoost = (facing == Direction.DOWN && openDrop >= HIGH_CEILING_MIN_DROP);
        int dyMin = doTallBoost ? -5 : -3;
        int dyMax = 1;

        snapshotLocalGrid3D(level, origin, null, rGrid, dyMin, dyMax, scratch);

        solveHorizontalLightSlice(
                origin, null, null, 0, dyMin, dyMax,
                coreRadius, clampedPeak, clampedMaxCoord, minReqLevel,
                rGrid, false, scratch, outDesiredLights
        );

        if (doTallBoost) {
            int size = rGrid * 2 + 1;
            System.arraycopy(scratch.sim, 0, scratch.primarySim, 0, size * size);
            int drop = Math.min(openDrop, HIGH_CEILING_MIN_DROP);
            solveHorizontalLightSlice(
                    origin, null, null, -drop, dyMin, dyMax,
                    coreRadius, clampedPeak, Math.max(4, clampedMaxCoord - 2), Math.max(minReqLevel, 10),
                    rGrid, true, scratch, outDesiredLights
            );
        }
        return rGrid;
    }

    /**
     * Computes a smooth, elongated stadium/capsule, strictly wall-occluded set of phantom
     * {@link LampLightBlock} nodes for 2-block T8 linear fixtures (Single &amp; Double, Fluorescent &amp; LED)
     * using a single-pass flat 3D {@code byte[]} opacity snapshot (zero per-cell heap allocations,
     * never force-loads chunks).
     *
     * @return the horizontal solve radius {@code rGrid} used to index this lamp's bounding volume
     */
    public static int solveLinearT8Light(ServerLevel level, BlockPos mainPos, BlockPos extPos,
                                         Direction mountFace, float coreRadius, int peakLevel,
                                         int maxSegCoord, int minReqLevel,
                                         Long2ByteOpenHashMap outDesiredLights) {
        if (peakLevel <= 0 || maxSegCoord <= 0) {
            return 0;
        }
        int clampedPeak = Math.min(15, peakLevel);
        // Segment-relative coord bound <= MAX_VERIFY_RADIUS - 2 (= 12) keeps both MAIN and EXTENSION halves
        // mirror-symmetric while staying strictly within MAX_VERIFY_RADIUS - 1 (= 13) of mainPos.
        int clampedMaxSegCoord = Math.min(maxSegCoord, LampLightBlock.MAX_VERIFY_RADIUS - 2);
        int rGrid = Math.min(CIRCULAR_MAX_RADIUS, Mth.ceil(coreRadius) + clampedPeak + 2);

        CircularLightScratch scratch = CIRCULAR_SCRATCH.get();
        int openDrop = 0;
        if (mountFace == Direction.DOWN) {
            openDrop = Math.max(
                    measureOpenDrop(level, mainPos, scratch.cursor),
                    measureOpenDrop(level, extPos, scratch.cursor)
            );
        }
        boolean doTallBoost = (mountFace == Direction.DOWN && openDrop >= HIGH_CEILING_MIN_DROP);
        int dyMin = doTallBoost ? -5 : -3;
        int dyMax = 1;

        snapshotLocalGrid3D(level, mainPos, extPos, rGrid, dyMin, dyMax, scratch);

        solveHorizontalLightSlice(
                mainPos, extPos, mountFace, 0, dyMin, dyMax,
                coreRadius, clampedPeak, clampedMaxSegCoord, minReqLevel,
                rGrid, false, scratch, outDesiredLights
        );

        if (doTallBoost) {
            int size = rGrid * 2 + 1;
            System.arraycopy(scratch.sim, 0, scratch.primarySim, 0, size * size);
            int drop = Math.min(openDrop, HIGH_CEILING_MIN_DROP);
            float boostCore = Math.max(4.0f, coreRadius - 1.8f);
            int boostPeak = Math.min(14, clampedPeak);
            int boostMaxSegCoord = Math.max(4, clampedMaxSegCoord - 5);
            solveHorizontalLightSlice(
                    mainPos, extPos, mountFace, -drop, dyMin, dyMax,
                    boostCore, boostPeak, boostMaxSegCoord, Math.max(minReqLevel, 13),
                    rGrid, true, scratch, outDesiredLights
            );
        }
        return rGrid;
    }

    private static int measureOpenDrop(ServerLevel level, BlockPos startPos, BlockPos.MutableBlockPos cursor) {
        int sx = startPos.getX();
        int sy = startPos.getY();
        int sz = startPos.getZ();
        LevelChunk chunk = level.getChunkSource().getChunkNow(sx >> 4, sz >> 4);
        if (chunk == null) {
            return 0;
        }
        int minBuild = level.getMinBuildHeight();
        int openDrop = 0;
        for (int d = 1; d <= HIGH_CEILING_SCAN_LIMIT; d++) {
            int wy = sy - d;
            if (wy < minBuild) {
                break;
            }
            cursor.set(sx, wy, sz);
            if (classifyGridCell(level, chunk, cursor, chunk.getBlockState(cursor)) >= CELL_OPAQUE) {
                break;
            }
            openDrop = d;
        }
        return openDrop;
    }

    /**
     * Reads the lamp's 3D bounding volume ONCE into {@code s.grid3d} grouped by loaded chunk
     * ({@code getChunkNow}, never force-loading unloaded chunks).
     */
    private static void snapshotLocalGrid3D(ServerLevel level, BlockPos origin, @Nullable BlockPos extPos,
                                            int rGrid, int dyMin, int dyMax,
                                            CircularLightScratch s) {
        int ox = origin.getX();
        int oy = origin.getY();
        int oz = origin.getZ();
        int size = rGrid * 2 + 1;
        int area = size * size;
        int height = dyMax - dyMin + 1;

        int minWx = ox - rGrid;
        int maxWx = ox + rGrid;
        int minWz = oz - rGrid;
        int maxWz = oz + rGrid;
        int minWy = oy + dyMin;

        int minBuild = level.getMinBuildHeight();
        int maxBuild = level.getMaxBuildHeight();

        int minCx = minWx >> 4;
        int maxCx = maxWx >> 4;
        int minCz = minWz >> 4;
        int maxCz = maxWz >> 4;

        byte[] grid = s.grid3d;
        BlockPos.MutableBlockPos cursor = s.cursor;

        for (int cx = minCx; cx <= maxCx; cx++) {
            int x0 = Math.max(minWx, cx << 4);
            int x1 = Math.min(maxWx, (cx << 4) + 15);

            for (int cz = minCz; cz <= maxCz; cz++) {
                int z0 = Math.max(minWz, cz << 4);
                int z1 = Math.min(maxWz, (cz << 4) + 15);

                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) {
                    // Unloaded chunk: mark CELL_UNLOADED without ever triggering chunk loads
                    for (int yIdx = 0; yIdx < height; yIdx++) {
                        int yBase = yIdx * area;
                        for (int wx = x0; wx <= x1; wx++) {
                            int rowBase = yBase + (wx - minWx) * size;
                            for (int wz = z0; wz <= z1; wz++) {
                                grid[rowBase + (wz - minWz)] = CELL_UNLOADED;
                            }
                        }
                    }
                    continue;
                }

                for (int wx = x0; wx <= x1; wx++) {
                    int gxOffset = (wx - minWx) * size;
                    for (int wz = z0; wz <= z1; wz++) {
                        int colIdx = gxOffset + (wz - minWz);
                        for (int yIdx = 0; yIdx < height; yIdx++) {
                            int wy = minWy + yIdx;
                            if (wy < minBuild || wy >= maxBuild) {
                                grid[yIdx * area + colIdx] = CELL_OPAQUE;
                                continue;
                            }
                            cursor.set(wx, wy, wz);
                            grid[yIdx * area + colIdx] = classifyGridCell(level, chunk, cursor, chunk.getBlockState(cursor));
                        }
                    }
                }
            }
        }

        // Explicitly keep the lamp's own block(s) transparent so rays never self-occlude and nodes never overwrite them
        int origYIdx = -dyMin;
        if (origYIdx >= 0 && origYIdx < height) {
            grid[origYIdx * area + rGrid * size + rGrid] = CELL_TRANSPARENT;
        }
        if (extPos != null && !extPos.equals(origin)) {
            int exGx = rGrid + (extPos.getX() - ox);
            int exYIdx = (extPos.getY() - oy) - dyMin;
            int exGz = rGrid + (extPos.getZ() - oz);
            if (exGx >= 0 && exGx < size && exGz >= 0 && exGz < size && exYIdx >= 0 && exYIdx < height) {
                grid[exYIdx * area + exGx * size + exGz] = CELL_TRANSPARENT;
            }
        }
    }

    /**
     * Strict voxel opacity classifier matching vanilla lighting + industrial conduits:
     * <ul>
     *   <li>{@link #CELL_AIR}: empty air / existing {@link LampLightBlock}.</li>
     *   <li>{@link #CELL_OPAQUE}: {@code TINTED_GLASS}, {@code getLightBlock >= 15}, or
     *       {@code canOcclude() && isSolidRender()} (including solid camouflaged {@link PaintableWireBlock}).</li>
     *   <li>{@link #CELL_TRANSPARENT}: glass/stained glass, panes, cables ({@link WireBlock}), pipes,
     *       bars, fences, chains, foliage, and lamp/fixture blocks.</li>
     * </ul>
     */
    private static byte classifyGridCell(ServerLevel level, LevelChunk chunk, BlockPos pos, BlockState rawState) {
        if (LampLightBlock.isSafeAirSlot(rawState)) {
            return CELL_AIR;
        }
        BlockState state = resolveOpticalStateFast(chunk, pos, rawState);
        if (state.is(Blocks.TINTED_GLASS) || state.getLightBlock(level, pos) >= 15) {
            return CELL_OPAQUE;
        }
        Block block = state.getBlock();
        if ((block instanceof WireBlock && !(block instanceof PaintableWireBlock))
                || block instanceof ElectricLampBlock
                || block instanceof EmptySocketBlock
                || block instanceof LinearFixtureBlock
                || block instanceof StainedGlassBlock
                || block instanceof StainedGlassPaneBlock
                || block instanceof TransparentBlock
                || block instanceof IronBarsBlock
                || block instanceof FenceBlock
                || block instanceof ChainBlock
                || state.is(Blocks.GLASS)
                || state.is(Blocks.GLASS_PANE)
                || state.is(Tags.Blocks.GLASS_BLOCKS)
                || state.is(Tags.Blocks.GLASS_PANES)) {
            return CELL_TRANSPARENT;
        }
        if (state.canOcclude() && state.isSolidRender(level, pos)) {
            return CELL_OPAQUE;
        }
        return CELL_TRANSPARENT;
    }

    private static BlockState resolveOpticalStateFast(LevelChunk chunk, BlockPos pos, BlockState rawState) {
        if (rawState.getBlock() instanceof PaintableWireBlock) {
            BlockEntity be = chunk.getBlockEntity(pos);
            if (be instanceof IPaintableConduit conduit) {
                BlockState mimic = conduit.getMimicState();
                if (mimic != null && !mimic.isAir() && !(mimic.getBlock() instanceof PaintableWireBlock)) {
                    return mimic;
                }
            }
        }
        return rawState;
    }

    private static void solveHorizontalLightSlice(BlockPos origin, @Nullable BlockPos extPos,
                                                  @Nullable Direction hemiFace,
                                                  int dy, int dyMin, int dyMax,
                                                  float coreRadius, int peakLevel,
                                                  int maxSegCoord, int minReqLevel,
                                                  int rGrid, boolean seedFromPrimary,
                                                  CircularLightScratch s,
                                                  Long2ByteOpenHashMap outDesiredLights) {
        int size = rGrid * 2 + 1;
        int area = size * size;
        int height = dyMax - dyMin + 1;
        int origYIdx = -dyMin;
        int sliceYIdx = dy - dyMin;
        if (sliceYIdx < 0 || sliceYIdx >= height) {
            return;
        }

        int ox = origin.getX();
        int oy = origin.getY();
        int oz = origin.getZ();
        int sliceWorldY = oy + dy;
        int absDy = Math.abs(dy);

        boolean hasExt = (extPos != null && !extPos.equals(origin));
        int ex = hasExt ? (extPos.getX() - ox) : 0;
        int ey = hasExt ? (extPos.getY() - oy) : 0;
        int ez = hasExt ? (extPos.getZ() - oz) : 0;
        int extGx = rGrid + ex;
        int extYIdx = origYIdx + ey;
        int extGz = rGrid + ez;
        boolean hasValidExtInGrid = hasExt
                && extGx >= 0 && extGx < size
                && extGz >= 0 && extGz < size
                && extYIdx >= 0 && extYIdx < height;
        float segLenSq = (float) (ex * ex + ey * ey + ez * ez);

        int mx = hemiFace != null ? hemiFace.getStepX() : 0;
        int my = hemiFace != null ? hemiFace.getStepY() : 0;
        int mz = hemiFace != null ? hemiFace.getStepZ() : 0;

        int maxVerify = LampLightBlock.MAX_VERIFY_RADIUS - 1;
        int minDxCand = Math.max(-maxVerify, Math.min(0, ex) - maxSegCoord);
        int maxDxCand = Math.min(maxVerify, Math.max(0, ex) + maxSegCoord);
        int minDzCand = Math.max(-maxVerify, Math.min(0, ez) - maxSegCoord);
        int maxDzCand = Math.min(maxVerify, Math.max(0, ez) + maxSegCoord);

        byte[] grid = s.grid3d;
        boolean[] sliceOpaque = s.sliceOpaque;
        boolean[] los = s.los;
        byte[] target = s.target;
        byte[] req = s.req;
        byte[] sim = s.sim;
        float[] dist = s.dist;
        byte[] placeYIdx = s.placeYIdx;
        byte[] placeYOff = s.placeYOff;
        int sliceBase = sliceYIdx * area;

        // Pass 1A: Visibility (exact primitive-array 3D DDA + vertical shadow-volume check) & radial target field
        for (int gx = 0; gx < size; gx++) {
            int dx = gx - rGrid;
            int rowBase = gx * size;

            for (int gz = 0; gz < size; gz++) {
                int dz = gz - rGrid;
                int idx = rowBase + gz;

                sim[idx] = 0;
                los[idx] = false;
                target[idx] = 0;
                req[idx] = 0;
                placeYIdx[idx] = -1;
                placeYOff[idx] = 0;

                // Strict open-hemisphere reflector cutoff for directional linear fixtures
                if (hemiFace != null && (dx * mx + dy * my + dz * mz) < 0) {
                    dist[idx] = 0.0f;
                    sliceOpaque[idx] = true;
                    continue;
                }

                boolean isOriginCell = (dx == 0 && dy == 0 && dz == 0)
                        || (hasExt && dx == ex && dy == ey && dz == ez);
                byte cell = grid[sliceBase + idx];
                boolean blocked = !isOriginCell && (cell >= CELL_OPAQUE);
                sliceOpaque[idx] = blocked;
                if (blocked) {
                    dist[idx] = 0.0f;
                    continue;
                }

                float d3d;
                if (hasExt && segLenSq > 0.0f) {
                    float proj = Mth.clamp((dx * ex + dy * ey + dz * ez) / segLenSq, 0.0f, 1.0f);
                    float px = dx - proj * ex;
                    float py = dy - proj * ey;
                    float pz = dz - proj * ez;
                    d3d = Mth.sqrt(px * px + py * py + pz * pz);
                } else {
                    d3d = Mth.sqrt((float) (dx * dx + dy * dy + dz * dz));
                }
                dist[idx] = d3d;

                int t;
                if (d3d <= coreRadius) {
                    t = peakLevel;
                } else {
                    float raw = peakLevel - (d3d - coreRadius);
                    t = raw <= 0.0f ? 0 : Math.min(peakLevel, Mth.floor(raw + 0.5f));
                }
                if (t <= 0) {
                    continue;
                }

                boolean visible = isOriginCell
                        || hasGridLineOfSight(grid, size, area, height, rGrid, origYIdx, rGrid,
                        hasValidExtInGrid, extGx, extYIdx, extGz, gx, sliceYIdx, gz);
                if (!visible) {
                    continue;
                }

                // Vertical shadow-volume check on elevated slices: if open air exists below (gx, sliceYIdx, gz),
                // verify 3D DDA line-of-sight down into the lower room volume so short walls cast clean shadows
                // instead of getting bypassed by floating overhead phantom nodes.
                if (!isOriginCell && !seedFromPrimary && sliceYIdx > 0
                        && grid[(sliceYIdx - 1) * area + idx] < CELL_OPAQUE) {
                    int yFloor = sliceYIdx - 1;
                    while (yFloor > 0 && grid[(yFloor - 1) * area + idx] < CELL_OPAQUE) {
                        yFloor--;
                    }
                    int yProbe = Math.max(yFloor, sliceYIdx - 3);
                    if (!hasGridLineOfSight(grid, size, area, height, rGrid, origYIdx, rGrid,
                            hasValidExtInGrid, extGx, extYIdx, extGz, gx, yProbe, gz)) {
                        continue;
                    }
                }

                los[idx] = true;
                target[idx] = (byte) t;
                if (t == peakLevel) {
                    req[idx] = (byte) Math.max(1, peakLevel - 1);
                } else if (t >= minReqLevel) {
                    req[idx] = (byte) t;
                }
            }
        }

        // Pass 1B: Resolve safe placement slots with wall-cap, shadow-seam, open-top wall, and strict cable fallback rules
        int minGx = Math.max(0, rGrid + minDxCand);
        int maxGx = Math.min(size - 1, rGrid + maxDxCand);
        int minGz = Math.max(0, rGrid + minDzCand);
        int maxGz = Math.min(size - 1, rGrid + maxDzCand);

        for (int gx = minGx; gx <= maxGx; gx++) {
            int dx = gx - rGrid;
            int rowBase = gx * size;
            for (int gz = minGz; gz <= maxGz; gz++) {
                int dz = gz - rGrid;
                int idx = rowBase + gz;

                if (!los[idx] || (target[idx] & 0xFF) < minReqLevel) {
                    continue;
                }
                if ((dx == 0 && dy == 0 && dz == 0) || (hasExt && dx == ex && dy == ey && dz == ez)) {
                    continue;
                }

                // Rule A: Never place a phantom light node directly on top of a short wall cap / ledge
                if (isWallCapCell(grid, size, area, gx, sliceYIdx, gz)) {
                    continue;
                }

                // Rule B: Avoid placing boosted nodes directly along a shadow seam or flush against an open-top wall
                // whose far side is shadowed air (prevents vanilla light from spilling over/around finite test walls)
                if (isNearShadowSeamOrOpenTopWall(grid, los, size, area, height, gx, sliceYIdx, gz)) {
                    continue;
                }

                byte cell = grid[sliceBase + idx];
                if (cell == CELL_AIR) {
                    if (Math.abs(dy) <= maxVerify) {
                        placeYIdx[idx] = (byte) sliceYIdx;
                        placeYOff[idx] = 0;
                    }
                } else if (cell == CELL_TRANSPARENT) {
                    // Strict cable/pipe fallback: ONLY when the target cell itself is non-opaque transparent,
                    // AND the fallback cell is safe air, passes exact 3D DDA LOS, and is not a wall cap.
                    if (hemiFace == Direction.DOWN) {
                        tryVerticalFallback(grid, size, area, height, rGrid, origYIdx,
                                hasValidExtInGrid, extGx, extYIdx, extGz,
                                gx, sliceYIdx - 1, gz, dy - 1, maxVerify, idx, placeYIdx, placeYOff);
                    } else if (hemiFace == Direction.UP) {
                        tryVerticalFallback(grid, size, area, height, rGrid, origYIdx,
                                hasValidExtInGrid, extGx, extYIdx, extGz,
                                gx, sliceYIdx + 1, gz, dy + 1, maxVerify, idx, placeYIdx, placeYOff);
                    } else {
                        if (!tryVerticalFallback(grid, size, area, height, rGrid, origYIdx,
                                hasValidExtInGrid, extGx, extYIdx, extGz,
                                gx, sliceYIdx + 1, gz, dy + 1, maxVerify, idx, placeYIdx, placeYOff)) {
                            tryVerticalFallback(grid, size, area, height, rGrid, origYIdx,
                                    hasValidExtInGrid, extGx, extYIdx, extGz,
                                    gx, sliceYIdx - 1, gz, dy - 1, maxVerify, idx, placeYIdx, placeYOff);
                        }
                    }
                }
            }
        }

        // Pass 2: Wall-aware 2D Manhattan BFS light simulation seeded from lamp block(s) or inherited vertical falloff
        if (!seedFromPrimary) {
            int qTail = 0;
            int startIdx = rGrid * size + rGrid;
            if (!sliceOpaque[startIdx] && peakLevel > (sim[startIdx] & 0xFF)) {
                sim[startIdx] = (byte) peakLevel;
                s.bfsQueue[qTail++] = startIdx;
            }
            if (hasValidExtInGrid && ey == 0) {
                int extIdx = extGx * size + extGz;
                if (!sliceOpaque[extIdx] && peakLevel > (sim[extIdx] & 0xFF)) {
                    sim[extIdx] = (byte) peakLevel;
                    s.bfsQueue[qTail++] = extIdx;
                }
            }
            if (qTail > 0) {
                drainManhattanBfs(s, size, 0, qTail);
            }
        } else {
            int qHead = 0;
            int qTail = 0;
            int qCap = s.bfsQueue.length;
            int yMin = Math.min(origYIdx, sliceYIdx);
            int yMax = Math.max(origYIdx, sliceYIdx);
            for (int gx = 0; gx < size; gx++) {
                int rowBase = gx * size;
                for (int gz = 0; gz < size; gz++) {
                    int idx = rowBase + gz;
                    if (sliceOpaque[idx]) {
                        continue;
                    }
                    int inherited = (s.primarySim[idx] & 0xFF) - absDy;
                    if (inherited <= 0) {
                        continue;
                    }
                    // Verify unobstructed vertical column purely inside flat byte[] grid3d
                    boolean colClear = true;
                    for (int yCheck = yMin + 1; yCheck < yMax; yCheck++) {
                        if (grid[yCheck * area + idx] >= CELL_OPAQUE) {
                            colClear = false;
                            break;
                        }
                    }
                    if (colClear && inherited > (sim[idx] & 0xFF)) {
                        sim[idx] = (byte) inherited;
                        if (qTail < qCap) {
                            s.bfsQueue[qTail++] = idx;
                        }
                    }
                }
            }
            drainManhattanBfs(s, size, qHead, qTail);
        }

        // Pass 3: Knight-lattice gain-packed greedy placement compensating Manhattan falloff with zero overshoot
        for (int iter = 0; iter < CIRCULAR_MAX_NODES_PER_SLICE; iter++) {
            int bestIdx = -1;
            int bestScore = Integer.MIN_VALUE;
            int bestPlaceLvl = 0;
            int bestEffLvl = 0;

            for (int gx = minGx; gx <= maxGx; gx++) {
                int dx = gx - rGrid;
                int rowBase = gx * size;
                for (int gz = minGz; gz <= maxGz; gz++) {
                    int idx = rowBase + gz;
                    if (placeYIdx[idx] < 0 || sliceOpaque[idx]) {
                        continue;
                    }
                    int t = target[idx] & 0xFF;
                    if (t < minReqLevel) {
                        continue;
                    }
                    int yOff = placeYOff[idx] & 0xFF;
                    int placeLvl = Math.min(peakLevel, t + yOff);
                    int effLvl = placeLvl - yOff;
                    int currentSim = sim[idx] & 0xFF;
                    if (effLvl <= currentSim) {
                        continue;
                    }

                    int gain = computeLocalCoverageGain(s, size, gx, gz, idx, currentSim, effLvl, t == peakLevel);
                    if (gain <= 0) {
                        continue;
                    }

                    // Knight's-move 5-cell cross lattice tie-breaker for peak core minimizes redundant core nodes
                    int dz = gz - rGrid;
                    int latticeBonus = (t == peakLevel && Math.floorMod(dx + 2 * dz, 5) == 0) ? 200 : 0;
                    int score = t * 100000 + gain * 1000 + latticeBonus + Math.round(dist[idx] * 10.0f);
                    if (score > bestScore) {
                        bestScore = score;
                        bestIdx = idx;
                        bestPlaceLvl = placeLvl;
                        bestEffLvl = effLvl;
                    }
                }
            }

            if (bestIdx < 0) {
                break;
            }

            int bestGx = bestIdx / size;
            int bestGz = bestIdx - bestGx * size;
            int wx = ox + (bestGx - rGrid);
            int wy = oy + (placeYIdx[bestIdx] + dyMin);
            int wz = oz + (bestGz - rGrid);

            long packedPos = BlockPos.asLong(wx, wy, wz);
            byte existing = outDesiredLights.get(packedPos);
            if (bestPlaceLvl > (existing & 0xFF)) {
                outDesiredLights.put(packedPos, (byte) bestPlaceLvl);
            }

            propagateManhattan2D(s, size, bestGx, bestGz, bestEffLvl);
        }
    }

    private static boolean isWallCapCell(byte[] grid, int size, int area, int gx, int yIdx, int gz) {
        if (yIdx <= 0) {
            return false;
        }
        int belowBase = (yIdx - 1) * area;
        int idx = gx * size + gz;
        if (grid[belowBase + idx] < CELL_OPAQUE) {
            return false;
        }
        // Continuous flat floor has opaque blocks on all 4 sides; a short wall/ledge cap has open air beside it
        if (gx > 0 && grid[belowBase + idx - size] < CELL_OPAQUE) return true;
        if (gx + 1 < size && grid[belowBase + idx + size] < CELL_OPAQUE) return true;
        if (gz > 0 && grid[belowBase + idx - 1] < CELL_OPAQUE) return true;
        if (gz + 1 < size && grid[belowBase + idx + 1] < CELL_OPAQUE) return true;
        return false;
    }

    private static boolean isNearShadowSeamOrOpenTopWall(byte[] grid, boolean[] los,
                                                         int size, int area, int height,
                                                         int gx, int yIdx, int gz) {
        int sliceBase = yIdx * area;
        int aboveBase = (yIdx + 1) * area;
        boolean hasAbove = (yIdx + 1 < height);

        for (int dir = 0; dir < 4; dir++) {
            int ox = (dir == 0) ? -1 : (dir == 1 ? 1 : 0);
            int oz = (dir == 2) ? -1 : (dir == 3 ? 1 : 0);
            int nx = gx + ox;
            int nz = gz + oz;
            if (nx < 0 || nx >= size || nz < 0 || nz >= size) {
                continue;
            }
            int ni = nx * size + nz;
            byte nCell = grid[sliceBase + ni];
            // Directly adjacent to a shadowed air cell (wall edge shadow seam)
            if (nCell < CELL_OPAQUE && !los[ni]) {
                return true;
            }
            // Directly against an open-top wall whose far side is shadowed air
            if (nCell >= CELL_OPAQUE && hasAbove && grid[aboveBase + ni] < CELL_OPAQUE) {
                int fx = nx + ox;
                int fz = nz + oz;
                if (fx >= 0 && fx < size && fz >= 0 && fz < size) {
                    int fi = fx * size + fz;
                    if (grid[sliceBase + fi] < CELL_OPAQUE && !los[fi]) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean tryVerticalFallback(byte[] grid, int size, int area, int height,
                                               int rGrid, int origYIdx,
                                               boolean hasExt, int extGx, int extYIdx, int extGz,
                                               int gx, int fbYIdx, int gz,
                                               int fbDy, int maxVerify, int idx,
                                               byte[] placeYIdx, byte[] placeYOff) {
        if (fbYIdx < 0 || fbYIdx >= height || Math.abs(fbDy) > maxVerify) {
            return false;
        }
        if (grid[fbYIdx * area + idx] != CELL_AIR) {
            return false;
        }
        if (isWallCapCell(grid, size, area, gx, fbYIdx, gz)) {
            return false;
        }
        if (!hasGridLineOfSight(grid, size, area, height, rGrid, origYIdx, rGrid,
                hasExt, extGx, extYIdx, extGz, gx, fbYIdx, gz)) {
            return false;
        }
        placeYIdx[idx] = (byte) fbYIdx;
        placeYOff[idx] = 1;
        return true;
    }

    private static boolean hasGridLineOfSight(byte[] grid, int size, int area, int height,
                                              int ox, int oy, int oz,
                                              boolean hasExt, int ex, int ey, int ez,
                                              int tx, int ty, int tz) {
        if (hasGridLineOfSight3D(grid, size, area, height, ox, oy, oz, tx, ty, tz)) {
            return true;
        }
        return hasExt && hasGridLineOfSight3D(grid, size, area, height, ex, ey, ez, tx, ty, tz);
    }

    /**
     * Exact 3D Amanatides-Woo voxel DDA running purely on the flat primitive {@code byte[]} opacity grid
     * with strict 2-axis and 3-axis anti-corner-squeeze checks (zero heap allocations, zero world lookups).
     */
    private static boolean hasGridLineOfSight3D(byte[] grid, int size, int area, int height,
                                                int sx, int sy, int sz,
                                                int tx, int ty, int tz) {
        if (sx == tx && sy == ty && sz == tz) {
            return true;
        }

        double dx = tx - sx;
        double dy = ty - sy;
        double dz = tz - sz;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1.0e-6) {
            return true;
        }
        dx /= len;
        dy /= len;
        dz /= len;

        int stepX = dx > 1.0e-7 ? 1 : (dx < -1.0e-7 ? -1 : 0);
        int stepY = dy > 1.0e-7 ? 1 : (dy < -1.0e-7 ? -1 : 0);
        int stepZ = dz > 1.0e-7 ? 1 : (dz < -1.0e-7 ? -1 : 0);

        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : 1.0e30;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : 1.0e30;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : 1.0e30;

        // Ray starts at voxel center (sx + 0.5, sy + 0.5, sz + 0.5) -> distance to first boundary is 0.5*tDelta
        double tMaxX = stepX != 0 ? 0.5 * tDeltaX : 1.0e30;
        double tMaxY = stepY != 0 ? 0.5 * tDeltaY : 1.0e30;
        double tMaxZ = stepZ != 0 ? 0.5 * tDeltaZ : 1.0e30;

        int vx = sx;
        int vy = sy;
        int vz = sz;
        int maxSteps = Math.abs(tx - sx) + Math.abs(ty - sy) + Math.abs(tz - sz) + 2;

        for (int step = 0; step < maxSteps; step++) {
            double minT = Math.min(tMaxX, Math.min(tMaxY, tMaxZ));
            boolean stepOnX = (stepX != 0) && (tMaxX <= minT + CORNER_TIE_EPS);
            boolean stepOnY = (stepY != 0) && (tMaxY <= minT + CORNER_TIE_EPS);
            boolean stepOnZ = (stepZ != 0) && (tMaxZ <= minT + CORNER_TIE_EPS);
            int axesStepped = (stepOnX ? 1 : 0) + (stepOnY ? 1 : 0) + (stepOnZ ? 1 : 0);

            if (axesStepped >= 2) {
                boolean bx = stepOnX && isGridCellBlocked(grid, size, area, height, vx + stepX, vy, vz);
                boolean by = stepOnY && isGridCellBlocked(grid, size, area, height, vx, vy + stepY, vz);
                boolean bz = stepOnZ && isGridCellBlocked(grid, size, area, height, vx, vy, vz + stepZ);
                if ((stepOnX && stepOnZ && bx && bz)
                        || (stepOnX && stepOnY && bx && by)
                        || (stepOnY && stepOnZ && by && bz)) {
                    return false;
                }
                if (axesStepped == 3) {
                    boolean bxy = isGridCellBlocked(grid, size, area, height, vx + stepX, vy + stepY, vz);
                    boolean bxz = isGridCellBlocked(grid, size, area, height, vx + stepX, vy, vz + stepZ);
                    boolean byz = isGridCellBlocked(grid, size, area, height, vx, vy + stepY, vz + stepZ);
                    if ((bx && byz) || (by && bxz) || (bz && bxy)) {
                        return false;
                    }
                }
            }

            if (stepOnX) { vx += stepX; tMaxX += tDeltaX; }
            if (stepOnY) { vy += stepY; tMaxY += tDeltaY; }
            if (stepOnZ) { vz += stepZ; tMaxZ += tDeltaZ; }

            if (isGridCellBlocked(grid, size, area, height, vx, vy, vz)) {
                return false;
            }
            if (vx == tx && vy == ty && vz == tz) {
                return true;
            }
        }
        return true;
    }

    private static boolean isGridCellBlocked(byte[] grid, int size, int area, int height, int x, int y, int z) {
        if (x < 0 || x >= size || z < 0 || z >= size || y < 0 || y >= height) {
            return true;
        }
        return grid[y * area + x * size + z] >= CELL_OPAQUE;
    }

    private static int computeLocalCoverageGain(CircularLightScratch s, int size,
                                                int gx, int gz, int idx,
                                                int currentSim, int effLvl, boolean isPeakBand) {
        byte[] req = s.req;
        byte[] sim = s.sim;
        boolean[] opaque = s.sliceOpaque;

        int gain = 0;
        int r0 = req[idx] & 0xFF;
        if (r0 > currentSim && effLvl >= r0) {
            gain += 4;
        }

        int nl1 = effLvl - 1;
        if (nl1 > 0) {
            if (gx > 0) {
                int ni = idx - size;
                if (!opaque[ni]) {
                    int rn = req[ni] & 0xFF;
                    if (rn > (sim[ni] & 0xFF) && nl1 >= rn) gain += 4;
                }
            }
            if (gx + 1 < size) {
                int ni = idx + size;
                if (!opaque[ni]) {
                    int rn = req[ni] & 0xFF;
                    if (rn > (sim[ni] & 0xFF) && nl1 >= rn) gain += 4;
                }
            }
            if (gz > 0) {
                int ni = idx - 1;
                if (!opaque[ni]) {
                    int rn = req[ni] & 0xFF;
                    if (rn > (sim[ni] & 0xFF) && nl1 >= rn) gain += 4;
                }
            }
            if (gz + 1 < size) {
                int ni = idx + 1;
                if (!opaque[ni]) {
                    int rn = req[ni] & 0xFF;
                    if (rn > (sim[ni] & 0xFF) && nl1 >= rn) gain += 4;
                }
            }
        }

        if (!isPeakBand) {
            int nl2 = effLvl - 2;
            if (nl2 > 0) {
                if (gx >= 2) {
                    int ni = idx - size * 2;
                    if (!opaque[ni]) {
                        int rn = req[ni] & 0xFF;
                        if (rn > (sim[ni] & 0xFF) && nl2 >= rn) gain += 2;
                    }
                }
                if (gx + 2 < size) {
                    int ni = idx + size * 2;
                    if (!opaque[ni]) {
                        int rn = req[ni] & 0xFF;
                        if (rn > (sim[ni] & 0xFF) && nl2 >= rn) gain += 2;
                    }
                }
                if (gz >= 2) {
                    int ni = idx - 2;
                    if (!opaque[ni]) {
                        int rn = req[ni] & 0xFF;
                        if (rn > (sim[ni] & 0xFF) && nl2 >= rn) gain += 2;
                    }
                }
                if (gz + 2 < size) {
                    int ni = idx + 2;
                    if (!opaque[ni]) {
                        int rn = req[ni] & 0xFF;
                        if (rn > (sim[ni] & 0xFF) && nl2 >= rn) gain += 2;
                    }
                }
                if (gx > 0 && gz > 0) {
                    int ni = idx - size - 1;
                    if (!opaque[ni]) {
                        int rn = req[ni] & 0xFF;
                        if (rn > (sim[ni] & 0xFF) && nl2 >= rn) gain += 2;
                    }
                }
                if (gx > 0 && gz + 1 < size) {
                    int ni = idx - size + 1;
                    if (!opaque[ni]) {
                        int rn = req[ni] & 0xFF;
                        if (rn > (sim[ni] & 0xFF) && nl2 >= rn) gain += 2;
                    }
                }
                if (gx + 1 < size && gz > 0) {
                    int ni = idx + size - 1;
                    if (!opaque[ni]) {
                        int rn = req[ni] & 0xFF;
                        if (rn > (sim[ni] & 0xFF) && nl2 >= rn) gain += 2;
                    }
                }
                if (gx + 1 < size && gz + 1 < size) {
                    int ni = idx + size + 1;
                    if (!opaque[ni]) {
                        int rn = req[ni] & 0xFF;
                        if (rn > (sim[ni] & 0xFF) && nl2 >= rn) gain += 2;
                    }
                }
            }
        }
        return gain;
    }

    private static void propagateManhattan2D(CircularLightScratch s, int size, int startGx, int startGz, int levelVal) {
        int startIdx = startGx * size + startGz;
        if (s.sliceOpaque[startIdx] || levelVal <= (s.sim[startIdx] & 0xFF)) {
            return;
        }
        s.sim[startIdx] = (byte) levelVal;
        s.bfsQueue[0] = startIdx;
        drainManhattanBfs(s, size, 0, 1);
    }

    private static void drainManhattanBfs(CircularLightScratch s, int size, int qHead, int qTail) {
        int[] queue = s.bfsQueue;
        int qCap = queue.length;
        byte[] sim = s.sim;
        boolean[] opaque = s.sliceOpaque;

        while (qHead < qTail) {
            int idx = queue[qHead++];
            int curLvl = sim[idx] & 0xFF;
            if (curLvl <= 1) {
                continue;
            }
            int nextLvl = curLvl - 1;
            int gx = idx / size;
            int gz = idx - gx * size;

            if (gx > 0) {
                int nIdx = idx - size;
                if (!opaque[nIdx] && nextLvl > (sim[nIdx] & 0xFF)) {
                    sim[nIdx] = (byte) nextLvl;
                    if (qTail < qCap) queue[qTail++] = nIdx;
                }
            }
            if (gx + 1 < size) {
                int nIdx = idx + size;
                if (!opaque[nIdx] && nextLvl > (sim[nIdx] & 0xFF)) {
                    sim[nIdx] = (byte) nextLvl;
                    if (qTail < qCap) queue[qTail++] = nIdx;
                }
            }
            if (gz > 0) {
                int nIdx = idx - 1;
                if (!opaque[nIdx] && nextLvl > (sim[nIdx] & 0xFF)) {
                    sim[nIdx] = (byte) nextLvl;
                    if (qTail < qCap) queue[qTail++] = nIdx;
                }
            }
            if (gz + 1 < size) {
                int nIdx = idx + 1;
                if (!opaque[nIdx] && nextLvl > (sim[nIdx] & 0xFF)) {
                    sim[nIdx] = (byte) nextLvl;
                    if (qTail < qCap) queue[qTail++] = nIdx;
                }
            }
        }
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
