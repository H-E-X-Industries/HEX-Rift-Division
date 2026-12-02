package com.trd.block.entity.industrial.lighting;

import com.trd.api.energy.EnergyNetworkManager;
import com.trd.api.energy.IEnergyConnector;
import com.trd.api.energy.IEnergyReceiver;
import com.trd.api.energy.LightEnergyStorage;
import com.trd.block.basic.industrial.lighting.LampLightBlock;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.block.basic.industrial.lighting.LinearTubeType;
import com.trd.block.entity.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * BlockEntity for 2-block T8 Linear Tube Light Fixtures (both MAIN and EXTENSION halves).
 * - MAIN stores independent per-slot tubes (0..1), independent per-slot fluorescent starter flicker
 *   timers, energy buffer, and elongated smooth oval helper light nodes centered across BOTH blocks.
 * - EXTENSION acts as a zero-overhead power/interaction proxy delegating all energy capabilities
 *   straight to the MAIN instance (deduplicated cleanly by EnergyNetwork's IdentityHashMap).
 */
public class LinearFixtureBlockEntity extends BlockEntity implements IEnergyReceiver, IEnergyConnector {

    // Fluorescent starter completes 3 crisp flashes in 15 ticks (0.75 s) and latches steady ON at tick 16 (0.80 s)
    private static final int FLUORESCENT_STEADY_TICK = 16;
    // Periodic lightweight wall-change validation (3s); state/tube/neighbor changes still refresh immediately
    private static final int LIGHT_REFRESH_INTERVAL = 60;

    private final LinearTubeType[] slots = new LinearTubeType[]{LinearTubeType.NONE, LinearTubeType.NONE};
    private final int[] slotWarmupTicks = new int[]{0, 0};
    private final int[] slotUnpoweredTicks = new int[]{0, 0};
    private final boolean[] slotLit = new boolean[]{false, false};

    private long energyStored = 0L;
    private long lastReceivedTick = -1L;

    private final Set<BlockPos> activeLightNodes = new HashSet<>();
    private boolean lightNodesDirty = true;
    private int lightRefreshCounter = 0;

    public LinearFixtureBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.LINEAR_FIXTURE_BE.get(), pos, state);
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
        return slotLit[slot];
    }

    public boolean hasAnyLitSlot() {
        int count = getSlotCount();
        for (int i = 0; i < count; i++) {
            if (slotLit[i] && !slots[i].isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public void insertTube(int slot, LinearTubeType type) {
        if (slot < 0 || slot >= getSlotCount() || type.isEmpty()) {
            return;
        }
        slots[slot] = type;
        slotWarmupTicks[slot] = 0;
        slotUnpoweredTicks[slot] = 0;
        slotLit[slot] = false;
        lightNodesDirty = true;
        setChanged();
        syncToClients();
    }

    public LinearTubeType extractTube(int slot) {
        if (slot < 0 || slot >= getSlotCount()) {
            return LinearTubeType.NONE;
        }
        LinearTubeType prev = slots[slot];
        slots[slot] = LinearTubeType.NONE;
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
            sum += slots[i].getConsumptionPerTick();
        }
        return sum;
    }

    public void markLightNodesDirty() {
        this.lightNodesDirty = true;
    }

    public boolean ownsLightNode(BlockPos lightPos) {
        return activeLightNodes.contains(lightPos);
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

            if (type == LinearTubeType.LED) {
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
                        newLit = true;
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
                lightNodesDirty = true;
            }
        }

        // Sync LIT blockstate across BOTH Main and Extension blocks so both halves emit light level 15!
        BlockState updatedMain = applyLitState(level, pos, state, anySlotLit);
        BlockPos extPos = LinearFixtureBlock.getPartnerPos(pos, updatedMain);
        if (level.isLoaded(extPos)) {
            BlockState extState = level.getBlockState(extPos);
            if (extState.is(fixture) && extState.getValue(LinearFixtureBlock.PART) == LinearFixtureBlock.FixturePart.EXTENSION) {
                applyLitState(level, extPos, extState, anySlotLit);
            }
        }

        if (visualChanged) {
            setChanged();
            syncToClients();
        }

        // Manage elongated smooth oval air-light nodes centered across BOTH blocks of the fixture
        int steadyTotal = steadyFluoCount + steadyLedCount;
        if (steadyTotal > 0 && anySlotLit) {
            lightRefreshCounter++;
            if (lightNodesDirty || activeLightNodes.isEmpty() || lightRefreshCounter >= LIGHT_REFRESH_INTERVAL) {
                lightRefreshCounter = 0;
                lightNodesDirty = false;
                updateElongatedLightNodes(level, pos, extPos, updatedMain, steadyFluoCount, steadyLedCount);
            }
        } else if (!activeLightNodes.isEmpty()) {
            cleanupLightNodes(level);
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

    // ==================== ELONGATED FILLED STAGGERED OVAL ILLUMINATION (ZERO DARK BANDS) ====================

    private void updateElongatedLightNodes(ServerLevel level, BlockPos mainPos, BlockPos extPos,
                                           BlockState state, int fluoCount, int ledCount) {
        Direction mountFace = state.getValue(LinearFixtureBlock.MOUNT_FACE);
        Direction extendDir = state.getValue(LinearFixtureBlock.EXTEND_DIR);

        // World-space midpoint across BOTH blocks of the 2-block fixture for LOS wall tracing
        Vec3 fixtureMid = Vec3.atCenterOf(mainPos).add(Vec3.atCenterOf(extPos)).scale(0.5);
        List<LightTarget> targets = buildElongatedTargets(mountFace, extendDir, fluoCount, ledCount);

        Map<BlockPos, Integer> desired = new LinkedHashMap<>();
        for (LightTarget t : targets) {
            BlockPos exactTarget = mainPos.offset(t.dx, t.dy, t.dz);
            BlockPos dest = traceClearAirToTarget(level, fixtureMid, mainPos, extPos, exactTarget);
            if (dest != null && !dest.equals(mainPos) && !dest.equals(extPos)) {
                desired.merge(dest, t.level, Math::max);
            }
        }

        // Release stale nodes no longer in clear line of sight
        boolean changed = false;
        Iterator<BlockPos> it = activeLightNodes.iterator();
        while (it.hasNext()) {
            BlockPos oldPos = it.next();
            if (!desired.containsKey(oldPos)) {
                LampLightBlock.releaseLightNode(level, oldPos, mainPos, true);
                it.remove();
                changed = true;
            }
        }

        // Claim & place desired nodes (LampLightBlock skips setBlock when unchanged -> zero update spam)
        for (Map.Entry<BlockPos, Integer> entry : desired.entrySet()) {
            BlockPos nodePos = entry.getKey();
            if (LampLightBlock.claimLightNode(level, nodePos, mainPos, entry.getValue())) {
                if (activeLightNodes.add(nodePos)) {
                    changed = true;
                }
            }
        }

        if (changed) {
            setChanged();
        }
    }

    /**
     * Builds a dense, filled staggered oval grid aligned along the 2-block fixture axis using
     * the unique 2D Manhattan-1 covering lattice b1 = (2, 1), b2 = (-1, 2) (neighbor spacing =
     * sqrt(5) ~ 2.24 blocks). Every interior block sits within Manhattan distance <= 1 of a light
     * node, completely eliminating dark cross troughs, clover gaps, and hollow ring bands.
     *
     * Coverage scales cleanly by active tubes:
     *   - 1x Fluorescent: smooth filled oval ~6.5 x 5.5 blocks (level 15 core -> 14 mid -> 13 outer rim)
     *   - 1x LED:         smooth filled oval ~8.2 x 7.2 blocks (level 15 core -> 14 mid -> 13 outer rim)
     *   - 2x Tubes (any): bright wide filled oval ~9.7-10.8 x 8.5-9.4 blocks along fixture axis
     */
    private List<LightTarget> buildElongatedTargets(Direction mountFace, Direction extendDir, int fluoCount, int ledCount) {
        Map<BlockPos, Integer> dedup = new LinkedHashMap<>();
        int total = fluoCount + ledCount;

        double rAlong, rPerp, subScale;
        int subCore, subMid, subRim;

        if (total == 1 && fluoCount == 1) {
            // 1x Mercury Fluorescent: smooth filled oval (~6-7 block radius)
            rAlong = 6.5;
            rPerp = 5.5;
            subScale = 0.50;
            subCore = 14;
            subMid = 13;
            subRim = 13;
        } else if (total == 1) {
            // 1x LED: wider smooth filled oval (~8 block radius)
            rAlong = 8.2;
            rPerp = 7.2;
            subScale = 0.54;
            subCore = 15;
            subMid = 14;
            subRim = 13;
        } else {
            // Double fixture with 2 active tubes (2x Fluo, Mixed 1 Fluo + 1 LED, or 2x LED):
            // Wide industrial filled oval (~10-11 block radius along fixture axis)
            double boost = (ledCount == 2) ? 1.0 : (ledCount == 1 ? 0.95 : 0.90);
            rAlong = 10.8 * boost;
            rPerp = 9.4 * boost;
            subScale = 0.58;
            subCore = 15;
            subMid = 14;
            subRim = 13;
        }

        if (extendDir.getAxis() == Direction.Axis.Y && mountFace.getAxis() != Direction.Axis.Y) {
            // Vertically wall-mounted fixture: project a true vertically elongated room-facing 3D
            // staggered oval (elongated along Y, centered on the 2-block vertical midpoint) across
            // closely spaced forward slices into the room (f = 1, 3, 5[, 7]) so there are zero dark
            // troughs vertically or horizontally and zero bleed behind the wall.
            int fx = mountFace.getStepX();
            int fz = mountFace.getStepZ();
            int lx = -fz;
            int lz = fx;
            double yCenter = 0.5 * extendDir.getStepY();

            addVerticalStaggeredOvalSlice(dedup, fx, fz, lx, lz, 1, yCenter,
                    rAlong, rPerp * 0.85, 0, 15, 14, 13);
            addVerticalStaggeredOvalSlice(dedup, fx, fz, lx, lz, 3, yCenter,
                    rAlong * 0.86, rPerp * 0.82, 1, 15, 14, 13);
            if (total == 1 && fluoCount == 1) {
                addVerticalStaggeredOvalSlice(dedup, fx, fz, lx, lz, 5, yCenter,
                        rAlong * 0.52, rPerp * 0.52, 0, 14, 13, 13);
            } else {
                addVerticalStaggeredOvalSlice(dedup, fx, fz, lx, lz, 5, yCenter,
                        rAlong * 0.65, rPerp * 0.65, 0, 15, 14, 13);
                addVerticalStaggeredOvalSlice(dedup, fx, fz, lx, lz, 7, yCenter,
                        rAlong * 0.42, rPerp * 0.42, 1, 14, 13, 13);
            }
        } else {
            // Horizontally oriented fixture (ceiling, floor, or horizontal wall):
            // Exact integer cardinal basis along the fixture's horizontal axis (zero rounding distortion)
            int ax = extendDir.getStepX();
            int az = extendDir.getStepZ();
            int px = -az;
            int pz = ax;
            double uCenter = 0.5;

            Direction wallForward = (mountFace.getAxis() != Direction.Axis.Y) ? mountFace : null;

            // Primary filled staggered oval on the fixture plane (dy = 0): core 15 -> mid 14 -> outer rim 13
            addStaggeredOvalLayer(dedup, ax, az, px, pz, uCenter, rAlong, rPerp, 0, 15, 14, 13, wallForward, 0);

            // Filled staggered lower drop-fill (dy = -2) so elevated ceiling/wall fixtures illuminate floors
            // brightly with the exact same 2.24-block gap-free lattice (never sparse isolated blobs!)
            if (mountFace == Direction.DOWN) {
                addStaggeredOvalLayer(dedup, ax, az, px, pz, uCenter,
                        rAlong * subScale, rPerp * subScale, -2, subCore, subMid, subRim, null, 0);
            } else if (wallForward != null) {
                // Horizontal wall-mounted fixture: forward-only staggered drop fill into the room in front of the wall
                addStaggeredOvalLayer(dedup, ax, az, px, pz, uCenter,
                        rAlong * subScale, rPerp * subScale, -2, subCore, subMid, subRim, wallForward, 1);
            }
        }

        List<LightTarget> out = new ArrayList<>(dedup.size());
        for (Map.Entry<BlockPos, Integer> e : dedup.entrySet()) {
            BlockPos p = e.getKey();
            out.add(new LightTarget(p.getX(), p.getY(), p.getZ(), e.getValue()));
        }
        return out;
    }

    private static void addVerticalStaggeredOvalSlice(Map<BlockPos, Integer> map,
                                                      int fx, int fz, int lx, int lz,
                                                      int forwardDist, double yCenter,
                                                      double rVert, double rLat, int phaseShift,
                                                      int coreLevel, int midLevel, int rimLevel) {
        int lim = (int) Math.ceil(Math.max(rVert, rLat)) + 3;
        for (int i = -lim; i <= lim; i++) {
            for (int j = -lim; j <= lim; j++) {
                // Manhattan-1 optimal staggered lattice in the (vertical Y, wall-lateral) plane
                int dy = 2 * i - j + phaseShift;
                int lat = i + 2 * j;

                double normY = (dy - yCenter) / rVert;
                double normLat = lat / rLat;
                double rNorm = Math.sqrt(normY * normY + normLat * normLat);
                if (rNorm > 1.0) {
                    continue;
                }

                int dx = forwardDist * fx + lat * lx;
                int dz = forwardDist * fz + lat * lz;

                int level;
                if (rNorm <= 0.72) {
                    level = coreLevel;
                } else if (rNorm <= 0.88) {
                    level = midLevel;
                } else {
                    level = rimLevel;
                }
                map.merge(new BlockPos(dx, dy, dz), level, Math::max);
            }
        }
    }

    private static void addStaggeredOvalLayer(Map<BlockPos, Integer> map,
                                              int ax, int az, int px, int pz, double uCenter,
                                              double rAlong, double rPerp, int dy,
                                              int coreLevel, int midLevel, int rimLevel,
                                              @Nullable Direction forwardFilter, int minForwardDot) {
        int lim = (int) Math.ceil(Math.max(rAlong, rPerp)) + 3;
        for (int i = -lim; i <= lim; i++) {
            for (int j = -lim; j <= lim; j++) {
                // Manhattan-1 optimal staggered lattice: b1 = (2, 1), b2 = (-1, 2), neighbor dist = 2.24 blocks
                int u = 2 * i - j;
                int v = i + 2 * j;

                double normU = (u - uCenter) / rAlong;
                double normV = v / rPerp;
                double rNorm = Math.sqrt(normU * normU + normV * normV);
                if (rNorm > 1.0) {
                    continue;
                }

                int dx = u * ax + v * px;
                int dz = u * az + v * pz;
                if (dy == 0 && dx == 0 && dz == 0) {
                    continue;
                }
                if (forwardFilter != null) {
                    int forwardDot = dx * forwardFilter.getStepX() + dz * forwardFilter.getStepZ();
                    if (forwardDot < minForwardDot) {
                        continue;
                    }
                }

                int level;
                if (rNorm <= 0.72) {
                    level = coreLevel;
                } else if (rNorm <= 0.88) {
                    level = midLevel;
                } else {
                    level = rimLevel;
                }
                map.merge(new BlockPos(dx, dy, dz), level, Math::max);
            }
        }
    }

    /**
     * Traces clear line-of-sight in 0.5-block steps from the 2-block fixture midpoint straight to
     * exact target block center. Stops cleanly at opaque/light-blocking walls so light never bleeds
     * through solid walls, returning the farthest strictly safe AIR / CAVE_AIR / LAMP_LIGHT slot.
     */
    @Nullable
    private BlockPos traceClearAirToTarget(ServerLevel level, Vec3 fixtureMid, BlockPos mainPos, BlockPos extPos,
                                           BlockPos targetPos) {
        if (targetPos.equals(mainPos) || targetPos.equals(extPos)) {
            return null;
        }
        Vec3 targetCenter = Vec3.atCenterOf(targetPos);
        Vec3 delta = targetCenter.subtract(fixtureMid);
        double len = delta.length();
        if (len < 0.5) {
            return null;
        }
        double ux = delta.x / len;
        double uy = delta.y / len;
        double uz = delta.z / len;

        BlockPos bestPos = null;
        BlockPos lastChecked = null;

        for (double dist = 0.5; dist <= len + 0.25; dist += 0.5) {
            double clamped = Math.min(dist, len);
            BlockPos checkPos = (clamped >= len - 0.05)
                    ? targetPos
                    : BlockPos.containing(
                            fixtureMid.x + ux * clamped,
                            fixtureMid.y + uy * clamped,
                            fixtureMid.z + uz * clamped
                    );
            if (checkPos.equals(lastChecked) || checkPos.equals(mainPos) || checkPos.equals(extPos)) {
                continue;
            }
            lastChecked = checkPos;

            if (!level.isLoaded(checkPos)) {
                break;
            }
            BlockState bs = level.getBlockState(checkPos);
            if (bs.canOcclude() && bs.getLightBlock(level, checkPos) > 0) {
                break;
            }
            if (LampLightBlock.isSafeAirSlot(bs)) {
                bestPos = checkPos.immutable();
            }
        }
        return bestPos;
    }

    private record LightTarget(int dx, int dy, int dz, int level) {
    }

    public void cleanupLightNodes(ServerLevel level) {
        if (!activeLightNodes.isEmpty()) {
            for (BlockPos nodePos : activeLightNodes) {
                LampLightBlock.releaseLightNode(level, nodePos, worldPosition, true);
            }
            activeLightNodes.clear();
            setChanged();
        }
        lightNodesDirty = true;
    }

    // ==================== LIFECYCLE ====================

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel serverLevel) {
            EnergyNetworkManager.get(serverLevel).refreshNode(worldPosition);
            if (isMain() && !activeLightNodes.isEmpty()) {
                int lvl = getExtendedLightLevel();
                if (lvl > 0) {
                    for (BlockPos nodePos : activeLightNodes) {
                        LampLightBlock.registerOwnerInMemory(serverLevel, nodePos, worldPosition, lvl);
                    }
                }
                lightNodesDirty = true;
            }
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.invalidateCapabilities(worldPosition);
            if (isMain() && !activeLightNodes.isEmpty()) {
                boolean blockGone = serverLevel.isLoaded(worldPosition)
                        && !(serverLevel.getBlockState(worldPosition).getBlock() instanceof LinearFixtureBlock);
                if (blockGone) {
                    cleanupLightNodes(serverLevel);
                } else {
                    for (BlockPos nodePos : activeLightNodes) {
                        LampLightBlock.releaseLightNode(serverLevel, nodePos, worldPosition, false);
                    }
                }
            }
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
        }
    }

    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        if (level instanceof ServerLevel serverLevel) {
            if (isMain() && !activeLightNodes.isEmpty()) {
                for (BlockPos nodePos : activeLightNodes) {
                    LampLightBlock.releaseLightNode(serverLevel, nodePos, worldPosition, false);
                }
            }
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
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
        tag.putInt("Warmup0", slotWarmupTicks[0]);
        tag.putInt("Warmup1", slotWarmupTicks[1]);
        tag.putInt("Unpowered0", slotUnpoweredTicks[0]);
        tag.putInt("Unpowered1", slotUnpoweredTicks[1]);
        tag.putBoolean("Lit0", slotLit[0]);
        tag.putBoolean("Lit1", slotLit[1]);
        tag.putLong("Energy", energyStored);
        tag.putLong("LastReceivedTick", lastReceivedTick);

        long[] nodeLongs = activeLightNodes.stream().mapToLong(BlockPos::asLong).toArray();
        tag.putLongArray("LightNodes", nodeLongs);
    }

    @Override
    public void loadAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        slots[0] = LinearTubeType.fromId(tag.getInt("Slot0"));
        slots[1] = LinearTubeType.fromId(tag.getInt("Slot1"));
        slotWarmupTicks[0] = tag.getInt("Warmup0");
        slotWarmupTicks[1] = tag.getInt("Warmup1");
        slotUnpoweredTicks[0] = tag.getInt("Unpowered0");
        slotUnpoweredTicks[1] = tag.getInt("Unpowered1");
        slotLit[0] = tag.getBoolean("Lit0");
        slotLit[1] = tag.getBoolean("Lit1");
        energyStored = tag.getLong("Energy");
        lastReceivedTick = tag.getLong("LastReceivedTick");

        activeLightNodes.clear();
        if (tag.contains("LightNodes")) {
            for (long posLong : tag.getLongArray("LightNodes")) {
                activeLightNodes.add(BlockPos.of(posLong));
            }
        }
        lightNodesDirty = true;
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
