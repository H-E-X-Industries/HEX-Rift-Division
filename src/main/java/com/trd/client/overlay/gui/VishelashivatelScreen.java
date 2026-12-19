package com.trd.client.overlay.gui;

import com.trd.api.industiral.fluids.ModFluids;
import com.trd.main.MainRegistry;
import com.trd.menu.industrial.VishelashivatelMenu;
import com.trd.multiblock.industrial.vishelashivatel.VishelashivatelBlockEntity;
import com.trd.multiblock.industrial.vishelashivatel.VishelashivatelRecipe;
import com.trd.multiblock.industrial.vishelashivatel.VishelashivatelRecipes;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

public class VishelashivatelScreen extends AbstractContainerScreen<VishelashivatelMenu> {
    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/gui/machine/ore_leacher_gui.png");

    // Вертикальная шкала жидкости
    private static final int FLUID_X = 115, FLUID_Y = 7, FLUID_W = 16, FLUID_H = 75;
    // Главный прогрессбар: две полосы одного цикла (спрайты на текстуре в (205,9) и (205,22))
    private static final int PROGRESS_1_X = 58, PROGRESS_1_Y = 27, PROGRESS_1_W = 44, PROGRESS_1_H = 12;
    private static final int PROGRESS_2_X = 58, PROGRESS_2_Y = 67, PROGRESS_2_W = 44, PROGRESS_2_H = 14;
    private static final int PROGRESS_U = 205, PROGRESS_1_V = 9, PROGRESS_2_V = 22;
    private static final int PROGRESS_SRC_W = 8;
    // Светодиод выбранного рецепта: спрайт на текстуре в (205,36)
    private static final int LED_X = 45, LED_Y = 44, LED_U = 205, LED_V = 36, LED_SIZE = 6;

