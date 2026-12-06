package com.trd.item.climate;

import com.trd.client.overlay.hud.ElectricThermometerHud;
import com.trd.event.climate.ThermometerEnergyDrainHandler;
import com.trd.api.capabilities.ModCapabilities;
import com.trd.item.industrial.energy.ModBatteryItem;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Электронный нательный термометр.
 * <p>
 * Работает как переносной аккумулятор: хранит энергию в компонентах стека
 * (CUSTOM_DATA -> "energy"), имеет полоску заряда и тултип заряда, унаследованные от {@link ModBatteryItem}.
 * <p>
 * Пока прибор лежит в любом слоте инвентаря игрока — в левом нижнем углу экрана
 * отображается дисплей прибора с показанием температуры тела и графиком её изменения
 * (см. {@link ElectricThermometerHud}). Если заряд кончился,
 * дисплей остаётся тёмным («выключенным»).
 * Энергия расходуется по 10 JE раз в 3 секунды (см. {@link ThermometerEnergyDrainHandler}).
 */
public class ElectricThermometerItem extends ModBatteryItem {

    /** Буфер энергии по умолчанию, JE. */
    public static final int DEFAULT_CAPACITY = 10_000;
    /** Резерв JE, снимаемый раз в 3 секунды за работу. */
    public static final int COST_PER_UPDATE = 5;

    public ElectricThermometerItem(Properties properties, int capacity, int maxReceive, int maxExtract) {
        super(properties, capacity, maxReceive, maxExtract);
    }

