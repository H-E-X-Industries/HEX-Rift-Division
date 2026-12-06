package com.trd.block.entity.industrial.lighting;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight client-only chunk-bucketed spatial registry of loaded E27 sockets and linear T8 fixtures.
 * Uses only common Minecraft/fastutil types so common BlockEntities can register safely without
 * referencing client-only rendering classes on dedicated servers.
 */
public final class ClientLampRegistry {

    private static final Long2ObjectOpenHashMap<ArrayList<BlockEntity>> BY_CHUNK = new Long2ObjectOpenHashMap<>();
    @Nullable
    private static Level trackedLevel = null;

    private ClientLampRegistry() {
    }

    public static void register(@Nullable Level level, BlockEntity be) {
        if (level == null || !level.isClientSide()) {
            return;
        }
        if (level != trackedLevel) {
            BY_CHUNK.clear();
            trackedLevel = level;
        }
        BlockPos pos = be.getBlockPos();
        long key = ChunkPos.asLong(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
        ArrayList<BlockEntity> bucket = BY_CHUNK.get(key);
        if (bucket == null) {
            bucket = new ArrayList<>(4);
            BY_CHUNK.put(key, bucket);
        } else {
            for (int i = 0; i < bucket.size(); i++) {
                if (bucket.get(i) == be) {
                    return;
                }
            }
        }
        bucket.add(be);
    }

    public static void unregister(@Nullable Level level, BlockEntity be) {
        if (level == null || !level.isClientSide() || level != trackedLevel) {
            return;
        }
        BlockPos pos = be.getBlockPos();
        long key = ChunkPos.asLong(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
        ArrayList<BlockEntity> bucket = BY_CHUNK.get(key);
        if (bucket == null) {
            return;
        }
        for (int i = bucket.size() - 1; i >= 0; i--) {
            if (bucket.get(i) == be) {
                int last = bucket.size() - 1;
                if (i != last) {
                    bucket.set(i, bucket.get(last));
                }
                bucket.remove(last);
                break;
            }
        }
        if (bucket.isEmpty()) {
            BY_CHUNK.remove(key);
        }
    }

    public static void clearForLevel(@Nullable Level level) {
        if (level == null || level == trackedLevel) {
            BY_CHUNK.clear();
            trackedLevel = null;
        }
    }

    public static boolean isEmptyFor(@Nullable Level level) {
        return level == null || level != trackedLevel || BY_CHUNK.isEmpty();
    }

    @Nullable
    public static List<BlockEntity> getChunkBucket(Level level, int chunkX, int chunkZ) {
        if (level != trackedLevel || BY_CHUNK.isEmpty()) {
            return null;
        }
        return BY_CHUNK.get(ChunkPos.asLong(chunkX, chunkZ));
    }
}
