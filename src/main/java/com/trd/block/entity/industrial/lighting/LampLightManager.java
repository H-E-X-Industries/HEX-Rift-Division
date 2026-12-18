package com.trd.block.entity.industrial.lighting;

import com.trd.block.basic.ModBlocks;
import com.trd.block.basic.industrial.energy.PaintableWireBlock;
import com.trd.block.basic.industrial.energy.WireBlock;
import com.trd.block.basic.industrial.lighting.ElectricLampBlock;
import com.trd.block.basic.industrial.lighting.LampLightBlock;
import com.trd.block.basic.industrial.lighting.LinearFixtureBlock;
import com.trd.main.MainRegistry;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.RedStoneWireBlock;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import net.minecraft.world.level.block.TripWireBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-{@link ServerLevel} event-driven manager for phantom {@link LampLightBlock} illumination across
 * E27 sockets (Carbon, Tungsten, Fluorescent, LED) and 2-block T8 Linear Fixtures.
 * <ul>
 *   <li><b>Zero Per-Tick Idle Cost:</b> Active lamps are indexed spatially by covered chunk keys
 *       ({@code Long2ObjectOpenHashMap<LongOpenHashSet>}); block place/break/explosion/neighbor events
 *       mark ONLY lamps whose bounding volume contains the modified block as dirty.</li>
 *   <li><b>Bounded Per-Tick Budget:</b> At most {@value #MAX_RECALCS_PER_TICK} dirty lamps recalculate
 *       per server tick so mass building or explosions near dozens of lamps cannot spike TPS.</li>
 *   <li><b>Primitive Multi-Lamp Ref-Counting &amp; Minimal-Diff {@code setBlock}:</b> Tracks per-node
 *       contributing lamp levels in primitive fastutil maps, computes the effective {@code max} level,
 *       skips {@code setBlock} completely when unchanged, and uses
 *       {@code Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE} to update server &amp; client light engines
 *       without triggering neighbor/redstone cascades.</li>
 *   <li><b>Never Force-Loads Chunks:</b> Uses {@code getChunkSource().getChunkNow(cx, cz)} everywhere.</li>
 * </ul>
 */
@EventBusSubscriber(modid = MainRegistry.MOD_ID)
public final class LampLightManager {

    /** Minimal flags that update both server and client light engines without cascading neighbor updates. */
    public static final int LIGHT_UPDATE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    /** Maximum number of dirty lamps recalculated per server tick per dimension. */
    public static final int MAX_RECALCS_PER_TICK = 2;

    private static final Map<ServerLevel, LampLightManager> MANAGERS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    private final ServerLevel level;

    // Active lamp registry: lampPosLong -> LampEntry (bounds + currently owned phantom nodes)
    private final Long2ObjectOpenHashMap<LampEntry> activeLamps = new Long2ObjectOpenHashMap<>();

    // Spatial chunk index: ChunkPos.asLong(cx, cz) -> set of active lampPosLong whose bounds overlap that chunk
    private final Long2ObjectOpenHashMap<LongOpenHashSet> lampsByChunk = new Long2ObjectOpenHashMap<>();

    // Shared multi-lamp ref-counting table: lightPosLong -> (lampPosLong -> byte level 1..15)
    private final Long2ObjectOpenHashMap<Long2ByteOpenHashMap> nodeOwners = new Long2ObjectOpenHashMap<>();

    // Bounded FIFO dirty queue with O(1) deduplication
    private final LongArrayFIFOQueue dirtyQueue = new LongArrayFIFOQueue();
    private final LongOpenHashSet dirtySet = new LongOpenHashSet();

    // Reusable scratch containers (main server thread only -> zero per-call heap churn)
    private final BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
    private final LongArrayList scratchRemoveKeys = new LongArrayList(160);
    private final LongArrayList scratchCandidateLamps = new LongArrayList(16);

    private static final class LampEntry {
        final long posLong;
        int minX, minY, minZ;
        int maxX, maxY, maxZ;
        int minChunkX, maxChunkX, minChunkZ, maxChunkZ;
        boolean indexed;
        final Long2ByteOpenHashMap ownedNodes = new Long2ByteOpenHashMap();

        LampEntry(long posLong) {
            this.posLong = posLong;
            this.ownedNodes.defaultReturnValue((byte) 0);
        }
    }

    private LampLightManager(ServerLevel level) {
        this.level = level;
    }

    public static LampLightManager get(ServerLevel level) {
        synchronized (MANAGERS) {
            return MANAGERS.computeIfAbsent(level, LampLightManager::new);
        }
    }

    public static LampLightManager getIfPresent(ServerLevel level) {
        synchronized (MANAGERS) {
            return MANAGERS.get(level);
        }
    }

    // ==================== DIRTY QUEUE & SPATIAL INDEX ====================

    /**
     * Enqueues a lamp for recalculation on the bounded per-tick dirty queue (O(1), deduplicated).
     */
    public void markLampDirty(BlockPos lampPos) {
        long key = lampPos.asLong();
        if (dirtySet.add(key)) {
            dirtyQueue.enqueue(key);
        }
    }

    /**
     * Marks every active lamp whose bounding volume contains {@code changedPos} as dirty.
     * Fast path: O(1) chunk lookup returns immediately when no active lamp covers the chunk.
     */
    public void onBlockChanged(BlockPos changedPos) {
        if (activeLamps.isEmpty()) {
            return;
        }
        int bx = changedPos.getX();
        int by = changedPos.getY();
        int bz = changedPos.getZ();
        long chunkKey = ChunkPos.asLong(bx >> 4, bz >> 4);
        LongOpenHashSet chunkLamps = lampsByChunk.get(chunkKey);
        if (chunkLamps == null || chunkLamps.isEmpty()) {
            return;
        }
        LongIterator it = chunkLamps.iterator();
        while (it.hasNext()) {
            long lampKey = it.nextLong();
            LampEntry entry = activeLamps.get(lampKey);
            if (entry == null) {
                continue;
            }
            if (bx >= entry.minX && bx <= entry.maxX
                    && by >= entry.minY && by <= entry.maxY
                    && bz >= entry.minZ && bz <= entry.maxZ) {
                if (dirtySet.add(lampKey)) {
                    dirtyQueue.enqueue(lampKey);
                }
            }
        }
    }

    private void updateSpatialIndex(LampEntry entry,
                                    int minX, int minY, int minZ,
                                    int maxX, int maxY, int maxZ) {
        int newMinCx = minX >> 4;
        int newMaxCx = maxX >> 4;
        int newMinCz = minZ >> 4;
        int newMaxCz = maxZ >> 4;

        if (entry.indexed
                && entry.minChunkX == newMinCx && entry.maxChunkX == newMaxCx
                && entry.minChunkZ == newMinCz && entry.maxChunkZ == newMaxCz) {
            entry.minX = minX;
            entry.minY = minY;
            entry.minZ = minZ;
            entry.maxX = maxX;
            entry.maxY = maxY;
            entry.maxZ = maxZ;
            return;
        }

        if (entry.indexed) {
            removeFromSpatialIndex(entry);
        }

        entry.minX = minX;
        entry.minY = minY;
        entry.minZ = minZ;
        entry.maxX = maxX;
        entry.maxY = maxY;
        entry.maxZ = maxZ;
        entry.minChunkX = newMinCx;
        entry.maxChunkX = newMaxCx;
        entry.minChunkZ = newMinCz;
        entry.maxChunkZ = newMaxCz;
        entry.indexed = true;

        for (int cx = newMinCx; cx <= newMaxCx; cx++) {
            for (int cz = newMinCz; cz <= newMaxCz; cz++) {
                long ck = ChunkPos.asLong(cx, cz);
                LongOpenHashSet set = lampsByChunk.get(ck);
                if (set == null) {
                    set = new LongOpenHashSet(4);
                    lampsByChunk.put(ck, set);
                }
                set.add(entry.posLong);
            }
        }
    }

    private void removeFromSpatialIndex(LampEntry entry) {
        if (!entry.indexed) {
            return;
        }
        for (int cx = entry.minChunkX; cx <= entry.maxChunkX; cx++) {
            for (int cz = entry.minChunkZ; cz <= entry.maxChunkZ; cz++) {
                long ck = ChunkPos.asLong(cx, cz);
                LongOpenHashSet set = lampsByChunk.get(ck);
                if (set != null) {
                    set.remove(entry.posLong);
                    if (set.isEmpty()) {
                        lampsByChunk.remove(ck);
                    }
                }
            }
        }
        entry.indexed = false;
    }

    // ==================== MINIMAL-DIFF APPLY, RELEASE & REF-COUNTING ====================

    /**
     * Atomically applies a lamp's newly solved phantom light set using minimal diffs and
     * shared multi-lamp ref-counting.
     *
     * @return {@code true} if the lamp's tracked node map changed (so the BE should mark itself dirty for NBT)
     */
    public boolean applyLampNodes(BlockPos lampPos,
                                  int minX, int minY, int minZ,
                                  int maxX, int maxY, int maxZ,
                                  Long2ByteOpenHashMap desiredNodes,
                                  Map<BlockPos, Integer> outBeTrackedNodes) {
        long lampKey = lampPos.asLong();
        LampEntry entry = activeLamps.get(lampKey);
        if (entry == null) {
            entry = new LampEntry(lampKey);
            activeLamps.put(lampKey, entry);
        }
        updateSpatialIndex(entry, minX, minY, minZ, maxX, maxY, maxZ);

        boolean changed = false;

        // 1. Release stale nodes previously owned by this lamp that are no longer desired
        scratchRemoveKeys.clear();
        for (Long2ByteMap.Entry prev : entry.ownedNodes.long2ByteEntrySet()) {
            long oldNodeKey = prev.getLongKey();
            if (!desiredNodes.containsKey(oldNodeKey)) {
                scratchRemoveKeys.add(oldNodeKey);
            }
        }
        for (int i = 0; i < scratchRemoveKeys.size(); i++) {
            long oldNodeKey = scratchRemoveKeys.getLong(i);
            entry.ownedNodes.remove(oldNodeKey);
            outBeTrackedNodes.remove(BlockPos.of(oldNodeKey));
            releaseOwnerInternal(oldNodeKey, lampKey, true);
            changed = true;
        }
        scratchRemoveKeys.clear();

        // Also release any legacy NBT-tracked nodes present in outBeTrackedNodes but not yet in entry.ownedNodes
        if (outBeTrackedNodes.size() > entry.ownedNodes.size()) {
            outBeTrackedNodes.entrySet().removeIf(e -> {
                long k = e.getKey().asLong();
                if (!desiredNodes.containsKey(k)) {
                    releaseOwnerInternal(k, lampKey, true);
                    return true;
                }
                return false;
            });
            changed = true;
        }

        // 2. Claim / update desired nodes with minimal-diff setBlock
        for (Long2ByteMap.Entry want : desiredNodes.long2ByteEntrySet()) {
            long nodeKey = want.getLongKey();
            int reqLvl = Math.max(1, Math.min(15, want.getByteValue() & 0xFF));
            byte prevOwned = entry.ownedNodes.get(nodeKey);

            if (claimOwnerInternal(nodeKey, lampKey, reqLvl)) {
                if (prevOwned != (byte) reqLvl) {
                    entry.ownedNodes.put(nodeKey, (byte) reqLvl);
                    outBeTrackedNodes.put(BlockPos.of(nodeKey), reqLvl);
                    changed = true;
                }
            } else if (prevOwned != 0) {
                // Slot became occupied by a non-air block: drop ownership cleanly without overwriting player blocks
                entry.ownedNodes.remove(nodeKey);
                outBeTrackedNodes.remove(BlockPos.of(nodeKey));
                releaseOwnerInternal(nodeKey, lampKey, false);
                changed = true;
            }
        }

        return changed;
    }

    /**
     * Unregisters a lamp (when turned off, broken, burned out, or chunk-unloaded) and releases all of its
     * ref-counted phantom light claims. Removes world blocks ONLY if {@code removeWorldBlocks} is true
     * and no other active lamp covers a given cell.
     */
    public void unregisterLamp(BlockPos lampPos, boolean removeWorldBlocks) {
        long lampKey = lampPos.asLong();
        dirtySet.remove(lampKey);

        LampEntry entry = activeLamps.remove(lampKey);
        if (entry == null) {
            return;
        }
        removeFromSpatialIndex(entry);

        for (Long2ByteMap.Entry owned : entry.ownedNodes.long2ByteEntrySet()) {
            releaseOwnerInternal(owned.getLongKey(), lampKey, removeWorldBlocks);
        }
        entry.ownedNodes.clear();
    }

    /**
     * Registers persisted light nodes in memory during world/chunk load (zero {@code setBlock} calls).
     */
    public void registerLoadedNodes(BlockPos lampPos,
                                    int minX, int minY, int minZ,
                                    int maxX, int maxY, int maxZ,
                                    Map<BlockPos, Integer> savedNodes,
                                    int fallbackLevel) {
        long lampKey = lampPos.asLong();
        LampEntry entry = activeLamps.get(lampKey);
        if (entry == null) {
            entry = new LampEntry(lampKey);
            activeLamps.put(lampKey, entry);
        }
        updateSpatialIndex(entry, minX, minY, minZ, maxX, maxY, maxZ);

        int clampedFallback = Math.max(1, Math.min(15, fallbackLevel));
        for (Map.Entry<BlockPos, Integer> e : savedNodes.entrySet()) {
            long nodeKey = e.getKey().asLong();
            int raw = e.getValue() != null && e.getValue() > 0 ? e.getValue() : clampedFallback;
            int clamped = Math.max(1, Math.min(15, raw));
            entry.ownedNodes.put(nodeKey, (byte) clamped);
            registerOwnerInMemory(nodeKey, lampKey, clamped);
        }
    }

    /**
     * Direct single-node memory registration (used by {@link LampLightBlock} orphan verification fallback).
     */
    public void registerOwnerInMemory(long lightPosLong, long lampPosLong, int requestedLevel) {
        int clamped = Math.max(1, Math.min(15, requestedLevel));
        Long2ByteOpenHashMap owners = nodeOwners.get(lightPosLong);
        if (owners == null) {
            owners = new Long2ByteOpenHashMap(2);
            owners.defaultReturnValue((byte) 0);
            nodeOwners.put(lightPosLong, owners);
        }
        owners.put(lampPosLong, (byte) clamped);
    }

    /**
     * Direct single-node claim helper (used if external callers invoke {@link LampLightBlock#claimLightNode}).
     */
    public boolean claimLightNode(BlockPos lightPos, BlockPos lampPos, int requestedLevel) {
        return claimOwnerInternal(lightPos.asLong(), lampPos.asLong(), Math.max(1, Math.min(15, requestedLevel)));
    }

    /**
     * Direct single-node release helper (used by {@link LampLightBlock#releaseLightNode} and cleanup fallbacks).
     */
    public void releaseLightNode(BlockPos lightPos, BlockPos lampPos, boolean removeBlockIfUnused) {
        long lightKey = lightPos.asLong();
        long lampKey = lampPos.asLong();
        LampEntry entry = activeLamps.get(lampKey);
        if (entry != null) {
            entry.ownedNodes.remove(lightKey);
        }
        releaseOwnerInternal(lightKey, lampKey, removeBlockIfUnused);
    }

    /**
     * Queries the ref-counted owner map for {@link LampLightBlock} orphan verification, pruning any
     * stale/unlit loaded owners and returning the effective best level (or {@code -1} if an unloaded
     * owner exists so the node should be preserved).
     */
    public int verifyOwnedLevel(BlockPos lightPos, OwnerValidator validator) {
        long lightKey = lightPos.asLong();
        Long2ByteOpenHashMap owners = nodeOwners.get(lightKey);
        if (owners == null || owners.isEmpty()) {
            return 0;
        }
        int bestLevel = 0;
        boolean hasUnloadedOwner = false;

        scratchRemoveKeys.clear();
        for (Long2ByteMap.Entry e : owners.long2ByteEntrySet()) {
            long parentKey = e.getLongKey();
            int lvl = e.getByteValue() & 0xFF;
            int px = BlockPos.getX(parentKey);
            int pz = BlockPos.getZ(parentKey);
            if (level.getChunkSource().getChunkNow(px >> 4, pz >> 4) == null) {
                hasUnloadedOwner = true;
                if (lvl > bestLevel) {
                    bestLevel = lvl;
                }
                continue;
            }
            mutablePos.set(px, BlockPos.getY(parentKey), pz);
            if (validator.isActiveLitParent(level, mutablePos, lightPos)) {
                if (lvl > bestLevel) {
                    bestLevel = lvl;
                }
            } else {
                scratchRemoveKeys.add(parentKey);
            }
        }
        for (int i = 0; i < scratchRemoveKeys.size(); i++) {
            owners.remove(scratchRemoveKeys.getLong(i));
        }
        scratchRemoveKeys.clear();

        if (owners.isEmpty()) {
            nodeOwners.remove(lightKey);
        }
        return (bestLevel == 0 && hasUnloadedOwner) ? -1 : bestLevel;
    }

    @FunctionalInterface
    public interface OwnerValidator {
        boolean isActiveLitParent(ServerLevel level, BlockPos parentPos, BlockPos lightPos);
    }

    private boolean claimOwnerInternal(long lightPosLong, long lampPosLong, int clampedLevel) {
        int lx = BlockPos.getX(lightPosLong);
        int ly = BlockPos.getY(lightPosLong);
        int lz = BlockPos.getZ(lightPosLong);
        LevelChunk chunk = level.getChunkSource().getChunkNow(lx >> 4, lz >> 4);
        if (chunk == null) {
            return false;
        }

        mutablePos.set(lx, ly, lz);
        BlockState existing = chunk.getBlockState(mutablePos);
        if (!LampLightBlock.isSafeAirSlot(existing)) {
            return false;
        }

        Long2ByteOpenHashMap owners = nodeOwners.get(lightPosLong);
        int bestLevel = clampedLevel;
        if (owners == null) {
            owners = new Long2ByteOpenHashMap(2);
            owners.defaultReturnValue((byte) 0);
            nodeOwners.put(lightPosLong, owners);
            owners.put(lampPosLong, (byte) clampedLevel);
        } else {
            owners.put(lampPosLong, (byte) clampedLevel);
            for (Long2ByteMap.Entry e : owners.long2ByteEntrySet()) {
                int v = e.getByteValue() & 0xFF;
                if (v > bestLevel) {
                    bestLevel = v;
                }
            }
        }

        // Minimal-diff short-circuit: ZERO setBlock calls when effective light level is unchanged
        if (existing.is(ModBlocks.LAMP_LIGHT.get())) {
            boolean expectedWater = existing.getFluidState().getType() == Fluids.WATER;
            if (existing.getValue(LampLightBlock.LEVEL) == bestLevel
                    && existing.getValue(LampLightBlock.WATERLOGGED) == expectedWater) {
                return true;
            }
            level.setBlock(
                    mutablePos,
                    existing.setValue(LampLightBlock.LEVEL, bestLevel)
                            .setValue(LampLightBlock.WATERLOGGED, expectedWater),
                    LIGHT_UPDATE_FLAGS
            );
            return true;
        }

        boolean waterlogged = existing.getFluidState().getType() == Fluids.WATER;
        BlockState desired = ModBlocks.LAMP_LIGHT.get().defaultBlockState()
                .setValue(LampLightBlock.LEVEL, bestLevel)
                .setValue(LampLightBlock.WATERLOGGED, waterlogged);
        level.setBlock(mutablePos, desired, LIGHT_UPDATE_FLAGS);
        return true;
    }

    private void releaseOwnerInternal(long lightPosLong, long lampPosLong, boolean removeBlockIfUnused) {
        int remainingBest = 0;
        Long2ByteOpenHashMap owners = nodeOwners.get(lightPosLong);
        if (owners != null) {
            owners.remove(lampPosLong);
            if (owners.isEmpty()) {
                nodeOwners.remove(lightPosLong);
            } else {
                for (Long2ByteMap.Entry e : owners.long2ByteEntrySet()) {
                    int v = e.getByteValue() & 0xFF;
                    if (v > remainingBest) {
                        remainingBest = v;
                    }
                }
            }
        }

        if (!removeBlockIfUnused) {
            return;
        }

        int lx = BlockPos.getX(lightPosLong);
        int ly = BlockPos.getY(lightPosLong);
        int lz = BlockPos.getZ(lightPosLong);
        LevelChunk chunk = level.getChunkSource().getChunkNow(lx >> 4, lz >> 4);
        if (chunk == null) {
            return;
        }

        mutablePos.set(lx, ly, lz);
        BlockState current = chunk.getBlockState(mutablePos);
        if (!current.is(ModBlocks.LAMP_LIGHT.get())) {
            return;
        }

        if (remainingBest <= 0) {
            boolean wasWater = current.getValue(LampLightBlock.WATERLOGGED);
            BlockState restored = wasWater ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
            level.setBlock(mutablePos, restored, wasWater ? Block.UPDATE_ALL : LIGHT_UPDATE_FLAGS);
        } else if (current.getValue(LampLightBlock.LEVEL) != remainingBest) {
            level.setBlock(mutablePos, current.setValue(LampLightBlock.LEVEL, remainingBest), LIGHT_UPDATE_FLAGS);
        }
    }

    // ==================== BOUNDED PER-TICK PROCESSING & CLEANUP ====================

    private void processDirtyBudget() {
        if (dirtyQueue.isEmpty()) {
            return;
        }

        int processed = 0;
        while (processed < MAX_RECALCS_PER_TICK && !dirtyQueue.isEmpty()) {
            long lampKey = dirtyQueue.dequeueLong();
            if (!dirtySet.remove(lampKey)) {
                continue;
            }

            int lx = BlockPos.getX(lampKey);
            int ly = BlockPos.getY(lampKey);
            int lz = BlockPos.getZ(lampKey);
            LevelChunk chunk = level.getChunkSource().getChunkNow(lx >> 4, lz >> 4);
            if (chunk == null) {
                continue;
            }

            mutablePos.set(lx, ly, lz);
            BlockEntity be = chunk.getBlockEntity(mutablePos);
            if (be instanceof SocketBlockEntity socketBE) {
                socketBE.recalculateLightNodesFromManager(level);
                processed++;
            } else if (be instanceof LinearFixtureBlockEntity linearBE && linearBE.isMain()) {
                linearBE.recalculateLightNodesFromManager(level);
                processed++;
            } else {
                // Stale entry whose block entity is gone: release any leftover nodes cleanly
                LampEntry stale = activeLamps.remove(lampKey);
                if (stale != null) {
                    removeFromSpatialIndex(stale);
                    for (Long2ByteMap.Entry owned : stale.ownedNodes.long2ByteEntrySet()) {
                        releaseOwnerInternal(owned.getLongKey(), lampKey, true);
                    }
                    stale.ownedNodes.clear();
                }
            }
        }
    }

    private void onChunkUnloaded(int chunkX, int chunkZ) {
        if (activeLamps.isEmpty()) {
            return;
        }
        long chunkKey = ChunkPos.asLong(chunkX, chunkZ);
        LongOpenHashSet chunkLamps = lampsByChunk.get(chunkKey);
        if (chunkLamps == null || chunkLamps.isEmpty()) {
            return;
        }
        // Only release lamps whose OWN block lives in this unloading chunk (without loading neighbor chunks)
        scratchCandidateLamps.clear();
        LongIterator it = chunkLamps.iterator();
        while (it.hasNext()) {
            long lampKey = it.nextLong();
            if ((BlockPos.getX(lampKey) >> 4) == chunkX && (BlockPos.getZ(lampKey) >> 4) == chunkZ) {
                scratchCandidateLamps.add(lampKey);
            }
        }
        for (int i = 0; i < scratchCandidateLamps.size(); i++) {
            long lampKey = scratchCandidateLamps.getLong(i);
            dirtySet.remove(lampKey);
            LampEntry entry = activeLamps.remove(lampKey);
            if (entry != null) {
                removeFromSpatialIndex(entry);
                for (Long2ByteMap.Entry owned : entry.ownedNodes.long2ByteEntrySet()) {
                    releaseOwnerInternal(owned.getLongKey(), lampKey, false);
                }
                entry.ownedNodes.clear();
            }
        }
        scratchCandidateLamps.clear();
    }

    private void clearAll() {
        activeLamps.clear();
        lampsByChunk.clear();
        nodeOwners.clear();
        dirtyQueue.clear();
        dirtySet.clear();
    }

    // ==================== NEOFORGE EVENT HOOKS ====================

    @SubscribeEvent
    public static void onLevelTickPost(LevelTickEvent.Post event) {
        if (event.getLevel() instanceof ServerLevel serverLevel) {
            LampLightManager mgr = getIfPresent(serverLevel);
            if (mgr != null) {
                mgr.processDirtyBudget();
            }
        }
    }

    @SubscribeEvent
    public static void onBlockPlaced(BlockEvent.EntityPlaceEvent event) {
        if (event.isCanceled()) {
            return;
        }
        if (event.getPlacedBlock().getBlock() instanceof LampLightBlock) {
            return;
        }
        if (event.getLevel() instanceof ServerLevel serverLevel) {
            LampLightManager mgr = getIfPresent(serverLevel);
            if (mgr != null) {
                mgr.onBlockChanged(event.getPos());
            }
        }
    }

    @SubscribeEvent
    public static void onBlockBroken(BlockEvent.BreakEvent event) {
        if (event.isCanceled()) {
            return;
        }
        if (event.getState().getBlock() instanceof LampLightBlock) {
            return;
        }
        if (event.getLevel() instanceof ServerLevel serverLevel) {
            LampLightManager mgr = getIfPresent(serverLevel);
            if (mgr != null) {
                mgr.onBlockChanged(event.getPos());
            }
        }
    }

    @SubscribeEvent
    public static void onNeighborNotify(BlockEvent.NeighborNotifyEvent event) {
        if (event.isCanceled()) {
            return;
        }
        // Ignore our own phantom light blocks and signal-only non-occluding redstone/wire updates
        // so redstone clocks and pulsing cables never trigger unnecessary lamp recalculations.
        Block block = event.getState().getBlock();
        if (block instanceof LampLightBlock
                || block instanceof ElectricLampBlock
                || block instanceof LinearFixtureBlock
                || (block instanceof WireBlock && !(block instanceof PaintableWireBlock))
                || block instanceof RedStoneWireBlock
                || block instanceof DiodeBlock
                || block instanceof RedstoneTorchBlock
                || block instanceof LeverBlock
                || block instanceof ButtonBlock
                || block instanceof BasePressurePlateBlock
                || block instanceof TripWireBlock) {
            return;
        }
        if (event.getLevel() instanceof ServerLevel serverLevel) {
            LampLightManager mgr = getIfPresent(serverLevel);
            if (mgr != null) {
                mgr.onBlockChanged(event.getPos());
            }
        }
    }

    @SubscribeEvent
    public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        Level rawLevel = event.getLevel();
        if (rawLevel instanceof ServerLevel serverLevel) {
            LampLightManager mgr = getIfPresent(serverLevel);
            if (mgr == null) {
                return;
            }
            List<BlockPos> affected = event.getAffectedBlocks();
            for (int i = 0; i < affected.size(); i++) {
                mgr.onBlockChanged(affected.get(i));
            }
        }
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel serverLevel) {
            LampLightManager mgr = getIfPresent(serverLevel);
            if (mgr != null) {
                ChunkPos cp = event.getChunk().getPos();
                mgr.onChunkUnloaded(cp.x, cp.z);
            }
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel serverLevel) {
            LampLightManager removed;
            synchronized (MANAGERS) {
                removed = MANAGERS.remove(serverLevel);
            }
            if (removed != null) {
                removed.clearAll();
            }
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        synchronized (MANAGERS) {
            for (LampLightManager mgr : MANAGERS.values()) {
                mgr.clearAll();
            }
            MANAGERS.clear();
        }
    }
}
