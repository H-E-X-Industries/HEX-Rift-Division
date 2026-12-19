package com.trd.block.entity.industrial;

import com.trd.api.industiral.fluids.ModFluids;
import com.trd.item.nature.conglomerates.ConglomerateItem;
import com.trd.item.nature.oil.OilRockChunkItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.List;
import java.util.function.Predicate;

/** Рецепты анализа микроскопа: тип куска определяет требуемую жидкость. */
public final class OpticMicroscopeRecipes {

    public record Recipe(Predicate<ItemStack> input, FluidStack requiredFluid, int processTime) {
        public boolean matches(ItemStack stack) { return input.test(stack); }
    }

    public static final Recipe CONGLOMERATE = new Recipe(
            stack -> stack.getItem() instanceof ConglomerateItem,
            new FluidStack(ModFluids.SULFURIC_ACID_SOURCE.get(), 50), 600);

    public static final Recipe OIL_ROCK = new Recipe(
            stack -> stack.getItem() instanceof OilRockChunkItem,
            new FluidStack(ModFluids.HYDROGEN_PEROXIDE_SOURCE.get(), 50), 600);

    private static final List<Recipe> RECIPES = List.of(CONGLOMERATE, OIL_ROCK);

    private OpticMicroscopeRecipes() {}

    public static Recipe find(ItemStack stack) {
        for (Recipe recipe : RECIPES) {
            if (recipe.matches(stack)) return recipe;
        }
        return null;
    }

    /** Только жидкости, используемые рецептами, можно выставить в идентификаторе. */
    public static boolean isFluidUsed(Fluid fluid) {
        if (fluid == null) return false;
        for (Recipe recipe : RECIPES) {
            if (recipe.requiredFluid().getFluid() == fluid) return true;
        }
        return false;
    }
}
