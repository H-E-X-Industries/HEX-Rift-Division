package com.trd.client.overlay.gui;

import com.trd.api.industiral.chemistry.ChemicalPlantRecipe;
import com.trd.api.industiral.chemistry.ChemicalPlantRecipeRegistry;
import com.trd.menu.industrial.ChemicalPlantReactionChamberMenu;
import com.trd.network.packet.industrial.chemistry.ClearChemicalRecipePacket;
import com.trd.network.packet.industrial.chemistry.SelectChemicalRecipePacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * Простая машина: сама плашка выбора рецепта является её единственным GUI.
 *
 * Раньше экран рисовал скролл-список из chemical_plant_reaction_chamber_gui.png;
 * теперь используется универсальная {@link RecipeSelectorPanel} с сеткой слотов.
 */
public class GUIChemicalPlantReactionChamber extends AbstractContainerScreen<ChemicalPlantReactionChamberMenu> {

    private final RecipeSelectorPanel panel;

    public GUIChemicalPlantReactionChamber(ChemicalPlantReactionChamberMenu menu,
                                            Inventory playerInventory, Component title) {
        super(menu, playerInventory, title);
        this.imageWidth = RecipeSelectorPanel.PANEL_W;
        this.imageHeight = RecipeSelectorPanel.PANEL_H;

        // this.font ещё null в конструкторе — Screen инициализирует его в init().
        this.panel = new RecipeSelectorPanel(
                Minecraft.getInstance().font,
                () -> menu.blockEntity != null ? menu.blockEntity.getCurrentRecipeId() : null,
                id -> {
                    if (menu.blockEntity != null) {
                        PacketDistributor.sendToServer(
                                new SelectChemicalRecipePacket(menu.blockEntity.getBlockPos(), id));
                    }
                },
                () -> {
                    if (menu.blockEntity != null) {
                        PacketDistributor.sendToServer(
                                new ClearChemicalRecipePacket(menu.blockEntity.getBlockPos()));
                    }
                });

        List<RecipeSelectorEntry> entries = new ArrayList<>();
        for (ChemicalPlantRecipe recipe : ChemicalPlantRecipeRegistry.getAllRecipes()) {
            entries.add(new ChemicalRecipeEntry(recipe));
        }
        panel.setEntries(entries);
    }

    @Override
    protected void init() {
        super.init();
        this.leftPos = (this.width - this.imageWidth) / 2;
        this.topPos = (this.height - this.imageHeight) / 2;
        this.titleLabelX = -9999;
        this.inventoryLabelX = -9999;
        panel.setOrigin(this.leftPos, this.topPos);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        // Панель рисуется один раз и поверх всего остального (в т.ч. тултипов).
        panel.render(graphics, mouseX, mouseY, partialTick);
        this.renderTooltip(graphics, mouseX, mouseY);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        // Заголовки не нужны — GUI целиком занят плашкой.
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        // Вся отрисовка делается в render(), чтобы панель не рисовалась дважды.
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (panel.mouseClicked(mouseX, mouseY, button)) return true;
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (panel.mouseScrolled(mouseX, mouseY, scrollY)) return true;
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button,
                                double dragX, double dragY) {
        if (panel.mouseDragged(mouseX, mouseY, button, dragX, dragY)) return true;
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        panel.mouseReleased(mouseX, mouseY, button);
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean charTyped(char c, int modifiers) {
        if (panel.charTyped(c, modifiers)) return true;
        return super.charTyped(c, modifiers);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (panel.keyPressed(keyCode, scanCode, modifiers)) return true;
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
