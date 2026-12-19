package com.trd.client.overlay.gui;

import com.trd.api.industiral.metallurgy.system.MetalUnits2;
import com.trd.block.entity.industrial.casting.SmallSmelterBlockEntity;
import com.trd.main.MainRegistry;
import com.trd.menu.industrial.SmallSmelterMenu;
import com.trd.multiblock.industrial.heaters.HeaterBlockEntity;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class GUISmallSmelter extends AbstractContainerScreen<SmallSmelterMenu> {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(
            MainRegistry.MOD_ID, "textures/gui/machine/small_smelter_gui.png");

    private static final int TANK_X = 83;
    private static final int TANK_Y = 8;
    private static final int TANK_W = 32;
    private static final int TANK_H = 54;
    private static final int TEMP_BAR_X = 40;
    private static final int TEMP_BAR_Y = 9;
    private static final int TEMP_BAR_W = 15;
    private static final int TEMP_BAR_H = 51;
    private static final int FLAME_X = 121;
    private static final int FLAME_Y = 35;
    private static final int FLAME_W = 14;
    private static final int FLAME_H = 14;
    private static final int PROGRESS_X = 121;
    private static final int PROGRESS_Y = 7;
    private static final int PROGRESS_W = 16;
    private static final int PROGRESS_H = 3;

    public GUISmallSmelter(SmallSmelterMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        this.imageWidth = 176;
        this.imageHeight = 168;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (JeiBarClick.handle(mouseX, mouseY, button, this.leftPos, this.topPos,
                PROGRESS_X, PROGRESS_Y, PROGRESS_W, PROGRESS_H, "smelting")) return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void renderBg(GuiGraphics gui, float partialTick, int mouseX, int mouseY) {
        int x = (this.width - this.imageWidth) / 2;
        int y = (this.height - this.imageHeight) / 2;
        gui.blit(TEXTURE, x, y, 0, 0, this.imageWidth, this.imageHeight);

        // Температурная полоска
        float temp = menu.getTemperature() / 10f;
        float maxTemp = SmallSmelterBlockEntity.MAX_TEMP;
        int filledHeight = (int) ((temp / maxTemp) * TEMP_BAR_H);
        if (filledHeight > 0) {
            gui.blit(TEXTURE, x + TEMP_BAR_X, y + TEMP_BAR_Y + (TEMP_BAR_H - filledHeight),
                    177, 19 + (TEMP_BAR_H - filledHeight), TEMP_BAR_W, filledHeight);
        }

        // Индикатор горения — только если burnTime > 0
        if (menu.isBurning() && menu.getBurnTime() > 0) {
            gui.blit(TEXTURE, x + FLAME_X, y + FLAME_Y, 179, 2, FLAME_W, FLAME_H);
        }

        // Прогресс плавки
        SmallSmelterBlockEntity be = menu.getBlockEntity();
        if (be != null && be.getSmeltMaxProgress() > 0) {
            float progress = be.getSmeltProgress();
            float maxProgress = be.getSmeltMaxProgress();
            if (progress > 0 || be.isSmelting() || be.isSlagRecipe() || be.getCurrentRecipe() != null) {
                int fillWidth = (int) ((progress / maxProgress) * PROGRESS_W);
                if (fillWidth > 0) {
                    gui.blit(TEXTURE, x + PROGRESS_X, y + PROGRESS_Y, 215, 15, fillWidth, PROGRESS_H);
                }
            }
        }

        // Резервуар металла (32x54)
        renderMetalTank(gui, x + TANK_X, y + TANK_Y, TANK_W, TANK_H);
    }

    private void renderMetalTank(GuiGraphics gui, int x, int y, int width, int height) {
        List<SmallSmelterBlockEntity.MetalStack> metals = menu.getBlockEntity().getMetalStacks();
        if (metals.isEmpty()) return;

        int totalCapacity = SmallSmelterBlockEntity.CAPACITY_UNITS;
        int currentY = y + height;

        for (SmallSmelterBlockEntity.MetalStack stack : metals) {
            int segmentHeight = (int) ((stack.amount * height) / (float) totalCapacity);
            if (segmentHeight <= 0) continue;
            int color = stack.metal.getColor();
            float r = ((color >> 16) & 0xFF) / 255f;
            float g = ((color >> 8) & 0xFF) / 255f;
            float b = (color & 0xFF) / 255f;
            gui.setColor(r, g, b, 1.0f);
            gui.blit(TEXTURE, x, currentY - segmentHeight, 194, 19, width, segmentHeight);
            gui.setColor(1.0f, 1.0f, 1.0f, 1.0f);
            gui.fill(x, currentY - segmentHeight, x + width, currentY - segmentHeight + 1, 0x40000000);
            currentY -= segmentHeight;
        }
    }

    @Override
    protected void renderLabels(GuiGraphics guiGraphics, int mouseX, int mouseY) {
        // Убираем текст "Малая плавильня" и "Инвентарь"
    }

    @Override
    public void render(GuiGraphics gui, int mouseX, int mouseY, float delta) {
        this.renderBackground(gui, mouseX, mouseY, delta);
        super.render(gui, mouseX, mouseY, delta);

        if (this.isHovering(TEMP_BAR_X, TEMP_BAR_Y, TEMP_BAR_W, TEMP_BAR_H, mouseX, mouseY)) {
            renderTemperatureTooltip(gui, mouseX, mouseY);
        } else if (this.isHovering(FLAME_X, FLAME_Y, FLAME_W, FLAME_H, mouseX, mouseY)) {
            renderFlameTooltip(gui, mouseX, mouseY);
        } else if (this.isHovering(PROGRESS_X, PROGRESS_Y, PROGRESS_W, PROGRESS_H, mouseX, mouseY)) {
            renderProgressTooltip(gui, mouseX, mouseY);
        } else if (this.isHovering(TANK_X, TANK_Y, TANK_W, TANK_H, mouseX, mouseY)) {
            renderMetalTankTooltip(gui, mouseX, mouseY);
        } else {
            this.renderTooltip(gui, mouseX, mouseY);
        }
    }

    private void renderTemperatureTooltip(GuiGraphics gui, int mx, int my) {
        List<Component> lines = new ArrayList<>();
        float temp = menu.getTemperature() / 10f;
        float maxTemp = SmallSmelterBlockEntity.MAX_TEMP;
        float percent = temp / maxTemp;
        int color = getSmoothTemperatureColor(percent);

        String tempText = String.format("%.0f / %.0f °C", temp, maxTemp);
        lines.add(Component.translatable("gui.trd.small_smelter.temperature_format",
                        String.format("%.0f", temp), String.format("%.0f", maxTemp))
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(color))));

        lines.add(Component.literal(""));
        lines.add(Component.translatable("gui.trd.small_smelter.fuel_tiers_title"));

        List<HeaterBlockEntity.FuelTierInfo> tiers = SmallSmelterBlockEntity.getAllTierInfos();
        for (int i = 0; i < tiers.size(); i++) {
            lines.add(Component.translatable("gui.trd.small_smelter.fuel_tier." + i));
        }

        gui.renderComponentTooltip(this.font, lines, mx, my);
    }

    private void renderFlameTooltip(GuiGraphics gui, int mx, int my) {
        if (menu.isBurning() && menu.getBurnTime() > 0) {
            String seconds = String.format("%.1f", menu.getBurnTime() / 20.0f);
            String totalSeconds = String.format("%.1f", menu.getTotalBurnTime() / 20.0f);
            Component text = Component.translatable("gui.trd.small_smelter.burn_time_format", seconds, totalSeconds);
            gui.renderTooltip(this.font, text, mx, my);
        } else {
            gui.renderTooltip(this.font, Component.translatable("gui.trd.small_smelter.stopped"), mx, my);
        }
    }

    private void renderProgressTooltip(GuiGraphics gui, int mx, int my) {
        List<Component> lines = new ArrayList<>();
        int currentTemp = (int) (menu.getTemperature() / 10f);
        SmallSmelterBlockEntity be = menu.getBlockEntity();
        int requiredTemp = be != null ? be.getRequiredTemp() : 0;
        boolean hasEnough = currentTemp >= requiredTemp;
        int tempColor = hasEnough ? 0x00FF00 : (System.currentTimeMillis() / 500 % 2 == 0 ? 0x910000 : 0x808080);
        lines.add(Component.translatable("gui.trd.small_smelter.progress.temperature_format", currentTemp, requiredTemp)
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(tempColor))));

        if (be != null && be.getSmeltMaxProgress() > 0) {
            float remaining = be.getSmeltMaxProgress() - be.getSmeltProgress();
            float seconds = remaining / (10 * 20.0f);
            lines.add(Component.translatable("gui.trd.small_smelter.progress.remaining",
                            String.format("%.1f", Math.max(0, seconds)))
                    .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0xAAAAAA))));
        }
        gui.renderComponentTooltip(this.font, lines, mx, my);
    }

    private void renderMetalTankTooltip(GuiGraphics gui, int mx, int my) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.translatable("gui.trd.small_smelter.metal_tank.title"));

        List<SmallSmelterBlockEntity.MetalStack> metals = menu.getBlockEntity().getMetalStacks();
        if (metals.isEmpty()) {
            lines.add(Component.translatable("gui.trd.small_smelter.metal_tank.empty"));
        } else {
            boolean showExact = hasShiftDown();
            List<SmallSmelterBlockEntity.MetalStack> displayOrder = new ArrayList<>(metals);
            Collections.reverse(displayOrder);
            for (SmallSmelterBlockEntity.MetalStack stack : displayOrder) {
                int units = stack.amount;
                MetalUnits2.MetalStack converted = MetalUnits2.convertFromUnits(units);
                String name = Component.translatable(stack.metal.getTranslationKey()).getString();
                if (showExact) {
                    lines.add(Component.translatable("gui.trd.small_smelter.metal_tank.exact_format", name, units)
                            .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(stack.metal.getColor()))));
                } else {
                    StringBuilder sb = new StringBuilder();
                    if (converted.blocks() > 0) sb.append(converted.blocks())
                            .append(Component.translatable("gui.trd.small_smelter.metal_tank.block_abbr").getString()).append(" ");
                    if (converted.ingots() > 0) sb.append(converted.ingots())
                            .append(Component.translatable("gui.trd.small_smelter.metal_tank.ingot_abbr").getString()).append(" ");
                    if (converted.nuggets() > 0) sb.append(converted.nuggets())
                            .append(Component.translatable("gui.trd.small_smelter.metal_tank.nugget_abbr").getString()).append(" ");
                    if (sb.length() == 0) sb.append("0");
                    lines.add(Component.literal(name + ": " + sb.toString())
                            .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(stack.metal.getColor()))));
                }
            }
            int total = menu.getBlockEntity().getTotalMetalAmount();
            lines.add(Component.translatable("gui.trd.small_smelter.metal_tank.total_exact",
                    total, SmallSmelterBlockEntity.CAPACITY_UNITS));
            lines.add(Component.translatable(showExact
                    ? "gui.trd.small_smelter.metal_tank.shift_hide"
                    : "gui.trd.small_smelter.metal_tank.shift_show"));
        }
        gui.renderComponentTooltip(this.font, lines, mx, my);
    }

    private int getSmoothTemperatureColor(float percent) {
        percent = Math.max(0.0f, Math.min(1.0f, percent));
        int colorGrey = 0xAAAAAA;
        int colorOrange = 0xFFAA00;
        int colorRed = 0xFF2222;
        if (percent <= 0.3f) return lerpColor(colorGrey, colorOrange, percent / 0.3f);
        else if (percent <= 0.7f) return lerpColor(colorOrange, colorRed, (percent - 0.3f) / 0.4f);
        else return colorRed;
    }

    private int lerpColor(int c1, int c2, float t) {
        int r = (int) (((c1 >> 16) & 0xFF) + (((c2 >> 16) & 0xFF) - ((c1 >> 16) & 0xFF)) * t);
        int g = (int) (((c1 >> 8) & 0xFF) + (((c2 >> 8) & 0xFF) - ((c1 >> 8) & 0xFF)) * t);
        int b = (int) ((c1 & 0xFF) + ((c2 & 0xFF) - (c1 & 0xFF)) * t);
        return (r << 16) | (g << 8) | b;
    }
}
