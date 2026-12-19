package com.trd.client.overlay.gui;

import com.trd.api.industiral.fluids.ModFluids;
import com.trd.main.MainRegistry;
import com.trd.menu.industrial.OpticMicroscopeMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;

public class GUIOpticMicroscope extends AbstractContainerScreen<OpticMicroscopeMenu> {

    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/gui/machine/optic_microscope_gui.png");

    private static final int TANK_X = 112;
    private static final int TANK_Y = 7;
    private static final int TANK_W = 16;
    private static final int TANK_H = 32;

    private static final int BAR_X = 70;
    private static final int BAR_Y = 41;
    private static final int BAR_W = 36;
    private static final int BAR_H = 2;
    private static final int BAR_UV_X = 177;
    private static final int BAR_UV_Y = 0;

    public GUIOpticMicroscope(OpticMicroscopeMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        this.imageWidth = 176;
        this.imageHeight = 158;
    }

    @Override
    protected void init() {
        super.init();
        this.titleLabelX = -9999;
        this.inventoryLabelX = -9999;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        this.renderTooltip(graphics, mouseX, mouseY);
        this.renderCustomTooltips(graphics, mouseX, mouseY);
    }

    private void renderCustomTooltips(GuiGraphics graphics, int mouseX, int mouseY) {
        int relX = mouseX - this.leftPos;
        int relY = mouseY - this.topPos;

        if (relX >= TANK_X && relX < TANK_X + TANK_W
                && relY >= TANK_Y && relY < TANK_Y + TANK_H) {
            List<Component> tooltip = new ArrayList<>();
            FluidStack fluid = menu.getFluid();

            if (fluid.isEmpty()) {
                // Как у бочки: при пустом буфере показываем выбранный тип жидкости
                Fluid target = menu.getTargetFluid();
                if (target != Fluids.EMPTY) {
                    MutableComponent filterName = new FluidStack(target, 1).getHoverName().copy();
                    int filterTint = IClientFluidTypeExtensions.of(target).getTintColor() | 0xFF000000;
                    filterName = filterName.withStyle(Style.EMPTY.withColor(TextColor.fromRgb(filterTint)));
                    tooltip.add(filterName);
                    tooltip.add(Component.translatable("gui.trd.optic_microscope.amount", 0, menu.getCapacity())
                            .withStyle(ChatFormatting.GRAY));
                } else {
                    tooltip.add(Component.translatable("gui.trd.optic_microscope.empty").withStyle(ChatFormatting.GRAY));
                }
            } else {
                MutableComponent fluidName = fluid.getHoverName().copy();
                int tintColor = IClientFluidTypeExtensions.of(fluid.getFluid()).getTintColor() | 0xFF000000;
                fluidName = fluidName.withStyle(Style.EMPTY.withColor(TextColor.fromRgb(tintColor)));
                tooltip.add(fluidName);
                tooltip.add(Component.translatable("gui.trd.optic_microscope.amount",
                        fluid.getAmount(), menu.getCapacity()).withStyle(ChatFormatting.GRAY));
                com.trd.api.industiral.fluids.system.FluidInfoHelper.appendWellheadFluidTooltip(fluid, tooltip);
            }
            graphics.renderComponentTooltip(this.font, tooltip, mouseX, mouseY);
        }

        // Тултип прогресса анализа
        if (relX >= BAR_X && relX < BAR_X + BAR_W
                && relY >= BAR_Y && relY < BAR_Y + BAR_H) {
            int progress = menu.getProgress();
            int maxProgress = menu.getMaxProgress();
            if (maxProgress > 0) {
                int remaining = maxProgress - progress;
                int seconds = (int) Math.ceil(remaining / 20.0);
                graphics.renderComponentTooltip(this.font, List.of(
                        Component.translatable("gui.trd.optic_microscope.progress_tooltip", seconds)), mouseX, mouseY);
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (JeiBarClick.handle(mouseX, mouseY, button, this.leftPos, this.topPos,
                BAR_X, BAR_Y, BAR_W, BAR_H, "optic_microscope")) return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;

        graphics.blit(TEXTURE, x, y, 0, 0, this.imageWidth, this.imageHeight);

        renderFluid(graphics, x + TANK_X, y + TANK_Y, TANK_W, TANK_H);

        int progress = menu.getProgress();
        int maxProgress = menu.getMaxProgress();
        if (maxProgress > 0 && progress > 0) {
            int barWidth = (int) (BAR_W * ((double) progress / maxProgress));
            if (barWidth > 0) {
                graphics.blit(TEXTURE, x + BAR_X, y + BAR_Y, BAR_UV_X, BAR_UV_Y, barWidth, BAR_H);
            }
        }
    }

    /** Рендер жидкости 1-в-1 как у бочки (заполнение снизу вверх). */
    private void renderFluid(GuiGraphics gui, int x, int y, int width, int height) {
        FluidStack fluid = menu.getFluid();
        if (fluid.isEmpty()) return;

        int capacity = menu.getCapacity();
        int fluidHeight = (int) (height * ((float) fluid.getAmount() / capacity));
        if (fluidHeight <= 0) return;

        ResourceLocation guiTexture = ModFluids.getGuiTexture(fluid.getFluid());

        gui.setColor(1.0F, 1.0F, 1.0F, 1.0F);

        int currentY = y + height - fluidHeight;

        for (int j = 0; j < fluidHeight; j += 16) {
            int segmentHeight = Math.min(fluidHeight - j, 16);
            int drawY = currentY + j;

            for (int i = 0; i < width; i += 16) {
                int segmentWidth = Math.min(width - i, 16);
                int drawX = x + i;

                gui.blit(guiTexture, drawX, drawY, 0, 0, segmentWidth, segmentHeight, 16, 16);
            }
        }

        int surfaceY = y + height - fluidHeight;
        gui.fill(x, surfaceY, x + width, surfaceY + 1, 0x40FFFFFF);

        gui.setColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    @Override
    protected void renderLabels(GuiGraphics gui, int mouseX, int mouseY) {
        // Убираем стандартные надписи, если мешают
    }
}
