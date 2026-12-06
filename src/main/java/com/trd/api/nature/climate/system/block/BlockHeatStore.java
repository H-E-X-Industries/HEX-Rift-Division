package com.trd.api.nature.climate.system.block;

import com.trd.api.nature.climate.system.calculation.HeatSourceHelper;
import com.trd.api.nature.climate.system.HeatSourceDef;
import com.trd.api.nature.climate.system.HeatSourceRegistry;
import com.trd.api.nature.climate.system.room.ThermalStateStore;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Накопительный прогрев блоков рядом с источниками тепла.
 * <p>
 * Блок рядом с горячим источником набирает «прогрев» (0..1) пропорционально
 * температуре воздуха в своей точке. На середине прогрева он загорается,
 * на полном — превращается в выжженную версию ({@link BlockHeatRules}).
 * Без нагрева прогресс медленно остывает, поэтому кратковременный жар не
 * уничтожает постройку, а долгий — да.
 * <p>
 * Работает вокруг игроков и ограничена по числу проверяемых блоков за тик,
 * чтобы не нагружать сервер: источники ищутся один раз на игрока, а позиции
 * для проверки берутся только на границе источников.
 */
public final class BlockHeatStore extends SavedData {

    public static final String NAME = "trd_block_heat";
    /** Предел записей, чтобы база не разрослась. */
    private static final int MAX_ENTRIES = 20_000;
    /** Сколько блоков максимум проверяется на игрока за секунду. */
    private static final int MAX_SAMPLES_PER_PLAYER = 1024;
    /** Температура, при которой прогрев набирается со скоростью 1/сек. */
    private static final float FULL_TEMP = 320.0f;
    /** Остывание прогрева в секунду без нагрева. */
    private static final float DECAY_PER_SECOND = 0.04f;
    /** Прогрев, после которого блок поджигается. */
    private static final float IGNITE_PROGRESS = 0.5f;
    /** Минимальное внешнее тепловое воздействие, делающее источник физичным вне комнаты. */
    private static final float EXTERNAL_INFLUENCE_MIN = 5.0f;
    /** Сколько тиков живёт внешнее воздействие без обновления. */
    private static final long EXTERNAL_HOLD_TICKS = 20L;

    private final Long2FloatOpenHashMap progress = new Long2FloatOpenHashMap();

    public static final SavedData.Factory<BlockHeatStore> FACTORY =
            new SavedData.Factory<>(BlockHeatStore::new, BlockHeatStore::load);

    public static BlockHeatStore get(ServerLevel level) {
        try {
            return level.getDataStorage().computeIfAbsent(FACTORY, NAME);
        } catch (Exception ignored) {
            return new BlockHeatStore();
        }
    }

    private static BlockHeatStore load(CompoundTag tag, HolderLookup.Provider registries) {
        BlockHeatStore store = new BlockHeatStore();
        ListTag list = tag.getList("blocks", Tag.TAG_COMPOUND);
        for (Tag element : list) {
            if (!(element instanceof CompoundTag entry)) continue;
            long pos = entry.getLong("p");
            float heat = entry.getFloat("h");
            if (store.progress.size() < MAX_ENTRIES && heat > 0.0f) {
                store.progress.put(pos, heat);
            }
        }
        return store;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (var entry : progress.long2FloatEntrySet()) {
            CompoundTag record = new CompoundTag();
            record.putLong("p", entry.getLongKey());
            record.putFloat("h", entry.getFloatValue());
            list.add(record);
        }
        tag.put("blocks", list);
        return tag;
    }

