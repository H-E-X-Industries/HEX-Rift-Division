package com.trd.client.overlay.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.trd.api.industiral.fluids.ModFluids;
import com.trd.api.industiral.fluids.system.FluidInfoHelper;
import com.trd.main.MainRegistry;
import com.trd.menu.industrial.CompressorMenu;
import com.trd.multiblock.industrial.compressor.CompressorBlockEntity;
import com.trd.network.packet.industrial.fluids.CompressorActionC2SPacket;
import com.trd.util.EnergyFormatter;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * GUI промышленного компрессора (249×199).
 */
public class GUICompressor extends AbstractContainerScreen<CompressorMenu> {

    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/gui/machine/compressor_gui.png");

    // Размеры окна GUI
    private static final int GUI_W = 249;
    private static final int GUI_H = 199;

    // Баки жидкости
    private static final int TANK1_X = 34;
    private static final int TANK1_Y = 29;
    private static final int TANK2_X = 152;
    private static final int TANK2_Y = 29;
    private static final int TANK_W = 37;
    private static final int TANK_H = 52;

    // Экранчик давления (спрайт 31×16 на u=2, v=238)
    private static final int SCREEN_X = 77;
    private static final int SCREEN_Y = 29;
    private static final int SCREEN_W = 31;
    private static final int SCREEN_H = 16;
    private static final int SCREEN_U = 2;
    private static final int SCREEN_V = 238;
    private static final int SCREEN_TEXT_COLOR = 0x2B2B2B;

    // Кнопка AUTO (затемнённый спрайт 31×16 на u=2, v=220)
    private static final int AUTO_X = 115;
    private static final int AUTO_Y = 29;
    private static final int AUTO_W = 31;
    private static final int AUTO_H = 16;
    private static final int AUTO_OFF_U = 2;
    private static final int AUTO_OFF_V = 220;

    // Прогрессбар (63×5, спрайт на u=35, v=249)
    private static final int PROGRESS_X = 80;
    private static final int PROGRESS_Y = 56;
    private static final int PROGRESS_W = 63;
    private static final int PROGRESS_H = 5;
    private static final int PROGRESS_U = 35;
    private static final int PROGRESS_V = 249;

    // Шкала энергии (16×52, заполненная на u=101, v=202)
    private static final int ENERGY_X = 228;
    private static final int ENERGY_Y = 29;
    private static final int ENERGY_W = 16;
    private static final int ENERGY_H = 52;
    private static final int ENERGY_U = 101;
    private static final int ENERGY_V = 202;

    // Ползунок давления (5×8, спрайт на u=2, v=210)
    // Деления (центры ползунка): 0 бар -> renderX=73 (center=75), 50 -> 88, 100 -> 103, 150 -> 117, 200 -> 132, 250 -> 147
    private static final int[] SLIDER_CENTERS = {75, 88, 103, 117, 132, 147};
    private static final int SLIDER_Y = 86;
    private static final int SLIDER_W = 5;
    private static final int SLIDER_H = 8;
    private static final int SLIDER_U = 2;
    private static final int SLIDER_V = 210;

    // Краны герметизации (23×23, спрайт на u=35, v=220)
    // Центры осей вентилей на трубах фона: левый (15.5, 58.5), правый (207.5, 58.5)
    private static final int VALVE_SIZE = 23;
    private static final int VALVE_U = 35;
    private static final int VALVE_V = 220;
    private static final float LEFT_VALVE_CX = 15.5f;
    private static final float RIGHT_VALVE_CX = 207.5f;
    private static final float VALVE_CY = 58.5f;
    private static final int LEFT_VALVE_X = 4;
    private static final int RIGHT_VALVE_X = 196;
    private static final int VALVE_Y = 47;

    private boolean draggingSlider = false;
    private float valveAngle = 90.0f;
    private float prevValveAngle = 90.0f;

    public GUICompressor(CompressorMenu menu, Inventory playerInventory, Component title) {
        super(menu, playerInventory, title);
        this.imageWidth = GUI_W;
        this.imageHeight = GUI_H;
    }

