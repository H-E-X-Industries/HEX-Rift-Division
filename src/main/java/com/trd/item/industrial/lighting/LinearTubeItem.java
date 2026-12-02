package com.trd.item.industrial.lighting;

import com.trd.block.basic.industrial.lighting.LinearTubeType;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.List;

/**
 * Replaceable T8 linear tube item (Mercury Fluorescent or LED) that snaps into
 * single or double 2-block linear batten fixtures.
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
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        if (tubeType == LinearTubeType.FLUORESCENT) {
            tooltipComponents.add(Component.translatable("tooltip.trd.tube.fluorescent").withStyle(ChatFormatting.AQUA));
        } else if (tubeType == LinearTubeType.LED) {
            tooltipComponents.add(Component.translatable("tooltip.trd.tube.led").withStyle(ChatFormatting.WHITE));
        }
        tooltipComponents.add(Component.translatable("tooltip.trd.tube.hint").withStyle(ChatFormatting.DARK_GRAY));
        super.appendHoverText(stack, context, tooltipComponents, tooltipFlag);
    }
}