    /** Секундный шаг: остывание старых записей и нагрев вокруг игроков. */
    public void tick(ServerLevel level) {
        boolean dirty = false;

        // 1. Остывание: без нагрева прогрев падает, полностью остывшие забываются.
        long[] keys = progress.keySet().toLongArray();
        for (long key : keys) {
            float next = progress.get(key) - DECAY_PER_SECOND;
            if (next <= 0.0f) {
                progress.remove(key);
            } else {
                progress.put(key, next);
            }
            dirty = true;
        }

        // 2. Нагрев вокруг игроков.
        for (ServerPlayer player : level.players()) {
            List<HeatSourceHelper.HeatSource> sources =
                    HeatSourceHelper.findNearbyHeatSources(level, player.blockPosition());
            if (sources.isEmpty()) {
                continue;
            }
            LongOpenHashSet candidates = collectInfluenceCells(sources);
            LongIterator it = candidates.iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                BlockPos pos = BlockPos.of(key);
                BlockState state = level.getBlockState(pos);
                // Passive sources touched by a strong external heat (ice next to
                // lava) become physical even outside sealed rooms and spend reserve.
                HeatSourceDef sourceDef = HeatSourceRegistry.resolveState(state);
                if (sourceDef != null && sourceDef.isPassive() && sourceDef.hasDepletion()) {
                    float external = externalInfluence(pos, sources, sourceDef);
                    if (Math.abs(external) >= EXTERNAL_INFLUENCE_MIN) {
                        ThermalStateStore.get(level).applyExternal(pos, external,
                                level.getGameTime() + EXTERNAL_HOLD_TICKS);
                    }
                }
                // Snow simply melts away above +1 C.
                float meltAway = BlockHeatRules.meltAwayTemp(state);
                if (!Float.isNaN(meltAway)) {
                    if (HeatSourceHelper.sampleHottest(pos, sources) > meltAway) {
                        meltAway(level, pos, state);
                    }
                    continue;
                }
                float threshold = BlockHeatRules.igniteTemp(state);
                if (threshold >= Float.MAX_VALUE) {
                    continue;
                }
                float temp = HeatSourceHelper.sampleHottest(pos, sources);
                if (temp <= threshold) {
                    continue;
                }
                if (progress.size() >= MAX_ENTRIES && !progress.containsKey(key)) {
                    continue;
                }
                float gain = Math.min(0.5f, (temp - threshold) / (FULL_TEMP - threshold));
                float next = progress.get(key) + gain;
                progress.put(key, next);
                dirty = true;

                if (next >= IGNITE_PROGRESS) {
                    tryIgnite(level, pos);
                }
                if (next >= 1.0f) {
                    burnOut(level, pos, state);
                    progress.remove(key);
                }
            }
        }

