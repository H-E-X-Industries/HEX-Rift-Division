package com.trd.client.overlay.gui;

import com.trd.api.industiral.chemistry.ChemicalPlantRecipe;
import com.trd.api.industiral.fluids.ModFluids;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

/** Adapter реакционной камеры: рецепт -> универсальная запись селектора. */
public final class ChemicalRecipeEntry implements RecipeSelectorEntry {

    private final ChemicalPlantRecipe recipe;

    public ChemicalRecipeEntry(ChemicalPlantRecipe recipe) {
        this.recipe = recipe;
    }

    @Override
    public ResourceLocation id() {
        return recipe.getId();
    }

    @Override
    public ItemStack icon() {
        if (!recipe.getItemOutputs().isEmpty()) {
            return recipe.getItemOutputs().get(0).copy();
        }
        if (!recipe.getFluidOutputs().isEmpty()) {
            FluidStack fluid = recipe.getFluidOutputs().get(0);
            Item drop = ModFluids.getFluidDrop(fluid.getFluid().getFluidType());
            return drop != null ? new ItemStack(drop) : new ItemStack(Items.BUCKET);
        }
        return new ItemStack(Items.BUCKET);
    }

    @Override
    public List<Component> tooltip() {
        List<Component> tooltip = new ArrayList<>();
        tooltip.add(Component.translatable("recipe.trd." + recipe.getId().getPath())
                .withStyle(Style.EMPTY.withColor(0xAEC6CF)));
        tooltip.add(Component.literal(""));

        if (!recipe.getFluidInputs().isEmpty() || !recipe.getItemInputs().isEmpty()) {
            tooltip.add(Component.translatable("gui.trd.chemistry.inputs")
                    .withStyle(Style.EMPTY.withColor(0xAAAAAA)));
            for (FluidStack fs : recipe.getFluidInputs()) {
                int tint = IClientFluidTypeExtensions.of(fs.getFluid()).getTintColor(fs) | 0xFF000000;
                MutableComponent name = fs.getHoverName().copy()
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(tint)));
                tooltip.add(Component.literal("  ").append(name)
                        .append(Component.literal(": " + fs.getAmount() + " mB")));
            }
            for (ItemStack is : recipe.getItemInputs()) {
                tooltip.add(Component.literal("  ").append(is.getDisplayName())
                        .append(Component.literal(" x" + is.getCount())));
            }
        }

        if (!recipe.getFluidOutputs().isEmpty() || !recipe.getItemOutputs().isEmpty()) {
            tooltip.add(Component.translatable("gui.trd.chemistry.outputs")
                    .withStyle(Style.EMPTY.withColor(0xAAAAAA)));
            for (FluidStack fs : recipe.getFluidOutputs()) {
                int tint = IClientFluidTypeExtensions.of(fs.getFluid()).getTintColor(fs) | 0xFF000000;
                MutableComponent name = fs.getHoverName().copy()
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(tint)));
                tooltip.add(Component.literal("  ").append(name)
                        .append(Component.literal(": " + fs.getAmount() + " mB")));
            }
            for (ItemStack is : recipe.getItemOutputs()) {
                tooltip.add(Component.literal("  ").append(is.getDisplayName())
                        .append(Component.literal(" x" + is.getCount())));
            }
        }

        tooltip.add(Component.literal(""));
        tooltip.add(Component.translatable("gui.trd.chemistry.time",
                String.format("%.1f", recipe.getProcessTime() / 20.0f))
                .withStyle(Style.EMPTY.withColor(0x888888)));
        return tooltip;
    }
}
