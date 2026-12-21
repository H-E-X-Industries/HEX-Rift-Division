package com.trd.client.overlay.gui;

import com.trd.multiblock.industrial.stanok.StanokRecipe;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/** Adapter станка: рецепт -> универсальная запись селектора. */
public final class StanokRecipeEntry implements RecipeSelectorEntry {

    private final StanokRecipe recipe;

    public StanokRecipeEntry(StanokRecipe recipe) {
        this.recipe = recipe;
    }

    @Override
    public ResourceLocation id() {
        return recipe.getId();
    }

    @Override
    public ItemStack icon() {
        return recipe.getOutputs().isEmpty()
                ? new ItemStack(Items.PAPER)
                : recipe.getOutputs().get(0).copy();
    }

    @Override
    public List<Component> tooltip() {
        List<Component> tt = new ArrayList<>();
        tt.add(Component.translatable("recipe.trd." + recipe.getId().getPath())
                .withStyle(Style.EMPTY.withColor(0xAEC6CF)));
        tt.add(Component.literal(""));

        tt.add(Component.translatable("gui.trd.stanok.tooltip.inputs")
                .withStyle(Style.EMPTY.withColor(0xAAAAAA)));
        for (ItemStack is : recipe.getInputs()) {
            tt.add(Component.literal("  ").append(is.getDisplayName())
                    .append(Component.literal(" ×" + is.getCount())));
        }

        tt.add(Component.translatable("gui.trd.stanok.tooltip.outputs")
                .withStyle(Style.EMPTY.withColor(0xAAAAAA)));
        for (ItemStack is : recipe.getOutputs()) {
            tt.add(Component.literal("  ").append(is.getDisplayName())
                    .append(Component.literal(" ×" + is.getCount())));
        }

        tt.add(Component.literal(""));
        tt.add(Component.translatable("gui.trd.stanok.tooltip.time",
                String.format("%.1f", recipe.getProcessTicks() / 20.0f))
                .withStyle(Style.EMPTY.withColor(0x888888)));
        tt.add(Component.translatable("gui.trd.stanok.tooltip.rpm",
                recipe.getRequiredRpm(), (int) (recipe.getRequiredRpm() * 0.25))
                .withStyle(Style.EMPTY.withColor(0x88AAFF)));
        tt.add(Component.translatable("gui.trd.stanok.tooltip.torque",
                recipe.getConsumedTorque())
                .withStyle(Style.EMPTY.withColor(0xFF8844)));

        String carriageKey = "item.trd." + recipe.getCarriageType().getId() + "_carriage";
        tt.add(Component.translatable("gui.trd.stanok.tooltip.carriage")
                .append(Component.literal(" "))
                .append(Component.translatable(carriageKey))
                .withStyle(Style.EMPTY.withColor(0xFFFF44)));

        return tt;
    }
}
