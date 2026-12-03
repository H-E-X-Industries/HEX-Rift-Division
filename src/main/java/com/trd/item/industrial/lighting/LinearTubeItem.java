package com.trd.item.industrial.lighting;

import com.trd.api.components.LampComponent;
import com.trd.api.capabilities.ModDataComponents;
import com.trd.block.basic.industrial.lighting.LinearTubeType;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.List;

/**
 * Replaceable T8 linear tube item (Mercury Fluorescent or LED) that snaps into
 * single or double 2-block linear batten fixtures.
 * Reuses {@link LampComponent} ({@link ModDataComponents#LAMP_DATA}) to display
 * durability bars and broken tooltips matching E27 bulbs.
 */
public class LinearTubeItem extends Item {

    private final LinearTubeType tubeType;

    public LinearTubeItem(LinearTubeType tubeType, Properties properties) {
        super(properties);
        this.tubeType = tubeType;
    }

    public LinearTubeType getTubeType() {
        return tubeType;
    }

    @Override
    public boolean isBarVisible(ItemStack stack) {
        LampComponent comp = stack.get(ModDataComponents.LAMP_DATA.get());
        if (comp != null) {
            return comp.isBroken() || comp.durability() < 1.0f;
        }
        return false;
    }

    @Override
    public int getBarWidth(ItemStack stack) {
        LampComponent comp = stack.get(ModDataComponents.LAMP_DATA.get());
        if (comp != null) {
            if (comp.isBroken()) {
                return 0;
            }
            return Math.round(13.0f * Math.clamp(comp.durability(), 0.0f, 1.0f));
        }
        return 13;
    }

    @Override
    public int getBarColor(ItemStack stack) {
        LampComponent comp = stack.get(ModDataComponents.LAMP_DATA.get());
        if (comp != null) {
            if (comp.isBroken()) {
                return 0xFF2222; // Red for burned out / broken tubes
            }
            float ratio = Math.clamp(comp.durability(), 0.0f, 1.0f);
            return Mth.hsvToRgb(ratio / 3.0F, 1.0F, 1.0F);
        }
        return 0x55FF55;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        if (tubeType == LinearTubeType.FLUORESCENT) {
            tooltipComponents.add(Component.translatable("tooltip.trd.tube.fluorescent").withStyle(ChatFormatting.AQUA));
        } else if (tubeType == LinearTubeType.LED) {
            tooltipComponents.add(Component.translatable("tooltip.trd.tube.led").withStyle(ChatFormatting.WHITE));
        }
        LampComponent comp = stack.get(ModDataComponents.LAMP_DATA.get());
        if (comp != null) {
            if (comp.isBroken()) {
                tooltipComponents.add(Component.translatable("tooltip.trd.lamp.broken").withStyle(ChatFormatting.RED));
            } else {
                int percent = comp.getDurabilityPercent();
                ChatFormatting color = percent > 50 ? ChatFormatting.GREEN : (percent > 20 ? ChatFormatting.YELLOW : ChatFormatting.RED);
                tooltipComponents.add(Component.translatable("tooltip.trd.lamp.durability", percent + "%").withStyle(color));
            }
        }
        tooltipComponents.add(Component.translatable("tooltip.trd.tube.hint").withStyle(ChatFormatting.DARK_GRAY));
        super.appendHoverText(stack, context, tooltipComponents, tooltipFlag);
    }
}
