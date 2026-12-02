package com.trd.block.entity.industrial.lighting;

import com.trd.api.components.LampComponent;
import com.trd.api.components.ModDataComponents;
import com.trd.api.energy.EnergyNetworkManager;
import com.trd.api.energy.IEnergyConnector;
import com.trd.api.energy.IEnergyReceiver;
import com.trd.api.energy.LightEnergyStorage;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.FluorescentLampBlock;
import com.trd.block.basic.industrial.lighting.LampLightBlock;
import com.trd.block.basic.industrial.lighting.LedLampBlock;
import com.trd.block.basic.industrial.lighting.TungstenLampBlock;
import com.trd.block.entity.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Energy block entity for lamp sockets and light fixtures.
 * Handles single-face base port wire connections, crisp fluorescent starter ignition,
 * incandescent thermal inertia, and line-of-sight extended air-light nodes.
 */
public class SocketBlockEntity extends BlockEntity implements IEnergyReceiver, IEnergyConnector {

    // Fluorescent starter finishes 3 crisp flashes in 15 ticks (0.75 s) and latches solid ON at tick 16 (0.80 s)
    private static final int CFL_STEADY_TICK = 16;
    private static final int LIGHT_REFRESH_INTERVAL = 20;

    private long energyStored = 0L;
    private long lastReceivedTick = -1L;
    private float durability = 1.0f;
    private boolean broken = false;

    private int currentLightLevel = 0;
    private int warmupTicks = 0;
    private int cooldownTicks = 0;
    private int unpoweredTicks = 0;

    private final Set<BlockPos> activeLightNodes = new HashSet<>();
    private boolean lightNodesDirty = true;
    private int lightRefreshCounter = 0;