        if (dirty) {
            setDirty();
        }
    }

    /** Позиции на границе источников: соседи каждой клетки источника, без повторов. */
    /**
     * Позиции в зоне теплового влияния: сначала вплотную к источникам (самое
     * горячее), затем весь объём в пределах эффективного радиуса. Ограничено
     * {@link #MAX_SAMPLES_PER_PLAYER}, поэтому огромные разливы не съедают TPS.
     */
    private static LongOpenHashSet collectInfluenceCells(List<HeatSourceHelper.HeatSource> sources) {
        LongOpenHashSet candidates = new LongOpenHashSet();

        // Фаза 1: воздух вплотную к источнику (гарантированно, даже при лимите).
        for (HeatSourceHelper.HeatSource source : sources) {
            for (BlockPos cell : source.cells()) {
                for (Direction dir : Direction.values()) {
                    candidates.add(cell.relative(dir).asLong());
                    if (candidates.size() >= MAX_SAMPLES_PER_PLAYER) {
                        return candidates;
                    }
                }
            }
        }

        // Фаза 2: остальная зона радиуса. Расстояние считается до габарита
        // источника, а не до каждого блока, поэтому это дёшево.
        for (HeatSourceHelper.HeatSource source : sources) {
            double radius = source.radius();
            if (radius <= 0.0) {
                continue;
            }
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (BlockPos cell : source.cells()) {
                minX = Math.min(minX, cell.getX());
                minY = Math.min(minY, cell.getY());
                minZ = Math.min(minZ, cell.getZ());
                maxX = Math.max(maxX, cell.getX());
                maxY = Math.max(maxY, cell.getY());
                maxZ = Math.max(maxZ, cell.getZ());
            }
            int r = (int) Math.ceil(radius);
            double rSq = radius * radius;
            for (int x = minX - r; x <= maxX + r; x++) {
                for (int y = minY - r; y <= maxY + r; y++) {
                    for (int z = minZ - r; z <= maxZ + r; z++) {
                        int dx = Math.max(Math.max(minX - x, 0), x - maxX);
                        int dy = Math.max(Math.max(minY - y, 0), y - maxY);
                        int dz = Math.max(Math.max(minZ - z, 0), z - maxZ);
                        if (dx * dx + dy * dy + dz * dz > rSq) {
                            continue;
                        }
                        candidates.add(BlockPos.asLong(x, y, z));
                        if (candidates.size() >= MAX_SAMPLES_PER_PLAYER) {
                            return candidates;
                        }
                    }
                }
            }
        }
        return candidates;
    }


    /**
     * Внешнее воздействие на блок: самое сильное по модулю тепло от источников
     * <b>другого типа</b>. Собственный жар блока не считается воздействием,
     * поэтому одинокая лава не тратит запас сама от себя.
     */
    private static float externalInfluence(BlockPos pos, List<HeatSourceHelper.HeatSource> sources,
                                           HeatSourceDef self) {
        Vec3 point = new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        float best = 0.0f;
        for (HeatSourceHelper.HeatSource source : sources) {
            if (sameFamily(source.def(), self)) {
                continue;
            }
            // Two heaters next to each other are not an external influence:
            // only a heater + cooler pair interacts.
            if (source.def().isCooling() == self.isCooling()) {
                continue;
            }
            if (source.magnitudeUpperBound(point) <= Math.abs(best)) {
                continue; // точный отсев: не может побить текущий максимум
            }
            float temp = HeatSourceHelper.sourceTemperatureAt(point, source);
            if (Math.abs(temp) > Math.abs(best)) {
                best = temp;
            }
        }
        return best;
    }

    /** Поджигает блок сверху, если там есть место. */
    /** Таяние снега: слой уменьшается, снежный блок исчезает. */
    private static void meltAway(ServerLevel level, BlockPos pos, BlockState state) {
        if (state.is(Blocks.SNOW) && state.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS) > 1) {
            level.setBlock(pos, state.setValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS,
                    state.getValue(net.minecraft.world.level.block.SnowLayerBlock.LAYERS) - 1), 3);
        } else {
            level.removeBlock(pos, false);
        }
    }

    private static void tryIgnite(ServerLevel level, BlockPos pos) {
        BlockPos above = pos.above();
        if (level.getBlockState(above).isAir()) {
            level.setBlock(above, Blocks.FIRE.defaultBlockState(), 3);
        }
    }

    /** Полное выгорание: выжженная форма, либо просто исчезновение с огнём. */
    private static void burnOut(ServerLevel level, BlockPos pos, BlockState state) {
        BlockState waste = BlockHeatRules.wasteVariant(state);
        if (waste != null) {
            level.setBlock(pos, waste, 3);
            return;
        }
        level.removeBlock(pos, false);
        BlockPos above = pos.above();
        if (level.getBlockState(above).isAir()) {
            level.setBlock(above, Blocks.FIRE.defaultBlockState(), 3);
        }
    }

    /**
     * Один и тот же вид тепла (лава и текучая лава, лёд и синий лёд...):
     * собственный жар не считается внешним воздействием.
     */
    private static boolean sameFamily(HeatSourceDef a, HeatSourceDef b) {
        String pa = a.id().substring(a.id().indexOf(':') + 1);
        String pb = b.id().substring(b.id().indexOf(':') + 1);
        for (String token : pa.split("[:_]")) {
            if (token.length() < 3) {
                continue;
            }
            for (String other : pb.split("[:_]")) {
                if (token.equals(other)) {
                    return true;
                }
            }
        }
        return false;
    }
}