    /**
     * Текущий заряд термометра (0 если стек пуст или это не термометр).
     * Работает и на клиенте (стак синхронизируется вместе с компонентом CUSTOM_DATA).
     */
    public static long getEnergy(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof ElectricThermometerItem)) {
            return 0;
        }
        var provider = stack.getCapability(ModCapabilities.ENERGY_PROVIDER_ITEM);
        return provider != null ? provider.getEnergyStored() : 0;
    }

    /**
     * Раз в 3 секунды полоска заряда меняет данные стека (CUSTOM_DATA -> energy).
     * Без этого переопределения предмет каждый раз «подпрыгивает» в руке
     * из-за переигровки анимации поднятия после синхронизации слота.
     * Анимация нужна только при смене реального предмета.
     */
    @Override
    public boolean shouldCauseReequipAnimation(ItemStack oldStack, ItemStack newStack, boolean slotChanged) {
        return !ItemStack.isSameItem(oldStack, newStack);
    }

    /**
     * Тултип: только уровень заряда.
     * Мощность входа/выхода (переносные аккумуляторы) у термометра не показываем.
     */
    @Override
    public void appendHoverText(@Nullable ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        if (stack != null) {
            var provider = stack.getCapability(ModCapabilities.ENERGY_PROVIDER_ITEM);
            if (provider != null) {
                addEnergyTooltip(tooltip, provider.getEnergyStored(), provider.getMaxEnergyStored(), ChatFormatting.AQUA);
            }
        }
        // Не вызываем super.appendHoverText (ModBatteryItem) — он добавляет строки входа/выхода
    }

    /**
     * ПКМ — замерить блок, на который смотрит игрок (до 5 блоков):
     * его температуру, а для источников тепла — ещё и теплопроводность,
     * текущую мощность и температуру самого прибора.
     */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide()) {
            var hit = getPlayerPOVHitResult(level, player,
                    net.minecraft.world.level.ClipContext.Fluid.NONE);
            net.minecraft.core.BlockPos pos = hit.getBlockPos();

            java.util.Locale locale = java.util.Locale.ROOT;

            var source = com.trd.api.nature.climate.system.calculation.HeatSourceHelper.resolveAt(level, pos);

            // Фоновые источники (текучая лава) не поддаются замеру: это не самостоятельный
            // источник, а продолжение блока-источника — замерять нужно именно его.
            if (source != null && source.def().background()) {
                source = null;
            }

            if (source == null) {
                // Обычный блок: температура САМОГО блока, а не воздуха над ним.
                float blockTemp = com.trd.api.nature.climate.system.calculation.TemperatureCalculator.calculatePointTemp(level, pos);
                // Heat-source influence with direct contact: the thermometer shows the
                // temperature the block actually experiences, not just the raw ambient.
                var nearby = com.trd.api.nature.climate.system.calculation.HeatSourceHelper.findNearbyHeatSources(level, pos);
                blockTemp = Math.max(blockTemp, com.trd.api.nature.climate.system.calculation.HeatSourceHelper.sampleHottest(pos, nearby));
                player.displayClientMessage(Component.translatable("chat.trd.thermometer.block_temp",
                                Component.literal(String.format(locale, "%.1f", blockTemp))
                                        .withStyle(ChatFormatting.AQUA)),
                        false);
                player.displayClientMessage(Component.translatable("chat.trd.thermometer.not_a_source"),
                        false);
            } else {
                var def = source.def();
                player.displayClientMessage(Component.translatable("chat.trd.thermometer.source_kind",
                                Component.literal(def.isCooling() ? "охладитель" : "нагреватель")
                                        .withStyle(ChatFormatting.GOLD),
                                Component.literal(def.isPassive() ? "пассивный" : "активный")
                                        .withStyle(ChatFormatting.AQUA)),
                        false);

                if (def.isPassive()) {
                    var state = com.trd.api.nature.climate.system.room.ThermalStateStore.stateAt(level, pos);
                    boolean physical = state != null && state.physical();

                    // Запас не печатаем: он дублирует «мощность источника» ниже.
                    boolean inRoom = com.trd.api.nature.climate.system.room.SealedRoomManager.findRoomAt(level, pos) != null;
                    Component physicalLabel = !physical
                            ? Component.translatable("chat.trd.thermometer.physical_no")
                            : Component.translatable(inRoom
                                    ? "chat.trd.thermometer.physical_room"
                                    : "chat.trd.thermometer.physical_external");
                    player.displayClientMessage(Component.translatable(
                                    "chat.trd.thermometer.physical_state",
                                    physicalLabel.copy().withStyle(physical ? ChatFormatting.GREEN : ChatFormatting.GRAY)),
                            false);

                    if (physical) {
                        // У физичного источника базовая и текущая температуры разные.
                        player.displayClientMessage(Component.translatable(
                                        "chat.trd.thermometer.source_temps",
                                        Component.literal(String.format(locale, "%.0f", def.surfaceTemp()))
                                                .withStyle(ChatFormatting.GRAY),
                                        Component.literal(String.format(locale, "%.0f", source.sourceTemp()))
                                                .withStyle(ChatFormatting.RED)),
                                false);
                    } else {
                        // Вне комнаты запас не тратится — одна строка «температура»
                        // (у побывавшего в комнате блока она остаётся замороженной).
                        player.displayClientMessage(Component.translatable("chat.trd.thermometer.source_temp",
                                        Component.literal(String.format(locale, "%.0f", source.sourceTemp()))
                                                .withStyle(ChatFormatting.RED)),
                                false);
                    }
                } else {
                    player.displayClientMessage(Component.translatable("chat.trd.thermometer.source_temp",
                                    Component.literal(String.format(locale, "%.0f", source.sourceTemp()))
                                            .withStyle(ChatFormatting.RED)),
                            false);
                }

                // У активных приборов доля отдачи живая (K/T), у пассивных фиксированная.
                player.displayClientMessage(Component.translatable("chat.trd.thermometer.conductivity",
                                Component.literal(String.format(locale, "%.2f%%",
                                        def.transferFactor(source.sourceTemp()) * 100.0f))
                                        .withStyle(ChatFormatting.GOLD)),
                        false);
                player.displayClientMessage(Component.translatable("chat.trd.thermometer.source_power",
                                Component.literal(String.format(locale, "%.0f%%", source.power() * 100.0f))
                                        .withStyle(ChatFormatting.YELLOW)),
                        false);
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }
}
