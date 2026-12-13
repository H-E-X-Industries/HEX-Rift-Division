package com.trd.client.overlay.hud;

import com.mojang.blaze3d.systems.RenderSystem;
import com.trd.api.industiral.fluids.system.FluidInfoHelper;
import com.trd.main.MainRegistry;
import com.trd.multiblock.industrial.separator.ThreePhaseSeparatorBlockEntity;
import com.trd.multiblock.system.MultiblockPartEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.fluids.FluidStack;

@EventBusSubscriber(modid = MainRegistry.MOD_ID, value = Dist.CLIENT)
public class ThreePhaseSeparatorOverlay {

    @SubscribeEvent
    public static void onRenderHud(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.options.hideGui || mc.screen != null) return;

        HitResult hit = mc.hitResult;
        if (!(hit instanceof BlockHitResult blockHit) || hit.getType() != HitResult.Type.BLOCK) return;

        BlockEntity be = mc.level.getBlockEntity(blockHit.getBlockPos());
        ThreePhaseSeparatorBlockEntity separator = null;
        if (be instanceof ThreePhaseSeparatorBlockEntity direct) {
            separator = direct;
        } else if (be instanceof MultiblockPartEntity part && part.getControllerPos() != null) {
            BlockEntity controllerBe = mc.level.getBlockEntity(part.getControllerPos());
            if (controllerBe instanceof ThreePhaseSeparatorBlockEntity ctrl) {
                separator = ctrl;
            }
        }

        if (separator != null) {
            GuiGraphics gui = event.getGuiGraphics();
            renderHud(gui, separator, gui.guiWidth(), gui.guiHeight(), mc.font);
        }
    }

    private static void renderHud(GuiGraphics gui, ThreePhaseSeparatorBlockEntity separator, int width, int height, Font font) {
        int x = width / 2 + 12;
        int y = height / 2 + 4;

        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

        String title = Component.translatable("hud.trd.3separator.title").getString();
        String arrowIn = Component.translatable("hud.trd.boiler.arrow_in").getString();
        String arrowOut = Component.translatable("hud.trd.boiler.arrow_out").getString();
        String mbSuffix = Component.translatable("hud.trd.boiler.amount_suffix").getString();

        String inPrefix = Component.translatable("hud.trd.3separator.wellhead").getString() + " ";
        String inSuffix = arrowIn + separator.getWellheadTank().getFluidAmount() + "/" + separator.getWellheadTank().getCapacity() + mbSuffix;

        FluidStack oilStack = separator.getCrudeOilTank().getFluid();
        int oilCorr = FluidInfoHelper.getCorrosivity(oilStack);
        String oilPrefix = Component.translatable("hud.trd.3separator.crude_oil").getString() + " ";
        String oilSuffix = arrowOut + separator.getCrudeOilTank().getFluidAmount() + "/" + separator.getCrudeOilTank().getCapacity() + mbSuffix
                + (oilCorr > 0 ? " §c[Корр: " + oilCorr + "]" : "");

        String waterPrefix = Component.translatable("hud.trd.boiler.water").getString() + " ";
        String waterSuffix = arrowOut + separator.getWaterTank().getFluidAmount() + "/" + separator.getWaterTank().getCapacity() + mbSuffix;

        String gasPrefix = Component.translatable("hud.trd.3separator.methane").getString() + " ";
        String gasSuffix = arrowOut + separator.getMethaneTank().getFluidAmount() + "/" + separator.getMethaneTank().getCapacity() + mbSuffix;

        int maxWidth = font.width(title);
        maxWidth = Math.max(maxWidth, font.width(inPrefix) + font.width(inSuffix));
        maxWidth = Math.max(maxWidth, font.width(oilPrefix) + font.width(oilSuffix));
        maxWidth = Math.max(maxWidth, font.width(waterPrefix) + font.width(waterSuffix));
        maxWidth = Math.max(maxWidth, font.width(gasPrefix) + font.width(gasSuffix));

        if (x + maxWidth + 4 > width) {
            x = width / 2 - maxWidth - 12;
        }

        gui.fill(x - 4, y - 3, x + maxWidth + 4, y + 53, 0x90000000);

        gui.drawString(font, title, x, y, 0xFFFFAA00, true);

        gui.drawString(font, inPrefix, x, y + 11, 0xFF9C7654, true);
        gui.drawString(font, inSuffix, x + font.width(inPrefix), y + 11, 0xFFFFFFFF, true);

        gui.drawString(font, oilPrefix, x, y + 21, 0xFF6E3822, true);
        gui.drawString(font, oilSuffix, x + font.width(oilPrefix), y + 21, 0xFFFFFFFF, true);

        gui.drawString(font, waterPrefix, x, y + 31, 0xFF3F76E4, true);
        gui.drawString(font, waterSuffix, x + font.width(waterPrefix), y + 31, 0xFFFFFFFF, true);

        gui.drawString(font, gasPrefix, x, y + 41, 0xFFCDD1AA, true);
        gui.drawString(font, gasSuffix, x + font.width(gasPrefix), y + 41, 0xFFFFFFFF, true);
    }
}