    public VishelashivatelScreen(VishelashivatelMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        this.imageWidth = 176;
        this.imageHeight = 189;
        this.inventoryLabelX = -9999;
        this.inventoryLabelY = -9999;
        this.titleLabelX = -9999;
        this.titleLabelY = -9999;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (JeiBarClick.handle(mouseX, mouseY, button, this.leftPos, this.topPos,
                PROGRESS_1_X, PROGRESS_1_Y, PROGRESS_1_W, PROGRESS_1_H,
                "ore_leacher", "chunk_process")) return true;
        if (JeiBarClick.handle(mouseX, mouseY, button, this.leftPos, this.topPos,
                PROGRESS_2_X, PROGRESS_2_Y, PROGRESS_2_W, PROGRESS_2_H,
                "ore_leacher", "chunk_process")) return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void renderBg(GuiGraphics gui, float partialTick, int mouseX, int mouseY) {
        int x = (this.width - this.imageWidth) / 2;
        int y = (this.height - this.imageHeight) / 2;
        gui.blit(TEXTURE, x, y, 0, 0, this.imageWidth, this.imageHeight);

        renderProgressBars(gui, x, y);

        if (menu.hasRecipe()) {
            gui.blit(TEXTURE, x + LED_X, y + LED_Y, LED_U, LED_V, LED_SIZE, LED_SIZE);
        }

        renderFluidTank(gui, x + FLUID_X, y + FLUID_Y, FLUID_W, FLUID_H);
    }

    /** Один цикл прогресса, разделённый на две полосы: верхняя не гаснет, пока не заполнится нижняя. */
    private void renderProgressBars(GuiGraphics gui, int x, int y) {
        int maxProgress = menu.getMaxProgress();
        if (maxProgress <= 0) return;

        float progress = Math.min(1.0F, menu.getProgress() / (float) maxProgress);
        int first = (int) (Math.min(1.0F, progress * 2.0F) * PROGRESS_1_W);
        int second = (int) (Math.max(0.0F, Math.min(1.0F, (progress - 0.5F) * 2.0F)) * PROGRESS_2_W);

        if (first > 0) {
            gui.blit(TEXTURE, x + PROGRESS_1_X, y + PROGRESS_1_Y, first, PROGRESS_1_H,
                    PROGRESS_U, PROGRESS_1_V, PROGRESS_SRC_W, PROGRESS_1_H, 256, 256);
        }
        if (second > 0) {
            gui.blit(TEXTURE, x + PROGRESS_2_X, y + PROGRESS_2_Y, second, PROGRESS_2_H,
                    PROGRESS_U, PROGRESS_2_V, PROGRESS_SRC_W, PROGRESS_2_H, 256, 256);
        }
    }

    /** Рендер жидкости — стиль бочки/коксовой печи. */
    private void renderFluidTank(GuiGraphics gui, int x, int y, int w, int h) {
        VishelashivatelBlockEntity be = menu.getBlockEntity();
        if (be == null) return;
        FluidStack fluid = be.getFluidTank().getFluid();
        if (fluid.isEmpty()) return;

        int amount = fluid.getAmount();
        int capacity = be.getFluidTank().getCapacity();
        int fillH = (int) ((amount * h) / (float) capacity);
        if (fillH <= 0) return;

        ResourceLocation guiTexture = ModFluids.getGuiTexture(fluid.getFluid());
        gui.setColor(1.0F, 1.0F, 1.0F, 1.0F);

        int top = y + h - fillH;
        for (int j = 0; j < fillH; j += 16) {
            int segH = Math.min(fillH - j, 16);
            int drawY = top + j;
            for (int i = 0; i < w; i += 16) {
                int segW = Math.min(w - i, 16);
                int drawX = x + i;
                gui.blit(guiTexture, drawX, drawY, 0, 0, segW, segH, 16, 16);
            }
        }

        int surfaceY = y + h - fillH;
        gui.fill(x, surfaceY, x + w, surfaceY + 1, 0x40FFFFFF);
        gui.setColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    @Override
    protected void renderLabels(GuiGraphics guiGraphics, int mouseX, int mouseY) {}

    @Override
    public void render(GuiGraphics gui, int mouseX, int mouseY, float delta) {
        this.renderBackground(gui, mouseX, mouseY, delta);
        super.render(gui, mouseX, mouseY, delta);

        if (isHovering(FLUID_X, FLUID_Y, FLUID_W, FLUID_H, mouseX, mouseY)) {
            renderFluidTooltip(gui, mouseX, mouseY);
        } else if (this.hoveredSlot != null && this.hoveredSlot.hasItem()
                && this.hoveredSlot.getContainerSlot() >= VishelashivatelBlockEntity.INPUT_SLOT
                && this.hoveredSlot.getContainerSlot() < VishelashivatelBlockEntity.INPUT_SLOT
                        + VishelashivatelBlockEntity.INPUT_SLOTS) {
            renderInputRecipeTooltip(gui, mouseX, mouseY);
        } else {
            this.renderTooltip(gui, mouseX, mouseY);
        }
    }

    /** Тултип жидкости — стиль жидкостной бочки; пустой буфер показывает запомненный тип. */
    private void renderFluidTooltip(GuiGraphics gui, int mx, int my) {
        VishelashivatelBlockEntity be = menu.getBlockEntity();
        if (be == null) return;
        FluidStack fluid = be.getFluidTank().getFluid();

        List<Component> lines = new ArrayList<>();

        if (!fluid.isEmpty()) {
            MutableComponent fluidName = fluid.getHoverName().copy();
            int tint = IClientFluidTypeExtensions.of(fluid.getFluid()).getTintColor(fluid) | 0xFF000000;
            fluidName = fluidName.withStyle(Style.EMPTY.withColor(TextColor.fromRgb(tint)));
            lines.add(fluidName);
            lines.add(Component.translatable("gui.trd.vishelashivatel.fluid_amount",
                            fluid.getAmount(), be.getFluidTank().getCapacity())
                    .withStyle(ChatFormatting.GRAY));
        } else if (be.getTargetFluid() != Fluids.EMPTY) {
            var target = be.getTargetFluid();
            FluidStack dummy = new FluidStack(target, 1000);
            MutableComponent targetName = dummy.getHoverName().copy();
            int tint = IClientFluidTypeExtensions.of(target).getTintColor(dummy) | 0xFF000000;
            targetName = targetName.withStyle(Style.EMPTY.withColor(TextColor.fromRgb(tint)));
            lines.add(targetName);
            lines.add(Component.translatable("gui.trd.vishelashivatel.fluid_amount",
                            0, be.getFluidTank().getCapacity())
                    .withStyle(ChatFormatting.GRAY));
        } else {
            gui.renderTooltip(this.font,
                    Component.translatable("gui.trd.vishelashivatel.empty_tank").withStyle(ChatFormatting.GRAY), mx, my);
            return;
        }
        gui.renderComponentTooltip(this.font, lines, mx, my);
    }

    /** Рецепты для предмета во входном слоте: жидкость, обороты, время. */
    private void renderInputRecipeTooltip(GuiGraphics gui, int mx, int my) {
        ItemStack input = this.hoveredSlot.getItem();
        List<Component> lines = new ArrayList<>();
        boolean any = false;

        for (VishelashivatelRecipe recipe : VishelashivatelRecipes.getAllRecipes()) {
            if (!ItemStack.isSameItemSameComponents(input, recipe.getItemInput())) continue;
            any = true;

            lines.add(Component.translatable("recipe.trd." + recipe.getId().getPath())
                    .withStyle(ChatFormatting.YELLOW));

            FluidStack required = recipe.getRequiredFluid();
            MutableComponent fluidName = required.getHoverName().copy();
            int tint = IClientFluidTypeExtensions.of(required.getFluid()).getTintColor(required) | 0xFF000000;
            fluidName = fluidName.withStyle(Style.EMPTY.withColor(TextColor.fromRgb(tint)));
            lines.add(Component.translatable("gui.trd.vishelashivatel.fluid_req").withStyle(ChatFormatting.GRAY)
                    .append(" ").append(fluidName)
                    .append(" x" + required.getAmount() + " mB"));

            // Предметные входы
            lines.add(Component.translatable("gui.trd.vishelashivatel.item_input").withStyle(ChatFormatting.GRAY)
                    .append(" ").append(recipe.getItemInput().getHoverName())
                    .append(" x" + recipe.getItemInput().getCount()));

            // Предметные выходы
            for (ItemStack out : recipe.getItemOutputs()) {
                lines.add(Component.translatable("gui.trd.vishelashivatel.item_output").withStyle(ChatFormatting.GRAY)
                        .append(" ").append(out.getHoverName())
                        .append(" x" + out.getCount()));
            }

            lines.add(Component.translatable("gui.trd.vishelashivatel.min_rpm", recipe.getMinRpm())
                    .withStyle(ChatFormatting.GRAY));
            lines.add(Component.translatable("gui.trd.vishelashivatel.time",
                            String.format("%.1f", recipe.getProcessTime() / 20f))
                    .withStyle(ChatFormatting.GRAY));
        }

        if (!any) {
            this.renderTooltip(gui, mx, my);
            return;
        }
        gui.renderComponentTooltip(this.font, lines, mx, my);
    }
}
