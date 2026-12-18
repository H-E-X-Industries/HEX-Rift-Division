package com.trd.block.entity.industrial.lighting;

import com.trd.api.components.LampComponent;
import com.trd.api.capabilities.ModDataComponents;
import com.trd.api.industiral.energy.EnergyNetworkManager;
import com.trd.api.industiral.energy.IEnergyConnector;
import com.trd.api.industiral.energy.IEnergyReceiver;
import com.trd.api.industiral.energy.LightEnergyStorage;
import com.trd.block.basic.ModBlocks;
import com.trd.block.basic.industrial.lighting.CarbonLampBlock;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.FluorescentLampBlock;
import com.trd.block.basic.industrial.lighting.LampLightBlock;
import com.trd.block.basic.industrial.lighting.LedLampBlock;
import com.trd.block.basic.industrial.lighting.TungstenLampBlock;
import com.trd.block.entity.ModBlockEntities;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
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
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * Energy block entity for lamp sockets and light fixtures.
 * Handles single-face base port wire connections, crisp fluorescent starter ignition,
 * incandescent thermal inertia, and physics-based 3D optical ray illumination.
 */
public class SocketBlockEntity extends BlockEntity implements IEnergyReceiver, IEnergyConnector {

    // Fluorescent starter finishes 3 crisp flashes in 15 ticks (0.75 s) and latches solid ON at tick 16 (0.80 s)
    private static final int CFL_STEADY_TICK = 16;

    private long energyStored = 0L;
    private long lastReceivedTick = -1L;
    private float durability = 1.0f;
    private boolean broken = false;

    private int currentLightLevel = 0;
    private int warmupTicks = 0;
    private int cooldownTicks = 0;
    private int unpoweredTicks = 0;

    // Tracks placed LampLightBlock positions -> last claimed level for NBT persistence & diff-only updates
    private final Map<BlockPos, Integer> activeLightNodes = new HashMap<>(96);
    private final Long2ByteOpenHashMap desiredLightBuffer = new Long2ByteOpenHashMap(128);
    private boolean lightNodesDirty = true;
    private boolean lightNodesComputed = false;
    private boolean steadyExtendedActive = false;

    @Nullable
    private AABB cachedRenderBounds = null;

