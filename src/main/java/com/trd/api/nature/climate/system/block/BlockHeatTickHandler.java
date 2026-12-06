package com.trd.api.nature.climate.system.block;

import com.trd.main.MainRegistry;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * Секундный тик системы нагрева блоков.
 * <p>
 * Отдельный обработчик от термического движка источников: здесь живёт
 * накопительный прогрев обычных ванильных блоков, а не запас источников.
 */
@EventBusSubscriber(modid = MainRegistry.MOD_ID)
public final class BlockHeatTickHandler {

    private BlockHeatTickHandler() {
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (level.getGameTime() % 20L != 0L) {
            return;
        }
        BlockHeatStore.get(level).tick(level);
    }
}
