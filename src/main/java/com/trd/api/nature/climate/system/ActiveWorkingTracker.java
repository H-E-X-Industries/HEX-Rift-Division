package com.trd.api.nature.climate.system;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Динамическая теплопроводность активных источников тепла
 * ({@link HeatSourceDef#dynamicConductivity()}).
 * <p>
 * Разгон по времени работы: пока прибор включён, он копит тики работы;
 * {@code ramp = min(1, workingTicks / warmupTicks)} — линейный разгон k от 0 до k_base.
 * При выключении счётчик сбрасывается, при повторном включении разгон начинается с нуля.
 * Применяется ТОЛЬКО к источникам с {@code dynamicConductivity == true}.
 * <p>
 * Сервер авторитетен: ramp считается только на серверной стороне. Клиенту ramp
 * всегда равен 1 (визуально источник работает на полную), иначе термометр и
 * визуальные эффекты показывали бы ноль, пока счётчик не синхронизирован.
 */
public final class ActiveWorkingTracker {

    private static final ConcurrentHashMap<Long, Integer> TICKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Long> LAST_TICK = new ConcurrentHashMap<>();
    /** Предел записей, чтобы карта не разрослась от сломанных блоков. */
    private static final int MAX_ENTRIES = 10_000;

    private ActiveWorkingTracker() {
    }

    /**
     * Множитель проводимости 0..1 от времени непрерывной работы.
     *
     * @param active работает ли прибор прямо сейчас
     * @param def    паспорт источника; без {@code dynamicConductivity} ramp всегда 1
     */
    public static float ramp(Level level, BlockPos pos, boolean active, HeatSourceDef def) {
        if (def == null || !def.dynamicConductivity()) {
            return 1.0f;
        }
        long key = pos.asLong();
        if (!active) {
            if (!level.isClientSide()) {
                TICKS.remove(key);
                LAST_TICK.remove(key);
            }
            return 0.0f;
        }
        if (level.isClientSide()) {
            // Клиент не считает разгон: визуально источник работает на полную.
            return 1.0f;
        }

        long now = level.getGameTime();
        long last = LAST_TICK.getOrDefault(key, Long.MIN_VALUE);
        int ticks = TICKS.getOrDefault(key, 0);
        if (last != now) {
            if (ticks == 0 && TICKS.size() >= MAX_ENTRIES) {
                return 0.0f;
            }
            ticks += 1;
            TICKS.put(key, ticks);
            LAST_TICK.put(key, now);
        }
        return Mth.clamp((float) ticks / (float) def.warmupTicks(), 0.0f, 1.0f);
    }

    /**
     * Сбросить разгон прибора (потух, сломан, выключен). Вызывается при встрече
     * выключенного динамического источника — иначе повторное включение продолжило
     * бы разгон со старого счётчика.
     */
    public static void reset(Level level, BlockPos pos) {
        if (!level.isClientSide()) {
            long key = pos.asLong();
            TICKS.remove(key);
            LAST_TICK.remove(key);
        }
    }
}