    @Override
    protected void init() {
        super.init();
        // Убираем заголовки GUI и инвентаря
        this.titleLabelX = -9999;
        this.inventoryLabelX = -9999;
        float initialAngle = menu.isCompressing() ? 0.0f : 90.0f;
        this.valveAngle = initialAngle;
        this.prevValveAngle = initialAngle;
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (menu.isCompressing()) {
            draggingSlider = false;
        }
        prevValveAngle = valveAngle;
        float targetAngle = menu.isCompressing() ? 0.0f : 90.0f;
        float diff = targetAngle - valveAngle;
        float step = 18.0f; // плавный поворот на 90° за ~5 тиков (0.25 сек)
        if (Math.abs(diff) <= step) {
            valveAngle = targetAngle;
        } else {
            valveAngle += Math.signum(diff) * step;
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        this.renderTooltip(graphics, mouseX, mouseY);
        this.renderCustomTooltips(graphics, mouseX, mouseY);
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;

        // 1. Фон GUI (249×199)
        graphics.blit(TEXTURE, x, y, 0, 0, this.imageWidth, this.imageHeight);

        // 2. Жидкость в баках (37×52)
        renderFluidTank(graphics, menu.getInputFluid(), x + TANK1_X, y + TANK1_Y, TANK_W, TANK_H);
        renderFluidTank(graphics, menu.getOutputFluid(), x + TANK2_X, y + TANK2_Y, TANK_W, TANK_H);

        // 3. Шкала энергии (16×52, заполнение снизу вверх)
        renderEnergyBar(graphics, x, y);

        // 4. Включённый экранчик давления и динамический текст (только если станок запитан)
        renderPressureScreen(graphics, x, y, partialTick);

        // 5. Затемнённая кнопка AUTO (поверх светящейся на фоне, только во время ручного запуска)
        if (menu.isManualMode()) {
            graphics.blit(TEXTURE, x + AUTO_X, y + AUTO_Y, AUTO_OFF_U, AUTO_OFF_V, AUTO_W, AUTO_H);
        }

        // 6. Линейный прогрессбар компрессии (63×5)
        renderProgressBar(graphics, x, y, partialTick);

        // 7. Ползунок выбора давления (5×8, центр на выбранном делении)
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        int step = Mth.clamp(menu.getPressureStep(), 0, CompressorBlockEntity.MAX_PRESSURE_STEP);
        int sliderRenderX = SLIDER_CENTERS[step] - (SLIDER_W / 2);
        graphics.blit(TEXTURE, x + sliderRenderX, y + SLIDER_Y, SLIDER_U, SLIDER_V, SLIDER_W, SLIDER_H);

        // 8. Два вращающихся крана герметизации (открыты = 90°, компрессия = 0°)
        float renderValveAngle = Mth.lerp(partialTick, prevValveAngle, valveAngle);
        renderValve(graphics, x + LEFT_VALVE_CX, y + VALVE_CY, renderValveAngle);
        renderValve(graphics, x + RIGHT_VALVE_CX, y + VALVE_CY, renderValveAngle);
        RenderSystem.disableBlend();
    }

    private void renderFluidTank(GuiGraphics gui, FluidStack fluid, int x, int y, int width, int height) {
        if (fluid.isEmpty()) return;

        int capacity = menu.getTankCapacity();
        int fluidHeight = (int) (height * ((float) fluid.getAmount() / capacity));
        if (fluidHeight <= 0) return;
        if (fluidHeight > height) fluidHeight = height;

        ResourceLocation guiTexture = ModFluids.getGuiTexture(fluid.getFluid());
        gui.setColor(1.0F, 1.0F, 1.0F, 1.0F);

        int currentY = y + height - fluidHeight;
        for (int j = 0; j < fluidHeight; j += 16) {
            int segHeight = Math.min(fluidHeight - j, 16);
            int drawY = currentY + j;
            for (int i = 0; i < width; i += 16) {
                int segWidth = Math.min(width - i, 16);
                int drawX = x + i;
                gui.blit(guiTexture, drawX, drawY, 0, 0, segWidth, segHeight, 16, 16);
            }
        }

        // Светлая полоса поверхности жидкости
        gui.fill(x, currentY, x + width, currentY + 1, 0x40FFFFFF);
        gui.setColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private void renderEnergyBar(GuiGraphics graphics, int x, int y) {
        long energy = menu.getEnergy();
        long maxEnergy = menu.getMaxEnergy();
        if (energy <= 0 || maxEnergy <= 0) return;

        int barHeight = (int) (ENERGY_H * ((double) energy / maxEnergy));
        if (barHeight > ENERGY_H) barHeight = ENERGY_H;
        if (barHeight <= 0) barHeight = 1;

        graphics.blit(
                TEXTURE,
                x + ENERGY_X,
                y + ENERGY_Y + (ENERGY_H - barHeight),
                ENERGY_U,
                ENERGY_V + (ENERGY_H - barHeight),
                ENERGY_W,
                barHeight
        );
    }

    private void renderPressureScreen(GuiGraphics graphics, int x, int y, float partialTick) {
        // Если станок не запитан, поверх ничего не рендерим (на фоне нарисован выключенный экранчик)
        if (menu.getEnergy() <= 0) return;

        // Включённый экранчик давления
        graphics.blit(TEXTURE, x + SCREEN_X, y + SCREEN_Y, SCREEN_U, SCREEN_V, SCREEN_W, SCREEN_H);

        // Текущее отображаемое давление по формуле квадратного корня (быстрый набор в начале, дожим в конце)
        int displayBar = 0;
        if (menu.isCompressing()) {
            int maxProgress = menu.getMaxProgress();
            int targetBar = menu.getActiveTargetBar();
            if (maxProgress > 0 && targetBar > 0) {
                double smoothProgress = menu.isActivelyWorking()
                        ? Math.min(maxProgress, menu.getProgress() + partialTick)
                        : menu.getProgress();
                double t = Mth.clamp(smoothProgress / (double) maxProgress, 0.0, 1.0);
                displayBar = (int) Math.round(targetBar * Math.sqrt(t));
            }
        }

        String text = displayBar + " bar";
        float scale = 0.68f;
        int rawWidth = this.font.width(text);
        float scaledW = rawWidth * scale;
        float scaledH = (this.font.lineHeight - 1) * scale;
        float textX = x + SCREEN_X + (SCREEN_W - scaledW) * 0.5f;
        float textY = y + SCREEN_Y + (SCREEN_H - scaledH) * 0.5f;

        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(textX, textY, 0.0f);
        pose.scale(scale, scale, 1.0f);
        graphics.drawString(this.font, text, 0, 0, SCREEN_TEXT_COLOR, false);
        pose.popPose();
    }

    private void renderProgressBar(GuiGraphics graphics, int x, int y, float partialTick) {
        if (!menu.isCompressing()) return;
        int maxProgress = menu.getMaxProgress();
        if (maxProgress <= 0) return;

        double smoothProgress = menu.isActivelyWorking()
                ? Math.min(maxProgress, menu.getProgress() + partialTick)
                : menu.getProgress();
        int filledW = Mth.clamp((int) Math.round(PROGRESS_W * (smoothProgress / (double) maxProgress)), 0, PROGRESS_W);
        if (filledW > 0) {
            graphics.blit(TEXTURE, x + PROGRESS_X, y + PROGRESS_Y, PROGRESS_U, PROGRESS_V, filledW, PROGRESS_H);
        }
    }

    private void renderValve(GuiGraphics graphics, float centerX, float centerY, float angleDeg) {
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(centerX, centerY, 0.0f);
        pose.mulPose(Axis.ZP.rotationDegrees(angleDeg));
        pose.translate(-VALVE_SIZE * 0.5f, -VALVE_SIZE * 0.5f, 0.0f);
        graphics.blit(TEXTURE, 0, 0, VALVE_U, VALVE_V, VALVE_SIZE, VALVE_SIZE);
        pose.popPose();
    }

    // ===================== TOOLTIPS =====================

    private void renderCustomTooltips(GuiGraphics graphics, int mouseX, int mouseY) {
        // Бак 1 (входной)
        if (isMouseOver(mouseX, mouseY, TANK1_X, TANK1_Y, TANK_W, TANK_H)) {
            renderTankTooltip(graphics, menu.getInputFluid(), true, mouseX, mouseY);
            return;
        }

        // Бак 2 (выходной)
        if (isMouseOver(mouseX, mouseY, TANK2_X, TANK2_Y, TANK_W, TANK_H)) {
            renderTankTooltip(graphics, menu.getOutputFluid(), false, mouseX, mouseY);
            return;
        }

        // Шкала энергии
        if (isMouseOver(mouseX, mouseY, ENERGY_X, ENERGY_Y, ENERGY_W, ENERGY_H)) {
            List<Component> tooltip = new ArrayList<>();
            long energy = menu.getEnergy();
            long maxEnergy = menu.getMaxEnergy();
            long delta = menu.getEnergyDelta();

            tooltip.add(Component.literal(EnergyFormatter.format(energy) + " / " + EnergyFormatter.format(maxEnergy) + " JE"));
            ChatFormatting deltaColor = delta > 0 ? ChatFormatting.GREEN : (delta < 0 ? ChatFormatting.RED : ChatFormatting.YELLOW);
            tooltip.add(Component.literal((delta >= 0 ? "+" : "") + EnergyFormatter.formatRate(delta)).withStyle(deltaColor));
            long deltaPerSec = delta * 20L;
            tooltip.add(Component.literal((deltaPerSec >= 0 ? "+" : "") + EnergyFormatter.formatWithUnit(deltaPerSec, "JE/s")).withStyle(deltaColor));

            graphics.renderTooltip(this.font, tooltip, Optional.empty(), mouseX, mouseY);
            return;
        }

        // Клапаны герметизации (ручной запуск)
        if (isMouseOver(mouseX, mouseY, LEFT_VALVE_X, VALVE_Y, VALVE_SIZE, VALVE_SIZE)
                || isMouseOver(mouseX, mouseY, RIGHT_VALVE_X, VALVE_Y, VALVE_SIZE, VALVE_SIZE)) {
            List<Component> tooltip = new ArrayList<>();
            if (menu.isCompressing()) {
                tooltip.add(Component.translatable("gui.trd.compressor.valve.sealed").withStyle(ChatFormatting.RED));
            } else {
                tooltip.add(Component.translatable("gui.trd.compressor.valve.open").withStyle(ChatFormatting.GREEN));
                tooltip.add(Component.translatable("gui.trd.compressor.valve.click_manual").withStyle(ChatFormatting.GRAY));
            }
            graphics.renderComponentTooltip(this.font, tooltip, mouseX, mouseY);
            return;
        }

        // Кнопка AUTO
        if (isMouseOver(mouseX, mouseY, AUTO_X, AUTO_Y, AUTO_W, AUTO_H)) {
            List<Component> tooltip = new ArrayList<>();
            if (menu.isManualMode()) {
                tooltip.add(Component.translatable("gui.trd.compressor.mode.manual").withStyle(ChatFormatting.GOLD));
                tooltip.add(Component.translatable("gui.trd.compressor.mode.manual.desc").withStyle(ChatFormatting.GRAY));
            } else {
                tooltip.add(Component.translatable("gui.trd.compressor.mode.auto").withStyle(ChatFormatting.GREEN));
                tooltip.add(Component.translatable("gui.trd.compressor.mode.auto.desc").withStyle(ChatFormatting.GRAY));
            }
            graphics.renderComponentTooltip(this.font, tooltip, mouseX, mouseY);
            return;
        }

        // Ползунок и шкала выбора давления
        if (isMouseOver(mouseX, mouseY, 71, 74, 80, 22)) {
            int step = menu.getPressureStep();
            int bar = step * CompressorBlockEntity.BAR_PER_STEP;
            int seconds = (step * CompressorBlockEntity.TICKS_PER_STEP) / 20;
            long totalEnergy = (long) step * CompressorBlockEntity.TICKS_PER_STEP * CompressorBlockEntity.ENERGY_PER_TICK;

            List<Component> tooltip = new ArrayList<>();
            tooltip.add(Component.translatable("gui.trd.compressor.slider.title", bar).withStyle(ChatFormatting.AQUA));
            if (step > 0) {
                tooltip.add(Component.translatable("gui.trd.compressor.slider.time", seconds).withStyle(ChatFormatting.GRAY));
                tooltip.add(Component.translatable("gui.trd.compressor.slider.energy", EnergyFormatter.format(totalEnergy)).withStyle(ChatFormatting.YELLOW));
            } else {
                tooltip.add(Component.translatable("gui.trd.compressor.slider.zero").withStyle(ChatFormatting.DARK_GRAY));
            }
            graphics.renderComponentTooltip(this.font, tooltip, mouseX, mouseY);
        }
    }

    private void renderTankTooltip(GuiGraphics graphics, FluidStack fluid, boolean isInput, int mouseX, int mouseY) {
        List<Component> tooltip = new ArrayList<>();
        if (fluid.isEmpty()) {
            if (isInput) {
                String filter = menu.blockEntity.getFluidFilter();
                ResourceLocation rl = (filter == null || filter.equals("none")) ? null : ResourceLocation.tryParse(filter);
                Fluid filterFluid = rl != null ? BuiltInRegistries.FLUID.get(rl) : null;
                if (filterFluid != null && filterFluid != Fluids.EMPTY) {
                    FluidStack filterStack = new FluidStack(filterFluid, 1);
                    MutableComponent name = filterStack.getHoverName().copy();
                    int tint = IClientFluidTypeExtensions.of(filterFluid).getTintColor() | 0xFF000000;
                    name.setStyle(Style.EMPTY.withColor(TextColor.fromRgb(tint)));
                    tooltip.add(name);
                    tooltip.add(Component.translatable("gui.trd.fluid_barrel.amount", 0, menu.getTankCapacity())
                            .withStyle(ChatFormatting.GRAY));
                } else {
                    tooltip.add(Component.translatable("gui.trd.fluid_barrel.empty").withStyle(ChatFormatting.GRAY));
                    tooltip.add(Component.translatable("gui.trd.compressor.filter_hint").withStyle(ChatFormatting.DARK_GRAY));
                }
            } else {
                tooltip.add(Component.translatable("gui.trd.fluid_barrel.empty").withStyle(ChatFormatting.GRAY));
            }
        } else {
            MutableComponent name = fluid.getHoverName().copy();
            int tint = IClientFluidTypeExtensions.of(fluid.getFluid()).getTintColor() | 0xFF000000;
            name.setStyle(Style.EMPTY.withColor(TextColor.fromRgb(tint)));
            tooltip.add(name);
            tooltip.add(Component.translatable("gui.trd.fluid_barrel.amount", fluid.getAmount(), menu.getTankCapacity())
                    .withStyle(ChatFormatting.GRAY));
            // Всегда показываем давление в баках компрессора, чтобы наглядно видеть разницу до и после
            FluidInfoHelper.appendPressureTooltip(fluid, tooltip, true);
            // Дополнительные геохимические параметры (если это нефть/скважинный флюид)
            if (fluid.has(com.trd.api.capabilities.ModDataComponents.WELLHEAD_FLUID_DATA.get())) {
                var data = fluid.get(com.trd.api.capabilities.ModDataComponents.WELLHEAD_FLUID_DATA.get());
                if (data != null) {
                    if (fluid.getFluid() == ModFluids.CRUDE_OIL_SOURCE.get()) {
                        FluidInfoHelper.appendCrudeOilDataTooltip(data, FluidInfoHelper.getCorrosivity(fluid), tooltip);
                    } else {
                        FluidInfoHelper.appendWellheadDataTooltip(data, tooltip);
                    }
                }
            }
        }
        graphics.renderComponentTooltip(this.font, tooltip, mouseX, mouseY);
    }

    // ===================== INPUT (VALVES & SLIDER) =====================

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            // Клик по любому из двух клапанов герметизации -> ручной запуск компрессии
            if (isMouseOver(mouseX, mouseY, LEFT_VALVE_X, VALVE_Y, VALVE_SIZE, VALVE_SIZE)
                    || isMouseOver(mouseX, mouseY, RIGHT_VALVE_X, VALVE_Y, VALVE_SIZE, VALVE_SIZE)) {
                if (!menu.isCompressing()) {
                    playClickSound(0.85f);
                    PacketDistributor.sendToServer(new CompressorActionC2SPacket(
                            menu.blockEntity.getBlockPos(),
                            CompressorActionC2SPacket.ACTION_MANUAL_START,
                            0
                    ));
                }
                return true;
            }

            // Клик/захват ползунка выбора давления (только когда не идёт компрессия)
            if (!menu.isCompressing() && isMouseOver(mouseX, mouseY, 71, 83, 80, 14)) {
                draggingSlider = true;
                updateSliderFromMouse(mouseX);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (draggingSlider && button == 0) {
            if (menu.isCompressing()) {
                draggingSlider = false;
                return true;
            }
            updateSliderFromMouse(mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && draggingSlider) {
            draggingSlider = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    /**
     * Магнитная привязка ползунка к ближайшему из 6 делений:
     * расстояние между соседними отметками делится ровно надвое.
     */
    private void updateSliderFromMouse(double mouseX) {
        double relX = mouseX - this.leftPos;
        int bestStep = 0;
        double bestDist = Double.MAX_VALUE;

        for (int i = 0; i < SLIDER_CENTERS.length; i++) {
            double dist = Math.abs(relX - SLIDER_CENTERS[i]);
            if (dist < bestDist) {
                bestDist = dist;
                bestStep = i;
            }
        }

        if (bestStep != menu.getPressureStep()) {
            menu.setData(2, bestStep);
            playClickSound(0.85f + bestStep * 0.08f);
            PacketDistributor.sendToServer(new CompressorActionC2SPacket(
                    menu.blockEntity.getBlockPos(),
                    CompressorActionC2SPacket.ACTION_SET_PRESSURE_STEP,
                    bestStep
            ));
        }
    }

    private boolean isMouseOver(double mouseX, double mouseY, int x, int y, int w, int h) {
        return mouseX >= this.leftPos + x && mouseX < this.leftPos + x + w
                && mouseY >= this.topPos + y && mouseY < this.topPos + y + h;
    }

    private void playClickSound(float pitch) {
        if (this.minecraft != null) {
            this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, pitch));
        }
    }
}
