package com.trd.block.entity.industrial.lighting;

import com.trd.api.industiral.energy.EnergyNetworkManager;
import com.trd.api.industiral.energy.IEnergyConnector;
import com.trd.api.industiral.energy.IEnergyReceiver;
import com.trd.api.industiral.energy.LightEnergyStorage;
import com.trd.block.basic.ModBlocks;
import com.trd.block.basic.industrial.lighting.LampLightBlock;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.block.basic.industrial.lighting.LinearTubeType;
import com.trd.block.entity.ModBlockEntities;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.Map;

/**
 * BlockEntity for 2-block T8 Linear Tube Light Fixtures (both MAIN and EXTENSION halves).
 * - MAIN stores independent per-slot tubes (0..1), independent per-slot fluorescent starter flicker
 *   timers, energy buffer, and physics-traced directional open-hemisphere helper light nodes emitted
 *   across BOTH blocks away from the opaque metal reflector housing.
 * - EXTENSION acts as a zero-overhead power/interaction proxy delegating all energy capabilities
 *   straight to the MAIN instance (deduplicated cleanly by EnergyNetwork's IdentityHashMap).
 */
public class LinearFixtureBlockEntity extends BlockEntity implements IEnergyReceiver, IEnergyConnector {

    // Packed per-slot tube visual state (type + lit + broken for Slot 0 & Slot 1) for chunk-baked LinearFixtureBakedModel
    public static final ModelProperty<Integer> PACKED_SLOTS_PROPERTY = new ModelProperty<>();

    // Fluorescent starter completes 3 crisp flashes in 15 ticks (0.75 s) and latches steady ON at tick 16 (0.80 s)
    private static final int FLUORESCENT_STEADY_TICK = 16;
    // Below 15% remaining life, fluorescent T8 tubes emit occasional subtle industrial warning stutters
    private static final float FLUORESCENT_EOL_FLICKER_THRESHOLD = 0.15f;

    private final LinearTubeType[] slots = new LinearTubeType[]{LinearTubeType.NONE, LinearTubeType.NONE};
    private final float[] slotDurability = new float[]{1.0f, 1.0f};
    private final boolean[] slotBroken = new boolean[]{false, false};
    private final int[] slotWarmupTicks = new int[]{0, 0};
    private final int[] slotUnpoweredTicks = new int[]{0, 0};
    private final boolean[] slotLit = new boolean[]{false, false};

    private long energyStored = 0L;
    private long lastReceivedTick = -1L;

    // Tracks placed LampLightBlock positions -> last claimed level for NBT persistence & diff-only updates
    private final Map<BlockPos, Integer> activeLightNodes = new HashMap<>(160);
    private final Long2ByteOpenHashMap desiredLightBuffer = new Long2ByteOpenHashMap(200);
    private boolean lightNodesDirty = true;
    private boolean lightNodesComputed = false;
    private int lastSteadyFluoCount = 0;
    private int lastSteadyLedCount = 0;

    // Thread-safe cached ModelData for chunk baking (rebuilt ONLY when slot type/lit/broken bits change)
    private volatile int cachedPackedSlots = 0;
    private volatile ModelData cachedModelData = ModelData.builder().with(PACKED_SLOTS_PROPERTY, 0).build();

    // Cached render/glare geometry vectors & AABB (recomputed ONLY when blockstate/orientation changes -> 0 allocs/frame)
    @Nullable
    private BlockState cachedGeomState = null;
    private float cachedMidX, cachedMidY, cachedMidZ;
    private float cachedAxisX, cachedAxisY, cachedAxisZ;
    private float cachedLatX, cachedLatY, cachedLatZ;
    private float cachedMountX, cachedMountY, cachedMountZ;
    @Nullable
    private Quaternionf cachedOrientation = null;
    @Nullable
    private AABB cachedRenderBounds = null;

