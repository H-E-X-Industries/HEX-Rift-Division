package com.trd.client.overlay.gui;

import com.trd.main.MainRegistry;
import com.trd.menu.industrial.DrobitelMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;

public class DrobitelScreen extends AbstractContainerScreen<DrobitelMenu> {

    private static final ResourceLocation GUI = ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "textures/gui/machine/ore_crusher_gui.png");

    public DrobitelScreen(DrobitelMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        this.imageWidth = 248;
        this.imageHeight = 173;
    }

    @Override
    protected void renderLabels(GuiGraphics guiGraphics, int mouseX, int mouseY) {
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (JeiBarClick.handle(mouseX, mouseY, button, this.leftPos, this.topPos,
                62, 53, 52, 6, "ore_crusher", "conglomerate_drobitel")) return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void renderBg(GuiGraphics guiGraphics, float partialTick, int mouseX, int mouseY) {
        int x = (this.width - this.imageWidth) / 2;
        int y = (this.height - this.imageHeight) / 2;

        guiGraphics.blit(GUI, x, y, 0, 0, this.imageWidth, this.imageHeight);

        // Прогрессбар: 62,53 | текстура 1,195 | 52×6
        int progress = menu.getProgress();
        int maxProgress = menu.getMaxProgress();
        if (maxProgress > 0 && progress > 0) {
            int w = (int) (Math.min(1.0f, (progress / (float) maxProgress)) * 52);
            guiGraphics.blit(GUI, x + 62, y + 53, 1, 195, w, 6);
        }

        // Индикатор лезвия 1: 67,36 | 42×10
        if (menu.hasBlade1()) {
            guiGraphics.blit(GUI, x + 67, y + 36, 0, 181, 42, 10);
        }

        // Индикатор лезвия 2: 67,64 | 42×10
        if (menu.hasBlade2()) {
            guiGraphics.blit(GUI, x + 67, y + 64, 0, 181, 42, 10);
        }

        // Полоска прочности 1: 66,29 | 44×2
        if (menu.hasBlade1()) {
            int dur = menu.getBlade1Durability();
            int maxDur = menu.getBlade1MaxDurability();
            if (maxDur <= 0) maxDur = 1500;
            float ratio = Math.max(0.0f, Math.min(1.0f, (float) dur / maxDur));
            int w = (int) Math.ceil(ratio * 44);
            if (dur > 0 && w == 0) w = 1;
            if (w > 0) {
                guiGraphics.blit(GUI, x + 66, y + 29, 0, 192, w, 2);
            }
        }

        // Полоска прочности 2: 66,79 | 44×2
        if (menu.hasBlade2()) {
            int dur = menu.getBlade2Durability();
            int maxDur = menu.getBlade2MaxDurability();
            if (maxDur <= 0) maxDur = 1500;
            float ratio = Math.max(0.0f, Math.min(1.0f, (float) dur / maxDur));
            int w = (int) Math.ceil(ratio * 44);
            if (dur > 0 && w == 0) w = 1;
            if (w > 0) {
                guiGraphics.blit(GUI, x + 66, y + 79, 0, 192, w, 2);
            }
        }

        // Сеть: светодиод в верхнем левом углу
        if (menu.isNetworkConnected()) {
            if (menu.isOverstressed() || menu.isTooSlow() || !menu.hasBlade1() || !menu.hasBlade2()) {
                guiGraphics.blit(GUI, x + 11, y + 12, 6, 174, 6, 6);
            } else {
                guiGraphics.blit(GUI, x + 11, y + 12, 0, 174, 6, 6);
            }
        }
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(guiGraphics, mouseX, mouseY, partialTick);
        super.render(guiGraphics, mouseX, mouseY, partialTick);

        if (isHovering(66, 27, 44, 20, mouseX, mouseY)) {
            if (menu.hasBlade1()) {
                int dur = menu.getBlade1Durability();
                int maxDur = menu.getBlade1MaxDurability();
                if (maxDur <= 0) maxDur = 1500;
                guiGraphics.renderTooltip(this.font, Component.literal(dur + " / " + maxDur), mouseX, mouseY);
            }
        } else if (isHovering(66, 63, 44, 20, mouseX, mouseY)) {
            if (menu.hasBlade2()) {
                int dur = menu.getBlade2Durability();
                int maxDur = menu.getBlade2MaxDurability();
                if (maxDur <= 0) maxDur = 1500;
                guiGraphics.renderTooltip(this.font, Component.literal(dur + " / " + maxDur), mouseX, mouseY);
            }
        } else {
            this.renderTooltip(guiGraphics, mouseX, mouseY);
        }
    }
}