    public SocketBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.SOCKET_BE.get(), pos, state);
    }

    public float getDurability() {
        return durability;
    }

    public void setDurability(float durability) {
        this.durability = Math.max(0.0f, Math.min(1.0f, durability));
        setChanged();
    }

    public boolean isBroken() {
        return broken;
    }

    public void setBroken(boolean broken) {
        this.broken = broken;
        setChanged();
    }

    public long getConsumption() {
        BlockState state = getBlockState();
        if (state.getBlock() instanceof ElectricLampBlock lamp) {
            return lamp.getConsumptionPerTick();
        }
        return 0L;
    }

    public int getCurrentLightLevel() {
        return currentLightLevel;
    }

    public void markLightNodesDirty() {
        this.lightNodesDirty = true;
    }

    public boolean ownsLightNode(BlockPos lightPos) {
        return activeLightNodes.contains(lightPos);
    }

    // ==================== BASE PORT CONNECTION ====================

    /**
     * Returns the allowed wire connection side, locked strictly to the fixture's mounting base/socket face.
     */
    public Direction getConnectionSide() {
        BlockState state = getBlockState();
        if (state.hasProperty(BlockStateProperties.FACING)) {
            return state.getValue(BlockStateProperties.FACING).getOpposite();
        }
        return Direction.DOWN;
    }

    public Direction getActiveConnectionSide() {
        return getConnectionSide();
    }

    // ==================== IEnergyReceiver ====================

    @Override
    public long getEnergyStored() {
        return energyStored;
    }

    @Override
    public long getMaxEnergyStored() {
        return Math.max(1L, getConsumption());
    }

    @Override
    public void setEnergyStored(long energy) {
        this.energyStored = Math.max(0L, Math.min(energy, getMaxEnergyStored()));
        setChanged();
    }

    @Override
    public long getReceiveSpeed() {
        return Math.max(1L, getConsumption());
    }

    @Override
    public Priority getPriority() {
        return Priority.LOW;
    }

    @Override
    public boolean canReceive() {
        long consumption = getConsumption();
        return consumption > 0L && !isBroken() && energyStored < getMaxEnergyStored();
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

    // ==================== IEnergyConnector ====================

    @Override
    public boolean canConnectEnergy(@Nullable Direction side) {
        if (side == null) {
            return true;
        }
        return side == getConnectionSide();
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
        return canConnectEnergy(side) ? new LightEnergyStorage(this) : null;
    }

    // ==================== TICKER, STARTER IGNITION & EXTENDED LIGHTING ====================

    public void serverTick(ServerLevel level, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof ElectricLampBlock lampBlock)) {
            if (!activeLightNodes.isEmpty()) {
                cleanupLightNodes(level);
            }
            return;
        }

        long consumption = lampBlock.getConsumptionPerTick();
        boolean isBrokenState = this.broken || (state.hasProperty(ElectricLampBlock.BROKEN) && state.getValue(ElectricLampBlock.BROKEN));
        boolean hasPower = !isBrokenState && consumption > 0L && this.energyStored >= consumption;

        int prevWarmup = this.warmupTicks;
        int prevCooldown = this.cooldownTicks;
        int prevLight = this.currentLightLevel;

        // Discard consumed energy immediately: light fixtures must not hoard battery energy
        this.energyStored = 0L;

        int maxLight = lampBlock.getMaxLightLevel();
        int targetLight;
        boolean shouldProjectExtendedLight;

        if (state.getBlock() instanceof LedLampBlock) {
            // LED: Instantaneous solid-state response
            this.unpoweredTicks = hasPower ? 0 : this.unpoweredTicks + 1;
            targetLight = hasPower ? maxLight : 0;
            this.warmupTicks = 0;
            this.cooldownTicks = 0;
            this.currentLightLevel = targetLight;
            shouldProjectExtendedLight = hasPower;
        } else if (state.getBlock() instanceof FluorescentLampBlock) {
            // Fluorescent (CFL): Crisp 3-flash starter ignition (< 1.0 s), then 100% steady ON while powered
            if (hasPower) {
                this.unpoweredTicks = 0;
                this.cooldownTicks = 0;
                if (this.warmupTicks < CFL_STEADY_TICK) {
                    this.warmupTicks++;
                    // 3 quick crisp flashes: [1-2] ON, [3-5] OFF, [6-7] ON, [8-10] OFF, [11-13] ON, [14-15] OFF, [16+] STEADY ON
                    boolean isFlashOn = (this.warmupTicks >= 1 && this.warmupTicks <= 2)
                            || (this.warmupTicks >= 6 && this.warmupTicks <= 7)
                            || (this.warmupTicks >= 11 && this.warmupTicks <= 13)
                            || (this.warmupTicks >= CFL_STEADY_TICK);

                    targetLight = isFlashOn ? maxLight : 0;

                    if (this.warmupTicks == 1 || this.warmupTicks == 6 || this.warmupTicks == 11) {
                        level.playSound(null, pos, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.BLOCKS,
                                0.30f, 1.85f + level.random.nextFloat() * 0.25f);
                    } else if (this.warmupTicks == CFL_STEADY_TICK) {
                        level.playSound(null, pos, SoundEvents.LEVER_CLICK, SoundSource.BLOCKS, 0.32f, 1.55f);
                        this.lightNodesDirty = true;
                    }
                    shouldProjectExtendedLight = (this.warmupTicks >= CFL_STEADY_TICK);
                } else {
                    // Steady operating state: zero blinking
                    targetLight = maxLight;
                    shouldProjectExtendedLight = true;
                }
            } else {
                this.unpoweredTicks++;
                // Absorb 1-tick network tick-order jitter while steady without re-triggering starter flicker
                if (this.warmupTicks >= CFL_STEADY_TICK && this.unpoweredTicks == 1 && !isBrokenState) {
                    targetLight = maxLight;
                    shouldProjectExtendedLight = true;
                } else {
                    this.warmupTicks = 0;
                    targetLight = 0;
                    shouldProjectExtendedLight = false;
                }
            }
            this.currentLightLevel = targetLight;
        } else {
            // Incandescent bulbs (Tungsten, Carbon): Quick thermal warmup and soft cooldown
            if (hasPower) {
                this.unpoweredTicks = 0;
                this.cooldownTicks = 0;
                if (this.warmupTicks < 2) {
                    this.warmupTicks++;
                    float factor = this.warmupTicks / 2.0f;
                    targetLight = Math.round(maxLight * factor);
                } else {
                    targetLight = maxLight;
                }
                shouldProjectExtendedLight = (targetLight >= maxLight);
            } else {
                this.unpoweredTicks++;
                this.warmupTicks = 0;
                if (this.currentLightLevel > 0 && !isBrokenState) {
                    this.cooldownTicks++;
                    int cooldownDuration = (lampBlock instanceof TungstenLampBlock) ? 4 : 5;
                    float remaining = Math.max(0.0f, 1.0f - (float) this.cooldownTicks / cooldownDuration);
                    targetLight = Math.round(maxLight * remaining);
                } else {
                    targetLight = 0;
                    this.cooldownTicks = 0;
                }
                shouldProjectExtendedLight = false;
            }
            this.currentLightLevel = targetLight;
        }

        BlockState updatedState = applyLightState(level, pos, state, targetLight);

        // Only mark chunk dirty when persistent lamp state actually transitioned (eliminates 20x/s idle spam)
        if (this.warmupTicks != prevWarmup || this.cooldownTicks != prevCooldown || this.currentLightLevel != prevLight) {
            setChanged();
        }

        // Manage extended invisible air-light nodes safely
        if (shouldProjectExtendedLight && updatedState.getValue(ElectricLampBlock.LIT) && !isBrokenState) {
            this.lightRefreshCounter++;
            if (this.lightNodesDirty || this.activeLightNodes.isEmpty() || this.lightRefreshCounter >= LIGHT_REFRESH_INTERVAL) {
                this.lightRefreshCounter = 0;
                this.lightNodesDirty = false;
                updateExtendedLightNodes(level, pos, updatedState, lampBlock);
            }
        } else if (!this.activeLightNodes.isEmpty()) {
            cleanupLightNodes(level);
        }
    }

    private BlockState applyLightState(ServerLevel level, BlockPos pos, BlockState state, int targetLight) {
        boolean shouldBeLit = targetLight > 0;
        int currentBlockLight = state.hasProperty(ElectricLampBlock.LIGHT_LEVEL)
                ? state.getValue(ElectricLampBlock.LIGHT_LEVEL)
                : (state.getValue(ElectricLampBlock.LIT) ? ((ElectricLampBlock) state.getBlock()).getMaxLightLevel() : 0);

        boolean currentLit = state.getValue(ElectricLampBlock.LIT);

        if (currentLit != shouldBeLit || currentBlockLight != targetLight) {
            BlockState newState = state.setValue(ElectricLampBlock.LIT, shouldBeLit)
                    .setValue(ElectricLampBlock.LIGHT_LEVEL, targetLight);
            level.setBlock(pos, newState, Block.UPDATE_ALL);
            setChanged();
            return newState;
        }
        return state;
    }

    // ==================== EXTENDED ROOM ILLUMINATION (CONCENTRIC LOS AIR NODES) ====================

    private void updateExtendedLightNodes(ServerLevel level, BlockPos origin, BlockState state, ElectricLampBlock lampBlock) {
        int radius = lampBlock.getExtendedLightRadius();
        int baseNodeLevel = lampBlock.getExtendedLightLevel();
        if (radius <= 0 || baseNodeLevel <= 0) {
            cleanupLightNodes(level);
            return;
        }

        Direction facing = state.hasProperty(ElectricLampBlock.FACING)
                ? state.getValue(ElectricLampBlock.FACING)
                : Direction.UP;

        List<LightNodeTarget> targets = buildConcentricTargets(radius, baseNodeLevel, facing);
        Map<BlockPos, Integer> desired = new LinkedHashMap<>();

        for (LightNodeTarget target : targets) {
            BlockPos found = traceClearAirTarget(level, origin, target.dx, target.dy, target.dz);
            if (found != null && !found.equals(origin)) {
                desired.merge(found, target.level, Math::max);
            }
        }

        // Release any old nodes no longer in clear line of sight
        boolean changed = false;
        Iterator<BlockPos> it = activeLightNodes.iterator();
        while (it.hasNext()) {
            BlockPos oldPos = it.next();
            if (!desired.containsKey(oldPos)) {
                LampLightBlock.releaseLightNode(level, oldPos, origin, true);
                it.remove();
                changed = true;
            }
        }

        // Claim and place/refresh desired nodes with their radial tapered light levels
        for (Map.Entry<BlockPos, Integer> entry : desired.entrySet()) {
            BlockPos targetPos = entry.getKey();
            int nodeLevel = entry.getValue();
            if (LampLightBlock.claimLightNode(level, targetPos, origin, nodeLevel)) {
                if (activeLightNodes.add(targetPos)) {
                    changed = true;
                }
            }
        }

        if (changed) {
            setChanged();
        }
    }

    /**
     * Marches in 0.5-block line-of-sight increments from the socket center to (dx, dy, dz) so rays
     * never bleed through solid walls or diagonal wall corners. Returns the farthest strictly safe
     * AIR / CAVE_AIR / LAMP_LIGHT slot along clear LOS up to the target offset.
     */
    @Nullable
    private BlockPos traceClearAirTarget(ServerLevel level, BlockPos origin, int dx, int dy, int dz) {
        double len = Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
        if (len < 1.0) {
            return null;
        }

        double ux = dx / len;
        double uy = dy / len;
        double uz = dz / len;

        Vec3 start = Vec3.atCenterOf(origin);
        BlockPos bestPos = null;
        BlockPos lastChecked = origin;

        for (double dist = 0.5; dist <= len + 0.25; dist += 0.5) {
            double clamped = Math.min(dist, len);
            BlockPos checkPos = BlockPos.containing(
                    start.x + ux * clamped,
                    start.y + uy * clamped,
                    start.z + uz * clamped
            );
            if (checkPos.equals(lastChecked) || checkPos.equals(origin)) {
                continue;
            }
            lastChecked = checkPos;

            if (!level.isLoaded(checkPos)) {
                break;
            }

            BlockState bs = level.getBlockState(checkPos);
            // Stop ray immediately at any opaque wall or light-blocking obstacle
            if (bs.canOcclude() && bs.getLightBlock(level, checkPos) > 0) {
                break;
            }

            // Only record strictly safe empty air (or our own LampLightBlock) as placement candidates
            if (LampLightBlock.isSafeAirSlot(bs) && clamped >= 1.4) {
                bestPos = checkPos.immutable();
            }
        }

        return bestPos;
    }

    /**
     * Builds smooth, evenly-spaced concentric circular horizontal light rings (neighbor spacing <= 3-4 blocks)
     * plus subtle vertical fill along the bulb's facing hemisphere so ground illumination forms a uniform
     * round pool with zero dark cross stripes or clover gaps.
     */
    private List<LightNodeTarget> buildConcentricTargets(int radius, int baseLevel, Direction facing) {
        Map<BlockPos, Integer> dedup = new LinkedHashMap<>();

        if (radius <= 3) {
            // Carbon bulb: tight 8-point circular ring (r ~2.4, level 13-14) + gentle facing fill
            addHorizontalRing(dedup, 2.4, 8, Math.min(14, baseLevel), 0);
            addTarget(dedup, facing.getStepX() * 2, facing.getStepY() * 2, facing.getStepZ() * 2, Math.min(14, baseLevel));
        } else if (radius <= 5) {
            // Tungsten bulb: inner 8-pt ring (r ~2.6, level 15) + outer 12-pt ring (r ~4.8, level 13)
            addHorizontalRing(dedup, 2.6, 8, 15, 0);
            addHorizontalRing(dedup, 4.8, 12, 13, 0);
            addVerticalFill(dedup, facing, 2, 15, 4, 13);
        } else if (radius <= 7) {
            // Fluorescent (CFL) & E27 LED: inner 8-pt (r ~2.8, 15) + mid 12-pt (r ~5.0, 15) + outer 16-pt (r ~7.0, 14)
            addHorizontalRing(dedup, 2.8, 8, 15, 0);
            addHorizontalRing(dedup, 5.0, 12, 15, 0);
            addHorizontalRing(dedup, 7.0, 16, 14, 0);
            addVerticalFill(dedup, facing, 2, 15, 4, 14);
        } else {
            // High-radius fallback (radius > 7): inner 8-pt (r ~3.0, 15) + mid 12-pt (r ~5.8, 15) + outer 16-pt (r ~8.6, 14)
            addHorizontalRing(dedup, 3.0, 8, 15, 0);
            addHorizontalRing(dedup, 5.8, 12, 15, 0);
            addHorizontalRing(dedup, 8.6, 16, 14, 0);
            addVerticalFill(dedup, facing, 2, 15, 5, 14);
        }

        List<LightNodeTarget> result = new ArrayList<>(dedup.size());
        for (Map.Entry<BlockPos, Integer> entry : dedup.entrySet()) {
            BlockPos p = entry.getKey();
            result.add(new LightNodeTarget(p.getX(), p.getY(), p.getZ(), entry.getValue()));
        }
        return result;
    }

    private void addHorizontalRing(Map<BlockPos, Integer> map, double ringRadius, int count, int lightLevel, int dy) {
        for (int i = 0; i < count; i++) {
            double ang = (2.0 * Math.PI * i) / count;
            int dx = (int) Math.round(ringRadius * Math.cos(ang));
            int dz = (int) Math.round(ringRadius * Math.sin(ang));
            addTarget(map, dx, dy, dz, lightLevel);
        }
    }

    private void addVerticalFill(Map<BlockPos, Integer> map, Direction facing, int nearDist, int nearLvl, int farDist, int farLvl) {
        if (facing == Direction.DOWN) {
            // Ceiling-mounted lamp: fill downward toward high-ceiling room floor
            addTarget(map, 0, -nearDist, 0, nearLvl);
            addTarget(map, 0, -farDist, 0, farLvl);
        } else if (facing == Direction.UP) {
            // Floor/post-mounted lamp: gentle upward dome fill
            addTarget(map, 0, nearDist, 0, nearLvl);
        } else {
            // Wall-mounted sconce: fill downward-forward toward floor in front of wall
            int fx = facing.getStepX();
            int fz = facing.getStepZ();
            addTarget(map, fx * nearDist, -nearDist, fz * nearDist, nearLvl);
            addTarget(map, fx * farDist, -nearDist, fz * farDist, farLvl);
        }
    }

    private void addTarget(Map<BlockPos, Integer> map, int dx, int dy, int dz, int lightLevel) {
        if (dx == 0 && dy == 0 && dz == 0) {
            return;
        }
        BlockPos key = new BlockPos(dx, dy, dz);
        map.merge(key, lightLevel, Math::max);
    }

    private record LightNodeTarget(int dx, int dy, int dz, int level) {
    }

    /**
     * Releases and removes all helper light nodes owned by this socket.
     */
    public void cleanupLightNodes(ServerLevel level) {
        if (!activeLightNodes.isEmpty()) {
            for (BlockPos nodePos : activeLightNodes) {
                LampLightBlock.releaseLightNode(level, nodePos, worldPosition, true);
            }
            activeLightNodes.clear();
            setChanged();
        }
        this.lightNodesDirty = true;
    }

    public void onScheduledTick(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.getBlock() instanceof ElectricLampBlock) {
            serverTick(level, pos, state);
        }
    }

    public void updateLitState() {
        if (level instanceof ServerLevel sl) {
            serverTick(sl, worldPosition, getBlockState());
        }
    }

    // ==================== LIFECYCLE ====================

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel serverLevel) {
            EnergyNetworkManager.get(serverLevel).refreshNode(worldPosition);
            BlockState state = getBlockState();
            if (state.getBlock() instanceof ElectricLampBlock lampBlock && !activeLightNodes.isEmpty()) {
                int lvl = lampBlock.getExtendedLightLevel();
                for (BlockPos nodePos : activeLightNodes) {
                    LampLightBlock.registerOwnerInMemory(serverLevel, nodePos, worldPosition, lvl);
                }
            }
            this.lightNodesDirty = true;
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.invalidateCapabilities(worldPosition);
            if (!activeLightNodes.isEmpty()) {
                // Remove world helper blocks if our block was destroyed/replaced (never on chunk unload)
                boolean blockGone = serverLevel.isLoaded(worldPosition)
                        && !(serverLevel.getBlockState(worldPosition).getBlock() instanceof ElectricLampBlock);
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
            // Release in-memory owner entries without forcing neighbor chunk loads during unload
            for (BlockPos nodePos : activeLightNodes) {
                LampLightBlock.releaseLightNode(serverLevel, nodePos, worldPosition, false);
            }
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
        }
    }

    // ==================== NBT PERSISTENCE ====================

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);
        tag.putLong("Energy", energyStored);
        tag.putLong("LastReceivedTick", lastReceivedTick);
        tag.putFloat("Durability", durability);
        tag.putBoolean("Broken", broken);
        tag.putInt("LightLevel", currentLightLevel);
        tag.putInt("WarmupTicks", warmupTicks);
        tag.putInt("CooldownTicks", cooldownTicks);
        tag.putInt("UnpoweredTicks", unpoweredTicks);

        long[] nodeLongs = activeLightNodes.stream().mapToLong(BlockPos::asLong).toArray();
        tag.putLongArray("LightNodes", nodeLongs);
    }

    @Override
    public void loadAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        energyStored = tag.getLong("Energy");
        lastReceivedTick = tag.getLong("LastReceivedTick");
        durability = tag.contains("Durability") ? tag.getFloat("Durability") : 1.0f;
        broken = tag.getBoolean("Broken");
        currentLightLevel = tag.getInt("LightLevel");
        warmupTicks = tag.getInt("WarmupTicks");
        cooldownTicks = tag.getInt("CooldownTicks");
        unpoweredTicks = tag.getInt("UnpoweredTicks");

        activeLightNodes.clear();
        if (tag.contains("LightNodes")) {
            for (long posLong : tag.getLongArray("LightNodes")) {
                activeLightNodes.add(BlockPos.of(posLong));
            }
        }
        lightNodesDirty = true;
    }

    @Override
    protected void applyImplicitComponents(BlockEntity.DataComponentInput input) {
        super.applyImplicitComponents(input);
        LampComponent comp = input.get(ModDataComponents.LAMP_DATA.get());
        if (comp != null) {
            this.durability = comp.durability();
            this.broken = comp.broken();
        }
    }

    @Override
    protected void collectImplicitComponents(DataComponentMap.Builder builder) {
        super.collectImplicitComponents(builder);
        builder.set(ModDataComponents.LAMP_DATA.get(), new LampComponent(this.durability, this.broken));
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
