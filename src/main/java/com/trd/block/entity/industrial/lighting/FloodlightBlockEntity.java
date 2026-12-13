package com.trd.block.entity.industrial.lighting;

import com.trd.api.industiral.energy.EnergyNetworkManager;
import com.trd.api.industiral.energy.IEnergyConnector;
import com.trd.api.industiral.energy.IEnergyReceiver;
import com.trd.block.basic.ModBlocks;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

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
    public static final float MIN_LOCAL_PITCH = -75.0f;
    public static final float MAX_LOCAL_PITCH = 90.0f;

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
    public static final float CONE_DIVERGENCE_TAN = 0.10863f; // Exact tan(6.2°): balanced industrial floodlight (~22.7% narrower than 8.0°)
    private static final int TOTAL_RAYS = 1 + SECTOR_COUNT;   // 1 center + 8 symmetric outer rays at 45° increments
    private static final int OPTICS_REVALIDATE_INTERVAL = 20; // Staggered 20-tick server validation
    private static final int CLIENT_OPTICS_INTERVAL = 10;     // Lightweight staggered client sync validation (zero alloc)
    private static final float LIGHT_SAMPLE_STEP = 2.0f;      // Strict 2.0-block axial sampling along every surviving ray
    private static final float OUTER_RAY_LIGHT_SCALE = 0.90f; // Cohesive Gaussian edge weighting (never brighter than center)
    public static final int MAX_BOUNCES = 3;                  // Up to 3 coherent reflections on trd:mirrors
    private static final int MAX_SEMI_REFLECTIVE_BOUNCES = 2; // Up to 2 coherent reflections on trd:semi_reflective
    public static final int MAX_GLASS_SPLITS = 4;             // Up to 4 stained-glass color-tint splits
    public static final int MAX_BEAM_SEGMENTS = 8;            // Primary + up to 3 reflections + up to 4 glass splits
    private static final float MIN_BOUNCE_ENERGY = 0.20f;
    private static final float MIN_REMAINING_RANGE = 1.0f;
    private static final float MIN_SPECULAR_REFLECTIVITY = 0.45f; // Strictly tag-driven mirrors / semi-reflective surfaces
    private static final float REFL_CONE_TAN = CONE_DIVERGENCE_TAN * 0.75f;
    private static final float REFL_MAX_VISUAL_RADIUS = 4.50f;
    private static final float PRIMARY_MAX_VISUAL_RADIUS = 100.0f;
    public static final float DEFAULT_BEAM_R = 1.00f;
    public static final float DEFAULT_BEAM_G = 0.96f;
    public static final float DEFAULT_BEAM_B = 0.85f;
    private static final float GLASS_BLOCK_TRANSMISSION = 0.88f;
    private static final float GLASS_PANE_TRANSMISSION = 0.94f;
    private static final float DARK_ND_GLASS_ATTENUATION = 0.45f;
    private static final int NEXT_NONE = 0;
    private static final int NEXT_GLASS = 1;
    private static final int NEXT_REFLECTION = 2;
    private static final float LENS_APERTURE_RADIUS = 0.17f;
    private static final float REFRACTIVE_INDEX_AIR = 1.00f;
    private static final float REFRACTIVE_INDEX_WATER = 1.33f;
    private static final float REFRACTIVE_INDEX_ICE = 1.31f;
    private static final double WATER_ABSORPTION_COEFF = 0.085; // Beer-Lambert alpha per block in water (visual bounce energy)
    private static final double WATER_LIGHT_ABSORPTION = 0.002; // Gentle underwater illumination decay (keeps seabed lit across throw)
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

    // Tracks currently placed LightBlock positions -> last written level (or PENDING_REMOVAL if chunk unloaded)
    private static final int PENDING_REMOVAL = -2;
    private static final Map<ServerLevel, Map<BlockPos, Map<BlockPos, Integer>>> ACTIVE_LIGHT_OWNERS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ServerLevel, Set<BlockPos>> DEFERRED_ORPHAN_REMOVALS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final Map<BlockPos, Integer> activeLightLevels = new HashMap<>(64);
    private int currentLightLevel = 0;
    private float beamDistance = 50.0f;
    private float centerDistance = 50.0f;
    public boolean centerHitWall = false;
    public float centerHitNx = 0.0f, centerHitNy = 0.0f, centerHitNz = 0.0f;
    public final float[] sectorDistances = new float[SECTOR_COUNT];

    /**
     * Pre-allocated coherent beam segment descriptor (primary, stained-glass continuation, or specular reflection)
     * shared identically by server ground lighting and client volumetric beam rendering (zero per-frame heap allocations).
     */
    public static final class BeamSegment {
        public float originX, originY, originZ; // Block-local offset relative to worldPosition
        public float dirX, dirY, dirZ;          // Unit world-space direction
        public float distance;                  // Exact segment length
        public float r, g, b;                   // Vivid linear RGB tint (0..1)
        public float intensity;                 // Surviving optical energy at segment start (0..1)
        public float startRadius;               // Exact cone start radius (seamless across glass splices)
        public float coneTan;                   // Cone divergence tangent
        public float maxVisualRadius;           // Uncapped on primary leg, REFL_MAX_VISUAL_RADIUS on reflected legs
        public float traveledBefore;            // Cumulative optical path length before this segment
        public boolean startsAtLens;            // True ONLY on initial segment leaving lens (applies nearFade + nearScatter)
        public boolean startsAtGlass;           // True on continuation segment exiting colored glass (zero seam/hotspot)
        public boolean endsAtGlass;             // True if split cleanly at colored glass (no wall end-fade or hit-plane)
        public boolean hitWall;                 // True if terminated by a solid opaque blocker
        public float hitNx, hitNy, hitNz;       // Outward normal of struck obstacle
        public boolean isReflected;             // True if bounceIndex > 0

        public void clear() {
            this.originX = this.originY = this.originZ = 0.0f;
            this.dirX = this.dirY = this.dirZ = 0.0f;
            this.distance = 0.0f;
            this.r = DEFAULT_BEAM_R;
            this.g = DEFAULT_BEAM_G;
            this.b = DEFAULT_BEAM_B;
            this.intensity = 0.0f;
            this.startRadius = LENS_VISUAL_RADIUS;
            this.coneTan = CONE_DIVERGENCE_TAN;
            this.maxVisualRadius = PRIMARY_MAX_VISUAL_RADIUS;
            this.traveledBefore = 0.0f;
            this.startsAtLens = false;
            this.startsAtGlass = false;
            this.endsAtGlass = false;
            this.hitWall = false;
            this.hitNx = this.hitNy = this.hitNz = 0.0f;
            this.isReflected = false;
        }

        public void copyFrom(BeamSegment other) {
            this.originX = other.originX;
            this.originY = other.originY;
            this.originZ = other.originZ;
            this.dirX = other.dirX;
            this.dirY = other.dirY;
            this.dirZ = other.dirZ;
            this.distance = other.distance;
            this.r = other.r;
            this.g = other.g;
            this.b = other.b;
            this.intensity = other.intensity;
            this.startRadius = other.startRadius;
            this.coneTan = other.coneTan;
            this.maxVisualRadius = other.maxVisualRadius;
            this.traveledBefore = other.traveledBefore;
            this.startsAtLens = other.startsAtLens;
            this.startsAtGlass = other.startsAtGlass;
            this.endsAtGlass = other.endsAtGlass;
            this.hitWall = other.hitWall;
            this.hitNx = other.hitNx;
            this.hitNy = other.hitNy;
            this.hitNz = other.hitNz;
            this.isReflected = other.isReflected;
        }

        public byte packFlags() {
            int f = 0;
            if (startsAtLens) f |= 1;
            if (startsAtGlass) f |= 2;
            if (endsAtGlass) f |= 4;
            if (hitWall) f |= 8;
            if (isReflected) f |= 16;
            return (byte) f;
        }

        public void unpackFlags(byte flags) {
            this.startsAtLens = (flags & 1) != 0;
            this.startsAtGlass = (flags & 2) != 0;
            this.endsAtGlass = (flags & 4) != 0;
            this.hitWall = (flags & 8) != 0;
            this.isReflected = (flags & 16) != 0;
        }
    }

    // Synced coherent beam segment chain (primary + up to 4 glass color-splits + up to 3 specular reflections)
    public final BeamSegment[] beamSegments = new BeamSegment[MAX_BEAM_SEGMENTS];
    public int beamSegmentCount = 0;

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
    private final BlockPos.MutableBlockPos scratchLosPos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos scratchCornerPos = new BlockPos.MutableBlockPos();
    private final Quaternionf scratchFrameQuat = new Quaternionf();
    private final Vector3f scratchOrigin = new Vector3f();
    private final Vector3f scratchForward = new Vector3f();
    private final Vector3f scratchRight = new Vector3f();
    private final Vector3f scratchUp = new Vector3f();
    private final Vector3f scratchVec = new Vector3f();
    private final Vector3f scratchReflRight = new Vector3f();
    private final Vector3f scratchReflUp = new Vector3f();
    private final Quaternionf scratchAimQuat = new Quaternionf();
    private final Vector3f scratchAimVec = new Vector3f();
    private final float[] scratchAimAngles = new float[2];
    private final float[] prevSectorSnapshot = new float[SECTOR_COUNT];
    private final BeamSegment[] prevSegmentSnapshot = new BeamSegment[MAX_BEAM_SEGMENTS];
    private final float[] scratchTintRgb = new float[3];
    private boolean centerHitFloor = false;

    // Iterative multi-segment (glass split + reflection) scratch state (zero steady-state heap allocations)
    private int scratchNextKind = NEXT_NONE;
    private double scratchNextOx, scratchNextOy, scratchNextOz;
    private double scratchNextDx, scratchNextDy, scratchNextDz;
    private float scratchNextEnergy = 0.0f;
    private float scratchNextLightEnergy = 0.0f;
    private float scratchNextR = DEFAULT_BEAM_R, scratchNextG = DEFAULT_BEAM_G, scratchNextB = DEFAULT_BEAM_B;
    private boolean scratchNextIsTinted = false;
    private int scratchSkipGlassX = Integer.MIN_VALUE, scratchSkipGlassY = Integer.MIN_VALUE, scratchSkipGlassZ = Integer.MIN_VALUE;
    private final AABB cachedRenderBoundingBox;

    public FloodlightBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.FLOODLIGHT_BE.get(), pos, state);
        if (state.hasProperty(FloodlightBlock.MOUNT_FACE)
                && state.getValue(FloodlightBlock.MOUNT_FACE).getAxis().isHorizontal()) {
            // Freshly placed wall floodlights default to pointing straight out from the wall (world pitch 0°)
            this.pitch = MAX_LOCAL_PITCH;
            this.prevPitch = MAX_LOCAL_PITCH;
            this.targetPitch = MAX_LOCAL_PITCH;
        }
        Arrays.fill(this.sectorDistances, (float) MAX_DISTANCE);
        for (int i = 0; i < MAX_BEAM_SEGMENTS; i++) {
            this.beamSegments[i] = new BeamSegment();
            this.prevSegmentSnapshot[i] = new BeamSegment();
        }
        // Generously encloses full 50-block 8° cone + glass splits & up to 3 specular reflections (zero frustum pop)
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
     * Converts mount-local gimbal angles {@code (localYawDeg, localPitchDeg)} into the canonical unit
     * mount-local forward vector matching {@code rotateY(180° - yaw) * rotateX(pitch) * (0, 0, -1)}.
     */
    public static Vector3f localAnglesToLocalDirection(float localYawDeg, float localPitchDeg, Vector3f outLocalDir) {
        float yawRad = (float) Math.toRadians(localYawDeg);
        float pitchRad = (float) Math.toRadians(localPitchDeg);
        float cosPitch = Mth.cos(pitchRad);
        outLocalDir.set(
                -Mth.sin(yawRad) * cosPitch,
                Mth.sin(pitchRad),
                Mth.cos(yawRad) * cosPitch
        );
        return outLocalDir;
    }

    /**
     * Exact inverse of {@link #getBeamDirection}: transforms a world-space look/aim vector into the
     * mount-local coordinate frame via {@code Q_mount.conjugate()} and extracts {@code [localYawDeg, localPitchDeg]}
     * with the exact same sign convention used by {@link #composeDrumQuaternion} and
     * {@link com.trd.client.render.ber.FloodlightBlockEntityRenderer}.
     */
    public static void worldDirectionToLocalAngles(Direction mountFace,
                                                   double worldDx, double worldDy, double worldDz,
                                                   float fallbackLocalYaw,
                                                   Quaternionf scratchQuat, Vector3f scratchLocal,
                                                   float[] outYawPitch) {
        double lenSq = worldDx * worldDx + worldDy * worldDy + worldDz * worldDz;
        if (lenSq < 1.0e-10) {
            outYawPitch[0] = Mth.wrapDegrees(fallbackLocalYaw);
            outYawPitch[1] = 0.0f;
            return;
        }
        double invLen = 1.0 / Math.sqrt(lenSq);
        scratchLocal.set(
                (float) (worldDx * invLen),
                (float) (worldDy * invLen),
                (float) (worldDz * invLen)
        );

        // Exact inverse mount rotation: localVec = Q_mount^-1 * worldVec = Q_mount.conjugate() * worldVec
        composeMountQuaternion(mountFace, scratchQuat).conjugate();
        scratchQuat.transform(scratchLocal);

        float lx = scratchLocal.x;
        float ly = Mth.clamp(scratchLocal.y, -1.0f, 1.0f);
        float lz = scratchLocal.z;

        float localPitch = Mth.clamp((float) Math.toDegrees(Math.asin(ly)), MIN_LOCAL_PITCH, MAX_LOCAL_PITCH);
        float horizLenSq = lx * lx + lz * lz;
        float localYaw = (horizLenSq > 1.0e-6f)
                ? Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-lx, lz)))
                : Mth.wrapDegrees(fallbackLocalYaw);

        outYawPitch[0] = localYaw;
        outYawPitch[1] = localPitch;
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
        composeMountQuaternion(mountFace, scratchQuat);
        localAnglesToLocalDirection(yawDeg, pitchDeg, outDir);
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
        this.targetPitch = Mth.clamp(targetPitch, MIN_LOCAL_PITCH, MAX_LOCAL_PITCH);
        this.raycastDirty = true;
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    /**
     * Aims this floodlight along a world-space direction vector on ANY of the 6 mounting faces
     * by converting {@code (worldDx, worldDy, worldDz)} through {@code Q_mount.conjugate()} into
     * mount-local {@code (targetYaw, targetPitch)}.
     */
    public void setTargetWorldDirection(Direction mountFace,
                                        double worldDx, double worldDy, double worldDz,
                                        float fallbackLocalYaw) {
        worldDirectionToLocalAngles(
                mountFace,
                worldDx, worldDy, worldDz,
                fallbackLocalYaw,
                scratchAimQuat, scratchAimVec, scratchAimAngles
        );
        setTargetOrientation(scratchAimAngles[0], scratchAimAngles[1]);
    }

    /**
     * Writes the achieved unit world-space target direction (after mount-local pitch clamping)
     * into the internal scratch vector and returns it without allocating.
     */
    public Vector3f getTargetWorldDirection(Direction mountFace) {
        return getBeamDirection(mountFace, this.targetYaw, this.targetPitch, scratchAimQuat, scratchAimVec);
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
            boolean finishedRotating = (this.yaw == this.targetYaw && this.yaw != this.lastRaycastYaw)
                    || (this.pitch == this.targetPitch && this.pitch != this.lastRaycastPitch);
            boolean staggeredTick = ((level.getGameTime() + (pos.hashCode() & 0x7FFFFFFF)) % OPTICS_REVALIDATE_INTERVAL) == 0L;
            if (this.raycastDirty || rotChanged || finishedRotating || staggeredTick) {
                this.raycastDirty = false;
                this.lastRaycastYaw = this.yaw;
                this.lastRaycastPitch = this.pitch;
                updateBeamOptics(level, pos, state);
            }
        } else {
            cleanupAllLightBlocks(level, false);
        }
        drainDeferredOrphanRemovals(level);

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
        boolean prevCenterHitWall = this.centerHitWall;
        float prevCenterHitNx = this.centerHitNx, prevCenterHitNy = this.centerHitNy, prevCenterHitNz = this.centerHitNz;
        int prevSegCount = this.beamSegmentCount;
        for (int i = 0; i < prevSegCount; i++) {
            this.prevSegmentSnapshot[i].copyFrom(this.beamSegments[i]);
        }
        System.arraycopy(this.sectorDistances, 0, this.prevSectorSnapshot, 0, SECTOR_COUNT);

        solveBeamOptics(level, pos, state, true);

        // ==================== COHERENT OCCLUDED PRIMARY & MULTI-BOUNCE LIGHT DISTRIBUTION ====================
        // Drive ground lighting strictly from the exact primary & reflected beam segments (including glass splits
        // and up to 3 bounces) used by the renderer, with per-voxel solid-wall stopping, diagonal corner sealing,
        // and spine-to-node LOS checks.
        float warmupRatio = this.currentLightLevel / 15.0f;
        depositPrimaryRayLights(level, pos, warmupRatio);
        for (int i = 0; i < this.beamSegmentCount; i++) {
            BeamSegment seg = this.beamSegments[i];
            if (seg.isReflected) {
                depositReflectedSegmentLights(level, pos, seg, warmupRatio);
            }
        }

        // Strict Math.max merge of verified impact nodes strictly along the traced beam path:
        // exact voxel first, stepping at most 1 block back along -beamDir if blocked by kelp/seagrass (NEVER off-axis!)
        for (Map.Entry<Long, Integer> entry : scratchSecondaryLights.entrySet()) {
            int lvl = Mth.clamp(Math.round(entry.getValue() * warmupRatio), 1, 15);
            long packed = entry.getKey();
            int sx = BlockPos.getX(packed);
            int sy = BlockPos.getY(packed);
            int sz = BlockPos.getZ(packed);
            if (!tryMergeOpenLight(level, pos, sx, sy, sz, lvl)) {
                scratchPos.set(sx, sy, sz);
                if (level.isLoaded(scratchPos)) {
                    BlockState occState = LampOpticsHelper.resolveOpticalState(level, scratchPos, level.getBlockState(scratchPos));
                    if (classifyOpticalBlock(level, scratchPos, occState) == OpticalClass.REFRACTIVE_WATER) {
                        int backX = Mth.floor((sx + 0.5) - scratchForward.x);
                        int backY = Mth.floor((sy + 0.5) - scratchForward.y);
                        int backZ = Mth.floor((sz + 0.5) - scratchForward.z);
                        if (backX != sx || backY != sy || backZ != sz) {
                            tryMergeOpenLight(level, pos, backX, backY, backZ, lvl);
                        }
                    }
                }
            }
        }

        // Zero-flicker diff-only world reconciliation with ref-counted ownership & unloaded-chunk safety:
        // 1. Remove every tracked BlockPos absent from the new desired set BEFORE updating active positions.
        //    If a distant light's chunk is currently unloaded, keep it marked PENDING_REMOVAL so it can NEVER orphan!
        Iterator<Map.Entry<BlockPos, Integer>> it = activeLightLevels.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, Integer> placed = it.next();
            BlockPos oldPos = placed.getKey();
            if (!scratchDesiredLights.containsKey(oldPos)) {
                if (releaseLightBlock(level, oldPos, pos, true)) {
                    it.remove();
                } else {
                    placed.setValue(PENDING_REMOVAL);
                }
            }
        }
        // 2. Claim & place/update every desired BlockPos, checking (pos, LEVEL, WATERLOGGED) for zero steady-state writes
        for (Map.Entry<BlockPos, Integer> entry : scratchDesiredLights.entrySet()) {
            BlockPos targetPos = entry.getKey();
            int desiredLvl = entry.getValue();
            Integer prevLvl = activeLightLevels.get(targetPos);
            boolean needsWrite = (prevLvl == null || prevLvl.intValue() != desiredLvl);
            if (!needsWrite && level.isLoaded(targetPos)) {
                BlockState cur = level.getBlockState(targetPos);
                boolean expectedWater = cur.getFluidState().getType() == Fluids.WATER;
                if (!cur.is(Blocks.LIGHT)
                        || cur.getValue(LightBlock.LEVEL) < desiredLvl
                        || cur.getValue(BlockStateProperties.WATERLOGGED) != expectedWater) {
                    needsWrite = true;
                }
            }
            if (needsWrite && claimLightBlock(level, targetPos, pos, desiredLvl)) {
                activeLightLevels.put(targetPos, desiredLvl);
            }
        }
        setChanged();

        // Sync to clients whenever ANY optical distance, tint, hit normal, or segment parameter visibly changed
        boolean opticsChanged = Math.abs(this.beamDistance - prevBeamDist) > 0.08f
                || Math.abs(this.centerDistance - prevCenterDist) > 0.08f
                || this.centerHitWall != prevCenterHitWall
                || (this.centerHitWall && (
                        Math.abs(this.centerHitNx - prevCenterHitNx) > 0.05f
                        || Math.abs(this.centerHitNy - prevCenterHitNy) > 0.05f
                        || Math.abs(this.centerHitNz - prevCenterHitNz) > 0.05f))
                || this.beamSegmentCount != prevSegCount;
        if (!opticsChanged) {
            for (int i = 0; i < this.beamSegmentCount; i++) {
                BeamSegment cur = this.beamSegments[i];
                BeamSegment prev = this.prevSegmentSnapshot[i];
                if (Math.abs(cur.distance - prev.distance) > 0.12f
                        || cur.packFlags() != prev.packFlags()
                        || Math.abs(cur.r - prev.r) > 0.02f
                        || Math.abs(cur.g - prev.g) > 0.02f
                        || Math.abs(cur.b - prev.b) > 0.02f
                        || Math.abs(cur.intensity - prev.intensity) > 0.04f
                        || Math.abs(cur.originX - prev.originX) > 0.10f
                        || Math.abs(cur.originY - prev.originY) > 0.10f
                        || Math.abs(cur.originZ - prev.originZ) > 0.10f
                        || Math.abs(cur.dirX - prev.dirX) > 0.04f
                        || Math.abs(cur.dirY - prev.dirY) > 0.04f
                        || Math.abs(cur.dirZ - prev.dirZ) > 0.04f
                        || (cur.hitWall && (
                                Math.abs(cur.hitNx - prev.hitNx) > 0.05f
                                || Math.abs(cur.hitNy - prev.hitNy) > 0.05f
                                || Math.abs(cur.hitNz - prev.hitNz) > 0.05f))) {
                    opticsChanged = true;
                    break;
                }
            }
        }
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
     * and client ({@code collectLights = false}) so volumetric beam clipping, stained-glass tinting,
     * specular reflections, and ground illumination never disagree.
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

        // 1. Unified iterative beam segment chain: primary + up to 4 stained-glass color splits + up to 3 specular bounces
        clearBeamSegments();
        double curOx = originX, curOy = originY, curOz = originZ;
        double curDx = fwdX, curDy = fwdY, curDz = fwdZ;
        float curEnergy = 1.0f;
        float curLightEnergy = 1.0f;
        float curTraveled = 0.0f;
        float curR = DEFAULT_BEAM_R, curG = DEFAULT_BEAM_G, curB = DEFAULT_BEAM_B;
        boolean curIsTinted = false;
        boolean curStartsAtLens = true;
        boolean curStartsAtGlass = false;
        float curStartRadius = LENS_VISUAL_RADIUS;
        float curConeTan = CONE_DIVERGENCE_TAN;
        float curMaxVisualRadius = PRIMARY_MAX_VISUAL_RADIUS;
        int bounceCount = 0;
        int glassSplitCount = 0;
        int skipGlassX = Integer.MIN_VALUE, skipGlassY = Integer.MIN_VALUE, skipGlassZ = Integer.MIN_VALUE;

        float primaryLegDist = 0.0f;
        boolean primaryLegHitWall = false;
        float primaryLegNx = 0.0f, primaryLegNy = 0.0f, primaryLegNz = 0.0f;

        for (int iter = 0; iter < MAX_BEAM_SEGMENTS + 4 && this.beamSegmentCount < MAX_BEAM_SEGMENTS; iter++) {
            if (curEnergy < 0.04f) {
                break;
            }
            float remainingRange = (float) MAX_DISTANCE - curTraveled;
            if (bounceCount > 0 && remainingRange < MIN_REMAINING_RANGE) {
                break;
            }
            if (remainingRange <= 0.05f) {
                break;
            }
            float segMaxDist = (bounceCount > 0) ? (remainingRange * curEnergy) : remainingRange;
            BeamSegment seg = this.beamSegments[this.beamSegmentCount];
            boolean canEmitMore = (this.beamSegmentCount + 1 < MAX_BEAM_SEGMENTS);

            boolean collectPrimaryLight = collectLights && (bounceCount == 0);
            float exactDist = traceBeamSegment(
                    level, pos,
                    curOx, curOy, curOz,
                    curDx, curDy, curDz,
                    segMaxDist, curEnergy, curLightEnergy, curTraveled,
                    curR, curG, curB, curIsTinted,
                    curStartRadius, curConeTan, curMaxVisualRadius,
                    curStartsAtLens, curStartsAtGlass,
                    bounceCount, glassSplitCount, canEmitMore, collectPrimaryLight,
                    skipGlassX, skipGlassY, skipGlassZ,
                    seg
            );

            if (this.scratchNextKind == NEXT_GLASS) {
                if (bounceCount == 0) {
                    primaryLegDist += exactDist;
                }
                float endRadius = Math.min(curStartRadius + exactDist * curConeTan, curMaxVisualRadius);
                if (exactDist > 0.05f) {
                    // Keep incoming segment ending cleanly at the glass surface; start seamless continuation right after it
                    this.beamSegmentCount++;
                    curStartsAtLens = false;
                    curStartsAtGlass = true;
                } else {
                    // Glass sits directly touching the lens/mirror (< 0.05b): reuse this slot directly as tinted beam
                    seg.clear();
                }
                curStartRadius = endRadius;
                curOx = this.scratchNextOx;
                curOy = this.scratchNextOy;
                curOz = this.scratchNextOz;
                curEnergy = this.scratchNextEnergy;
                curLightEnergy = this.scratchNextLightEnergy;
                curR = this.scratchNextR;
                curG = this.scratchNextG;
                curB = this.scratchNextB;
                curIsTinted = this.scratchNextIsTinted;
                curTraveled += exactDist;
                glassSplitCount++;
                skipGlassX = this.scratchSkipGlassX;
                skipGlassY = this.scratchSkipGlassY;
                skipGlassZ = this.scratchSkipGlassZ;
                continue;
            }

            // Segment ended at a solid wall, sealed diagonal corner, or open-air range limit
            if (bounceCount == 0) {
                primaryLegDist += exactDist;
                primaryLegHitWall = seg.hitWall;
                primaryLegNx = seg.hitNx;
                primaryLegNy = seg.hitNy;
                primaryLegNz = seg.hitNz;
            }

            float minKeepDist = (bounceCount == 0) ? 0.12f : 0.25f;
            if (exactDist > minKeepDist) {
                this.beamSegmentCount++;
            } else {
                seg.clear();
                break;
            }

            if (this.scratchNextKind == NEXT_REFLECTION
                    && bounceCount < MAX_BOUNCES
                    && this.scratchNextEnergy >= MIN_BOUNCE_ENERGY
                    && this.beamSegmentCount < MAX_BEAM_SEGMENTS) {
                curTraveled += exactDist;
                bounceCount++;
                curOx = this.scratchNextOx;
                curOy = this.scratchNextOy;
                curOz = this.scratchNextOz;
                curDx = this.scratchNextDx;
                curDy = this.scratchNextDy;
                curDz = this.scratchNextDz;
                curEnergy = this.scratchNextEnergy;
                // Inherit exact tinted RGB color across mirror/semi-reflective reflections!
                curStartsAtLens = false;
                curStartsAtGlass = false;
                // Continue smoothly from exact hit radius at the reflective surface (zero widening/pinching jump)
                float hitRadius = Math.min(curStartRadius + exactDist * curConeTan, curMaxVisualRadius);
                curStartRadius = Math.min(hitRadius, REFL_MAX_VISUAL_RADIUS);
                curConeTan = REFL_CONE_TAN;
                curMaxVisualRadius = REFL_MAX_VISUAL_RADIUS;
                skipGlassX = skipGlassY = skipGlassZ = Integer.MIN_VALUE;
                continue;
            }
            break;
        }

        this.centerDistance = primaryLegDist;
        this.centerHitWall = primaryLegHitWall;
        this.centerHitNx = primaryLegNx;
        this.centerHitNy = primaryLegNy;
        this.centerHitNz = primaryLegNz;
        this.beamDistance = this.centerDistance;

        // 2. Server-side primary energy sampling + water/clear-ice Snell refraction + bounded sector cone width
        if (collectLights) {
            FluidState startFluid = level.getFluidState(pos);
            float initialN = (startFluid.is(Fluids.WATER) || startFluid.is(Fluids.FLOWING_WATER))
                    ? REFRACTIVE_INDEX_WATER : REFRACTIVE_INDEX_AIR;

            traceOpticalRay(
                    level, pos,
                    originX, originY, originZ,
                    fwdX, fwdY, fwdZ,
                    1.0f, 0.20f, 0.0f, Math.max(0.1f, this.centerDistance), 0, initialN,
                    0, true
            );

            // Symmetric 8 outer cone rays strictly bounded by centerDistance (used only for occluded lateral width)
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
                        1.0f, 0.10f, 0.0f, this.centerDistance, 0, initialN,
                        k + 1, true
                );
                this.sectorDistances[k] = Math.min(sDist, this.centerDistance);
            }
        }
        return this.beamDistance;
    }

    private void clearBeamSegments() {
        this.beamSegmentCount = 0;
        for (int i = 0; i < MAX_BEAM_SEGMENTS; i++) {
            this.beamSegments[i].clear();
        }
    }

    /**
     * Unified zero-allocation voxel-accurate 3D DDA tracer for one coherent beam segment (primary,
     * glass continuation, or specular reflection).
     * <ol>
     *   <li>Checks colored stained glass blocks AND thin stained glass panes FIRST (before solid/thin bypass),
     *       splitting seamlessly at the exact glass surface with vibrant RGB mixing and anti-double-tint tracking.</li>
     *   <li>Terminates strictly on {@code HARD_BLOCKER} ({@code tinted_glass}), {@code SOLID_OPAQUE}
     *       (full walls, {@code trd:mirrors}, {@code trd:semi_reflective}, solid-painted {@code paintable_wire}),
     *       or sealed diagonal corners, preparing the next tag-driven specular bounce while inheriting color.</li>
     * </ol>
     */
    private float traceBeamSegment(Level level, BlockPos selfPos,
                                   double ox, double oy, double oz,
                                   double dx, double dy, double dz,
                                   float maxSegDist, float startEnergy, float startLightEnergy, float traveledBefore,
                                   float r, float g, float b, boolean isTinted,
                                   float startRadius, float coneTan, float maxVisualRadius,
                                   boolean startsAtLens, boolean startsAtGlass,
                                   int bounceIndex, int glassSplitCount, boolean canEmitMore,
                                   boolean collectPrimaryLight,
                                   int skipGlassX, int skipGlassY, int skipGlassZ,
                                   BeamSegment outSeg) {
        outSeg.clear();
        this.scratchNextKind = NEXT_NONE;
        this.scratchNextEnergy = 0.0f;
        this.scratchNextLightEnergy = 0.0f;

        if (maxSegDist <= 0.05f || startEnergy < 0.04f) {
            return 0.0f;
        }

        outSeg.originX = (float) (ox - selfPos.getX());
        outSeg.originY = (float) (oy - selfPos.getY());
        outSeg.originZ = (float) (oz - selfPos.getZ());
        outSeg.dirX = (float) dx;
        outSeg.dirY = (float) dy;
        outSeg.dirZ = (float) dz;
        outSeg.r = r;
        outSeg.g = g;
        outSeg.b = b;
        outSeg.intensity = Mth.clamp(startEnergy, 0.0f, 1.0f);
        outSeg.startRadius = startRadius;
        outSeg.coneTan = coneTan;
        outSeg.maxVisualRadius = maxVisualRadius;
        outSeg.traveledBefore = traveledBefore;
        outSeg.startsAtLens = startsAtLens;
        outSeg.startsAtGlass = startsAtGlass;
        outSeg.isReflected = (bounceIndex > 0);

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
        int enterNx = 0, enterNy = 0, enterNz = 0;
        float curEnergy = startEnergy;
        float curLightEnergy = startLightEnergy;
        int selfX = selfPos.getX(), selfY = selfPos.getY(), selfZ = selfPos.getZ();

        for (int step = 0; step < 96 && tCur < maxSegDist; step++) {
            double tNext = Math.min(Math.min(tMaxX, tMaxY), Math.min(tMaxZ, maxSegDist));
            double voxelLen = Math.max(0.0, tNext - tCur);

            boolean skipSelf = (bounceIndex == 0 && startsAtLens && vx == selfX && vy == selfY && vz == selfZ);
            boolean skipMirrorGrazing = (bounceIndex > 0 && !startsAtGlass && step == 0 && tNext < 0.08);
            boolean isSameGlassVoxel = (vx == skipGlassX && vy == skipGlassY && vz == skipGlassZ);

            if (!skipSelf && !skipMirrorGrazing && !isSameGlassVoxel) {
                scratchPos.set(vx, vy, vz);
                if (!level.isLoaded(scratchPos)) {
                    outSeg.distance = (float) tCur;
                    return outSeg.distance;
                }

                BlockState bs = LampOpticsHelper.resolveOpticalState(level, scratchPos, level.getBlockState(scratchPos));
                OpticalClass matClass = classifyOpticalBlock(level, scratchPos, bs);

                // ==================== PRIORITY 1B: STAINED GLASS BLOCKS & THIN PANES (BEFORE THIN BYPASS!) ====================
                Integer glassArgb = (matClass != OpticalClass.HARD_BLOCKER)
                        ? LampOpticsHelper.getGlassTintArgb(level, scratchPos, selfPos, bs)
                        : null;
                if (glassArgb != null) {
                    boolean isPane = LampOpticsHelper.isThinGlassPane(level, scratchPos, bs);
                    boolean hitGlass = false;
                    double hitDist = tCur;
                    double hitX = ox + dx * tCur;
                    double hitY = oy + dy * tCur;
                    double hitZ = oz + dz * tCur;

                    if (!isPane) {
                        hitGlass = true;
                    } else {
                        VoxelShape shape = bs.getShape(level, scratchPos);
                        if (!shape.isEmpty()) {
                            double c0 = Math.max(0.0, tCur - 0.005);
                            double c1 = Math.min(maxSegDist, tNext + 0.005);
                            BlockHitResult hit = shape.clip(
                                    new Vec3(ox + dx * c0, oy + dy * c0, oz + dz * c0),
                                    new Vec3(ox + dx * c1, oy + dy * c1, oz + dz * c1),
                                    scratchPos
                            );
                            if (hit != null) {
                                hitGlass = true;
                                Vec3 loc = hit.getLocation();
                                hitX = loc.x;
                                hitY = loc.y;
                                hitZ = loc.z;
                                hitDist = Math.sqrt((hitX - ox) * (hitX - ox)
                                        + (hitY - oy) * (hitY - oy)
                                        + (hitZ - oz) * (hitZ - oz));
                            }
                        }
                    }

                    if (hitGlass) {
                        float ndAtten = LampOpticsHelper.applyStainedGlassTint(
                                glassArgb, r, g, b, isTinted, this.scratchTintRgb);
                        float trans = isPane ? GLASS_PANE_TRANSMISSION : GLASS_BLOCK_TRANSMISSION;
                        float nextEnergy = curEnergy * trans * ndAtten;
                        float nextLightEnergy = curLightEnergy * trans * ndAtten;

                        if (glassSplitCount < MAX_GLASS_SPLITS && canEmitMore) {
                            if (collectPrimaryLight && hitDist > tCur) {
                                recordPrimaryRayProgress(0, traveledBefore + tCur, traveledBefore + hitDist, curLightEnergy);
                            }
                            outSeg.distance = (float) hitDist;
                            outSeg.endsAtGlass = true;
                            outSeg.hitWall = false;

                            this.scratchNextKind = NEXT_GLASS;
                            this.scratchNextOx = hitX;
                            this.scratchNextOy = hitY;
                            this.scratchNextOz = hitZ;
                            this.scratchNextDx = dx;
                            this.scratchNextDy = dy;
                            this.scratchNextDz = dz;
                            this.scratchNextEnergy = nextEnergy;
                            this.scratchNextLightEnergy = nextLightEnergy;
                            this.scratchNextR = this.scratchTintRgb[0];
                            this.scratchNextG = this.scratchTintRgb[1];
                            this.scratchNextB = this.scratchTintRgb[2];
                            this.scratchNextIsTinted = true;
                            this.scratchSkipGlassX = vx;
                            this.scratchSkipGlassY = vy;
                            this.scratchSkipGlassZ = vz;
                            return outSeg.distance;
                        } else {
                            // Glass split budget reached: still transmit cleanly without blocking
                            curEnergy = nextEnergy;
                            curLightEnergy = nextLightEnergy;
                        }
                    }
                } else if (matClass == OpticalClass.HARD_BLOCKER || matClass == OpticalClass.SOLID_OPAQUE) {
                    boolean guaranteedFullCube = (matClass == OpticalClass.HARD_BLOCKER)
                            || bs.is(LampOpticsHelper.MIRRORS)
                            || bs.is(LampOpticsHelper.SEMI_REFLECTIVE)
                            || bs.is(Blocks.PACKED_ICE)
                            || bs.is(Blocks.BLUE_ICE)
                            || bs.isSolidRender(level, scratchPos)
                            || bs.getLightBlock(level, scratchPos) >= 15
                            || bs.isCollisionShapeFullBlock(level, scratchPos);

                    boolean hitSolid = false;
                    double hitDist = tCur;
                    double hitX = ox + dx * tCur;
                    double hitY = oy + dy * tCur;
                    double hitZ = oz + dz * tCur;
                    double nx = enterNx, ny = enterNy, nz = enterNz;

                    if (guaranteedFullCube) {
                        hitSolid = true;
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
                            BlockHitResult hit = shape.clip(
                                    new Vec3(ox + dx * clipStartT, oy + dy * clipStartT, oz + dz * clipStartT),
                                    new Vec3(ox + dx * clipEndT, oy + dy * clipEndT, oz + dz * clipEndT),
                                    scratchPos
                            );
                            if (hit != null) {
                                hitSolid = true;
                                Vec3 loc = hit.getLocation();
                                hitX = loc.x; hitY = loc.y; hitZ = loc.z;
                                hitDist = Math.sqrt((hitX - ox) * (hitX - ox)
                                        + (hitY - oy) * (hitY - oy)
                                        + (hitZ - oz) * (hitZ - oz));
                                Direction face = hit.getDirection();
                                nx = face.getStepX(); ny = face.getStepY(); nz = face.getStepZ();
                            }
                        }
                    }

                    if (hitSolid) {
                        if (collectPrimaryLight && hitDist > 0.05) {
                            recordPrimaryRayProgress(0, traveledBefore + tCur,
                                    traveledBefore + Math.max(tCur, hitDist - 0.15), curLightEnergy);
                        }
                        outSeg.distance = (float) hitDist;
                        outSeg.hitWall = true;
                        outSeg.endsAtGlass = false;
                        outSeg.hitNx = (float) nx;
                        outSeg.hitNy = (float) ny;
                        outSeg.hitNz = (float) nz;

                        // Tag-driven specular reflection: trd:mirrors (0.92, up to 3 bounces) vs trd:semi_reflective (0.62, up to 2 bounces)
                        if (canEmitMore && matClass == OpticalClass.SOLID_OPAQUE) {
                            float reflectivity = LampOpticsHelper.getFloodlightBounceReflectivity(bs);
                            int maxBouncesForFace = LampOpticsHelper.isMirrorSurface(bs)
                                    ? MAX_BOUNCES
                                    : MAX_SEMI_REFLECTIVE_BOUNCES;
                            if (bounceIndex < maxBouncesForFace && reflectivity >= MIN_SPECULAR_REFLECTIVITY) {
                                float nextEnergy = curEnergy * reflectivity;
                                if (nextEnergy >= MIN_BOUNCE_ENERGY) {
                                    double dot = dx * nx + dy * ny + dz * nz;
                                    if (dot < -1.0e-4) {
                                        double rdx = dx - 2.0 * dot * nx;
                                        double rdy = dy - 2.0 * dot * ny;
                                        double rdz = dz - 2.0 * dot * nz;
                                        double rLen = Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz);
                                        if (rLen > 1.0e-6) {
                                            this.scratchNextKind = NEXT_REFLECTION;
                                            this.scratchNextOx = hitX + nx * 0.03;
                                            this.scratchNextOy = hitY + ny * 0.03;
                                            this.scratchNextOz = hitZ + nz * 0.03;
                                            this.scratchNextDx = rdx / rLen;
                                            this.scratchNextDy = rdy / rLen;
                                            this.scratchNextDz = rdz / rLen;
                                            this.scratchNextEnergy = nextEnergy;
                                            this.scratchNextR = r;
                                            this.scratchNextG = g;
                                            this.scratchNextB = b;
                                            this.scratchNextIsTinted = isTinted;
                                        }
                                    }
                                }
                            }
                        }
                        return outSeg.distance;
                    }
                } else if (matClass == OpticalClass.REFRACTIVE_WATER && voxelLen > 0.0) {
                    curEnergy *= (float) Math.exp(-WATER_ABSORPTION_COEFF * voxelLen);
                    curLightEnergy *= (float) Math.exp(-WATER_LIGHT_ABSORPTION * voxelLen);
                } else if (matClass == OpticalClass.REFRACTIVE_CLEAR_ICE && voxelLen > 0.0) {
                    float iceTrans = (float) Math.exp(-ICE_ABSORPTION_COEFF * voxelLen);
                    curEnergy *= iceTrans;
                    curLightEnergy *= iceTrans;
                } else if (matClass == OpticalClass.TRANSPARENT) {
                    VoxelShape shape = bs.getShape(level, scratchPos);
                    if (!shape.isEmpty()) {
                        double c0 = Math.max(0.0, tCur - 0.005);
                        double c1 = Math.min(maxSegDist, tNext + 0.005);
                        BlockHitResult hit = shape.clip(
                                new Vec3(ox + dx * c0, oy + dy * c0, oz + dz * c0),
                                new Vec3(ox + dx * c1, oy + dy * c1, oz + dz * c1),
                                scratchPos
                        );
                        if (hit != null) {
                            float trans = getTransparentTransmittance(bs);
                            curEnergy *= trans;
                            curLightEnergy *= trans;
                        }
                    }
                }
            }

            if (collectPrimaryLight) {
                recordPrimaryRayProgress(0, traveledBefore + tCur, traveledBefore + tNext, curLightEnergy);
            }

            if (tNext >= maxSegDist - 1.0e-5) {
                outSeg.distance = maxSegDist;
                return maxSegDist;
            }

            boolean advX = (stepX != 0) && (tMaxX <= tNext + 1.0e-4);
            boolean advY = (stepY != 0) && (tMaxY <= tNext + 1.0e-4);
            boolean advZ = (stepZ != 0) && (tMaxZ <= tNext + 1.0e-4);
            int axisCount = (advX ? 1 : 0) + (advY ? 1 : 0) + (advZ ? 1 : 0);
            if (axisCount >= 2 && isDiagonalCornerSealed(level, vx, vy, vz,
                    advX ? stepX : 0, advY ? stepY : 0, advZ ? stepZ : 0, scratchCornerPos)) {
                double nx = advX ? -stepX : 0.0;
                double ny = advY ? -stepY : 0.0;
                double nz = advZ ? -stepZ : 0.0;
                double nLen = Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (nLen > 1.0e-5) {
                    nx /= nLen; ny /= nLen; nz /= nLen;
                }
                outSeg.distance = (float) tNext;
                outSeg.hitWall = true;
                outSeg.endsAtGlass = false;
                outSeg.hitNx = (float) nx;
                outSeg.hitNy = (float) ny;
                outSeg.hitNz = (float) nz;
                return outSeg.distance;
            }

            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                vx += stepX;
                tCur = tMaxX;
                tMaxX += tDeltaX;
                enterNx = -stepX; enterNy = 0; enterNz = 0;
            } else if (tMaxY <= tMaxZ) {
                vy += stepY;
                tCur = tMaxY;
                tMaxY += tDeltaY;
                enterNx = 0; enterNy = -stepY; enterNz = 0;
            } else {
                vz += stepZ;
                tCur = tMaxZ;
                tMaxZ += tDeltaZ;
                enterNx = 0; enterNy = 0; enterNz = -stepZ;
            }
        }

        outSeg.distance = (float) Math.min(tCur, maxSegDist);
        return outSeg.distance;
    }

    /**
     * Checks whether a simultaneous multi-axis DDA corner step is sealed by two orthogonal solid blockers
     * (zero allocations, matching {@link LampOpticsHelper}).
     */
    private boolean isDiagonalCornerSealed(Level level, int vx, int vy, int vz, int sx, int sy, int sz,
                                           BlockPos.MutableBlockPos tempPos) {
        boolean blockX = (sx != 0) && isVisualCornerSealingBlock(level, vx + sx, vy, vz, tempPos);
        boolean blockY = (sy != 0) && isVisualCornerSealingBlock(level, vx, vy + sy, vz, tempPos);
        boolean blockZ = (sz != 0) && isVisualCornerSealingBlock(level, vx, vy, vz + sz, tempPos);
        return (sx != 0 && sz != 0 && blockX && blockZ)
                || (sx != 0 && sy != 0 && blockX && blockY)
                || (sy != 0 && sz != 0 && blockY && blockZ);
    }

    private boolean isVisualCornerSealingBlock(Level level, int x, int y, int z, BlockPos.MutableBlockPos tempPos) {
        tempPos.set(x, y, z);
        if (!level.isLoaded(tempPos)) {
            return true;
        }
        BlockState bs = LampOpticsHelper.resolveOpticalState(level, tempPos, level.getBlockState(tempPos));
        OpticalClass cls = classifyOpticalBlock(level, tempPos, bs);
        if (cls == OpticalClass.HARD_BLOCKER) {
            return true;
        }
        if (cls == OpticalClass.SOLID_OPAQUE) {
            return bs.is(LampOpticsHelper.MIRRORS)
                    || bs.is(LampOpticsHelper.SEMI_REFLECTIVE)
                    || bs.is(Blocks.PACKED_ICE)
                    || bs.is(Blocks.BLUE_ICE)
                    || bs.isSolidRender(level, tempPos)
                    || bs.getLightBlock(level, tempPos) >= 15
                    || bs.isCollisionShapeFullBlock(level, tempPos);
        }
        return false;
    }

    /**
     * Zero-allocation voxel-accurate 3D DDA line-of-sight verifier between a verified beam spine point
     * {@code (x0, y0, z0)} and any candidate {@link Blocks#LIGHT} placement center {@code (x1, y1, z1)}.
     * Rejects any path crossing a full solid wall, {@code tinted_glass}, solid-painted {@code paintable_wire},
     * closed partial solid shape, or sealed diagonal corner — guaranteeing zero bleed through 1-block walls.
     */
    private boolean hasUnobstructedLightLOS(Level level, BlockPos selfPos,
                                            double x0, double y0, double z0,
                                            double x1, double y1, double z1) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq < 1.0e-6) {
            return true;
        }
        double dist = Math.sqrt(distSq);
        dx /= dist;
        dy /= dist;
        dz /= dist;

        int vx = Mth.floor(x0);
        int vy = Mth.floor(y0);
        int vz = Mth.floor(z0);

        int stepX = dx > 1.0e-7 ? 1 : (dx < -1.0e-7 ? -1 : 0);
        int stepY = dy > 1.0e-7 ? 1 : (dy < -1.0e-7 ? -1 : 0);
        int stepZ = dz > 1.0e-7 ? 1 : (dz < -1.0e-7 ? -1 : 0);

        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : 1.0e30;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : 1.0e30;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : 1.0e30;

        double tMaxX = stepX > 0 ? ((vx + 1.0) - x0) * tDeltaX : (stepX < 0 ? (x0 - vx) * tDeltaX : 1.0e30);
        double tMaxY = stepY > 0 ? ((vy + 1.0) - y0) * tDeltaY : (stepY < 0 ? (y0 - vy) * tDeltaY : 1.0e30);
        double tMaxZ = stepZ > 0 ? ((vz + 1.0) - z0) * tDeltaZ : (stepZ < 0 ? (z0 - vz) * tDeltaZ : 1.0e30);

        double tCur = 0.0;
        int selfX = selfPos.getX(), selfY = selfPos.getY(), selfZ = selfPos.getZ();

        for (int step = 0; step < 32 && tCur < dist - 1.0e-4; step++) {
            double tNext = Math.min(Math.min(tMaxX, tMaxY), Math.min(tMaxZ, dist));

            boolean isSelf = (vx == selfX && vy == selfY && vz == selfZ);
            if (!isSelf) {
                scratchLosPos.set(vx, vy, vz);
                if (!level.isLoaded(scratchLosPos)) {
                    return false;
                }
                BlockState bs = LampOpticsHelper.resolveOpticalState(level, scratchLosPos, level.getBlockState(scratchLosPos));
                OpticalClass cls = classifyOpticalBlock(level, scratchLosPos, bs);

                if (cls == OpticalClass.HARD_BLOCKER) {
                    return false;
                }
                if (cls == OpticalClass.SOLID_OPAQUE) {
                    boolean fullCube = bs.is(LampOpticsHelper.MIRRORS)
                            || bs.is(LampOpticsHelper.SEMI_REFLECTIVE)
                            || bs.is(Blocks.PACKED_ICE)
                            || bs.is(Blocks.BLUE_ICE)
                            || bs.isSolidRender(level, scratchLosPos)
                            || bs.getLightBlock(level, scratchLosPos) >= 15
                            || bs.isCollisionShapeFullBlock(level, scratchLosPos);
                    if (fullCube) {
                        return false;
                    }
                    VoxelShape shape = bs.getShape(level, scratchLosPos);
                    if (!shape.isEmpty()) {
                        double c0 = Math.max(0.0, tCur - 0.005);
                        double c1 = Math.min(dist, tNext + 0.005);
                        BlockHitResult hit = shape.clip(
                                new Vec3(x0 + dx * c0, y0 + dy * c0, z0 + dz * c0),
                                new Vec3(x0 + dx * c1, y0 + dy * c1, z0 + dz * c1),
                                scratchLosPos
                        );
                        if (hit != null) {
                            return false;
                        }
                    }
                }
            }

            if (tNext >= dist - 1.0e-4) {
                return true;
            }

            boolean advX = (stepX != 0) && (tMaxX <= tNext + 1.0e-4);
            boolean advY = (stepY != 0) && (tMaxY <= tNext + 1.0e-4);
            boolean advZ = (stepZ != 0) && (tMaxZ <= tNext + 1.0e-4);
            int axisCount = (advX ? 1 : 0) + (advY ? 1 : 0) + (advZ ? 1 : 0);
            if (axisCount >= 2 && isDiagonalCornerSealed(level, vx, vy, vz,
                    advX ? stepX : 0, advY ? stepY : 0, advZ ? stepZ : 0, scratchCornerPos)) {
                return false;
            }

            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                vx += stepX;
                tCur = tMaxX;
                tMaxX += tDeltaX;
            } else if (tMaxY <= tMaxZ) {
                vy += stepY;
                tCur = tMaxY;
                tMaxY += tDeltaY;
            } else {
                vz += stepZ;
                tCur = tMaxZ;
                tMaxZ += tDeltaZ;
            }
        }
        return true;
    }

    /**
     * Samples and merges light nodes at strict 2.0-block intervals strictly along the primary visual beam
     * segment ({@code 0 .. centerDistance - 0.15}), with occluded vertical floor projection and LOS-verified
     * lateral cone fill so light NEVER continues past a wall edge or bleeds through side walls.
     */
    private void depositPrimaryRayLights(ServerLevel level, BlockPos selfPos, float warmupRatio) {
        double originX = scratchOrigin.x;
        double originY = scratchOrigin.y;
        double originZ = scratchOrigin.z;
        double fwdX = scratchForward.x;
        double fwdY = scratchForward.y;
        double fwdZ = scratchForward.z;

        // 1. Center optical axis (ray 0): full brightness LEVEL 15 across first 60%, monotonic taper 15 -> 1 across final 40%
        //    (underwater voxels use dedicated 11 -> 15 ramp & seabed projection without collapsing to level 3-5)
        float centerMaxT = Math.min((float) MAX_DISTANCE, this.centerDistance - 0.15f);
        if (centerMaxT >= 0.75f) {
            float t = Math.min(1.5f, centerMaxT);
            while (true) {
                float energy = samplePrimaryRayEnergy(0, t);
                double cx = originX + fwdX * t;
                double cy = originY + fwdY * t;
                double cz = originZ + fwdZ * t;
                boolean inWater = isWaterVoxel(level, Mth.floor(cx), Mth.floor(cy), Mth.floor(cz));
                int lvl = computeRayLightLevel(t, energy, false, inWater, false, warmupRatio);
                if (lvl > 0) {
                    putDesiredLightWithFloorProjection(
                            level, selfPos,
                            cx, cy, cz,
                            cx, cy, cz,
                            fwdX, fwdY, fwdZ, lvl
                    );
                }
                if (t >= centerMaxT - 1.0e-3f) {
                    break;
                }
                t = Math.min(centerMaxT, t + LIGHT_SAMPLE_STEP);
            }
        }

        // Strong LEVEL 15 underwater seabed/rock impact illumination strictly at the traced impact voxel
        // (stepping at most 1 block back along -beamDir if blocked by kelp/seagrass — NEVER off-axis!)
        if (this.centerHitWall && this.centerDistance >= 0.45f) {
            double hitX = originX + fwdX * this.centerDistance + this.centerHitNx * 0.15;
            double hitY = originY + fwdY * this.centerDistance + this.centerHitNy * 0.15;
            double hitZ = originZ + fwdZ * this.centerDistance + this.centerHitNz * 0.15;
            double backT = Math.max(0.25, this.centerDistance - 0.85);
            double backX = originX + fwdX * backT;
            double backY = originY + fwdY * backT;
            double backZ = originZ + fwdZ * backT;

            boolean impactInWater = isWaterVoxel(level, Mth.floor(hitX), Mth.floor(hitY), Mth.floor(hitZ))
                    || isWaterVoxel(level, Mth.floor(backX), Mth.floor(backY), Mth.floor(backZ));
            if (impactInWater) {
                float impactEnergy = samplePrimaryRayEnergy(0, Math.max(0.0f, this.centerDistance - 0.25f));
                int impactLvl = computeRayLightLevel(this.centerDistance, impactEnergy, false, true, true, warmupRatio);
                if (impactLvl > 0) {
                    double spineT = Math.max(0.15, this.centerDistance - 0.50);
                    double spX = originX + fwdX * spineT;
                    double spY = originY + fwdY * spineT;
                    double spZ = originZ + fwdZ * spineT;
                    putDesiredLightWithFallback(
                            level, selfPos,
                            spX, spY, spZ,
                            hitX, hitY, hitZ,
                            fwdX, fwdY, fwdZ, impactLvl
                    );
                }
            }
        }

        // 2. Cohesive lateral cone fill STRICTLY bounded by centerMaxT AND verified by spine-to-node solid-block LOS!
        //    Outer rays can NEVER march past a struck wall or create a split second trail near a wall edge.
        if (centerMaxT < 1.0f) {
            return;
        }
        for (int k = 0; k < SECTOR_COUNT; k++) {
            float rayMaxT = Math.min(centerMaxT, this.sectorDistances[k] - 0.15f);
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
                float energy = Math.min(samplePrimaryRayEnergy(0, t), samplePrimaryRayEnergy(k + 1, t));
                double wx = rx + rdx * t;
                double wy = ry + rdy * t;
                double wz = rz + rdz * t;
                boolean inWater = isWaterVoxel(level, Mth.floor(wx), Mth.floor(wy), Mth.floor(wz));
                int lvl = computeRayLightLevel(t, energy, true, inWater, false, warmupRatio);
                if (lvl >= 4) {
                    double cx = originX + fwdX * t;
                    double cy = originY + fwdY * t;
                    double cz = originZ + fwdZ * t;

                    float rCone = LENS_APERTURE_RADIUS + t * CONE_DIVERGENCE_TAN;
                    if (rCone > 2.20f) {
                        putDesiredLightWithFloorProjection(
                                level, selfPos,
                                cx, cy, cz,
                                0.5 * (cx + wx), 0.5 * (cy + wy), 0.5 * (cz + wz),
                                fwdX, fwdY, fwdZ, lvl
                        );
                    }
                    float maxLateral = Math.min(rCone, Math.min(3.80f, (lvl - 3) * 0.42f));
                    if (maxLateral >= 0.65f) {
                        float blend = Mth.clamp(maxLateral / Math.max(0.01f, rCone), 0.0f, 1.0f);
                        putDesiredLightWithFloorProjection(
                                level, selfPos,
                                cx, cy, cz,
                                cx + (wx - cx) * blend, cy + (wy - cy) * blend, cz + (wz - cz) * blend,
                                fwdX, fwdY, fwdZ, lvl
                        );
                    }
                }
                if (t >= rayMaxT - 1.0e-3f) {
                    break;
                }
                t = Math.min(rayMaxT, t + LIGHT_SAMPLE_STEP);
            }
        }
    }

    /**
     * Marches voxel-by-voxel via airtight 3D DDA strictly along one exact rendered reflected bounce segment
     * {@code seg} so ground lighting matches every visual bounce 1-to-1, terminates immediately at any solid
     * wall (even 1-block-thick walls), and projects smoothly to grass with solid-block LOS verification.
     */
    private void depositReflectedSegmentLights(ServerLevel level, BlockPos selfPos,
                                               BeamSegment seg, float warmupRatio) {
        if (seg.distance <= 0.15f || seg.intensity <= 0.05f) {
            return;
        }
        double ox = selfPos.getX() + seg.originX;
        double oy = selfPos.getY() + seg.originY;
        double oz = selfPos.getZ() + seg.originZ;
        double dx = seg.dirX;
        double dy = seg.dirY;
        double dz = seg.dirZ;
        double dLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (dLen < 1.0e-5) {
            return;
        }
        dx /= dLen;
        dy /= dLen;
        dz /= dLen;

        // Build orthonormal lateral basis (scratchReflRight, scratchReflUp) for occluded reflected cone width
        if (Math.abs(dy) < 0.92) {
            scratchReflUp.set(0.0f, 1.0f, 0.0f);
        } else {
            scratchReflUp.set(1.0f, 0.0f, 0.0f);
        }
        scratchReflRight.set((float) dx, (float) dy, (float) dz).cross(scratchReflUp).normalize();
        scratchReflUp.set(scratchReflRight).cross((float) dx, (float) dy, (float) dz).normalize();

        float reflStartR = seg.startRadius;
        float maxLightT = seg.endsAtGlass ? seg.distance : Math.max(0.0f, seg.distance - 0.15f);
        if (maxLightT < 0.15f) {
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
        double nextSampleT = Math.min(1.0, maxLightT);
        float segEnergy = seg.intensity;
        double lastSafeT = 0.0;

        for (int step = 0; step < 96 && tCur < maxLightT && segEnergy >= 0.04f; step++) {
            double tNext = Math.min(Math.min(tMaxX, tMaxY), Math.min(tMaxZ, maxLightT));
            double voxelLen = Math.max(0.0, tNext - tCur);

            boolean skipMirrorGrazing = (!seg.startsAtGlass && step == 0 && tNext < 0.08);
            boolean skipStartGlassAtten = (seg.startsAtGlass && step == 0);
            if (!skipMirrorGrazing) {
                scratchPos.set(vx, vy, vz);
                if (!level.isLoaded(scratchPos)) {
                    break;
                }
                BlockState bs = LampOpticsHelper.resolveOpticalState(level, scratchPos, level.getBlockState(scratchPos));
                OpticalClass cls = classifyOpticalBlock(level, scratchPos, bs);

                if (cls == OpticalClass.HARD_BLOCKER) {
                    break;
                }
                if (cls == OpticalClass.SOLID_OPAQUE) {
                    boolean fullCube = bs.is(LampOpticsHelper.MIRRORS)
                            || bs.is(LampOpticsHelper.SEMI_REFLECTIVE)
                            || bs.is(Blocks.PACKED_ICE)
                            || bs.is(Blocks.BLUE_ICE)
                            || bs.isSolidRender(level, scratchPos)
                            || bs.getLightBlock(level, scratchPos) >= 15
                            || bs.isCollisionShapeFullBlock(level, scratchPos);
                    if (fullCube) {
                        break;
                    }
                    VoxelShape shape = bs.getShape(level, scratchPos);
                    if (!shape.isEmpty()) {
                        double c0 = Math.max(0.0, tCur - 0.005);
                        double c1 = Math.min(maxLightT, tNext + 0.005);
                        BlockHitResult hit = shape.clip(
                                new Vec3(ox + dx * c0, oy + dy * c0, oz + dz * c0),
                                new Vec3(ox + dx * c1, oy + dy * c1, oz + dz * c1),
                                scratchPos
                        );
                        if (hit != null) {
                            break;
                        }
                    }
                } else if (cls == OpticalClass.REFRACTIVE_WATER && voxelLen > 0.0) {
                    segEnergy *= (float) Math.exp(-WATER_LIGHT_ABSORPTION * voxelLen);
                } else if (cls == OpticalClass.REFRACTIVE_CLEAR_ICE && voxelLen > 0.0) {
                    segEnergy *= (float) Math.exp(-ICE_ABSORPTION_COEFF * voxelLen);
                } else if (cls == OpticalClass.TRANSPARENT && !skipStartGlassAtten) {
                    VoxelShape shape = bs.getShape(level, scratchPos);
                    if (!shape.isEmpty()) {
                        double c0 = Math.max(0.0, tCur - 0.005);
                        double c1 = Math.min(maxLightT, tNext + 0.005);
                        BlockHitResult hit = shape.clip(
                                new Vec3(ox + dx * c0, oy + dy * c0, oz + dz * c0),
                                new Vec3(ox + dx * c1, oy + dy * c1, oz + dz * c1),
                                scratchPos
                        );
                        if (hit != null) {
                            segEnergy *= getTransparentTransmittance(bs);
                        }
                    }
                }

                // Deposit reflected spine + occluded lateral/floor lights strictly inside this verified open segment
                boolean segVoxelInWater = (cls == OpticalClass.REFRACTIVE_WATER);
                while (nextSampleT <= tNext + 1.0e-4 && nextSampleT <= maxLightT + 1.0e-4) {
                    if (nextSampleT >= tCur - 1.0e-4) {
                        double st = Math.min(nextSampleT, maxLightT);
                        float totalDist = seg.traveledBefore + (float) st;
                        int lvl = computeRayLightLevel(totalDist, segEnergy, false, segVoxelInWater, false, warmupRatio);
                        if (lvl > 0) {
                            double sx = ox + dx * st;
                            double sy = oy + dy * st;
                            double sz = oz + dz * st;
                            putDesiredLightWithFloorProjection(
                                    level, selfPos,
                                    sx, sy, sz,
                                    sx, sy, sz,
                                    dx, dy, dz, lvl
                            );
                            // Cohesive lateral width matching the visual reflected cone (strictly LOS-verified!)
                            float reflRad = Math.min(reflStartR + (float) st * REFL_CONE_TAN, REFL_MAX_VISUAL_RADIUS);
                            int latLvl = Math.max(1, lvl - 1);
                            if (reflRad >= 0.85f && latLvl >= 4) {
                                double latDist = reflRad * 0.72;
                                putDesiredLightWithFloorProjection(
                                        level, selfPos,
                                        sx, sy, sz,
                                        sx + scratchReflRight.x * latDist,
                                        sy + scratchReflRight.y * latDist,
                                        sz + scratchReflRight.z * latDist,
                                        dx, dy, dz, latLvl
                                );
                                putDesiredLightWithFloorProjection(
                                        level, selfPos,
                                        sx, sy, sz,
                                        sx - scratchReflRight.x * latDist,
                                        sy - scratchReflRight.y * latDist,
                                        sz - scratchReflRight.z * latDist,
                                        dx, dy, dz, latLvl
                                );
                            }
                        }
                        lastSafeT = st;
                    }
                    nextSampleT += LIGHT_SAMPLE_STEP;
                }
            }

            if (tNext >= maxLightT - 1.0e-5) {
                lastSafeT = maxLightT;
                break;
            }

            boolean advX = (stepX != 0) && (tMaxX <= tNext + 1.0e-4);
            boolean advY = (stepY != 0) && (tMaxY <= tNext + 1.0e-4);
            boolean advZ = (stepZ != 0) && (tMaxZ <= tNext + 1.0e-4);
            int axisCount = (advX ? 1 : 0) + (advY ? 1 : 0) + (advZ ? 1 : 0);
            if (axisCount >= 2 && isDiagonalCornerSealed(level, vx, vy, vz,
                    advX ? stepX : 0, advY ? stepY : 0, advZ ? stepZ : 0, scratchCornerPos)) {
                lastSafeT = tNext;
                break;
            }

            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                vx += stepX;
                tCur = tMaxX;
                tMaxX += tDeltaX;
            } else if (tMaxY <= tMaxZ) {
                vy += stepY;
                tCur = tMaxY;
                tMaxY += tDeltaY;
            } else {
                vz += stepZ;
                tCur = tMaxZ;
                tMaxZ += tDeltaZ;
            }
        }

        // Gentle wall-impact node strictly on the front/lit face of the struck wall (verified by spine LOS)
        if (seg.hitWall && segEnergy >= 0.04f && lastSafeT >= 0.15) {
            float totalDist = seg.traveledBefore + seg.distance;
            double sx = ox + dx * Math.max(0.0, lastSafeT - 0.10);
            double sy = oy + dy * Math.max(0.0, lastSafeT - 0.10);
            double sz = oz + dz * Math.max(0.0, lastSafeT - 0.10);
            double hx = ox + dx * seg.distance + seg.hitNx * 0.15;
            double hy = oy + dy * seg.distance + seg.hitNy * 0.15;
            double hz = oz + dz * seg.distance + seg.hitNz * 0.15;
            boolean impactInWater = isWaterVoxel(level, Mth.floor(hx), Mth.floor(hy), Mth.floor(hz));
            int impactLvl = computeRayLightLevel(totalDist, segEnergy, false, impactInWater, impactInWater, warmupRatio);
            if (impactLvl > 0) {
                putDesiredLightWithFloorProjection(level, selfPos, sx, sy, sz, hx, hy, hz, dx, dy, dz, impactLvl);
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
     * Unified strictly monotonic light-level function used by BOTH in-flight ray nodes AND surface impact nodes:
     * keeps dry-air attenuation identical to {@code main} while providing bright underwater illumination
     * ({@code 11 -> 15} along the beam and {@code LEVEL 15} at underwater seabed/rock impacts).
     */
    private int computeRayLightLevel(float dist, float energy, boolean isOuterRay,
                                     boolean inWater, boolean isImpact, float warmupRatio) {
        if (energy <= 0.03f || dist > MAX_DISTANCE + (isImpact ? 0.5f : 0.0f)) {
            return 0;
        }
        float base = inWater
                ? computeUnderwaterBaseLevel(dist, isImpact)
                : computeSearchlightBaseLevel(dist);
        if (base <= 0.0f) {
            return 0;
        }
        float energyExp = inWater ? 0.45f : 1.00f;
        float energyScale = (float) Math.pow(Mth.clamp(energy, 0.0f, 1.0f), energyExp);
        float radialScale = isOuterRay ? OUTER_RAY_LIGHT_SCALE : 1.0f;
        float raw = base * energyScale * radialScale * warmupRatio;
        if (raw < 0.5f) {
            return 0;
        }
        return Mth.clamp(Math.round(raw), 1, 15);
    }

    /**
     * Dedicated underwater searchlight curve across {@code MAX_DISTANCE = 50} blocks so submerged beams
     * illuminate underwater terrain and seabeds brightly without collapsing under water attenuation.
     */
    private static float computeUnderwaterBaseLevel(float dist, boolean isImpact) {
        if (isImpact) {
            if (dist > MAX_DISTANCE + 0.5f) {
                return 0.0f;
            }
            if (dist <= 40.0f) {
                return 15.6f;
            }
            float farFrac = Mth.clamp((dist - 40.0f) / (MAX_DISTANCE - 40.0f), 0.0f, 1.0f);
            return Mth.lerp(farFrac, 15.6f, 11.0f);
        }
        if (dist <= 10.0f) {
            float u = Mth.clamp((dist - 1.5f) / 8.5f, 0.0f, 1.0f);
            return Mth.lerp(u, 11.0f, 15.0f);
        }
        if (dist <= 35.0f) {
            return 15.0f;
        }
        float farFrac = Mth.clamp((dist - 35.0f) / (MAX_DISTANCE - 35.0f), 0.0f, 1.0f);
        return Mth.lerp(farFrac, 15.0f, 2.0f);
    }

    /**
     * Zero-allocation check whether voxel {@code (x, y, z)} contains water (still/flowing water,
     * waterlogged light nodes, seagrass, tall_seagrass, kelp, etc.).
     */
    private boolean isWaterVoxel(Level level, int x, int y, int z) {
        scratchPos.set(x, y, z);
        if (!level.isLoaded(scratchPos)) {
            return false;
        }
        FluidState fs = level.getFluidState(scratchPos);
        return fs.is(Fluids.WATER) || fs.is(Fluids.FLOWING_WATER);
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
     * Places a beam light node at {@code (wx, wy, wz)} ONLY after verifying unobstructed solid-block LOS from
     * the beam spine {@code (spineX, spineY, spineZ)}, and on shallow/downward beams ({@code rayDy <= 0.12})
     * projects through 1-3 blocks of unobstructed open air straight down onto a solid floor beneath the beam
     * (resolving camouflaged {@code paintable_wire} and verifying LOS so light NEVER bleeds across walls/roofs).
     */
    private boolean putDesiredLightWithFloorProjection(ServerLevel level, BlockPos selfPos,
                                                       double spineX, double spineY, double spineZ,
                                                       double wx, double wy, double wz,
                                                       double rayDx, double rayDy, double rayDz,
                                                       int lightLevel) {
        if (!putDesiredLightWithFallback(level, selfPos, spineX, spineY, spineZ, wx, wy, wz, rayDx, rayDy, rayDz, lightLevel)) {
            return false;
        }
        // Only project vertically onto floor for dry-air horizontal/shallow/downward beams (NEVER drop underwater lights off-axis!)
        if (rayDy > 0.12 || lightLevel < 2) {
            return true;
        }

        int px = scratchPlacedPos.getX();
        int py = scratchPlacedPos.getY();
        int pz = scratchPlacedPos.getZ();
        if (isWaterVoxel(level, px, py, pz)) {
            return true;
        }

        // Walk straight down up to 4 blocks of OPEN_AIR to find a solid floor below this dry-air beam node
        for (int drop = 1; drop <= 4; drop++) {
            int checkY = py - drop;
            scratchFloorPos.set(px, checkY, pz);
            if (!level.isLoaded(scratchFloorPos)) {
                return true;
            }
            BlockState belowState = LampOpticsHelper.resolveOpticalState(level, scratchFloorPos, level.getBlockState(scratchFloorPos));
            OpticalClass belowClass = classifyOpticalBlock(level, scratchFloorPos, belowState);

            if (belowClass == OpticalClass.OPEN_AIR) {
                continue;
            }
            // Stop cleanly on solid floor (NEVER project through water, tinted_glass, roofs, ice, or solid paintable_wire!)
            if (belowClass == OpticalClass.SOLID_OPAQUE) {
                if (drop >= 2) {
                    int airAboveFloorY = checkY + 1;
                    if (hasUnobstructedLightLOS(level, selfPos, spineX, spineY, spineZ,
                            px + 0.5, airAboveFloorY + 0.5, pz + 0.5)) {
                        int floorLevel = (drop <= 3) ? lightLevel : Math.max(1, lightLevel - 1);
                        tryMergeOpenLight(level, selfPos, px, airAboveFloorY, pz, floorLevel);
                    }
                }
            }
            return true;
        }
        return true;
    }

    /**
     * Places a candidate light node strictly along the traced beam at {@code (wx, wy, wz)} verified by
     * solid-block LOS from the beam spine. Underwater voxels blocked by passable kelp/seagrass step at
     * most 1 block back along {@code -beamDir} (never vertically off-axis).
     */
    private boolean putDesiredLightWithFallback(ServerLevel level, BlockPos selfPos,
                                                double spineX, double spineY, double spineZ,
                                                double wx, double wy, double wz,
                                                double fwdX, double fwdY, double fwdZ,
                                                int lightLevel) {
        int bx = Mth.floor(wx);
        int by = Mth.floor(wy);
        int bz = Mth.floor(wz);

        // 1. Primary exact voxel (must have unobstructed LOS from beam spine)
        if (hasUnobstructedLightLOS(level, selfPos, spineX, spineY, spineZ, bx + 0.5, by + 0.5, bz + 0.5)
                && tryMergeOpenLight(level, selfPos, bx, by, bz, lightLevel)) {
            scratchPlacedPos.set(bx, by, bz);
            return true;
        }

        // Classify occupying block so we NEVER hop +Y over a 1-block solid wall/roof or underwater off-axis
        scratchPos.set(bx, by, bz);
        OpticalClass occClass = OpticalClass.SOLID_OPAQUE;
        if (level.isLoaded(scratchPos)) {
            BlockState occState = LampOpticsHelper.resolveOpticalState(level, scratchPos, level.getBlockState(scratchPos));
            occClass = classifyOpticalBlock(level, scratchPos, occState);
        }

        // 2. Dry-air land only: 1 block above (+Y) above passable grass/transparent obstacles or grazing solid floor
        //    (underwater REFRACTIVE_WATER kelp/seagrass skips +Y and steps strictly 1 block back along -beamDir!)
        boolean isWaterVoxelOcc = (occClass == OpticalClass.REFRACTIVE_WATER);
        boolean allowStepUp = !isWaterVoxelOcc
                && (occClass == OpticalClass.OPEN_AIR || occClass == OpticalClass.TRANSPARENT || fwdY < -0.05);
        if (allowStepUp
                && hasUnobstructedLightLOS(level, selfPos, spineX, spineY, spineZ, bx + 0.5, by + 1.5, bz + 0.5)
                && tryMergeOpenLight(level, selfPos, bx, by + 1, bz, lightLevel)) {
            scratchPlacedPos.set(bx, by + 1, bz);
            return true;
        }

        // 3. At most 1 block back along the ray (-beamDir): stays strictly on the traced beam trajectory
        int backX = Mth.floor(wx - fwdX);
        int backY = Mth.floor(wy - fwdY);
        int backZ = Mth.floor(wz - fwdZ);
        if ((backX != bx || backY != by || backZ != bz)
                && hasUnobstructedLightLOS(level, selfPos, spineX, spineY, spineZ, backX + 0.5, backY + 0.5, backZ + 0.5)
                && tryMergeOpenLight(level, selfPos, backX, backY, backZ, lightLevel)) {
            scratchPlacedPos.set(backX, backY, backZ);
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

    private void recordSecondaryLight(Level level, BlockPos pos, float totalDist, float energy, boolean isImpact) {
        if (totalDist < (isImpact ? 0.45f : 0.75f) || totalDist > MAX_DISTANCE + (isImpact ? 0.5f : 0.0f) || energy <= 0.05f) {
            return;
        }
        boolean inWater = false;
        if (level.isLoaded(pos)) {
            FluidState fs = level.getFluidState(pos);
            inWater = fs.is(Fluids.WATER) || fs.is(Fluids.FLOWING_WATER);
        }
        int lvl = computeRayLightLevel(totalDist, energy, false, inWater, isImpact && inWater, 1.0f);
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
                        if (primaryRayIdx == 0 || primaryRayIdx == -1) {
                            scratchBouncePos.set(
                                    Mth.floor(ox + dx * hitDist + nx * 0.15),
                                    Mth.floor(oy + dy * hitDist + ny * 0.15),
                                    Mth.floor(oz + dz * hitDist + nz * 0.15)
                            );
                            recordSecondaryLight(level, scratchBouncePos, traveledDist + (float) hitDist, energy, true);
                        }
                    }
                    return (float) hitDist;
                }

                // ==================== PRIORITY 2: SOLID OPAQUE BLOCKS (PACKED_ICE, BLUE_ICE, METALS, WALLS) ====================
                // 0% transmission — STOP FORWARD RAY DEAD + specular Law of Reflection ONLY if R >= 0.45!
                if (matClass == OpticalClass.SOLID_OPAQUE) {
                    boolean guaranteedFullCube = bs.is(LampOpticsHelper.MIRRORS)
                            || bs.is(LampOpticsHelper.SEMI_REFLECTIVE)
                            || bs.is(Blocks.PACKED_ICE)
                            || bs.is(Blocks.BLUE_ICE)
                            || bs.isSolidRender(level, scratchPos)
                            || bs.getLightBlock(level, scratchPos) >= 15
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
                            nextSecondarySampleT = recordOpenSegment(level, primaryRayIdx, ox, oy, oz, dx, dy, dz,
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
                            if (hitDist > 0.20 && (primaryRayIdx == 0 || primaryRayIdx == -1)) {
                                scratchBouncePos.set(
                                        Mth.floor(hitX + nx * 0.15),
                                        Mth.floor(hitY + ny * 0.15),
                                        Mth.floor(hitZ + nz * 0.15)
                                );
                                recordSecondaryLight(level, scratchBouncePos, traveledDist + (float) hitDist, energy, true);
                            }
                        }

                        // Specular bounces & stained-glass splits are handled by the unified iterative traceBeamSegment chain
                        return (float) hitDist;
                    }
                } else if (matClass == OpticalClass.OPEN_AIR
                        || matClass == OpticalClass.REFRACTIVE_WATER
                        || matClass == OpticalClass.REFRACTIVE_CLEAR_ICE) {
                    // ==================== PRIORITY 3A: OPEN AIR / WATER / CLEAR ICE (STRAIGHT PARITY WITH VISUAL BEAM) ====================
                    // Pass straight through water & clear ice identically to traceBeamSegment (NO Snell bending / TIR
                    // divergence at shallow water-entry angles so light blocks ALWAYS stay locked to the volumetric cone!)
                    boolean isWater = (matClass == OpticalClass.REFRACTIVE_WATER);
                    boolean isClearIce = (matClass == OpticalClass.REFRACTIVE_CLEAR_ICE);

                    if (isWater && segLen > 0.0) {
                        energy *= (float) Math.exp(-WATER_LIGHT_ABSORPTION * segLen);
                    } else if (isClearIce && segLen > 0.0) {
                        energy *= (float) Math.exp(-ICE_ABSORPTION_COEFF * segLen);
                    }

                    if (collectLights) {
                        nextSecondarySampleT = recordOpenSegment(level, primaryRayIdx, ox, oy, oz, dx, dy, dz,
                                traveledDist, tCur, tNext, nextSecondarySampleT, energy, !isClearIce);
                    }
                } else {
                    // ==================== PRIORITY 3B: TRUE TRANSPARENT / PERFORATED BLOCKS ====================
                    // Clear/stained glass, panes, iron bars, fences, cables, E27 lamps — bypass thin shapes or transmit cleanly!
                    VoxelShape shape = bs.getShape(level, scratchPos);
                    if (shape.isEmpty()) {
                        if (collectLights) {
                            nextSecondarySampleT = recordOpenSegment(level, primaryRayIdx, ox, oy, oz, dx, dy, dz,
                                    traveledDist, tCur, tNext, nextSecondarySampleT, energy, false);
                        }
                    } else {
                        double clipStartT = Math.max(0.0, tCur - 0.005);
                        double clipEndT = Math.min(maxSegDist, tNext + 0.005);
                        Vec3 segStart = new Vec3(ox + dx * clipStartT, oy + dy * clipStartT, oz + dz * clipStartT);
                        Vec3 segEnd = new Vec3(ox + dx * clipEndT, oy + dy * clipEndT, oz + dz * clipEndT);
                        BlockHitResult hit = shape.clip(segStart, segEnd, scratchPos);

                        if (hit != null) {
                            Integer glassArgb = LampOpticsHelper.getGlassTintArgb(level, scratchPos, selfPos, bs);
                            if (glassArgb != null) {
                                float rawR = ((glassArgb >> 16) & 0xFF) * (1.0f / 255.0f);
                                float rawG = ((glassArgb >> 8) & 0xFF) * (1.0f / 255.0f);
                                float rawB = (glassArgb & 0xFF) * (1.0f / 255.0f);
                                float ndAtten = Math.max(rawR, Math.max(rawG, rawB)) < 0.22f ? DARK_ND_GLASS_ATTENUATION : 1.0f;
                                float trans = LampOpticsHelper.isThinGlassPane(level, scratchPos, bs)
                                        ? GLASS_PANE_TRANSMISSION : GLASS_BLOCK_TRANSMISSION;
                                energy *= trans * ndAtten;
                            } else {
                                energy *= getTransparentTransmittance(bs);
                            }
                        }
                        if (collectLights) {
                            nextSecondarySampleT = recordOpenSegment(level, primaryRayIdx, ox, oy, oz, dx, dy, dz,
                                    traveledDist, tCur, tNext, nextSecondarySampleT, energy, false);
                        }
                    }
                }
            }

            if (tNext >= maxSegDist - 1.0e-5) {
                return maxSegDist;
            }

            // Airtight diagonal corner-seal check (prevents rays leaking through 1-block diagonal corners)
            boolean advX = (stepX != 0) && (tMaxX <= tNext + 1.0e-4);
            boolean advY = (stepY != 0) && (tMaxY <= tNext + 1.0e-4);
            boolean advZ = (stepZ != 0) && (tMaxZ <= tNext + 1.0e-4);
            int axisCount = (advX ? 1 : 0) + (advY ? 1 : 0) + (advZ ? 1 : 0);
            if (axisCount >= 2 && isDiagonalCornerSealed(level, vx, vy, vz,
                    advX ? stepX : 0, advY ? stepY : 0, advZ ? stepZ : 0, scratchCornerPos)) {
                return (float) tNext;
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
     * along center-ray Snell-refracted water/clear-ice child rays.
     */
    private double recordOpenSegment(Level level, int primaryRayIdx,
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
                    recordSecondaryLight(level, scratchBouncePos, traveledDist + (float) sampleT, energy, false);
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

    public static float getFloodlightBounceReflectivity(BlockState state) {
        return LampOpticsHelper.getFloodlightBounceReflectivity(state);
    }

    private static Map<BlockPos, Map<BlockPos, Integer>> getOwnerMap(ServerLevel level) {
        synchronized (ACTIVE_LIGHT_OWNERS) {
            return ACTIVE_LIGHT_OWNERS.computeIfAbsent(level, k -> new HashMap<>());
        }
    }

    private static void enqueueDeferredRemoval(ServerLevel level, BlockPos lightPos) {
        synchronized (DEFERRED_ORPHAN_REMOVALS) {
            DEFERRED_ORPHAN_REMOVALS.computeIfAbsent(level, k -> new HashSet<>()).add(lightPos.immutable());
        }
    }

    private static void drainDeferredOrphanRemovals(ServerLevel level) {
        Set<BlockPos> deferred;
        synchronized (DEFERRED_ORPHAN_REMOVALS) {
            deferred = DEFERRED_ORPHAN_REMOVALS.get(level);
            if (deferred == null || deferred.isEmpty()) {
                return;
            }
            Iterator<BlockPos> it = deferred.iterator();
            while (it.hasNext()) {
                BlockPos p = it.next();
                if (!level.isLoaded(p)) {
                    continue;
                }
                if (releaseLightBlock(level, p, null, true)) {
                    it.remove();
                }
            }
        }
    }

    private static void registerOwnerInMemory(ServerLevel level, BlockPos lightPos, BlockPos ownerPos, int lightLevel) {
        int clamped = Mth.clamp(lightLevel, 1, 15);
        Map<BlockPos, Map<BlockPos, Integer>> levelMap = getOwnerMap(level);
        synchronized (levelMap) {
            levelMap.computeIfAbsent(lightPos.immutable(), k -> new HashMap<>(2))
                    .put(ownerPos.immutable(), clamped);
        }
    }

    private boolean claimLightBlock(ServerLevel level, BlockPos p, BlockPos ownerPos, int lightLevel) {
        if (!level.isLoaded(p)) {
            return false;
        }
        BlockState bs = level.getBlockState(p);
        boolean isWaterSource = bs.is(Blocks.WATER) && bs.getFluidState().isSource();
        if (!bs.isAir() && !bs.is(Blocks.LIGHT) && !isWaterSource) {
            return false;
        }

        int clamped = Mth.clamp(lightLevel, 1, 15);
        int bestLevel = clamped;
        Map<BlockPos, Map<BlockPos, Integer>> levelMap = getOwnerMap(level);
        synchronized (levelMap) {
            Map<BlockPos, Integer> owners = levelMap.computeIfAbsent(p.immutable(), k -> new HashMap<>(2));
            owners.put(ownerPos.immutable(), clamped);
            for (int lvl : owners.values()) {
                if (lvl > bestLevel) {
                    bestLevel = lvl;
                }
            }
        }

        boolean isWater = bs.getFluidState().getType() == Fluids.WATER;
        BlockState desiredLight = Blocks.LIGHT.defaultBlockState()
                .setValue(LightBlock.LEVEL, bestLevel)
                .setValue(BlockStateProperties.WATERLOGGED, isWater);
        if (!bs.equals(desiredLight)) {
            level.setBlock(p, desiredLight, Block.UPDATE_ALL);
        }
        return true;
    }

    /**
     * Releases an owner's claim on {@code p} and removes or downgrades the light block in-world if
     * {@code removeInWorld} is true and the chunk is loaded. Returns {@code true} when world state
     * was handled (or block was already non-light), or {@code false} if the chunk is currently unloaded
     * so callers keep {@code p} tracked until it can be removed cleanly.
     */
    private static boolean releaseLightBlock(ServerLevel level, BlockPos p, @Nullable BlockPos ownerPos, boolean removeInWorld) {
        int remainingBestLevel = 0;
        Map<BlockPos, Map<BlockPos, Integer>> levelMap = getOwnerMap(level);
        synchronized (levelMap) {
            Map<BlockPos, Integer> owners = levelMap.get(p);
            if (owners != null) {
                if (ownerPos != null) {
                    owners.remove(ownerPos);
                }
                Iterator<Map.Entry<BlockPos, Integer>> oit = owners.entrySet().iterator();
                while (oit.hasNext()) {
                    Map.Entry<BlockPos, Integer> oe = oit.next();
                    BlockPos otherPos = oe.getKey();
                    if (level.isLoaded(otherPos)) {
                        BlockState otherState = level.getBlockState(otherPos);
                        if (!(otherState.getBlock() instanceof FloodlightBlock) || !otherState.getValue(FloodlightBlock.LIT)) {
                            oit.remove();
                            continue;
                        }
                    }
                    if (oe.getValue() > remainingBestLevel) {
                        remainingBestLevel = oe.getValue();
                    }
                }
                if (owners.isEmpty()) {
                    levelMap.remove(p);
                }
            }
        }

        if (!removeInWorld) {
            return true;
        }
        if (!level.isLoaded(p)) {
            return false;
        }

        BlockState bs = level.getBlockState(p);
        boolean isLightBlock = bs.is(Blocks.LIGHT) || bs.is(ModBlocks.LAMP_LIGHT.get());
        if (!isLightBlock) {
            return true;
        }

        if (remainingBestLevel <= 0) {
            BlockState restored = (bs.hasProperty(BlockStateProperties.WATERLOGGED)
                    && bs.getValue(BlockStateProperties.WATERLOGGED))
                    ? Blocks.WATER.defaultBlockState()
                    : Blocks.AIR.defaultBlockState();
            level.setBlock(p, restored, Block.UPDATE_ALL);
        } else if (bs.is(Blocks.LIGHT) && bs.getValue(LightBlock.LEVEL) != remainingBestLevel) {
            level.setBlock(p, bs.setValue(LightBlock.LEVEL, remainingBestLevel), Block.UPDATE_ALL);
        }
        return true;
    }

    private void releaseAllOwnersInMemory(ServerLevel level) {
        for (BlockPos p : activeLightLevels.keySet()) {
            releaseLightBlock(level, p, worldPosition, false);
        }
    }

    public void cleanupAllLightBlocks(ServerLevel level) {
        cleanupAllLightBlocks(level, true);
    }

    public void cleanupAllLightBlocks(ServerLevel level, boolean blockDestroyed) {
        if (!activeLightLevels.isEmpty()) {
            boolean anyRemoved = false;
            Iterator<Map.Entry<BlockPos, Integer>> it = activeLightLevels.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<BlockPos, Integer> entry = it.next();
                BlockPos p = entry.getKey();
                if (releaseLightBlock(level, p, worldPosition, true)) {
                    it.remove();
                    anyRemoved = true;
                } else if (blockDestroyed) {
                    enqueueDeferredRemoval(level, p);
                    it.remove();
                    anyRemoved = true;
                } else {
                    entry.setValue(PENDING_REMOVAL);
                }
            }
            if (anyRemoved) {
                setChanged();
            }
        }
        if (this.beamDistance != 0.0f || this.beamSegmentCount > 0) {
            this.beamDistance = 0.0f;
            this.centerDistance = 0.0f;
            Arrays.fill(this.sectorDistances, 0.0f);
            clearBeamSegments();
            if (!blockDestroyed) {
                level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
            }
        }
    }

    public void cleanupLightBlocks() {
        if (level instanceof ServerLevel sl) {
            cleanupAllLightBlocks(sl, true);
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
            if (!activeLightLevels.isEmpty()) {
                BlockState state = getBlockState();
                if (state.getBlock() instanceof FloodlightBlock && state.getValue(FloodlightBlock.LIT)) {
                    for (Map.Entry<BlockPos, Integer> entry : activeLightLevels.entrySet()) {
                        int lvl = entry.getValue();
                        if (lvl != PENDING_REMOVAL) {
                            registerOwnerInMemory(serverLevel, entry.getKey(), worldPosition, lvl > 0 ? lvl : 15);
                        }
                    }
                }
            }
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level instanceof ServerLevel serverLevel) {
            if (!activeLightLevels.isEmpty()) {
                // Only remove world light blocks if this block was actually destroyed/replaced (NEVER on chunk unload!)
                boolean blockGone = serverLevel.isLoaded(worldPosition)
                        && !(serverLevel.getBlockState(worldPosition).getBlock() instanceof FloodlightBlock);
                if (blockGone) {
                    cleanupAllLightBlocks(serverLevel, true);
                } else {
                    releaseAllOwnersInMemory(serverLevel);
                }
            }
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
        }
    }

    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        if (level instanceof ServerLevel serverLevel) {
            // Preserve activeLightLevels in NBT for reload & release only in-memory owner entries
            // (never call setBlock or clear activeLightLevels while neighbor chunks may already be unloaded!)
            releaseAllOwnersInMemory(serverLevel);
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
        tag.putBoolean("CenterHitWall", centerHitWall);
        if (centerHitWall) {
            tag.putFloat("CenterHitNx", centerHitNx);
            tag.putFloat("CenterHitNy", centerHitNy);
            tag.putFloat("CenterHitNz", centerHitNz);
        }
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

        tag.putInt("SegCount", beamSegmentCount);
        for (int i = 0; i < beamSegmentCount; i++) {
            BeamSegment seg = beamSegments[i];
            String p = "Seg" + i;
            tag.putFloat(p + "Ox", seg.originX);
            tag.putFloat(p + "Oy", seg.originY);
            tag.putFloat(p + "Oz", seg.originZ);
            tag.putFloat(p + "Dx", seg.dirX);
            tag.putFloat(p + "Dy", seg.dirY);
            tag.putFloat(p + "Dz", seg.dirZ);
            tag.putFloat(p + "Dist", seg.distance);
            tag.putFloat(p + "R", seg.r);
            tag.putFloat(p + "G", seg.g);
            tag.putFloat(p + "B", seg.b);
            tag.putFloat(p + "Int", seg.intensity);
            tag.putFloat(p + "SRad", seg.startRadius);
            tag.putFloat(p + "Tan", seg.coneTan);
            tag.putFloat(p + "MRad", seg.maxVisualRadius);
            tag.putFloat(p + "Trav", seg.traveledBefore);
            tag.putByte(p + "Flags", seg.packFlags());
            if (seg.hitWall) {
                tag.putFloat(p + "Nx", seg.hitNx);
                tag.putFloat(p + "Ny", seg.hitNy);
                tag.putFloat(p + "Nz", seg.hitNz);
            }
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
        centerHitWall = tag.getBoolean("CenterHitWall");
        if (centerHitWall) {
            centerHitNx = tag.getFloat("CenterHitNx");
            centerHitNy = tag.getFloat("CenterHitNy");
            centerHitNz = tag.getFloat("CenterHitNz");
        } else {
            centerHitNx = centerHitNy = centerHitNz = 0.0f;
        }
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

        clearBeamSegments();
        if (tag.contains("SegCount")) {
            int count = Mth.clamp(tag.getInt("SegCount"), 0, MAX_BEAM_SEGMENTS);
            for (int i = 0; i < count; i++) {
                BeamSegment seg = beamSegments[i];
                String p = "Seg" + i;
                seg.originX = tag.getFloat(p + "Ox");
                seg.originY = tag.getFloat(p + "Oy");
                seg.originZ = tag.getFloat(p + "Oz");
                seg.dirX = tag.getFloat(p + "Dx");
                seg.dirY = tag.getFloat(p + "Dy");
                seg.dirZ = tag.getFloat(p + "Dz");
                seg.distance = tag.getFloat(p + "Dist");
                seg.r = tag.contains(p + "R") ? tag.getFloat(p + "R") : DEFAULT_BEAM_R;
                seg.g = tag.contains(p + "G") ? tag.getFloat(p + "G") : DEFAULT_BEAM_G;
                seg.b = tag.contains(p + "B") ? tag.getFloat(p + "B") : DEFAULT_BEAM_B;
                seg.intensity = tag.getFloat(p + "Int");
                seg.startRadius = tag.contains(p + "SRad") ? tag.getFloat(p + "SRad") : LENS_VISUAL_RADIUS;
                seg.coneTan = tag.contains(p + "Tan") ? tag.getFloat(p + "Tan") : CONE_DIVERGENCE_TAN;
                seg.maxVisualRadius = tag.contains(p + "MRad") ? tag.getFloat(p + "MRad") : PRIMARY_MAX_VISUAL_RADIUS;
                seg.traveledBefore = tag.getFloat(p + "Trav");
                seg.unpackFlags(tag.getByte(p + "Flags"));
                if (seg.hitWall) {
                    seg.hitNx = tag.getFloat(p + "Nx");
                    seg.hitNy = tag.getFloat(p + "Ny");
                    seg.hitNz = tag.getFloat(p + "Nz");
                }
            }
            beamSegmentCount = count;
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
