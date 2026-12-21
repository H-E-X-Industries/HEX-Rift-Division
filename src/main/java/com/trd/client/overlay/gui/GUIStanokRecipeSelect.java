package com.trd.client.overlay.gui;

import com.trd.multiblock.industrial.stanok.CarriageType;
import com.trd.multiblock.industrial.stanok.StanokBlockEntity;
import com.trd.multiblock.industrial.stanok.StanokRecipe;
import com.trd.multiblock.industrial.stanok.StanokRecipeRegistry;
import com.trd.network.packet.industrial.rotation.ClearStanokRecipePacket;
import com.trd.network.packet.industrial.rotation.SelectStanokRecipePacket;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Оверлей выбора рецепта станка поверх GUIStanok.
 *
 * Вся логика поиска/скролла/отрисовки вынесена в универсальную
 * {@link RecipeSelectorPanel}; здесь только источник рецептов и пакеты.
 */
public final class GUIStanokRecipeSelect {

    private final StanokBlockEntity blockEntity;
    private final RecipeSelectorPanel panel;

    public GUIStanokRecipeSelect(GUIStanok parent, StanokBlockEntity be,
                                 @Nullable CarriageType filterCarriage) {
        this.blockEntity = be;

        this.panel = new RecipeSelectorPanel(
                Minecraft.getInstance().font,
                blockEntity::getCurrentRecipeId,
                id -> PacketDistributor.sendToServer(
                        new SelectStanokRecipePacket(blockEntity.getBlockPos(), id)),
                () -> PacketDistributor.sendToServer(
                        new ClearStanokRecipePacket(blockEntity.getBlockPos())));

        int screenW = Minecraft.getInstance().getWindow().getGuiScaledWidth();
        int screenH = Minecraft.getInstance().getWindow().getGuiScaledHeight();
        panel.setOrigin((screenW - RecipeSelectorPanel.PANEL_W) / 2,
                (screenH - RecipeSelectorPanel.PANEL_H) / 2);

        List<StanokRecipe> source = filterCarriage != null
                ? StanokRecipeRegistry.getForCarriage(filterCarriage)
                : StanokRecipeRegistry.getAll();

        List<RecipeSelectorEntry> entries = new ArrayList<>();
        for (StanokRecipe recipe : source) {
            entries.add(new StanokRecipeEntry(recipe));
        }
        panel.setEntries(entries);
    }

    public void renderOverlay(net.minecraft.client.gui.GuiGraphics graphics,
                              int mouseX, int mouseY, float partialTick) {
        panel.render(graphics, mouseX, mouseY, partialTick);
    }

    public boolean handleMouseClick(double mouseX, double mouseY, int button) {
        return panel.mouseClicked(mouseX, mouseY, button);
    }

    public boolean handleMouseScroll(double mouseX, double mouseY, double delta) {
        return panel.mouseScrolled(mouseX, mouseY, delta);
    }

    public boolean handleMouseDragged(double mouseX, double mouseY, int button,
                                      double dx, double dy) {
        return panel.mouseDragged(mouseX, mouseY, button, dx, dy);
    }

    public void handleMouseReleased(double mouseX, double mouseY, int button) {
        panel.mouseReleased(mouseX, mouseY, button);
    }

    public boolean handleCharTyped(char c, int modifiers) {
        return panel.charTyped(c, modifiers);
    }

    public boolean handleKeyPressed(int keyCode, int scanCode, int modifiers) {
        return panel.keyPressed(keyCode, scanCode, modifiers);
    }

    public boolean isInsidePanel(double mouseX, double mouseY) {
        return panel.isInside(mouseX, mouseY);
    }
}