    public LinearFixtureBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.LINEAR_FIXTURE_BE.get(), pos, state);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setBlockState(BlockState state) {
        super.setBlockState(state);
        this.cachedGeomState = null;
        this.cachedRenderBounds = null;
    }

    // ==================== CACHED RENDER GEOMETRY & CHUNK MODEL DATA ====================

    public void ensureGeometryCache(BlockState state) {
        if (state == cachedGeomState && cachedOrientation != null) {
            return;
        }
        if (!(state.getBlock() instanceof LinearFixtureBlock)) {
            return;
        }
        Direction mountFace = state.getValue(LinearFixtureBlock.MOUNT_FACE);
        Direction extendDir = state.getValue(LinearFixtureBlock.EXTEND_DIR);

        Vec3 mid = LinearFixtureBlock.transformLocalPoint(0.5, 0.095, 0.0, mountFace, extendDir);
        Vec3 lat = LinearFixtureBlock.getLateralAxis(mountFace, extendDir);

        this.cachedMidX = (float) mid.x;
        this.cachedMidY = (float) mid.y;
        this.cachedMidZ = (float) mid.z;

        this.cachedAxisX = extendDir.getStepX();
        this.cachedAxisY = extendDir.getStepY();
        this.cachedAxisZ = extendDir.getStepZ();

        this.cachedLatX = (float) lat.x;
        this.cachedLatY = (float) lat.y;
        this.cachedLatZ = (float) lat.z;

        this.cachedMountX = mountFace.getStepX();
        this.cachedMountY = mountFace.getStepY();
        this.cachedMountZ = mountFace.getStepZ();

        Matrix3f rot = new Matrix3f()
                .setColumn(0, this.cachedLatX, this.cachedLatY, this.cachedLatZ)
                .setColumn(1, this.cachedMountX, this.cachedMountY, this.cachedMountZ)
                .setColumn(2, -this.cachedAxisX, -this.cachedAxisY, -this.cachedAxisZ);
        this.cachedOrientation = new Quaternionf().setFromNormalized(rot);

        BlockPos partner = LinearFixtureBlock.getPartnerPos(worldPosition, state);
        this.cachedRenderBounds = new AABB(worldPosition).minmax(new AABB(partner)).inflate(2.0);
        this.cachedGeomState = state;
    }

    public float getCachedMidX() { return cachedMidX; }
    public float getCachedMidY() { return cachedMidY; }
    public float getCachedMidZ() { return cachedMidZ; }
    public float getCachedAxisX() { return cachedAxisX; }
    public float getCachedAxisY() { return cachedAxisY; }
    public float getCachedAxisZ() { return cachedAxisZ; }
    public float getCachedLatX() { return cachedLatX; }
    public float getCachedLatY() { return cachedLatY; }
    public float getCachedLatZ() { return cachedLatZ; }
    public float getCachedMountX() { return cachedMountX; }
    public float getCachedMountY() { return cachedMountY; }
    public float getCachedMountZ() { return cachedMountZ; }

    @Nullable
    public Quaternionf getCachedOrientation() {
        ensureGeometryCache(getBlockState());
        return cachedOrientation;
    }

    public AABB getCachedRenderBoundingBox() {
        BlockState state = getBlockState();
        if (cachedRenderBounds == null || state != cachedGeomState) {
            if (state.getBlock() instanceof LinearFixtureBlock) {
                ensureGeometryCache(state);
            } else {
                cachedRenderBounds = new AABB(worldPosition).inflate(2.0);
            }
        }
        return cachedRenderBounds;
    }

    private int computePackedSlots() {
        int s0 = (slots[0].getId() & 0x3)
                | (isSlotLit(0) ? 0x4 : 0)
                | (isSlotBroken(0) ? 0x8 : 0);
        int s1 = (slots[1].getId() & 0x3)
                | (isSlotLit(1) ? 0x4 : 0)
                | (isSlotBroken(1) ? 0x8 : 0);
        return s0 | (s1 << 4);
    }

    private void refreshClientModelData(boolean triggerChunkRebuild) {
        int packed = computePackedSlots();
        if (packed != cachedPackedSlots) {
            cachedPackedSlots = packed;
            cachedModelData = ModelData.builder().with(PACKED_SLOTS_PROPERTY, packed).build();
            if (triggerChunkRebuild && level != null && level.isClientSide() && isMain()) {
                requestModelDataUpdate();
                BlockState state = getBlockState();
                level.sendBlockUpdated(worldPosition, state, state, Block.UPDATE_ALL | Block.UPDATE_IMMEDIATE);
            }
        }
    }

    @Override
    public @NotNull ModelData getModelData() {
        return isMain() ? cachedModelData : ModelData.EMPTY;
    }

    public boolean isMain() {
        BlockState state = getBlockState();
        return state.getBlock() instanceof LinearFixtureBlock
                && state.getValue(LinearFixtureBlock.PART) == LinearFixtureBlock.FixturePart.MAIN;
    }

    public int getSlotCount() {
        BlockState state = getBlockState();
        if (state.getBlock() instanceof LinearFixtureBlock fixture) {
            return fixture.getSlotCount();
        }
        return 1;
    }

    @Nullable
    public LinearFixtureBlockEntity getMainBlockEntity() {
        if (isMain()) {
            return this;
        }
        if (level == null) {
            return null;
        }
        BlockState state = getBlockState();
        if (!(state.getBlock() instanceof LinearFixtureBlock)) {
            return null;
        }
        BlockPos mainPos = LinearFixtureBlock.getMainPos(worldPosition, state);
        if (!level.isLoaded(mainPos)) {
            return null;
        }
        return level.getBlockEntity(mainPos) instanceof LinearFixtureBlockEntity mainBE && mainBE.isMain()
                ? mainBE
                : null;
    }

    // ==================== PER-SLOT TUBE MANAGEMENT ====================

    public LinearTubeType getSlotType(int slot) {
        if (slot < 0 || slot >= slots.length) {
            return LinearTubeType.NONE;
        }
        return slots[slot];
    }

    public boolean isSlotLit(int slot) {
        if (slot < 0 || slot >= slotLit.length) {
            return false;
        }
        return slotLit[slot] && !slotBroken[slot] && !slots[slot].isEmpty();
    }

    public float getSlotDurability(int slot) {
        if (slot < 0 || slot >= slotDurability.length) {
            return 1.0f;
        }
        return slotDurability[slot];
    }

    public boolean isSlotBroken(int slot) {
        if (slot < 0 || slot >= slotBroken.length) {
            return false;
        }
        return slotBroken[slot] && !slots[slot].isEmpty();
    }

    public boolean hasAnyLitSlot() {
        int count = getSlotCount();
        for (int i = 0; i < count; i++) {
            if (slotLit[i] && !slotBroken[i] && !slots[i].isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public ItemStack createSlotStack(int slot) {
        if (slot < 0 || slot >= getSlotCount() || slots[slot].isEmpty()) {
            return ItemStack.EMPTY;
        }
        return slots[slot].createStack(slotDurability[slot], slotBroken[slot]);
    }

    public void insertTube(int slot, LinearTubeType type) {
        insertTube(slot, type, 1.0f, false);
    }

    public void insertTube(int slot, LinearTubeType type, float durability, boolean broken) {
        if (slot < 0 || slot >= getSlotCount() || type.isEmpty()) {
            return;
        }
        float clampedDur = Mth.clamp(durability, 0.0f, 1.0f);
        boolean isBroken = broken || clampedDur <= 0.0f;
        slots[slot] = type;
        slotDurability[slot] = isBroken ? 0.0f : clampedDur;
        slotBroken[slot] = isBroken;
        slotWarmupTicks[slot] = 0;
        slotUnpoweredTicks[slot] = 0;
        slotLit[slot] = false;
        lightNodesDirty = true;
        setChanged();
        syncToClients();
    }

    public ItemStack extractTubeStack(int slot) {
        if (slot < 0 || slot >= getSlotCount() || slots[slot].isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack extracted = slots[slot].createStack(slotDurability[slot], slotBroken[slot]);
        slots[slot] = LinearTubeType.NONE;
        slotDurability[slot] = 1.0f;
        slotBroken[slot] = false;
        slotWarmupTicks[slot] = 0;
        slotUnpoweredTicks[slot] = 0;
        slotLit[slot] = false;
        lightNodesDirty = true;
        setChanged();
        syncToClients();
        return extracted;
    }

    public LinearTubeType extractTube(int slot) {
        if (slot < 0 || slot >= getSlotCount()) {
            return LinearTubeType.NONE;
        }
        LinearTubeType prev = slots[slot];
        slots[slot] = LinearTubeType.NONE;
        slotDurability[slot] = 1.0f;
        slotBroken[slot] = false;
        slotWarmupTicks[slot] = 0;
        slotUnpoweredTicks[slot] = 0;
        slotLit[slot] = false;
        lightNodesDirty = true;
        setChanged();
        syncToClients();
        return prev;
    }

    public void clearAllSlotsWithoutSync() {
        for (int i = 0; i < slots.length; i++) {
            slots[i] = LinearTubeType.NONE;
            slotDurability[i] = 1.0f;
            slotBroken[i] = false;
            slotWarmupTicks[i] = 0;
            slotUnpoweredTicks[i] = 0;
            slotLit[i] = false;
        }
        setChanged();
    }

    public long getTotalConsumption() {
        long sum = 0L;
        int count = getSlotCount();
        for (int i = 0; i < count; i++) {
            if (!slots[i].isEmpty() && !slotBroken[i]) {
                sum += slots[i].getConsumptionPerTick();
            }
        }
        return sum;
    }

    public void markLightNodesDirty() {
        this.lightNodesDirty = true;
        if (level instanceof ServerLevel serverLevel && isMain() && (lastSteadyFluoCount + lastSteadyLedCount) > 0) {
            LampLightManager.get(serverLevel).markLampDirty(worldPosition);
        }
    }

    public boolean ownsLightNode(BlockPos lightPos) {
        return activeLightNodes.containsKey(lightPos);
    }

    public int getExtendedLightLevel() {
        return hasAnyLitSlot() ? 15 : 0;
    }

    private void syncToClients() {
        if (level != null && !level.isClientSide()) {
            BlockState state = getBlockState();
            level.sendBlockUpdated(worldPosition, state, state, Block.UPDATE_ALL);
        }
    }

    // ==================== POWER CONNECTION & EXTENSION FORWARDING ====================

    @Override
    public boolean canConnectEnergy(@Nullable Direction side) {
        if (side == null) {
            return true;
        }
        BlockState state = getBlockState();
        if (!(state.getBlock() instanceof LinearFixtureBlock)) {
            return false;
        }
        Direction mountBack = state.getValue(LinearFixtureBlock.MOUNT_FACE).getOpposite();
        Direction extDir = state.getValue(LinearFixtureBlock.EXTEND_DIR);
        // Connect on flush mounting backplate OR either end along the fixture axis (supports surface conduits & daisy-chaining)
        return side == mountBack || side == extDir || side == extDir.getOpposite();
    }

    @Nullable
    public IEnergyReceiver getEnergyReceiver(@Nullable Direction side) {
        if (!canConnectEnergy(side)) {
            return null;
        }
        return getMainBlockEntity();
    }

    @Nullable
    public IEnergyConnector getEnergyConnector(@Nullable Direction side) {
        return canConnectEnergy(side) ? this : null;
    }

    @Nullable
    public IEnergyStorage getEnergyStorage(@Nullable Direction side) {
        if (!canConnectEnergy(side)) {
            return null;
        }
        LinearFixtureBlockEntity main = getMainBlockEntity();
        return main != null ? new LightEnergyStorage(main) : null;
    }

    // ==================== IEnergyReceiver (MAIN INSTANCE) ====================

    @Override
    public long getEnergyStored() {
        return energyStored;
    }

    @Override
    public long getMaxEnergyStored() {
        return Math.max(1L, getTotalConsumption());
    }

    @Override
    public void setEnergyStored(long energy) {
        this.energyStored = Math.max(0L, Math.min(energy, getMaxEnergyStored()));
        setChanged();
    }

    @Override
    public long getReceiveSpeed() {
        return Math.max(1L, getTotalConsumption());
    }

    @Override
    public Priority getPriority() {
        return Priority.LOW;
    }

    @Override
    public boolean canReceive() {
        if (!isMain()) {
            return false;
        }
        long consumption = getTotalConsumption();
        return consumption > 0L && energyStored < getMaxEnergyStored();
    }

    @Override
    public long receiveEnergy(long maxReceive, boolean simulate) {
        if (maxReceive <= 0L || !canReceive()) {
            return 0L;
        }
        long maxEnergy = getMaxEnergyStored();
        long canAccept = Math.min(maxEnergy - energyStored, Math.min(maxReceive, getReceiveSpeed()));
        if (canAccept <= 0L) {
            return 0L;
        }
        if (!simulate) {
            energyStored = Math.min(maxEnergy, energyStored + canAccept);
            lastReceivedTick = level != null ? level.getGameTime() : -1L;
        }
        return canAccept;
    }

    // ==================== SERVER TICK: INDEPENDENT PER-SLOT STARTER & LIGHTING ====================

    public void serverTick(ServerLevel level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof LinearFixtureBlock fixture) || !isMain()) {
            return;
        }

        int count = fixture.getSlotCount();
        long consumption = getTotalConsumption();
        boolean hasPower = consumption > 0L && this.energyStored >= consumption;

        // Immediately consume frame energy (fixtures do not buffer energy like batteries)
        this.energyStored = 0L;

        boolean visualChanged = false;
        int steadyFluoCount = 0;
        int steadyLedCount = 0;
        boolean anySlotLit = false;

        for (int i = 0; i < count; i++) {
            LinearTubeType type = slots[i];
            boolean prevLit = slotLit[i];
            boolean newLit;

            if (type.isEmpty() || slotBroken[i]) {
                slotWarmupTicks[i] = 0;
                slotUnpoweredTicks[i] = 0;
                newLit = false;
            } else if (type == LinearTubeType.LED) {
                // LED T8 tube: instant-on solid-state response with 1-tick network jitter guard
                if (hasPower) {
                    slotUnpoweredTicks[i] = 0;
                    slotWarmupTicks[i] = 1;
                    newLit = true;
                    steadyLedCount++;
                } else {
                    slotUnpoweredTicks[i]++;
                    if (slotWarmupTicks[i] > 0 && slotUnpoweredTicks[i] == 1) {
                        newLit = true;
                        steadyLedCount++;
                    } else {
                        slotWarmupTicks[i] = 0;
                        newLit = false;
                    }
                }
            } else if (type == LinearTubeType.FLUORESCENT) {
                // Mercury Fluorescent T8 tube: independent 3-flash starter ignition (< 1.0 s), then steady ON
                if (hasPower) {
                    slotUnpoweredTicks[i] = 0;
                    if (slotWarmupTicks[i] < FLUORESCENT_STEADY_TICK) {
                        slotWarmupTicks[i]++;
                        int t = slotWarmupTicks[i];
                        // Slight 2-tick stagger on slot 1 so two parallel fluorescent tubes feel organically alive!
                        int st = (i == 1) ? Math.max(0, t - 2) : t;
                        newLit = (st >= 1 && st <= 2)
                                || (st >= 6 && st <= 7)
                                || (st >= 11 && st <= 13)
                                || (t >= FLUORESCENT_STEADY_TICK);

                        if (st == 1 || st == 6 || st == 11) {
                            level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS,
                                    0.26f, 1.80f + level.random.nextFloat() * 0.25f);
                        } else if (t == FLUORESCENT_STEADY_TICK) {
                            level.playSound(null, pos, SoundEvents.LEVER_CLICK, SoundSource.BLOCKS, 0.28f, 1.55f);
                            lightNodesDirty = true;
                        }
                        if (t >= FLUORESCENT_STEADY_TICK) {
                            steadyFluoCount++;
                        }
                    } else {
                        if (slotDurability[i] < FLUORESCENT_EOL_FLICKER_THRESHOLD) {
                            // Subtle industrial end-of-life warning stutter before fluorescent burnout
                            float wearProgress = Mth.clamp(
                                    1.0f - (slotDurability[i] / FLUORESCENT_EOL_FLICKER_THRESHOLD), 0.0f, 1.0f);
                            long period = Math.round(Mth.lerp(wearProgress, 72.0f, 36.0f));
                            long phase = Math.floorMod(level.getGameTime() + pos.asLong() * 31L + i * 19L, period);
                            boolean eolBlinkOff = (phase == 0L || phase == 1L) || (wearProgress > 0.65f && phase == 5L);
                            newLit = !eolBlinkOff;
                            if (phase == 0L) {
                                level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS,
                                        0.16f, 1.85f + level.random.nextFloat() * 0.20f);
                            }
                        } else {
                            newLit = true;
                        }
                        steadyFluoCount++;
                    }
                } else {
                    slotUnpoweredTicks[i]++;
                    if (slotWarmupTicks[i] >= FLUORESCENT_STEADY_TICK && slotUnpoweredTicks[i] == 1) {
                        newLit = true;
                        steadyFluoCount++;
                    } else {
                        slotWarmupTicks[i] = 0;
                        newLit = false;
                    }
                }
            } else {
                slotWarmupTicks[i] = 0;
                slotUnpoweredTicks[i] = 0;
                newLit = false;
            }

            slotLit[i] = newLit;
            if (newLit) {
                anySlotLit = true;
            }
            if (newLit != prevLit) {
                visualChanged = true;
            }
        }

        int steadyTotal = steadyFluoCount + steadyLedCount;
        if (steadyFluoCount != lastSteadyFluoCount || steadyLedCount != lastSteadyLedCount) {
            lastSteadyFluoCount = steadyFluoCount;
            lastSteadyLedCount = steadyLedCount;
            lightNodesDirty = true;
        }

        // Keep LIT blockstate & helper air nodes steady across brief 2-tick EOL warning blinks
        boolean shouldEmitBlockLight = anySlotLit || steadyTotal > 0;
        BlockState updatedMain = applyLitState(level, pos, state, shouldEmitBlockLight);
        BlockPos extPos = LinearFixtureBlock.getPartnerPos(pos, updatedMain);
        if (level.isLoaded(extPos)) {
            BlockState extState = level.getBlockState(extPos);
            if (extState.is(fixture) && extState.getValue(LinearFixtureBlock.PART) == LinearFixtureBlock.FixturePart.EXTENSION) {
                applyLitState(level, extPos, extState, shouldEmitBlockLight);
            }
        }

        if (visualChanged) {
            setChanged();
            syncToClients();
        }

        // Strictly event-driven open-hemisphere air-light nodes via LampLightManager (ZERO per-tick idle polling!)
        if (steadyTotal > 0) {
            if (lightNodesDirty || !lightNodesComputed) {
                lightNodesDirty = false;
                lightNodesComputed = true;
                LampLightManager.get(level).markLampDirty(pos);
            }
        } else if (!activeLightNodes.isEmpty() || lightNodesComputed) {
            cleanupLightNodes(level);
        }
    }

    /**
     * Applies per-slot durability wear on random block ticks (invoked strictly from MAIN half).
     * Only currently lit, non-broken tubes with positive wearPerRandomTick degrade (FLUORESCENT = 0.002f, LED = 0.0f).
     */
    public void applyRandomTickWear(ServerLevel level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof LinearFixtureBlock fixture) || !isMain()) {
            return;
        }

        int count = fixture.getSlotCount();
        boolean anyWorn = false;
        boolean anyBurnedOut = false;

        Direction mountFace = state.getValue(LinearFixtureBlock.MOUNT_FACE);
        Direction extendDir = state.getValue(LinearFixtureBlock.EXTEND_DIR);

        for (int i = 0; i < count; i++) {
            LinearTubeType type = slots[i];
            if (type.isEmpty() || slotBroken[i]) {
                continue;
            }
            boolean slotActive = slotLit[i]
                    || (type == LinearTubeType.FLUORESCENT && slotWarmupTicks[i] >= FLUORESCENT_STEADY_TICK && slotUnpoweredTicks[i] == 0);
            if (!slotActive) {
                continue;
            }

            float wear = type.getWearPerRandomTick();
            if (wear <= 0.0f) {
                continue;
            }

            float newDurability = slotDurability[i] - wear;
            if (newDurability <= 0.0f) {
                slotDurability[i] = 0.0f;
                slotBroken[i] = true;
                slotLit[i] = false;
                slotWarmupTicks[i] = 0;
                slotUnpoweredTicks[i] = 0;
                anyBurnedOut = true;

                // Spawn burnout smoke and glass-pop sound at the burned-out tube's 2-block midpoint
                double slotX = (count >= 2) ? (i == 0 ? -0.105 : 0.105) : 0.0;
                Vec3 localMid = LinearFixtureBlock.transformLocalPoint(0.5 + slotX, 0.095, 0.0, mountFace, extendDir);
                double wx = pos.getX() + localMid.x;
                double wy = pos.getY() + localMid.y;
                double wz = pos.getZ() + localMid.z;
                level.playSound(null, wx, wy, wz, SoundEvents.GLASS_BREAK, SoundSource.BLOCKS, 0.75f, 1.15f);
                level.sendParticles(ParticleTypes.SMOKE, wx, wy, wz, 12, 0.25, 0.12, 0.25, 0.02);
            } else {
                slotDurability[i] = newDurability;
                anyWorn = true;
            }
        }

        if (anyBurnedOut) {
            if (getTotalConsumption() <= 0L) {
                this.energyStored = 0L;
            }

            int steadyFluo = 0;
            int steadyLed = 0;
            boolean anyStillLit = false;
            for (int i = 0; i < count; i++) {
                if (slots[i].isEmpty() || slotBroken[i] || !slotLit[i]) {
                    continue;
                }
                anyStillLit = true;
                if (slots[i] == LinearTubeType.LED) {
                    steadyLed++;
                } else if (slots[i] == LinearTubeType.FLUORESCENT && slotWarmupTicks[i] >= FLUORESCENT_STEADY_TICK) {
                    steadyFluo++;
                }
            }
            lastSteadyFluoCount = steadyFluo;
            lastSteadyLedCount = steadyLed;

            BlockState updatedMain = applyLitState(level, pos, state, anyStillLit);
            BlockPos extPos = LinearFixtureBlock.getPartnerPos(pos, updatedMain);
            if (level.isLoaded(extPos)) {
                BlockState extState = level.getBlockState(extPos);
                if (extState.is(fixture) && extState.getValue(LinearFixtureBlock.PART) == LinearFixtureBlock.FixturePart.EXTENSION) {
                    applyLitState(level, extPos, extState, anyStillLit);
                }
            }

            // Immediately adjust helper light coverage (2-tube -> 1-tube or full cleanup if all tubes broken)
            if (steadyFluo + steadyLed > 0 && anyStillLit) {
                lightNodesDirty = false;
                lightNodesComputed = true;
                LampLightManager.get(level).markLampDirty(pos);
            } else {
                cleanupLightNodes(level);
            }

            setChanged();
            syncToClients();
        } else if (anyWorn) {
            setChanged();
        }
    }

    private BlockState applyLitState(ServerLevel level, BlockPos pos, BlockState state, boolean shouldBeLit) {
        if (state.getValue(LinearFixtureBlock.LIT) != shouldBeLit) {
            BlockState next = state.setValue(LinearFixtureBlock.LIT, shouldBeLit);
            level.setBlock(pos, next, Block.UPDATE_ALL);
            setChanged();
            return next;
        }
        return state;
    }

    // ==================== SMOOTH DUAL-HALF OPEN-HEMISPHERE ILLUMINATION ====================

    /**
     * Invoked by {@link LampLightManager} under its bounded per-tick recalculation budget when
     * this fixture turns on, changes active tubes, or when a block changes inside its bounding volume.
     */
    public void recalculateLightNodesFromManager(ServerLevel level) {
        if (!isMain()) {
            return;
        }
        BlockState state = getBlockState();
        if (!(state.getBlock() instanceof LinearFixtureBlock)
                || !state.getValue(LinearFixtureBlock.LIT)
                || (lastSteadyFluoCount + lastSteadyLedCount) <= 0) {
            cleanupLightNodes(level);
            return;
        }
        lightNodesDirty = false;
        lightNodesComputed = true;
        BlockPos extPos = LinearFixtureBlock.getPartnerPos(worldPosition, state);
        updateElongatedLightNodes(level, worldPosition, extPos, state, lastSteadyFluoCount, lastSteadyLedCount);
    }

    private void updateElongatedLightNodes(ServerLevel level, BlockPos mainPos, BlockPos extPos,
                                           BlockState state, int fluoCount, int ledCount) {
        int total = fluoCount + ledCount;
        if (total <= 0) {
            cleanupLightNodes(level);
            return;
        }

        Direction mountFace = state.getValue(LinearFixtureBlock.MOUNT_FACE);

        // Scale smooth stadium/capsule reach cleanly by active working tube count & type:
        // 1x Fluo < 1x LED < 2x Fluo < 1x Fluo + 1x LED < 2x LED
        float coreRadius;
        int maxSegCoord;
        int minReqLevel = 8;
        if (total == 1 && fluoCount == 1) {
            coreRadius = 4.0f;
            maxSegCoord = 10;
        } else if (total == 1) {
            coreRadius = 6.0f;
            maxSegCoord = 11;
        } else if (ledCount == 0) {
            coreRadius = 6.8f;
            maxSegCoord = 12;
        } else if (ledCount == 1) {
            coreRadius = 7.4f;
            maxSegCoord = 12;
        } else {
            coreRadius = 8.0f;
            maxSegCoord = 12;
        }

        Long2ByteOpenHashMap desired = this.desiredLightBuffer;
        desired.clear();
        desired.defaultReturnValue((byte) 0);

        // Zero-allocation flat 3D byte[] opacity grid solver with exact 3D DDA & wall-aware BFS
        int rGrid = LampOpticsHelper.solveLinearT8Light(
                level, mainPos, extPos, mountFace, coreRadius, 15, maxSegCoord, minReqLevel, desired
        );

        int minX = Math.min(mainPos.getX(), extPos.getX()) - rGrid;
        int maxX = Math.max(mainPos.getX(), extPos.getX()) + rGrid;
        int minY = Math.min(mainPos.getY(), extPos.getY()) - 6;
        int maxY = Math.max(mainPos.getY(), extPos.getY()) + 2;
        int minZ = Math.min(mainPos.getZ(), extPos.getZ()) - rGrid;
        int maxZ = Math.max(mainPos.getZ(), extPos.getZ()) + rGrid;

        boolean changed = LampLightManager.get(level).applyLampNodes(
                mainPos, minX, minY, minZ, maxX, maxY, maxZ, desired, activeLightNodes
        );
        desired.clear();

        if (changed) {
            setChanged();
        }
    }

    public void cleanupLightNodes(ServerLevel level) {
        LampLightManager manager = LampLightManager.get(level);
        manager.unregisterLamp(worldPosition, true);
        if (!activeLightNodes.isEmpty()) {
            for (BlockPos nodePos : activeLightNodes.keySet()) {
                manager.releaseLightNode(nodePos, worldPosition, true);
            }
            activeLightNodes.clear();
            setChanged();
        }
        lightNodesDirty = true;
        lightNodesComputed = false;
    }

    public int getLightNodeLevel(BlockPos lightPos) {
        Integer lvl = activeLightNodes.get(lightPos);
        return lvl != null ? lvl : -1;
    }

    // ==================== LIFECYCLE ====================

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel serverLevel) {
            EnergyNetworkManager.get(serverLevel).refreshNode(worldPosition);
            if (isMain()) {
                if (!activeLightNodes.isEmpty()) {
                    int fallbackLvl = getExtendedLightLevel();
                    if (fallbackLvl > 0) {
                        int r = 24;
                        int ox = worldPosition.getX();
                        int oy = worldPosition.getY();
                        int oz = worldPosition.getZ();
                        LampLightManager.get(serverLevel).registerLoadedNodes(
                                worldPosition,
                                ox - r, oy - 6, oz - r,
                                ox + r, oy + 2, oz + r,
                                activeLightNodes,
                                fallbackLvl
                        );
                    }
                }
                lightNodesDirty = true;
                lightNodesComputed = false;
            }
        } else if (level != null && level.isClientSide() && isMain()) {
            refreshClientModelData(false);
            requestModelDataUpdate();
            ClientLampRegistry.register(level, this);
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.invalidateCapabilities(worldPosition);
            if (isMain()) {
                boolean blockGone = serverLevel.isLoaded(worldPosition)
                        && !(serverLevel.getBlockState(worldPosition).getBlock() instanceof LinearFixtureBlock);
                if (blockGone) {
                    cleanupLightNodes(serverLevel);
                } else {
                    LampLightManager manager = LampLightManager.getIfPresent(serverLevel);
                    if (manager != null) {
                        manager.unregisterLamp(worldPosition, false);
                    }
                }
            }
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
        } else if (level != null && level.isClientSide()) {
            ClientLampRegistry.unregister(level, this);
        }
    }

    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        if (level instanceof ServerLevel serverLevel) {
            if (isMain()) {
                LampLightManager manager = LampLightManager.getIfPresent(serverLevel);
                if (manager != null) {
                    manager.unregisterLamp(worldPosition, false);
                }
            }
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
        } else if (level != null && level.isClientSide()) {
            ClientLampRegistry.unregister(level, this);
        }
    }

    // ==================== NBT & CLIENT SYNC ====================

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);
        if (!isMain()) {
            return;
        }
        tag.putInt("Slot0", slots[0].getId());
        tag.putInt("Slot1", slots[1].getId());
        tag.putFloat("Durability0", slotDurability[0]);
        tag.putFloat("Durability1", slotDurability[1]);
        tag.putBoolean("Broken0", slotBroken[0]);
        tag.putBoolean("Broken1", slotBroken[1]);
        tag.putInt("Warmup0", slotWarmupTicks[0]);
        tag.putInt("Warmup1", slotWarmupTicks[1]);
        tag.putInt("Unpowered0", slotUnpoweredTicks[0]);
        tag.putInt("Unpowered1", slotUnpoweredTicks[1]);
        tag.putBoolean("Lit0", slotLit[0]);
        tag.putBoolean("Lit1", slotLit[1]);
        tag.putLong("Energy", energyStored);
        tag.putLong("LastReceivedTick", lastReceivedTick);

        int nodeCount = activeLightNodes.size();
        long[] nodeLongs = new long[nodeCount];
        byte[] nodeLevels = new byte[nodeCount];
        int idx = 0;
        for (Map.Entry<BlockPos, Integer> entry : activeLightNodes.entrySet()) {
            nodeLongs[idx] = entry.getKey().asLong();
            int lvl = entry.getValue() != null ? entry.getValue() : -1;
            nodeLevels[idx] = (byte) Math.max(-1, Math.min(15, lvl));
            idx++;
        }
        tag.putLongArray("LightNodes", nodeLongs);
        tag.putByteArray("LightNodeLevels", nodeLevels);
    }

    @Override
    public void loadAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        slots[0] = LinearTubeType.fromId(tag.getInt("Slot0"));
        slots[1] = LinearTubeType.fromId(tag.getInt("Slot1"));
        slotDurability[0] = tag.contains("Durability0") ? Mth.clamp(tag.getFloat("Durability0"), 0.0f, 1.0f) : 1.0f;
        slotDurability[1] = tag.contains("Durability1") ? Mth.clamp(tag.getFloat("Durability1"), 0.0f, 1.0f) : 1.0f;
        slotBroken[0] = !slots[0].isEmpty() && (tag.getBoolean("Broken0") || slotDurability[0] <= 0.0f);
        slotBroken[1] = !slots[1].isEmpty() && (tag.getBoolean("Broken1") || slotDurability[1] <= 0.0f);
        slotWarmupTicks[0] = tag.getInt("Warmup0");
        slotWarmupTicks[1] = tag.getInt("Warmup1");
        slotUnpoweredTicks[0] = tag.getInt("Unpowered0");
        slotUnpoweredTicks[1] = tag.getInt("Unpowered1");
        slotLit[0] = !slotBroken[0] && tag.getBoolean("Lit0");
        slotLit[1] = !slotBroken[1] && tag.getBoolean("Lit1");
        energyStored = tag.getLong("Energy");
        lastReceivedTick = tag.getLong("LastReceivedTick");

        activeLightNodes.clear();
        if (tag.contains("LightNodes")) {
            long[] posLongs = tag.getLongArray("LightNodes");
            byte[] lvlBytes = tag.contains("LightNodeLevels") ? tag.getByteArray("LightNodeLevels") : null;
            for (int i = 0; i < posLongs.length; i++) {
                int savedLvl = (lvlBytes != null && i < lvlBytes.length && lvlBytes[i] > 0) ? (lvlBytes[i] & 0xFF) : -1;
                activeLightNodes.put(BlockPos.of(posLongs[i]), savedLvl);
            }
        }
        lightNodesDirty = true;
        lightNodesComputed = false;
        refreshClientModelData(true);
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
        loadAdditional(tag, lookupProvider);
    }
}
