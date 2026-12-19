package com.trd.client.overlay.gui;

import com.trd.block.entity.industrial.conveyors.ConveyorBufferBlockEntity;
import com.trd.menu.industrial.ConveyorBufferMenu;
import com.trd.network.packet.industrial.conveyor.UpdateConveyorBufferFilterC2SPacket;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

public class ConveyorBufferScreen extends AbstractContainerScreen<ConveyorBufferMenu> {
    private static final ResourceLocation GUI_IN =
            ResourceLocation.fromNamespaceAndPath("trd", "textures/gui/storage/buffer_in.png");
    private static final ResourceLocation GUI_EX =
            ResourceLocation.fromNamespaceAndPath("trd", "textures/gui/storage/buffer_ex.png");

    private final ResourceLocation gui;
    private final boolean extractor;

    // Сетки фильтров извлекателя (левый верх внутреннего поля первого слота)
    private static final int WHITE_X = 131;
    private static final int WHITE_Y = 41;
    private static final int BLACK_X = 91;
    private static final int BLACK_Y = 41;

    // Иконки-подсказки чёрного/белого списка
    private static final int HELP_BLACK_X = 101;
    private static final int HELP_WHITE_X = 140;
    private static final int HELP_Y = 23;
    private static final int HELP_SIZE = 15;

    public ConveyorBufferScreen(ConveyorBufferMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        this.extractor = menu.getBlockEntity() != null
                && menu.getBlockEntity().getMode() == ConveyorBufferBlockEntity.Mode.EXTRACTOR;
        this.gui = extractor ? GUI_EX : GUI_IN;
        this.imageWidth = 176;
        this.imageHeight = 167;
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mx, int my) {
        // Названия контейнеров в этом GUI не показываем
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mx, int my) {
        int x = this.leftPos;
        int y = this.topPos;

        g.blit(gui, x, y, 0, 0, this.imageWidth, this.imageHeight);

        // Светодиод: текстура (177,0) → рендер (11,12), размер 7×7
        if (menu.getBlockEntity() != null && menu.getBlockEntity().isConnectedToMachine()) {
            g.blit(gui, x + 11, y + 12, 177, 0, 7, 7);
        }

        // Фантомные предметы фильтров извлекателя
        if (extractor) {
            drawFilters(g, x, y);
        }
    }

    private void drawFilters(GuiGraphics g, int x, int y) {
        for (int i = 0; i < ConveyorBufferBlockEntity.LIST_SLOTS; i++) {
            ItemStack ghost = menu.getFilter(ConveyorBufferBlockEntity.WHITE_LIST_START + i);
            if (!ghost.isEmpty()) {
                g.renderItem(ghost, x + WHITE_X + (i % 2) * 18, y + WHITE_Y + (i / 2) * 18);
            }
            ghost = menu.getFilter(ConveyorBufferBlockEntity.BLACK_LIST_START + i);
            if (!ghost.isEmpty()) {
                g.renderItem(ghost, x + BLACK_X + (i % 2) * 18, y + BLACK_Y + (i / 2) * 18);
            }
        }
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        renderBackground(g, mx, my, pt);
        super.render(g, mx, my, pt);

        if (extractor) {
            Integer filterIndex = hoveredFilter(mx, my);
            if (filterIndex != null) {
                boolean white = filterIndex < ConveyorBufferBlockEntity.LIST_SLOTS;
                int local = filterIndex % ConveyorBufferBlockEntity.LIST_SLOTS;
                int sx = this.leftPos + (white ? WHITE_X : BLACK_X) + (local % 2) * 18;
                int sy = this.topPos + (white ? WHITE_Y : BLACK_Y) + (local / 2) * 18;
                AbstractContainerScreen.renderSlotHighlight(g, sx, sy, 100, 0x80FFFFFF);
            }
        }

        renderTooltip(g, mx, my);
    }

    @Override
    protected void renderTooltip(GuiGraphics g, int mx, int my) {
        super.renderTooltip(g, mx, my);
        if (!extractor) return;

        Integer filterIndex = hoveredFilter(mx, my);
        if (filterIndex != null) {
            ItemStack ghost = menu.getFilter(filterIndex);
            if (!ghost.isEmpty()) {
                g.renderTooltip(this.font, ghost, mx, my);
            }
        }

        // Подсказки про чёрный/белый списки — как у сортировщика
        if (isMouseOver(mx, my, HELP_BLACK_X, HELP_Y, HELP_SIZE, HELP_SIZE)) {
            renderListTooltip(g, (int) mx, (int) my, "blacklist", ChatFormatting.RED);
        } else if (isMouseOver(mx, my, HELP_WHITE_X, HELP_Y, HELP_SIZE, HELP_SIZE)) {
            renderListTooltip(g, (int) mx, (int) my, "whitelist", ChatFormatting.GOLD);
        }
    }

    private void renderListTooltip(GuiGraphics g, int mx, int my, String key, ChatFormatting color) {
        List<Component> tooltip = new ArrayList<>();
        tooltip.add(Component.translatable("gui.trd.sortirovshik.mode." + key).withStyle(color));
        tooltip.add(Component.translatable("gui.trd.sortirovshik.mode." + key + ".desc")
                .withStyle(ChatFormatting.GRAY));
        g.renderTooltip(this.font, tooltip, java.util.Optional.empty(), mx, my);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (extractor) {
            Integer filterIndex = hoveredFilter(mx, my);
            if (filterIndex != null) {
                if (menu.getBlockEntity() == null) return true;
                ItemStack carried = menu.getCarried();
                if (!carried.isEmpty()) {
                    menu.getBlockEntity().setFilter(filterIndex, carried);
                } else {
                    menu.getBlockEntity().clearFilter(filterIndex);
                }
                PacketDistributor.sendToServer(new UpdateConveyorBufferFilterC2SPacket(
                        menu.getBlockEntity().getBlockPos(), filterIndex));
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    private Integer hoveredFilter(double mx, double my) {
        if (!extractor) return null;
        for (int i = 0; i < ConveyorBufferBlockEntity.LIST_SLOTS; i++) {
            if (isMouseOver(mx, my, WHITE_X + (i % 2) * 18, WHITE_Y + (i / 2) * 18, 16, 16)) {
                return ConveyorBufferBlockEntity.WHITE_LIST_START + i;
            }
            if (isMouseOver(mx, my, BLACK_X + (i % 2) * 18, BLACK_Y + (i / 2) * 18, 16, 16)) {
                return ConveyorBufferBlockEntity.BLACK_LIST_START + i;
            }
        }
        return null;
    }

    private boolean isMouseOver(double mx, double my, int x, int y, int w, int h) {
        return mx >= this.leftPos + x && mx <= this.leftPos + x + w
                && my >= this.topPos + y && my <= this.topPos + y + h;
    }
}
