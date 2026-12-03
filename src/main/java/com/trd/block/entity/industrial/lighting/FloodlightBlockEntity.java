package com.trd.block.entity.industrial.lighting;

import com.trd.api.industiral.energy.EnergyNetworkManager;
import com.trd.api.industiral.energy.IEnergyConnector;
import com.trd.api.industiral.energy.IEnergyReceiver;
import com.trd.block.basic.industrial.lighting.FloodlightBlock;
import com.trd.block.entity.ModBlockEntities;
import com.trd.block.entity.industrial.lighting.LampOpticsHelper.OpticalClass;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Industrial swiveling searchlight block entity with geometric-optics beam propagation.
 * Power consumption: 40 energy units/tick (40-unit buffer).
 * Dual-axis gimbal: smooth 360° Yaw rotation and -75° to +90° Pitch tilting.
 *
 * Single source of truth for beam origin & direction ({@link #getBeamOrigin} / {@link #getBeamDirection} /
 * {@link #composeMountQuaternion}) ensures 100% alignment between the visual volumetric cone and placed light nodes
 * across all 6 mounting orientations (floor, ceiling, and all 4 walls).
 */
public class FloodlightBlockEntity extends BlockEntity implements IEnergyReceiver, IEnergyConnector {

    public static final long CONSUMPTION = 40L;
    public static final long MAX_ENERGY = 40L;
    public static final long RECEIVE_SPEED = 40L;
    public static final int MAX_BEAM_DISTANCE = 50;
    public static final int MAX_DISTANCE = MAX_BEAM_DISTANCE;

    public static final float MAX_YAW_SPEED = 6.0f;   // degrees per tick
    public static final float MAX_PITCH_SPEED = 5.0f; // degrees per tick

    // Shared Floodlight 2.0 geometry constants (single source of truth for BE optics & BER renderer)
    public static final float DRUM_PIVOT_Y = 0.6200f;
    public static final float LENS_LOCAL_Z = 0.3200f;
    public static final float LENS_FORWARD_OFFSET = 0.5000f - LENS_LOCAL_Z; // 0.18 blocks forward of trunnion pivot
    public static final float LENS_VISUAL_RADIUS = 0.22f; // Matches Floodlight 2.0 circular lens aperture

    // Pre-allocated mount face quaternions matching blockstates/floodlight.json BlockModelRotation (pure JOML, server+client safe)
    private static final Quaternionf ROT_X_NEG_180 = new Quaternionf().rotateX((float) Math.toRadians(-180.0));
    private static final Quaternionf ROT_X_NEG_90  = new Quaternionf().rotateX((float) Math.toRadians(-90.0));
    private static final Quaternionf ROT_Y_NEG_90  = new Quaternionf().rotateY((float) Math.toRadians(-90.0));
    private static final Quaternionf ROT_Y_NEG_180 = new Quaternionf().rotateY((float) Math.toRadians(-180.0));
    private static final Quaternionf ROT_Y_NEG_270 = new Quaternionf().rotateY((float) Math.toRadians(-270.0));

    // Optics constants (shared by server lighting & client volumetric beam renderer)
    public static final int SECTOR_COUNT = 8;
    public static final float CONE_DIVERGENCE_TAN = 0.14054f; // Exact tan(8.0°): cohesive industrial searchlight spread
    private static final int TOTAL_RAYS = 1 + SECTOR_COUNT;   // 1 center + 8 symmetric outer rays at 45° increments
    private static final int OPTICS_REVALIDATE_INTERVAL = 20; // Staggered 20-tick server validation
    private static final int CLIENT_OPTICS_INTERVAL = 10;     // Lightweight staggered client sync validation (zero alloc)
    private static final float LIGHT_SAMPLE_STEP = 2.0f;      // Strict 2.0-block axial sampling along every surviving ray
    private static final float OUTER_RAY_LIGHT_SCALE = 0.90f; // Cohesive Gaussian edge weighting (never brighter than center)
    private static final float FLOOR_APRON_DISTANCE = 16.0f;  // Smooth taper for lone upper rim rays past floor touchdown
    private static final int MAX_BOUNCES = 2;
    private static final float MIN_BOUNCE_ENERGY = 0.14f;
    private static final float MIN_SPECULAR_REFLECTIVITY = 0.45f; // Strictly high-reflectivity opaque surfaces (packed/blue ice, metals, quartz, glazed)
    private static final float MAX_REFLECTED_DISTANCE = 28.0f;
    private static final float LENS_APERTURE_RADIUS = 0.17f;
    private static final float REFRACTIVE_INDEX_AIR = 1.00f;
    private static final float REFRACTIVE_INDEX_WATER = 1.33f;
    private static final float REFRACTIVE_INDEX_ICE = 1.31f;
    private static final double WATER_ABSORPTION_COEFF = 0.085; // Beer-Lambert alpha per block in water
    private static final double ICE_ABSORPTION_COEFF = 0.140;   // Beer-Lambert alpha per block in clear ice

    private static final float[] SECTOR_COS = new float[SECTOR_COUNT];
    private static final float[] SECTOR_SIN = new float[SECTOR_COUNT];

    static {
        for (int k = 0; k < SECTOR_COUNT; k++) {
            double ang = (2.0 * Math.PI * k) / SECTOR_COUNT;
            SECTOR_COS[k] = (float) Math.cos(ang);
            SECTOR_SIN[k] = (float) Math.sin(ang);
        }
    }

    private long energyStored = 0L;

    // Tracks currently placed LightBlock positions -> last written level for zero-flicker diff-only updates
    private final Map<BlockPos, Integer> activeLightLevels = new HashMap<>(64);
    private int currentLightLevel = 0;
    private float beamDistance = 50.0f;
    private float centerDistance = 50.0f;
    public final float[] sectorDistances = new float[SECTOR_COUNT];

    // Synced secondary reflected volumetric beam (high-reflectivity packed_ice/blue_ice/metal/quartz/glazed hit)
    public boolean hasReflectedBeam = false;
    public float reflOriginX, reflOriginY, reflOriginZ; // Offset relative to worldPosition
    public float reflDirX, reflDirY, reflDirZ;          // Unit world-space reflected direction
    public float reflDistance = 0.0f;
    public float reflIntensity = 0.0f;
    public float reflIncidentDistance = 0.0f;           // Incident distance to mirror face (scales reflected cone start width)

    private int warmupTicks = 0;
    private int cooldownTicks = 0;
    private boolean raycastDirty = true;

    // Smooth gimbal orientation angles (in degrees)
    public float yaw = 0.0f;
    public float prevYaw = 0.0f;
    public float targetYaw = 0.0f;

    public float pitch = 0.0f;
    public float prevPitch = 0.0f;
    public float targetPitch = 0.0f;

    private float lastRaycastYaw = -999.0f;
    private float lastRaycastPitch = -999.0f;
    private float lastClientOpticsYaw = -999.0f;
    private float lastClientOpticsPitch = -999.0f;

    // Pre-allocated scratch buffers reused on every optics solve (zero steady-state GC overhead)
    private final float[][] scratchRayEnergy = new float[TOTAL_RAYS][MAX_DISTANCE + 1];
    private final Map<Long, Integer> scratchSecondaryLights = new HashMap<>(128);
    private final Map<BlockPos, Integer> scratchDesiredLights = new HashMap<>(512);
    private final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos scratchBouncePos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos scratchFloorPos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos scratchPlacedPos = new BlockPos.MutableBlockPos();
    private final Quaternionf scratchFrameQuat = new Quaternionf();
    private final Vector3f scratchOrigin = new Vector3f();
    private final Vector3f scratchForward = new Vector3f();
    private final Vector3f scratchRight = new Vector3f();
    private final Vector3f scratchUp = new Vector3f();
    private final Vector3f scratchVec = new Vector3f();
    private final float[] prevSectorSnapshot = new float[SECTOR_COUNT];
    private boolean centerHitFloor = false;

    // Reflection vote accumulator reused per optics update
    private float reflVoteWeight;
    private float reflSumOx, reflSumOy, reflSumOz;
    private float reflSumDx, reflSumDy, reflSumDz;
    private float reflSumDist;
    private float reflSumIntensity;
    private float reflSumIncidentDist;
    private final AABB cachedRenderBoundingBox;

    public FloodlightBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.FLOODLIGHT_BE.get(), pos, state);
        Arrays.fill(this.sectorDistances, (float) MAX_DISTANCE);
        // Generously encloses full 50-block 8° cone + 28-block specular reflected segments (zero frustum pop)
        this.cachedRenderBoundingBox = new AABB(pos).inflate(84.0);
    }

    // ==================== SINGLE SOURCE OF TRUTH FOR BEAM FRAME ====================

    /**
     * Composes the exact mount-face quaternion matching {@code blockstates/floodlight.json} BlockModelRotation.
     * Shared by both server optics and client {@code FloodlightBlockEntityRenderer} (single source of truth).
     */
    public static Quaternionf composeMountQuaternion(Direction mountFace, Quaternionf out) {
        out.identity();
        switch (mountFace) {
            case DOWN -> out.mul(ROT_X_NEG_180);
            case NORTH -> out.mul(ROT_X_NEG_90);
            case SOUTH -> out.mul(ROT_Y_NEG_180).mul(ROT_X_NEG_90);
            case WEST -> out.mul(ROT_Y_NEG_270).mul(ROT_X_NEG_90);
            case EAST -> out.mul(ROT_Y_NEG_90).mul(ROT_X_NEG_90);
            default -> {}
        }
        return out;
    }

    /**
     * Composes the full drum-to-world orientation quaternion: {@code MountFace * Yaw(180 - yaw) * Pitch(+pitch)}.
     * Identical multiplication order to {@link com.trd.client.render.ber.FloodlightBlockEntityRenderer}.
     */
    public static Quaternionf composeDrumQuaternion(Direction mountFace, float yawDeg, float pitchDeg, Quaternionf out) {
        composeMountQuaternion(mountFace, out);
        out.rotateY((float) Math.toRadians(180.0f - yawDeg));
        out.rotateX((float) Math.toRadians(pitchDeg));
        return out;
    }

    /**
     * Shared deterministic helper: writes the world-space beam lens aperture origin into {@code outOrigin}.
     */
    public static Vector3f getBeamOrigin(BlockPos pos, Direction mountFace, float yawDeg, float pitchDeg,
                                         Quaternionf scratchQuat, Vector3f outOrigin) {
        // 1. Trunnion pivot offset relative to block center (0, DRUM_PIVOT_Y - 0.5, 0) rotated by mountFace
        composeMountQuaternion(mountFace, scratchQuat);
        outOrigin.set(0.0f, DRUM_PIVOT_Y - 0.5f, 0.0f);
        scratchQuat.transform(outOrigin);
        float px = pos.getX() + 0.5f + outOrigin.x;
        float py = pos.getY() + 0.5f + outOrigin.y;
        float pz = pos.getZ() + 0.5f + outOrigin.z;

        // 2. Front lens aperture sits LENS_FORWARD_OFFSET along local -Z from the trunnion pivot
        composeDrumQuaternion(mountFace, yawDeg, pitchDeg, scratchQuat);
        outOrigin.set(0.0f, 0.0f, -LENS_FORWARD_OFFSET);
        scratchQuat.transform(outOrigin);
        outOrigin.add(px, py, pz);
        return outOrigin;
    }

    /**
     * Shared deterministic helper: writes the unit world-space beam forward direction into {@code outDir}.
     */
    public static Vector3f getBeamDirection(Direction mountFace, float yawDeg, float pitchDeg,
                                            Quaternionf scratchQuat, Vector3f outDir) {
        composeDrumQuaternion(mountFace, yawDeg, pitchDeg, scratchQuat);
        outDir.set(0.0f, 0.0f, -1.0f);
        scratchQuat.transform(outDir);
        outDir.normalize();
        return outDir;
    }

    /**
     * Shared deterministic helper: computes exact orthonormal drum basis (forward = -Z, right = +X, up = +Y)
     * in world space matching the volumetric cone's 32 angular slices bit-for-bit.
     */
    public static void computeBeamBasis(Direction mountFace, float yawDeg, float pitchDeg,
                                        Quaternionf scratchQuat,
                                        Vector3f outForward, Vector3f outRight, Vector3f outUp) {
        composeDrumQuaternion(mountFace, yawDeg, pitchDeg, scratchQuat);
        outForward.set(0.0f, 0.0f, -1.0f);
        scratchQuat.transform(outForward).normalize();
        outRight.set(1.0f, 0.0f, 0.0f);
        scratchQuat.transform(outRight).normalize();
        outUp.set(0.0f, 1.0f, 0.0f);
        scratchQuat.transform(outUp).normalize();
    }

    public void markRaycastDirty() {
        this.raycastDirty = true;
    }

    public float getBeamDistance() {
        return beamDistance;
    }

    public float getCenterDistance() {
        return centerDistance;
    }

    public int getCurrentLightLevel() {
        return currentLightLevel;
    }

    public int getEffectiveLightLevel() {
        if (currentLightLevel > 0) return currentLightLevel;
        BlockState state = getBlockState();
        return (state.hasProperty(FloodlightBlock.LIT) && state.getValue(FloodlightBlock.LIT)) ? 15 : 0;
    }

    // ==================== ORIENTATION CONTROL ====================

    public void setTargetOrientation(float targetYaw, float targetPitch) {
        this.targetYaw = Mth.wrapDegrees(targetYaw);
        this.targetPitch = Mth.clamp(targetPitch, -75.0f, 90.0f);
        this.raycastDirty = true;
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    public void tickRotation() {
        this.prevYaw = this.yaw;
        this.prevPitch = this.pitch;

        float yawDiff = Mth.wrapDegrees(this.targetYaw - this.yaw);
        if (Math.abs(yawDiff) > 0.01f) {
            float step = Mth.clamp(yawDiff, -MAX_YAW_SPEED, MAX_YAW_SPEED);
            this.yaw = Mth.wrapDegrees(this.yaw + step);
        } else {
            this.yaw = this.targetYaw;
        }

        float pitchDiff = this.targetPitch - this.pitch;
        if (Math.abs(pitchDiff) > 0.01f) {
            float step = Mth.clamp(pitchDiff, -MAX_PITCH_SPEED, MAX_PITCH_SPEED);
            this.pitch = Mth.clamp(this.pitch + step, -75.0f, 90.0f);
        } else {
            this.pitch = this.targetPitch;
        }
    }

    public void clientTick(Level level, BlockPos pos, BlockState state) {
        tickRotation();

        boolean isLit = state.hasProperty(FloodlightBlock.LIT) && state.getValue(FloodlightBlock.LIT);
        if (!isLit) {
            return;
        }
        boolean rotChanged = Math.abs(this.yaw - this.lastClientOpticsYaw) > 1.5f
                || Math.abs(this.pitch - this.lastClientOpticsPitch) > 1.5f;
        boolean staggered = ((level.getGameTime() + (pos.hashCode() & 0x7FFFFFFF)) % CLIENT_OPTICS_INTERVAL) == 0L;
        if (rotChanged || staggered) {
            this.lastClientOpticsYaw = this.yaw;
            this.lastClientOpticsPitch = this.pitch;
            solveBeamOptics(level, pos, state, false);
        }
    }

    // ==================== BASE PORT CONNECTION ====================

    public Direction getConnectionSide() {
        BlockState state = getBlockState();
        if (state.hasProperty(FloodlightBlock.MOUNT_FACE)) {
            return state.getValue(FloodlightBlock.MOUNT_FACE).getOpposite();
        }
        return Direction.DOWN;
    }

    public Direction getActiveConnectionSide() {
        return getConnectionSide();
    }

    // ==================== TICKER & THERMAL INERTIA ====================

    public void serverTick(ServerLevel level, BlockPos pos, BlockState state) {
        tickRotation();

        boolean hasPower = this.energyStored >= CONSUMPTION;
        this.energyStored = 0L;
        setChanged();

        int prevLightLevel = this.currentLightLevel;
        if (hasPower) {
            this.cooldownTicks = 0;
            this.warmupTicks++;
            if (this.warmupTicks == 1) {
                this.currentLightLevel = 5;
            } else if (this.warmupTicks == 2) {
                this.currentLightLevel = 10;
            } else {
                this.currentLightLevel = 15;
            }
        } else {
            this.warmupTicks = 0;
            if (this.currentLightLevel > 0) {
                this.cooldownTicks++;
                if (this.cooldownTicks % 2 == 0) {
                    this.currentLightLevel = Math.max(0, this.currentLightLevel - 5);
                }
                if (this.cooldownTicks >= 6) {
                    this.currentLightLevel = 0;
                }
            } else {
                this.cooldownTicks = 0;
            }
        }

        boolean lightLevelChanged = (prevLightLevel != this.currentLightLevel);
        if (lightLevelChanged) {
            this.raycastDirty = true;
        }

        boolean shouldBeLit = this.currentLightLevel > 0;
        boolean wasLit = state.getValue(FloodlightBlock.LIT);

        if (wasLit != shouldBeLit) {
            state = state.setValue(FloodlightBlock.LIT, shouldBeLit);
            level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            this.raycastDirty = true;
        }

        boolean rotChanged = Math.abs(this.yaw - this.lastRaycastYaw) > 2.0f
                || Math.abs(this.pitch - this.lastRaycastPitch) > 2.0f;

        if (shouldBeLit) {
            boolean staggeredTick = ((level.getGameTime() + (pos.hashCode() & 0x7FFFFFFF)) % OPTICS_REVALIDATE_INTERVAL) == 0L;
            if (this.raycastDirty || rotChanged || staggeredTick) {
                this.raycastDirty = false;
                this.lastRaycastYaw = this.yaw;
                this.lastRaycastPitch = this.pitch;
                updateBeamOptics(level, pos, state);
            }
        } else {
            cleanupAllLightBlocks(level);
        }

        if (lightLevelChanged || Math.abs(this.prevYaw - this.yaw) > 0.05f || Math.abs(this.prevPitch - this.pitch) > 0.05f) {
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
        }
    }

    // ==================== SHARED DETERMINISTIC GEOMETRIC OPTICS SOLVER ====================

    /**
     * Server-side optics + light footprint update: runs the exact same {@link #solveBeamOptics} helper
     * used by the client, places diff-only {@link Blocks#LIGHT} nodes at tight 2-block axial spacing,
     * and syncs optical changes to clients.
     */
    private void updateBeamOptics(ServerLevel level, BlockPos pos, BlockState state) {
        // Snapshot previous optics for minimal client sync
        float prevBeamDist = this.beamDistance;
        float prevCenterDist = this.centerDistance;
        boolean prevHasRefl = this.hasReflectedBeam;
        float prevReflOx = this.reflOriginX, prevReflOy = this.reflOriginY, prevReflOz = this.reflOriginZ;
        float prevReflDx = this.reflDirX, prevReflDy = this.reflDirY, prevReflDz = this.reflDirZ;
        float prevReflDist = this.reflDistance;
        float prevReflInt = this.reflIntensity;
        System.arraycopy(this.sectorDistances, 0, this.prevSectorSnapshot, 0, SECTOR_COUNT);

        solveBeamOptics(level, pos, state, true);

        // ==================== MONOTONIC 2-BLOCK PER-RAY GROUND & AIR LIGHT DISTRIBUTION ====================
        // Place light nodes at strict 2.0-block intervals directly along EVERY surviving ray's true 3D path
        // (with unobstructed 1-3 block floor projection on shallow beams, mid-cone fill, strict Math.max merging,
        // and no arbitrary node cap), so shallow pitches produce a seamless monotonic carpet with zero dark valleys.
        float warmupRatio = this.currentLightLevel / 15.0f;
        depositPrimaryRayLights(level, pos, warmupRatio);

        // Strict Math.max merge of refracted (water/clear-ice Snell), reflected (packed_ice/blue_ice/metal), and impact nodes
        for (Map.Entry<Long, Integer> entry : scratchSecondaryLights.entrySet()) {
            int lvl = Mth.clamp(Math.round(entry.getValue() * warmupRatio), 1, 15);
            BlockPos bp = BlockPos.of(entry.getKey());
            if (!tryMergeOpenLight(level, pos, bp.getX(), bp.getY(), bp.getZ(), lvl)) {
                tryMergeOpenLight(level, pos, bp.getX(), bp.getY() + 1, bp.getZ(), lvl);
            }
        }

        // Zero-flicker diff-only world reconciliation: only touch blocks added, removed, or whose level changed!
        Iterator<Map.Entry<BlockPos, Integer>> it = activeLightLevels.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, Integer> placed = it.next();
            if (!scratchDesiredLights.containsKey(placed.getKey())) {
                removeLightAt(level, placed.getKey());
                it.remove();
            }
        }
        for (Map.Entry<BlockPos, Integer> entry : scratchDesiredLights.entrySet()) {
            BlockPos targetPos = entry.getKey();
            int desiredLvl = entry.getValue();
            Integer prevLvl = activeLightLevels.get(targetPos);
            if (prevLvl == null || prevLvl.intValue() != desiredLvl) {
                if (placeOrUpdateLight(level, targetPos, desiredLvl)) {
                    activeLightLevels.put(targetPos, desiredLvl);
                }
            }
        }
        setChanged();

        // Sync to clients whenever ANY optical distance or reflected beam parameter visibly changed
        boolean opticsChanged = Math.abs(this.beamDistance - prevBeamDist) > 0.08f
                || Math.abs(this.centerDistance - prevCenterDist) > 0.08f
                || this.hasReflectedBeam != prevHasRefl
                || Math.abs(this.reflDistance - prevReflDist) > 0.15f
                || Math.abs(this.reflIntensity - prevReflInt) > 0.05f
                || (this.hasReflectedBeam && (
                        Math.abs(this.reflOriginX - prevReflOx) > 0.15f
                        || Math.abs(this.reflOriginY - prevReflOy) > 0.15f
                        || Math.abs(this.reflOriginZ - prevReflOz) > 0.15f
                        || Math.abs(this.reflDirX - prevReflDx) > 0.05f
                        || Math.abs(this.reflDirY - prevReflDy) > 0.05f
                        || Math.abs(this.reflDirZ - prevReflDz) > 0.05f));
        if (!opticsChanged) {
            for (int k = 0; k < SECTOR_COUNT; k++) {
                if (Math.abs(this.sectorDistances[k] - this.prevSectorSnapshot[k]) > 0.12f) {
                    opticsChanged = true;
                    break;
                }
            }
        }
        if (opticsChanged) {
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
        }
    }

    /**
     * Single deterministic geometric-optics ray solver shared by BOTH server ({@code collectLights = true})
     * and client ({@code collectLights = false}) so volumetric beam clipping, specular reflections, and
     * ground illumination never disagree.
     */
    private float solveBeamOptics(Level level, BlockPos pos, BlockState state, boolean collectLights) {
        Direction mountFace = state.hasProperty(FloodlightBlock.MOUNT_FACE)
                ? state.getValue(FloodlightBlock.MOUNT_FACE)
                : Direction.UP;

        // Single source of truth: exact lens origin & orthonormal basis matching visual volumetric cone
        getBeamOrigin(pos, mountFace, this.yaw, this.pitch, scratchFrameQuat, scratchOrigin);
        computeBeamBasis(mountFace, this.yaw, this.pitch, scratchFrameQuat, scratchForward, scratchRight, scratchUp);

        double originX = scratchOrigin.x;
        double originY = scratchOrigin.y;
        double originZ = scratchOrigin.z;
        double fwdX = scratchForward.x;
        double fwdY = scratchForward.y;
        double fwdZ = scratchForward.z;

        // Clear reusable scratch buffers
        if (collectLights) {
            for (int r = 0; r < TOTAL_RAYS; r++) {
                Arrays.fill(scratchRayEnergy[r], 0.0f);
            }
            scratchSecondaryLights.clear();
            scratchDesiredLights.clear();
        }
        this.centerHitFloor = false;
        this.reflVoteWeight = 0.0f;
        this.reflSumOx = this.reflSumOy = this.reflSumOz = 0.0f;
        this.reflSumDx = this.reflSumDy = this.reflSumDz = 0.0f;
        this.reflSumDist = 0.0f;
        this.reflSumIntensity = 0.0f;
        this.reflSumIncidentDist = 0.0f;

        FluidState startFluid = level.getFluidState(pos);
        float initialN = (startFluid.is(Fluids.WATER) || startFluid.is(Fluids.FLOWING_WATER))
                ? REFRACTIVE_INDEX_WATER : REFRACTIVE_INDEX_AIR;

        // Ray 0: Exact center optical axis (weight 0.20)
        this.centerDistance = traceOpticalRay(
                level, pos,
                originX, originY, originZ,
                fwdX, fwdY, fwdZ,
                1.0f, 0.20f, 0.0f, MAX_DISTANCE, 0, initialN,
                collectLights ? 0 : -2, collectLights
        );

        // Rays 1..8: Strictly symmetric 8 outer cone rays at 45° increments with 8.0° half-angle (weight 0.10 each)
        float maxReach = this.centerDistance;
        for (int k = 0; k < SECTOR_COUNT; k++) {
            float ca = SECTOR_COS[k];
            float sa = SECTOR_SIN[k];

            double offX = scratchRight.x * ca + scratchUp.x * sa;
            double offY = scratchRight.y * ca + scratchUp.y * sa;
            double offZ = scratchRight.z * ca + scratchUp.z * sa;

            double rx = originX + offX * LENS_APERTURE_RADIUS;
            double ry = originY + offY * LENS_APERTURE_RADIUS;
            double rz = originZ + offZ * LENS_APERTURE_RADIUS;

            scratchVec.set(
                    (float) (fwdX + offX * CONE_DIVERGENCE_TAN),
                    (float) (fwdY + offY * CONE_DIVERGENCE_TAN),
                    (float) (fwdZ + offZ * CONE_DIVERGENCE_TAN)
            ).normalize();

            float sDist = traceOpticalRay(
                    level, pos,
                    rx, ry, rz,
                    scratchVec.x(), scratchVec.y(), scratchVec.z(),
                    1.0f, 0.10f, 0.0f, MAX_DISTANCE, 0, initialN,
                    collectLights ? (k + 1) : -2, collectLights
            );
            this.sectorDistances[k] = sDist;
            if (sDist > maxReach) {
                maxReach = sDist;
            }
        }
        this.beamDistance = maxReach;

        // Aggregate secondary specular reflected beam (packed_ice / blue_ice / polished metals / smooth quartz / glazed terracotta)
        if (this.reflVoteWeight >= 0.10f) {
            float invW = 1.0f / this.reflVoteWeight;
            float rdx = this.reflSumDx * invW;
            float rdy = this.reflSumDy * invW;
            float rdz = this.reflSumDz * invW;
            float rLen = Mth.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
            if (rLen > 0.25f) {
                this.hasReflectedBeam = true;
                this.reflOriginX = (this.reflSumOx * invW) - pos.getX();
                this.reflOriginY = (this.reflSumOy * invW) - pos.getY();
                this.reflOriginZ = (this.reflSumOz * invW) - pos.getZ();
                this.reflDirX = rdx / rLen;
                this.reflDirY = rdy / rLen;
                this.reflDirZ = rdz / rLen;
                this.reflDistance = this.reflSumDist * invW;
                this.reflIncidentDistance = this.reflSumIncidentDist * invW;
                this.reflIntensity = Mth.clamp(
                        (this.reflSumIntensity * invW) * Math.min(1.0f, 0.35f + this.reflVoteWeight * 1.15f),
                        0.0f, 1.0f
                );
            } else {
                clearReflectedBeamState();
            }
        } else {
            clearReflectedBeamState();
        }
        return maxReach;
    }

    private void clearReflectedBeamState() {
        this.hasReflectedBeam = false;
        this.reflDistance = 0.0f;
        this.reflIntensity = 0.0f;
        this.reflIncidentDistance = 0.0f;
    }

    /**
     * Samples and merges light nodes at strict 2.0-block intervals directly along the center ray and all 8
     * surviving outer cone rays' true 3D trajectories (strictly before each ray's hard optical hit distance),
     * with unobstructed 1-3 block vertical floor projection on shallow/downward beams and mid-cone fill.
     */
    private void depositPrimaryRayLights(ServerLevel level, BlockPos selfPos, float warmupRatio) {
        double originX = scratchOrigin.x;
        double originY = scratchOrigin.y;
        double originZ = scratchOrigin.z;
        double fwdX = scratchForward.x;
        double fwdY = scratchForward.y;
        double fwdZ = scratchForward.z;

        // 1. Center optical axis (ray 0): full brightness LEVEL 15 across first 60%, monotonic taper 15 -> 1 across final 40%
        float centerMaxT = Math.min((float) MAX_DISTANCE, this.centerDistance - 0.15f);
        if (centerMaxT >= 0.75f) {
            float t = Math.min(1.5f, centerMaxT);
            while (true) {
                float energy = samplePrimaryRayEnergy(0, t);
                int lvl = computeRayLightLevel(t, energy, false, false, warmupRatio);
                if (lvl > 0) {
                    putDesiredLightWithFloorProjection(
                            level, selfPos,
                            originX + fwdX * t, originY + fwdY * t, originZ + fwdZ * t,
                            fwdX, fwdY, fwdZ, lvl
                    );
                }
                if (t >= centerMaxT - 1.0e-3f) {
                    break;
                }
                t = Math.min(centerMaxT, t + LIGHT_SAMPLE_STEP);
            }
        }

        // 2. All 8 outer 8.0° cone rays along their exact 3D paths (never diving underground when center hits floor!)
        for (int k = 0; k < SECTOR_COUNT; k++) {
            float rayMaxT = Math.min((float) MAX_DISTANCE, this.sectorDistances[k] - 0.15f);
            if (rayMaxT < 1.0f) {
                continue;
            }

            float ca = SECTOR_COS[k];
            float sa = SECTOR_SIN[k];
            double offX = scratchRight.x * ca + scratchUp.x * sa;
            double offY = scratchRight.y * ca + scratchUp.y * sa;
            double offZ = scratchRight.z * ca + scratchUp.z * sa;

            double rx = originX + offX * LENS_APERTURE_RADIUS;
            double ry = originY + offY * LENS_APERTURE_RADIUS;
            double rz = originZ + offZ * LENS_APERTURE_RADIUS;

            scratchVec.set(
                    (float) (fwdX + offX * CONE_DIVERGENCE_TAN),
                    (float) (fwdY + offY * CONE_DIVERGENCE_TAN),
                    (float) (fwdZ + offZ * CONE_DIVERGENCE_TAN)
            ).normalize();
            double rdx = scratchVec.x();
            double rdy = scratchVec.y();
            double rdz = scratchVec.z();

            float t = Math.min(1.5f, rayMaxT);
            while (true) {
                float energy = samplePrimaryRayEnergy(k + 1, t);
                int lvl = computeRayLightLevel(t, energy, true, true, warmupRatio);
                if (lvl > 0) {
                    double wx = rx + rdx * t;
                    double wy = ry + rdy * t;
                    double wz = rz + rdz * t;

                    boolean centerAliveHere = (t <= centerMaxT);
                    if (centerAliveHere) {
                        // Cohesive cone fill: pull outer tip organically inward as level fades (zero detached side wings)
                        float rCone = LENS_APERTURE_RADIUS + t * CONE_DIVERGENCE_TAN;
                        double cx = originX + fwdX * t;
                        double cy = originY + fwdY * t;
                        double cz = originZ + fwdZ * t;

                        if (lvl >= 4) {
                            // Intermediate mid-cone node guarantees lateral spacing <= 2.2 blocks all the way downrange
                            if (rCone > 2.20f) {
                                putDesiredLightWithFloorProjection(
                                        level, selfPos,
                                        0.5 * (cx + wx), 0.5 * (cy + wy), 0.5 * (cz + wz),
                                        rdx, rdy, rdz, lvl
                                );
                            }
                            float maxLateral = Math.min(rCone, Math.min(3.80f, (lvl - 3) * 0.42f));
                            if (maxLateral >= 0.65f) {
                                float blend = Mth.clamp(maxLateral / Math.max(0.01f, rCone), 0.0f, 1.0f);
                                putDesiredLightWithFloorProjection(
                                        level, selfPos,
                                        cx + (wx - cx) * blend, cy + (wy - cy) * blend, cz + (wz - cz) * blend,
                                        rdx, rdy, rdz, lvl
                                );
                            }
                        }
                    } else {
                        // Center ray already touched down on floor (e.g., Pitch -10°) or hit a narrow pillar:
                        // deposit smoothly along this surviving outer ray's exact 3D trajectory above the ground!
                        putDesiredLightWithFloorProjection(level, selfPos, wx, wy, wz, rdx, rdy, rdz, lvl);
                    }
                }
                if (t >= rayMaxT - 1.0e-3f) {
                    break;
                }
                t = Math.min(rayMaxT, t + LIGHT_SAMPLE_STEP);
            }
        }
    }

    private float samplePrimaryRayEnergy(int rayIdx, float dist) {
        float[] row = scratchRayEnergy[rayIdx];
        int idx = Mth.clamp((int) Math.floor(dist), 0, MAX_DISTANCE);
        float e = row[idx];
        if (e <= 0.0f && idx + 1 <= MAX_DISTANCE) {
            e = row[idx + 1];
        }
        if (e <= 0.0f && idx > 0) {
            e = row[idx - 1];
        }
        return e;
    }

    /**
     * Unified strictly monotonic light-level function used by BOTH in-flight ray nodes AND surface impact nodes
     * so a far grazing ground-hit point can NEVER spike brighter than the incoming mid-beam trajectory.
     */
    private int computeRayLightLevel(float dist, float energy, boolean isOuterRay, boolean applyFloorApron, float warmupRatio) {
        if (energy <= 0.03f || dist > MAX_DISTANCE) {
            return 0;
        }
        float base = computeSearchlightBaseLevel(dist);
        float energyScale = (float) Math.pow(Mth.clamp(energy, 0.0f, 1.0f), 0.55);
        float radialScale = isOuterRay ? OUTER_RAY_LIGHT_SCALE : 1.0f;
        float apronScale = 1.0f;
        if (isOuterRay && applyFloorApron && this.centerHitFloor && dist > this.centerDistance) {
            float beyond = dist - this.centerDistance;
            if (beyond >= FLOOR_APRON_DISTANCE) {
                return 0;
            }
            apronScale = 1.0f - (beyond / FLOOR_APRON_DISTANCE);
        }
        float raw = base * energyScale * radialScale * apronScale * warmupRatio;
        if (raw < 0.5f) {
            return 0;
        }
        return Mth.clamp(Math.round(raw), 1, 15);
    }

    /**
     * Strictly monotonic searchlight distance attenuation curve:
     * - Full LEVEL 15 across the first 60% of open-air throw (0..30 blocks)
     * - Smooth linear step-by-step taper from 15 down to 1 across the final 40% (30..50 blocks)
     */
    private static float computeSearchlightBaseLevel(float dist) {
        if (dist <= 30.0f) {
            return 15.0f;
        }
        float farFrac = Mth.clamp((dist - 30.0f) / (MAX_DISTANCE - 30.0f), 0.0f, 1.0f);
        return Mth.lerp(farFrac, 15.0f, 1.0f);
    }

    /**
     * Places a beam light node at (wx, wy, wz) with adjacent open-air fallback, and on shallow/downward beams
     * ({@code rayDy <= 0.12}) projects through 1-3 blocks of unobstructed open air straight down onto a solid
     * floor beneath the beam so elevated mid-beam nodes never create a vertical Manhattan dark trough before
     * a grazing touchdown point.
     */
    private void putDesiredLightWithFloorProjection(ServerLevel level, BlockPos selfPos,
                                                    double wx, double wy, double wz,
                                                    double rayDx, double rayDy, double rayDz,
                                                    int lightLevel) {
        if (!putDesiredLightWithFallback(level, selfPos, wx, wy, wz, rayDx, rayDy, rayDz, lightLevel)) {
            return;
        }
        // Only project vertically onto floor for horizontal/shallow/downward beams (never sky-pointing beams)
        if (rayDy > 0.12 || lightLevel < 2) {
            return;
        }

        int px = scratchPlacedPos.getX();
        int py = scratchPlacedPos.getY();
        int pz = scratchPlacedPos.getZ();

        // Walk straight down up to 4 blocks to find a solid floor 1-3 air blocks below this beam node
        for (int drop = 1; drop <= 4; drop++) {
            int checkY = py - drop;
            scratchFloorPos.set(px, checkY, pz);
            if (!level.isLoaded(scratchFloorPos)) {
                return;
            }
            BlockState belowState = level.getBlockState(scratchFloorPos);
            OpticalClass belowClass = classifyOpticalBlock(level, scratchFloorPos, belowState);

            if (belowClass == OpticalClass.OPEN_AIR) {
                continue;
            }
            // Stop cleanly on solid floor (NEVER project through tinted_glass, roofs, or water!)
            if (belowClass == OpticalClass.SOLID_OPAQUE) {
                // drop == 1 means beam node is already resting directly on the floor -> nothing extra needed
                if (drop >= 2) {
                    int airAboveFloorY = checkY + 1;
                    // Seamless monotonic floor light: drop 2-3 (1-2 air blocks above floor) keeps full level,
                    // drop 4 (3 air blocks above floor) softens gently by 1 level
                    int floorLevel = (drop <= 3) ? lightLevel : Math.max(1, lightLevel - 1);
                    tryMergeOpenLight(level, selfPos, px, airAboveFloorY, pz, floorLevel);
                }
            }
            return;
        }
    }

    /**
     * Places a candidate light node at (wx, wy, wz), smoothly falling back to the nearest open air block
     * (+Y above grass/terrain/slabs, 1 block back along -beamDir, or -Y under ceilings) if occupied.
     * Records the placed coordinates in {@link #scratchPlacedPos} when successful.
     */
    private boolean putDesiredLightWithFallback(ServerLevel level, BlockPos selfPos,
                                                double wx, double wy, double wz,
                                                double fwdX, double fwdY, double fwdZ,
                                                int lightLevel) {
        int bx = Mth.floor(wx);
        int by = Mth.floor(wy);
        int bz = Mth.floor(wz);

        // 1. Primary exact voxel
        if (tryMergeOpenLight(level, selfPos, bx, by, bz, lightLevel)) {
            scratchPlacedPos.set(bx, by, bz);
            return true;
        }
        // 2. 1 block above (+Y): cleanly clears grass, terrain slopes, slabs, fences, and cables
        if (tryMergeOpenLight(level, selfPos, bx, by + 1, bz, lightLevel)) {
            scratchPlacedPos.set(bx, by + 1, bz);
            return true;
        }
        // 3. 1 block back along the ray (-beamDir): illuminates right in front of hit walls/obstacles
        int backX = Mth.floor(wx - fwdX);
        int backY = Mth.floor(wy - fwdY);
        int backZ = Mth.floor(wz - fwdZ);
        if ((backX != bx || backY != by || backZ != bz)
                && tryMergeOpenLight(level, selfPos, backX, backY, backZ, lightLevel)) {
            scratchPlacedPos.set(backX, backY, backZ);
            return true;
        }
        // 4. 1 block below (-Y): handles ceiling-skimming beams
        if (tryMergeOpenLight(level, selfPos, bx, by - 1, bz, lightLevel)) {
            scratchPlacedPos.set(bx, by - 1, bz);
            return true;
        }
        return false;
    }

    private boolean tryMergeOpenLight(ServerLevel level, BlockPos selfPos, int x, int y, int z, int lightLevel) {
        if (x == selfPos.getX() && y == selfPos.getY() && z == selfPos.getZ()) {
            return false;
        }
        scratchPos.set(x, y, z);
        if (!level.isLoaded(scratchPos)) {
            return false;
        }
        BlockState bs = level.getBlockState(scratchPos);
        boolean isWaterSource = bs.is(Blocks.WATER) && bs.getFluidState().isSource();
        if (bs.isAir() || bs.is(Blocks.LIGHT) || isWaterSource) {
            mergeMaxDesiredLight(scratchPos.immutable(), lightLevel);
            return true;
        }
        return false;
    }

    /** Strict Math.max merge: a weaker ray or reflection can NEVER downgrade a brighter core LightBlock. */
    private void mergeMaxDesiredLight(BlockPos pos, int newLevel) {
        Integer existing = scratchDesiredLights.get(pos);
        if (existing == null || newLevel > existing) {
            scratchDesiredLights.put(pos, newLevel);
        }
    }

    private void recordSecondaryLight(BlockPos pos, float totalDist, float energy, boolean isOuterRay, boolean applyFloorApron) {
        if (totalDist < 0.75f || totalDist > MAX_DISTANCE || energy <= 0.05f) {
            return;
        }
        int lvl = computeRayLightLevel(totalDist, energy, isOuterRay, applyFloorApron, 1.0f);
        if (lvl <= 0) {
            return;
        }
        long key = pos.asLong();
        Integer prev = scratchSecondaryLights.get(key);
        if (prev == null || lvl > prev) {
            scratchSecondaryLights.put(key, lvl);
        }
    }

    /**
     * Traces a single geometric-optics ray via 3D Amanatides-Woo DDA using strict deterministic material priority:
     * <ol>
     *   <li><b>Priority 1 — Hard Absorbing Blockers ({@code Blocks.TINTED_GLASS}):</b> 0% transmit, 0% reflect, STOP IMMEDIATELY.</li>
     *   <li><b>Priority 2 — Solid Opaque Blocks ({@code PACKED_ICE}, {@code BLUE_ICE}, metals, stone, etc.):</b>
     *       0% transmit, STOP forward ray dead + specular Law of Reflection ({@code r = d - 2(d·n)n}) if {@code R >= 0.45}.</li>
     *   <li><b>Priority 3 — True Transparent/Translucent Blocks:</b> Snell's Law refraction + Beer-Lambert attenuation in
     *       {@code WATER} / clear {@code ICE} only; forward transmission through glass, panes, bars, fences, cables, E27 lamps.</li>
     * </ol>
     *
     * @param primaryRayIdx {@code 0..8} for primary straight beam rays on server; {@code -1} for refracted/reflected child rays
     *                      on server; {@code -2} for client-side visual-only solve (zero light collection).
     */
    private float traceOpticalRay(Level level, BlockPos selfPos,
                                  double ox, double oy, double oz,
                                  double dx, double dy, double dz,
                                  float energy, float weight,
                                  float traveledDist, float maxSegDist,
                                  int bounce, float currentN, int primaryRayIdx, boolean collectLights) {
        if (energy < 0.03f || maxSegDist <= 0.05f) {
            return 0.0f;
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
        double nextSecondarySampleT = 1.0;
        int enterNx = 0, enterNy = 0, enterNz = 0;
        int selfX = selfPos.getX(), selfY = selfPos.getY(), selfZ = selfPos.getZ();

        for (int step = 0; step < 96 && tCur < maxSegDist && energy >= 0.03f; step++) {
            double tNext = Math.min(Math.min(tMaxX, tMaxY), Math.min(tMaxZ, maxSegDist));
            double segLen = Math.max(0.0, tNext - tCur);

            boolean isSelf = (vx == selfX && vy == selfY && vz == selfZ);
            if (!isSelf) {
                scratchPos.set(vx, vy, vz);
                if (!level.isLoaded(scratchPos)) {
                    return (float) tCur;
                }

                BlockState bs = LampOpticsHelper.resolveOpticalState(level, scratchPos, level.getBlockState(scratchPos));
                OpticalClass matClass = classifyOpticalBlock(level, scratchPos, bs);

                // ==================== PRIORITY 1: HARD ABSORBING BLOCKER (TINTED GLASS) ====================
                // 0% transmission, 0% reflection — STOP RAY IMMEDIATELY at exact analytic DDA entry face!
                if (matClass == OpticalClass.HARD_BLOCKER) {
                    double hitDist = tCur;
                    double nx = enterNx, ny = enterNy, nz = enterNz;
                    if (nx == 0.0 && ny == 0.0 && nz == 0.0) {
                        if (Math.abs(dx) >= Math.abs(dy) && Math.abs(dx) >= Math.abs(dz)) nx = -Math.signum(dx);
                        else if (Math.abs(dy) >= Math.abs(dz)) ny = -Math.signum(dy);
                        else nz = -Math.signum(dz);
                    }
                    if (primaryRayIdx == 0 && ny > 0.5) {
                        this.centerHitFloor = true;
                    }
                    if (collectLights && hitDist > 0.20) {
                        if (primaryRayIdx >= 0) {
                            recordPrimaryRayProgress(primaryRayIdx, tCur, Math.max(0.0, hitDist - 0.15), energy);
                        }
                        scratchBouncePos.set(
                                Mth.floor(ox + dx * hitDist + nx * 0.15),
                                Mth.floor(oy + dy * hitDist + ny * 0.15),
                                Mth.floor(oz + dz * hitDist + nz * 0.15)
                        );
                        boolean isOuter = (primaryRayIdx > 0);
                        recordSecondaryLight(scratchBouncePos, traveledDist + (float) hitDist, energy, isOuter, isOuter);
                    }
                    return (float) hitDist;
                }

                // ==================== PRIORITY 2: SOLID OPAQUE BLOCKS (PACKED_ICE, BLUE_ICE, METALS, WALLS) ====================
                // 0% transmission — STOP FORWARD RAY DEAD + specular Law of Reflection ONLY if R >= 0.45!
                if (matClass == OpticalClass.SOLID_OPAQUE) {
                    boolean guaranteedFullCube = bs.is(Blocks.PACKED_ICE)
                            || bs.is(Blocks.BLUE_ICE)
                            || bs.isCollisionShapeFullBlock(level, scratchPos);

                    boolean hitOpaque = false;
                    double hitDist = tCur;
                    double hitX = ox + dx * tCur;
                    double hitY = oy + dy * tCur;
                    double hitZ = oz + dz * tCur;
                    double nx = enterNx, ny = enterNy, nz = enterNz;

                    if (guaranteedFullCube) {
                        hitOpaque = true;
                        if (nx == 0.0 && ny == 0.0 && nz == 0.0) {
                            if (Math.abs(dx) >= Math.abs(dy) && Math.abs(dx) >= Math.abs(dz)) nx = -Math.signum(dx);
                            else if (Math.abs(dy) >= Math.abs(dz)) ny = -Math.signum(dy);
                            else nz = -Math.signum(dz);
                        }
                    } else {
                        VoxelShape shape = bs.getShape(level, scratchPos);
                        if (!shape.isEmpty()) {
                            double clipStartT = Math.max(0.0, tCur - 0.005);
                            double clipEndT = Math.min(maxSegDist, tNext + 0.005);
                            Vec3 segStart = new Vec3(ox + dx * clipStartT, oy + dy * clipStartT, oz + dz * clipStartT);
                            Vec3 segEnd = new Vec3(ox + dx * clipEndT, oy + dy * clipEndT, oz + dz * clipEndT);
                            BlockHitResult hit = shape.clip(segStart, segEnd, scratchPos);
                            if (hit != null) {
                                hitOpaque = true;
                                Vec3 loc = hit.getLocation();
                                hitX = loc.x; hitY = loc.y; hitZ = loc.z;
                                hitDist = Math.sqrt((hitX - ox) * (hitX - ox) + (hitY - oy) * (hitY - oy) + (hitZ - oz) * (hitZ - oz));
                                Direction face = hit.getDirection();
                                nx = face.getStepX(); ny = face.getStepY(); nz = face.getStepZ();
                            }
                        }
                    }

                    if (!hitOpaque) {
                        // Passed cleanly through the empty half of a non-full opaque block (e.g., upper half of bottom slab)
                        if (collectLights) {
                            nextSecondarySampleT = recordOpenSegment(primaryRayIdx, ox, oy, oz, dx, dy, dz,
                                    traveledDist, tCur, tNext, nextSecondarySampleT, energy, false);
                        }
                    } else {
                        if (primaryRayIdx == 0 && ny > 0.5) {
                            this.centerHitFloor = true;
                        }
                        if (collectLights) {
                            if (primaryRayIdx >= 0 && hitDist > 0.15) {
                                recordPrimaryRayProgress(primaryRayIdx, tCur, Math.min(tNext, hitDist - 0.15), energy);
                            }
                            if (hitDist > 0.20) {
                                scratchBouncePos.set(
                                        Mth.floor(hitX + nx * 0.15),
                                        Mth.floor(hitY + ny * 0.15),
                                        Mth.floor(hitZ + nz * 0.15)
                                );
                                boolean isOuter = (primaryRayIdx > 0);
                                recordSecondaryLight(scratchBouncePos, traveledDist + (float) hitDist, energy, isOuter, isOuter);
                            }
                        }

                        // Specular Law of Reflection: r = d - 2*(d·n)*n (STRICTLY R >= 0.45: packed_ice, blue_ice, metals, quartz, glazed)
                        float reflectivity = getSurfaceReflectivity(bs);
                        float reflectedEnergy = energy * reflectivity;
                        if (reflectivity >= MIN_SPECULAR_REFLECTIVITY && bounce < MAX_BOUNCES && reflectedEnergy >= MIN_BOUNCE_ENERGY) {
                            double dot = dx * nx + dy * ny + dz * nz;
                            double rdx = dx - 2.0 * dot * nx;
                            double rdy = dy - 2.0 * dot * ny;
                            double rdz = dz - 2.0 * dot * nz;
                            double rLen = Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                            if (rLen > 1.0e-6) {
                                rdx /= rLen; rdy /= rLen; rdz /= rLen;
                                float remAfterHit = Math.min(maxSegDist - (float) hitDist, MAX_REFLECTED_DISTANCE);
                                float reflDist = traceOpticalRay(
                                        level, selfPos,
                                        hitX + nx * 0.03, hitY + ny * 0.03, hitZ + nz * 0.03,
                                        rdx, rdy, rdz,
                                        reflectedEnergy, weight,
                                        traveledDist + (float) hitDist,
                                        remAfterHit,
                                        bounce + 1, currentN,
                                        collectLights ? -1 : -2, collectLights
                                );
                                if (bounce == 0 && reflDist > 0.25f) {
                                    recordReflectionVote(weight, hitX + nx * 0.025, hitY + ny * 0.025, hitZ + nz * 0.025,
                                            rdx, rdy, rdz, reflDist, reflectedEnergy, (float) hitDist);
                                }
                            }
                        }
                        return (float) hitDist;
                    }
                } else if (matClass == OpticalClass.OPEN_AIR
                        || matClass == OpticalClass.REFRACTIVE_WATER
                        || matClass == OpticalClass.REFRACTIVE_CLEAR_ICE) {
                    // ==================== PRIORITY 3A: OPEN AIR / WATER / CLEAR ICE (SNELL + BEER-LAMBERT) ====================
                    boolean isWater = (matClass == OpticalClass.REFRACTIVE_WATER);
                    boolean isClearIce = (matClass == OpticalClass.REFRACTIVE_CLEAR_ICE);
                    float mediumN = isWater ? REFRACTIVE_INDEX_WATER : (isClearIce ? REFRACTIVE_INDEX_ICE : REFRACTIVE_INDEX_AIR);

                    // Snell's Law refraction on Air <-> Water / Clear Ice interface (NEVER reached by packed_ice or blue_ice!)
                    if (step > 0 && Math.abs(mediumN - currentN) > 0.01f && (enterNx != 0 || enterNy != 0 || enterNz != 0)) {
                        double hitX = ox + dx * tCur;
                        double hitY = oy + dy * tCur;
                        double hitZ = oz + dz * tCur;

                        double eta = currentN / mediumN;
                        double cosI = -(dx * enterNx + dy * enterNy + dz * enterNz);
                        if (cosI < 0.0) {
                            enterNx = -enterNx; enterNy = -enterNy; enterNz = -enterNz;
                            cosI = -cosI;
                        }
                        double kSnell = 1.0 - eta * eta * (1.0 - cosI * cosI);
                        double newDx, newDy, newDz;
                        float nextMediumN;
                        double nudgeSign;
                        if (kSnell >= 0.0) {
                            double sqrtK = Math.sqrt(kSnell);
                            double coeff = eta * cosI - sqrtK;
                            newDx = eta * dx + coeff * enterNx;
                            newDy = eta * dy + coeff * enterNy;
                            newDz = eta * dz + coeff * enterNz;
                            nextMediumN = mediumN;
                            nudgeSign = -0.02;
                        } else {
                            // Total Internal Reflection
                            double dot = dx * enterNx + dy * enterNy + dz * enterNz;
                            newDx = dx - 2.0 * dot * enterNx;
                            newDy = dy - 2.0 * dot * enterNy;
                            newDz = dz - 2.0 * dot * enterNz;
                            nextMediumN = currentN;
                            nudgeSign = 0.02;
                        }
                        double nLen = Math.sqrt(newDx * newDx + newDy * newDy + newDz * newDz);
                        if (nLen > 1.0e-6) {
                            newDx /= nLen; newDy /= nLen; newDz /= nLen;
                            float transmitEnergy = isClearIce ? energy * 0.86f : energy * 0.96f;
                            float childDist = traceOpticalRay(
                                    level, selfPos,
                                    hitX + enterNx * nudgeSign, hitY + enterNy * nudgeSign, hitZ + enterNz * nudgeSign,
                                    newDx, newDy, newDz,
                                    transmitEnergy, weight,
                                    traveledDist + (float) tCur,
                                    maxSegDist - (float) tCur,
                                    bounce, nextMediumN,
                                    collectLights ? -1 : -2, collectLights
                            );
                            return (float) Math.min(maxSegDist, tCur + childDist);
                        }
                    }

                    // Beer-Lambert exponential absorption inside water / clear ice
                    if (isWater && segLen > 0.0) {
                        energy *= (float) Math.exp(-WATER_ABSORPTION_COEFF * segLen);
                    } else if (isClearIce && segLen > 0.0) {
                        energy *= (float) Math.exp(-ICE_ABSORPTION_COEFF * segLen);
                    }

                    if (collectLights) {
                        nextSecondarySampleT = recordOpenSegment(primaryRayIdx, ox, oy, oz, dx, dy, dz,
                                traveledDist, tCur, tNext, nextSecondarySampleT, energy, !isClearIce);
                    }
                } else {
                    // ==================== PRIORITY 3B: TRUE TRANSPARENT / PERFORATED BLOCKS ====================
                    // Clear/stained glass, panes, iron bars, fences, cables, E27 lamps — bypass thin shapes or transmit cleanly!
                    VoxelShape shape = bs.getShape(level, scratchPos);
                    if (shape.isEmpty()) {
                        if (collectLights) {
                            nextSecondarySampleT = recordOpenSegment(primaryRayIdx, ox, oy, oz, dx, dy, dz,
                                    traveledDist, tCur, tNext, nextSecondarySampleT, energy, false);
                        }
                    } else {
                        double clipStartT = Math.max(0.0, tCur - 0.005);
                        double clipEndT = Math.min(maxSegDist, tNext + 0.005);
                        Vec3 segStart = new Vec3(ox + dx * clipStartT, oy + dy * clipStartT, oz + dz * clipStartT);
                        Vec3 segEnd = new Vec3(ox + dx * clipEndT, oy + dy * clipEndT, oz + dz * clipEndT);
                        BlockHitResult hit = shape.clip(segStart, segEnd, scratchPos);

                        if (hit != null) {
                            energy *= getTransparentTransmittance(bs);
                        }
                        if (collectLights) {
                            nextSecondarySampleT = recordOpenSegment(primaryRayIdx, ox, oy, oz, dx, dy, dz,
                                    traveledDist, tCur, tNext, nextSecondarySampleT, energy, false);
                        }
                    }
                }
            }

            // Advance DDA to next voxel & track entry face normal
            tCur = tNext;
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                vx += stepX;
                tMaxX += tDeltaX;
                enterNx = -stepX; enterNy = 0; enterNz = 0;
            } else if (tMaxY <= tMaxZ) {
                vy += stepY;
                tMaxY += tDeltaY;
                enterNx = 0; enterNy = -stepY; enterNz = 0;
            } else {
                vz += stepZ;
                tMaxZ += tDeltaZ;
                enterNx = 0; enterNy = 0; enterNz = -stepZ;
            }
        }

        return maxSegDist;
    }

    /**
     * Records primary ray surviving energy per integer block distance, or 2-block-spaced secondary lights
     * along refracted/reflected child rays.
     */
    private double recordOpenSegment(int primaryRayIdx,
                                     double ox, double oy, double oz,
                                     double dx, double dy, double dz,
                                     float traveledDist, double tCur, double tNext,
                                     double nextSampleT, float energy, boolean placeableVoxel) {
        if (primaryRayIdx >= 0) {
            recordPrimaryRayProgress(primaryRayIdx, tCur, tNext, energy);
            return nextSampleT;
        }
        if (primaryRayIdx == -1 && placeableVoxel) {
            double sampleT = nextSampleT;
            while (sampleT <= tNext) {
                if (sampleT >= tCur) {
                    scratchBouncePos.set(
                            Mth.floor(ox + dx * sampleT),
                            Mth.floor(oy + dy * sampleT),
                            Mth.floor(oz + dz * sampleT)
                    );
                    recordSecondaryLight(scratchBouncePos, traveledDist + (float) sampleT, energy, false, false);
                }
                sampleT += LIGHT_SAMPLE_STEP;
            }
            return sampleT;
        }
        return nextSampleT;
    }

    private void recordPrimaryRayProgress(int primaryRayIdx, double tCur, double tEnd, float energy) {
        int dStart = Math.max(0, (int) Math.floor(tCur));
        int dEnd = Math.min(MAX_DISTANCE, (int) Math.floor(tEnd));
        float[] row = scratchRayEnergy[primaryRayIdx];
        for (int d = dStart; d <= dEnd; d++) {
            if (energy > row[d]) {
                row[d] = energy;
            }
        }
    }

    private void recordReflectionVote(float weight, double ox, double oy, double oz,
                                      double rdx, double rdy, double rdz,
                                      float reflDist, float reflEnergy, float incidentDist) {
        this.reflVoteWeight += weight;
        this.reflSumOx += (float) (ox * weight);
        this.reflSumOy += (float) (oy * weight);
        this.reflSumOz += (float) (oz * weight);
        this.reflSumDx += (float) (rdx * weight);
        this.reflSumDy += (float) (rdy * weight);
        this.reflSumDz += (float) (rdz * weight);
        this.reflSumDist += reflDist * weight;
        this.reflSumIntensity += reflEnergy * weight;
        this.reflSumIncidentDist += incidentDist * weight;
    }

    /**
     * Shared deterministic optical material classification — delegates directly to {@link LampOpticsHelper}
     * so Floodlights, E27 Sockets, and T8 Linear Fixtures obey identical physics.
     */
    public static LampOpticsHelper.OpticalClass classifyOpticalBlock(Level level, BlockPos pos, BlockState state) {
        return LampOpticsHelper.classifyOpticalBlock(level, pos, state);
    }

    public static float getTransparentTransmittance(BlockState state) {
        return LampOpticsHelper.getTransparentTransmittance(state);
    }

    public static float getSurfaceReflectivity(BlockState state) {
        return LampOpticsHelper.getSurfaceReflectivity(state);
    }

    private boolean placeOrUpdateLight(ServerLevel level, BlockPos p, int lightLevel) {
        if (level.isLoaded(p)) {
            BlockState bs = level.getBlockState(p);
            boolean isWaterSource = bs.is(Blocks.WATER) && bs.getFluidState().isSource();
            if (bs.isAir() || bs.is(Blocks.LIGHT) || isWaterSource) {
                boolean isWater = level.getFluidState(p).getType() == Fluids.WATER;
                BlockState desiredLight = Blocks.LIGHT.defaultBlockState()
                        .setValue(LightBlock.LEVEL, lightLevel)
                        .setValue(BlockStateProperties.WATERLOGGED, isWater);
                if (!bs.equals(desiredLight)) {
                    level.setBlock(p, desiredLight, Block.UPDATE_CLIENTS);
                }
                return true;
            }
        }
        return false;
    }

    private void removeLightAt(ServerLevel level, BlockPos p) {
        if (level.isLoaded(p)) {
            BlockState bs = level.getBlockState(p);
            if (bs.is(Blocks.LIGHT)) {
                if (bs.hasProperty(BlockStateProperties.WATERLOGGED) && bs.getValue(BlockStateProperties.WATERLOGGED)) {
                    level.setBlock(p, Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
                } else {
                    level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    public void cleanupAllLightBlocks(ServerLevel level) {
        if (!activeLightLevels.isEmpty()) {
            for (BlockPos p : activeLightLevels.keySet()) {
                removeLightAt(level, p);
            }
            activeLightLevels.clear();
            setChanged();
        }
        if (this.beamDistance != 0.0f || this.hasReflectedBeam) {
            this.beamDistance = 0.0f;
            this.centerDistance = 0.0f;
            Arrays.fill(this.sectorDistances, 0.0f);
            clearReflectedBeamState();
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    public void cleanupLightBlocks() {
        if (level instanceof ServerLevel sl) {
            cleanupAllLightBlocks(sl);
        }
    }

    // ==================== IEnergyReceiver ====================

    @Override
    public long getEnergyStored() {
        return energyStored;
    }

    @Override
    public long getMaxEnergyStored() {
        return MAX_ENERGY;
    }

    @Override
    public void setEnergyStored(long energy) {
        this.energyStored = Math.max(0L, Math.min(energy, MAX_ENERGY));
        setChanged();
    }

    @Override
    public long getReceiveSpeed() {
        return RECEIVE_SPEED;
    }

    @Override
    public Priority getPriority() {
        return Priority.NORMAL;
    }

    @Override
    public boolean canReceive() {
        return energyStored < MAX_ENERGY;
    }

    @Override
    public long receiveEnergy(long maxReceive, boolean simulate) {
        long canAccept = Math.min(MAX_ENERGY - energyStored, Math.min(maxReceive, RECEIVE_SPEED));
        if (!simulate && canAccept > 0L) {
            energyStored += canAccept;
            setChanged();
        }
        return canAccept;
    }

    // ==================== IEnergyConnector ====================

    @Override
    public boolean canConnectEnergy(@Nullable Direction side) {
        if (side == null) {
            return true;
        }
        return side == getActiveConnectionSide();
    }

    @Nullable
    public IEnergyReceiver getEnergyReceiver(@Nullable Direction side) {
        return canConnectEnergy(side) ? this : null;
    }

    @Nullable
    public IEnergyConnector getEnergyConnector(@Nullable Direction side) {
        return canConnectEnergy(side) ? this : null;
    }

    @Nullable
    public net.neoforged.neoforge.energy.IEnergyStorage getEnergyStorage(@Nullable Direction side) {
        return canConnectEnergy(side) ? new com.trd.api.industiral.energy.LightEnergyStorage(this) : null;
    }

    // ==================== LIFECYCLE & NETWORK ====================

    @Override
    public void onLoad() {
        super.onLoad();
        this.raycastDirty = true;
        if (level instanceof ServerLevel serverLevel) {
            EnergyNetworkManager.get(serverLevel).addNode(worldPosition);
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        cleanupLightBlocks();
        if (level instanceof ServerLevel serverLevel) {
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
        }
    }

    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        cleanupLightBlocks();
        if (level instanceof ServerLevel serverLevel) {
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
        }
    }

    // ==================== NBT PERSISTENCE ====================

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);
        tag.putLong("Energy", energyStored);
        tag.putInt("LightLevel", currentLightLevel);
        tag.putFloat("BeamDistance", beamDistance);
        tag.putFloat("CenterDistance", centerDistance);
        tag.putInt("WarmupTicks", warmupTicks);
        tag.putInt("CooldownTicks", cooldownTicks);

        tag.putFloat("Yaw", yaw);
        tag.putFloat("Pitch", pitch);
        tag.putFloat("TargetYaw", targetYaw);
        tag.putFloat("TargetPitch", targetPitch);

        int[] packedSectors = new int[SECTOR_COUNT];
        for (int k = 0; k < SECTOR_COUNT; k++) {
            packedSectors[k] = Math.round(sectorDistances[k] * 100.0f);
        }
        tag.putIntArray("SectorDist", packedSectors);

        tag.putBoolean("HasRefl", hasReflectedBeam);
        if (hasReflectedBeam) {
            tag.putFloat("ReflOx", reflOriginX);
            tag.putFloat("ReflOy", reflOriginY);
            tag.putFloat("ReflOz", reflOriginZ);
            tag.putFloat("ReflDx", reflDirX);
            tag.putFloat("ReflDy", reflDirY);
            tag.putFloat("ReflDz", reflDirZ);
            tag.putFloat("ReflDist", reflDistance);
            tag.putFloat("ReflInt", reflIntensity);
            tag.putFloat("ReflIncDist", reflIncidentDistance);
        }

        long[] positions = activeLightLevels.keySet().stream().mapToLong(BlockPos::asLong).toArray();
        tag.putLongArray("LightPositions", positions);
    }

    @Override
    public void loadAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        energyStored = tag.getLong("Energy");
        currentLightLevel = tag.getInt("LightLevel");
        beamDistance = tag.contains("BeamDistance") ? tag.getFloat("BeamDistance") : 50.0f;
        centerDistance = tag.contains("CenterDistance") ? tag.getFloat("CenterDistance") : beamDistance;
        warmupTicks = tag.getInt("WarmupTicks");
        cooldownTicks = tag.getInt("CooldownTicks");

        if (tag.contains("Yaw")) yaw = tag.getFloat("Yaw");
        if (tag.contains("Pitch")) pitch = tag.getFloat("Pitch");
        if (tag.contains("TargetYaw")) targetYaw = tag.getFloat("TargetYaw");
        if (tag.contains("TargetPitch")) targetPitch = tag.getFloat("TargetPitch");
        prevYaw = yaw;
        prevPitch = pitch;

        int[] packedSectors = tag.getIntArray("SectorDist");
        if (packedSectors.length == SECTOR_COUNT) {
            for (int k = 0; k < SECTOR_COUNT; k++) {
                sectorDistances[k] = packedSectors[k] * 0.01f;
            }
        } else {
            Arrays.fill(sectorDistances, beamDistance);
        }

        hasReflectedBeam = tag.getBoolean("HasRefl");
        if (hasReflectedBeam) {
            reflOriginX = tag.getFloat("ReflOx");
            reflOriginY = tag.getFloat("ReflOy");
            reflOriginZ = tag.getFloat("ReflOz");
            reflDirX = tag.getFloat("ReflDx");
            reflDirY = tag.getFloat("ReflDy");
            reflDirZ = tag.getFloat("ReflDz");
            reflDistance = tag.getFloat("ReflDist");
            reflIntensity = tag.getFloat("ReflInt");
            reflIncidentDistance = tag.getFloat("ReflIncDist");
        } else {
            clearReflectedBeamState();
        }

        activeLightLevels.clear();
        if (tag.contains("LightPositions")) {
            for (long posLong : tag.getLongArray("LightPositions")) {
                // Unknown persisted level (-1) forces clean one-time verification on first optics update
                activeLightLevels.put(BlockPos.of(posLong), -1);
            }
        }
        raycastDirty = true;
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider provider) {
        CompoundTag tag = new CompoundTag();
        saveAdditional(tag, provider);
        return tag;
    }

    @Override
    public void onDataPacket(net.minecraft.network.Connection net, ClientboundBlockEntityDataPacket pkt, HolderLookup.Provider lookupProvider) {
        CompoundTag tag = pkt.getTag();
        if (tag != null) {
            loadAdditional(tag, lookupProvider);
        }
    }

    @Override
    public void handleUpdateTag(CompoundTag tag, HolderLookup.Provider lookupProvider) {
        super.handleUpdateTag(tag, lookupProvider);
        loadAdditional(tag, lookupProvider);
    }

    public AABB getRenderBoundingBox() {
        return cachedRenderBoundingBox;
    }
}