    public SocketBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.SOCKET_BE.get(), pos, state);
    }

    public AABB getCachedRenderBoundingBox() {
        if (this.cachedRenderBounds == null) {
            this.cachedRenderBounds = new AABB(worldPosition).inflate(1.5);
        }
        return this.cachedRenderBounds;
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
        if (level instanceof ServerLevel serverLevel && this.steadyExtendedActive) {
            LampLightManager.get(serverLevel).markLampDirty(worldPosition);
        }
    }

    public boolean ownsLightNode(BlockPos lightPos) {
        return activeLightNodes.containsKey(lightPos);
    }

    public int getLightNodeLevel(BlockPos lightPos) {
        Integer lvl = activeLightNodes.get(lightPos);
        return lvl != null && lvl > 0 ? lvl : 0;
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

        // Strictly event-driven extended lighting via LampLightManager (ZERO per-tick idle polling!)
        if (shouldProjectExtendedLight && updatedState.getValue(ElectricLampBlock.LIT) && !isBrokenState) {
            this.steadyExtendedActive = true;
            if (this.lightNodesDirty || !this.lightNodesComputed) {
                this.lightNodesDirty = false;
                this.lightNodesComputed = true;
                LampLightManager.get(level).markLampDirty(pos);
            }
        } else {
            this.steadyExtendedActive = false;
            if (!this.activeLightNodes.isEmpty() || this.lightNodesComputed) {
                cleanupLightNodes(level);
            }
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

    // ==================== EXTENDED ROOM ILLUMINATION (EVENT-DRIVEN FLAT-GRID SOLVER) ====================

    /**
     * Invoked by {@link LampLightManager} under its bounded per-tick recalculation budget when
     * this lamp turns on or when a block changes inside its bounding volume.
     */
    public void recalculateLightNodesFromManager(ServerLevel level) {
        BlockState state = getBlockState();
        if (!(state.getBlock() instanceof ElectricLampBlock lampBlock)) {
            cleanupLightNodes(level);
            return;
        }
        boolean isBrokenState = this.broken
                || (state.hasProperty(ElectricLampBlock.BROKEN) && state.getValue(ElectricLampBlock.BROKEN));
        if (!this.steadyExtendedActive || !state.getValue(ElectricLampBlock.LIT) || isBrokenState) {
            cleanupLightNodes(level);
            return;
        }
        this.lightNodesDirty = false;
        this.lightNodesComputed = true;
        updateExtendedLightNodes(level, worldPosition, state, lampBlock);
    }

    private void updateExtendedLightNodes(ServerLevel level, BlockPos origin, BlockState state, ElectricLampBlock lampBlock) {
        int baseRadius = lampBlock.getExtendedLightRadius();
        int maxNodeLevel = lampBlock.getExtendedLightLevel();
        if (baseRadius <= 0 || maxNodeLevel <= 0) {
            cleanupLightNodes(level);
            return;
        }

        // Bulb tier smooth circular coverage: carbon < tungsten < fluorescent < led
        float coreRadius;
        int maxNodeCoord;
        int minReqLevel = 8;
        if (lampBlock instanceof CarbonLampBlock) {
            coreRadius = 0.0f;
            maxNodeCoord = 6;
        } else if (lampBlock instanceof TungstenLampBlock) {
            coreRadius = 2.0f;
            maxNodeCoord = 9;
        } else if (lampBlock instanceof FluorescentLampBlock) {
            coreRadius = 4.0f;
            maxNodeCoord = 10;
        } else if (lampBlock instanceof LedLampBlock) {
            coreRadius = 6.0f;
            maxNodeCoord = 11;
        } else {
            coreRadius = Math.max(0.0f, Math.min(7.0f, baseRadius - 1.5f));
            maxNodeCoord = Math.min(11, baseRadius + 4);
        }

        Direction facing = state.hasProperty(ElectricLampBlock.FACING)
                ? state.getValue(ElectricLampBlock.FACING)
                : Direction.UP;

        Long2ByteOpenHashMap desired = this.desiredLightBuffer;
        desired.clear();
        desired.defaultReturnValue((byte) 0);

        // Zero-allocation flat 3D byte[] opacity grid solver with exact 3D DDA & wall-aware BFS
        int rGrid = LampOpticsHelper.solveCircularOmniLight(
                level, origin, facing, coreRadius, maxNodeLevel, maxNodeCoord, minReqLevel, desired
        );

        int ox = origin.getX();
        int oy = origin.getY();
        int oz = origin.getZ();
        boolean changed = LampLightManager.get(level).applyLampNodes(
                origin,
                ox - rGrid, oy - 6, oz - rGrid,
                ox + rGrid, oy + 2, oz + rGrid,
                desired,
                activeLightNodes
        );
        desired.clear();

        if (changed) {
            setChanged();
        }
    }

    /**
     * Releases and removes all helper light nodes owned by this socket via {@link LampLightManager}.
     */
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
        this.lightNodesDirty = true;
        this.lightNodesComputed = false;
        this.steadyExtendedActive = false;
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
                int fallbackLvl = lampBlock.getExtendedLightLevel();
                int r = 22;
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
            this.lightNodesDirty = true;
            this.lightNodesComputed = false;
        } else if (level != null && level.isClientSide()) {
            ClientLampRegistry.register(level, this);
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.invalidateCapabilities(worldPosition);
            boolean blockGone = serverLevel.isLoaded(worldPosition)
                    && !(serverLevel.getBlockState(worldPosition).getBlock() instanceof ElectricLampBlock);
            if (blockGone) {
                cleanupLightNodes(serverLevel);
            } else {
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

    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        if (level instanceof ServerLevel serverLevel) {
            LampLightManager manager = LampLightManager.getIfPresent(serverLevel);
            if (manager != null) {
                manager.unregisterLamp(worldPosition, false);
            }
            EnergyNetworkManager.get(serverLevel).removeNode(worldPosition);
        } else if (level != null && level.isClientSide()) {
            ClientLampRegistry.unregister(level, this);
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
            long[] posLongs = tag.getLongArray("LightNodes");
            byte[] lvlBytes = tag.contains("LightNodeLevels") ? tag.getByteArray("LightNodeLevels") : null;
            for (int i = 0; i < posLongs.length; i++) {
                int savedLvl = (lvlBytes != null && i < lvlBytes.length && lvlBytes[i] > 0) ? (lvlBytes[i] & 0xFF) : -1;
                activeLightNodes.put(BlockPos.of(posLongs[i]), savedLvl);
            }
        }
        lightNodesDirty = true;
        lightNodesComputed = false;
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
