package com.trd.client.overlay.gui;

import com.trd.main.MainRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Универсальная панель выбора рецепта.
 *
 * Текстура: textures/gui/machine/recipe_selector_gui.png (256×256),
 * видимая часть панели — 122×135 в левом верхнем углу. Остальное — атлас
 * элементов: плашка из 5 слотов, маркер выделения, ползунок и нажатая кнопка
 * сброса.
 *
 * Панель самодостаточна: поиск, скролл, подсветка слотов, тултипы и ввод
 * обрабатываются здесь. Хост (экран машины) лишь передаёт список записей,
 * текущий выбранный id и обработчики выбора/сброса.
 *
 * Поддерживает оба сценария:
 *  - оверлей поверх основного GUI сложной машины (станок);
 *  - единственный GUI простой машины (реакционная камера химзавода).
 */
public final class RecipeSelectorPanel {

    public static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(
            MainRegistry.MOD_ID, "textures/gui/machine/recipe_selector_gui.png");

    public static final int PANEL_W = 122;
    public static final int PANEL_H = 135;

    // Поиск — такие же размеры/стиль, как у жидкостного идентификатора.
    private static final int SEARCH_X = 28;
    private static final int SEARCH_Y = 11;
    private static final int SEARCH_W = 64;
    private static final int SEARCH_H = 15;
    private static final int SEARCH_TEXT_DX = 3; // 1 + 2 по просьбе
    private static final int SEARCH_TEXT_DY = 2;
    private static final int SEARCH_MAX_WIDTH = 60;
    private static final int COLOR_INFO = 0xAEC6CF;

    // Рельса и ползунок скролла.
    private static final int TRACK_X = 103;
    private static final int TRACK_Y = 28;
    private static final int TRACK_W = 8;
    private static final int TRACK_H = 72;
    private static final int THUMB_U = 123;
    private static final int THUMB_V = 39;
    private static final int THUMB_W = 8;
    private static final int THUMB_H = 15;

    // Список плашек.
    private static final int LIST_X = 11;
    private static final int LIST_Y = 28;
    private static final int LIST_W = 90;
    private static final int LIST_H = 72;

    private static final int SLOT_SIZE = 18;
    private static final int SLOTS_PER_PLATE = 5;
    private static final int PLATE_W = 90;   // 5 * 18
    private static final int PLATE_H = 18;
    private static final int VISIBLE_PLATES = LIST_H / PLATE_H; // 4

    private static final int PLATE_U = 123;
    private static final int PLATE_V = 1;
    private static final int MARKER_U = 123;
    private static final int MARKER_V = 20;
    private static final int MARKER_SIZE = 18;

    // Указательный слот и кнопка сброса.
    private static final int POINTER_X = 15;
    private static final int POINTER_Y = 105;
    private static final int POINTER_SIZE = 16;
    private static final int RESET_X = 35;
    private static final int RESET_Y = 105;
    private static final int RESET_W = 16;
    private static final int RESET_H = 16;
    private static final int RESET_PRESSED_U = 123;
    private static final int RESET_PRESSED_V = 55;

    private final Font font;
    private final EditBox searchBox;
    private final Supplier<@Nullable ResourceLocation> selectedId;
    private final Consumer<ResourceLocation> onSelect;
    private final Runnable onClear;

    private final List<RecipeSelectorEntry> allEntries = new ArrayList<>();
    private final List<RecipeSelectorEntry> displayList = new ArrayList<>();

    private int panelX;
    private int panelY;
    private float scrollAmount = 0f;
    private boolean draggingScrollBar = false;
    private int resetPressTimer = 0;
    private int cursorTimer = 0;
    private int tickCount = 0;

    public RecipeSelectorPanel(Font font,
                               Supplier<@Nullable ResourceLocation> selectedId,
                               Consumer<ResourceLocation> onSelect,
                               Runnable onClear) {
        this.font = font;
        this.selectedId = selectedId;
        this.onSelect = onSelect;
        this.onClear = onClear;

        this.searchBox = new EditBox(font, 0, 0, SEARCH_W, SEARCH_H, Component.empty());
        this.searchBox.setBordered(false);
        this.searchBox.setMaxLength(16);
        this.searchBox.setTextColor(0x00FFFFFF);
        this.searchBox.setFocused(true);
        this.searchBox.setResponder(text -> {
            scrollAmount = 0f;
            updateList();
        });
    }

    /** Задаёт положение панели на экране. */
    public void setOrigin(int x, int y) {
        this.panelX = x;
        this.panelY = y;
        this.searchBox.setX(x + SEARCH_X);
        this.searchBox.setY(y + SEARCH_Y);
    }

    public void setEntries(List<RecipeSelectorEntry> entries) {
        allEntries.clear();
        allEntries.addAll(entries);
        updateList();
    }

    public boolean isInside(double mouseX, double mouseY) {
        return mouseX >= panelX && mouseX <= panelX + PANEL_W
                && mouseY >= panelY && mouseY <= panelY + PANEL_H;
    }

    private void updateList() {
        displayList.clear();
        String search = searchBox.getValue().toLowerCase().trim();

        for (RecipeSelectorEntry entry : allEntries) {
            String id = entry.id().toString().toLowerCase();
            String localized = Component.translatable("recipe.trd." + entry.id().getPath())
                    .getString().toLowerCase();
            if (search.isEmpty() || id.contains(search) || localized.contains(search)) {
                displayList.add(entry);
            }
        }
    }

    // ─── Рендер ───

    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        tick();

        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 400); // поверх слотов инвентаря

        graphics.blit(TEXTURE, panelX, panelY, 0, 0, PANEL_W, PANEL_H);

        if (resetPressTimer > 0) {
            graphics.blit(TEXTURE, panelX + RESET_X, panelY + RESET_Y,
                    RESET_PRESSED_U, RESET_PRESSED_V, RESET_W, RESET_H);
        }

        List<Component> tooltip = renderPlates(graphics, mouseX, mouseY);
        renderScrollBar(graphics);
        renderSearchText(graphics);

        // Тултип указательного слота имеет приоритет над тултипом плашки.
        List<Component> pointerTooltip = renderPointerSlot(graphics, mouseX, mouseY);
        if (pointerTooltip != null) tooltip = pointerTooltip;

        graphics.pose().popPose();

        if (tooltip != null && !tooltip.isEmpty()) {
            // renderComponentTooltip сам добавляет z=400; ещё +400 гарантирует,
            // что тултип будет поверх иконок, отрисованных в слотах.
            graphics.pose().pushPose();
            graphics.pose().translate(0, 0, 400);
            graphics.renderComponentTooltip(font, tooltip, mouseX, mouseY);
            graphics.pose().popPose();
        }
    }

    /**
     * Рисует плашки (по 5 слотов в ряд) и возвращает тултип наведённого слота.
     */
    @Nullable
    private List<Component> renderPlates(GuiGraphics graphics, int mouseX, int mouseY) {
        int listX = panelX + LIST_X;
        int listY = panelY + LIST_Y;

        int totalPlates = (displayList.size() + SLOTS_PER_PLATE - 1) / SLOTS_PER_PLATE;
        int firstPlate = firstVisiblePlate(totalPlates);
        ResourceLocation selected = selectedId.get();

        @Nullable RecipeSelectorEntry hovered = null;

        graphics.enableScissor(listX, listY, listX + LIST_W, listY + LIST_H);

        for (int row = 0; row < VISIBLE_PLATES; row++) {
            int plateIndex = firstPlate + row;
            if (plateIndex >= totalPlates) break; // пустые плашки не рисуем
            int plateY = listY + row * PLATE_H;

            graphics.blit(TEXTURE, listX, plateY, PLATE_U, PLATE_V, PLATE_W, PLATE_H);

            for (int col = 0; col < SLOTS_PER_PLATE; col++) {
                int index = plateIndex * SLOTS_PER_PLATE + col;
                if (index >= displayList.size()) break;

                RecipeSelectorEntry entry = displayList.get(index);
                int slotX = listX + col * SLOT_SIZE;
                int slotY = plateY;

                boolean hoveredHere = mouseX >= slotX && mouseX < slotX + SLOT_SIZE
                        && mouseY >= slotY && mouseY < slotY + PLATE_H;

                if (hoveredHere) {
                    hovered = entry;
                }

                renderIcon(graphics, entry, slotX + 2, slotY + 2);

                // Подсветка как у ванильного слота инвентаря. renderItem поднимает
                // иконку на z=150, поэтому z=200 и RenderType.guiOverlay() нужны,
                // чтобы заливка накрывала и фон, и саму иконку.
                if (hoveredHere) {
                    AbstractContainerScreen.renderSlotHighlight(
                            graphics, slotX + 1, slotY + 1, 200, 0x80FFFFFF);
                }

                // Маркер выбранного рецепта покрывает весь слот.
                if (selected != null && selected.equals(entry.id())) {
                    graphics.blit(TEXTURE, slotX, slotY,
                            MARKER_U, MARKER_V, MARKER_SIZE, MARKER_SIZE);
                }
            }
        }

        graphics.disableScissor();
        return hovered != null ? hovered.tooltip() : null;
    }

    /**
     * Дублирует иконку выбранного рецепта в нижнем указательном слоте.
     * При наведении показывает либо полный тултип рецепта, либо «Нет рецепта».
     */
    @Nullable
    private List<Component> renderPointerSlot(GuiGraphics graphics, int mouseX, int mouseY) {
        ResourceLocation selected = selectedId.get();

        RecipeSelectorEntry match = null;
        if (selected != null) {
            for (RecipeSelectorEntry entry : displayList) {
                if (selected.equals(entry.id())) {
                    match = entry;
                    break;
                }
            }
            if (match == null) {
                for (RecipeSelectorEntry entry : allEntries) {
                    if (selected.equals(entry.id())) {
                        match = entry;
                        break;
                    }
                }
            }
        }

        if (match != null) {
            // Иконка 13×13 центрируется внутри 16×16 слота.
            int iconOffset = (POINTER_SIZE - 13) / 2;
            renderIcon(graphics, match,
                    panelX + POINTER_X + iconOffset,
                    panelY + POINTER_Y + iconOffset);
        }

        boolean hovered = inRect(mouseX, mouseY,
                panelX + POINTER_X, panelY + POINTER_Y, POINTER_SIZE, POINTER_SIZE);
        if (!hovered) return null;

        if (match != null) return match.tooltip();

        List<Component> tooltip = new ArrayList<>();
        tooltip.add(Component.translatable("gui.trd.recipe_selector.no_recipe")
                .withStyle(style -> style.withColor(0xAEC6CF)));
        return tooltip;
    }

    private void renderIcon(GuiGraphics graphics, RecipeSelectorEntry entry, int x, int y) {
        ItemStack icon = entry.icon();
        if (icon == null || icon.isEmpty()) return;

        graphics.pose().pushPose();
        graphics.pose().translate(x, y, 0);
        graphics.pose().scale(13f / 16f, 13f / 16f, 1f);
        graphics.renderItem(icon, 0, 0);
        graphics.pose().popPose();
    }

    private void renderScrollBar(GuiGraphics graphics) {
        int trackX = panelX + TRACK_X;
        int trackY = panelY + TRACK_Y + (int) (scrollAmount * (TRACK_H - THUMB_H));
        graphics.blit(TEXTURE, trackX, trackY, THUMB_U, THUMB_V, THUMB_W, THUMB_H);
    }

    private void renderSearchText(GuiGraphics graphics) {
        String content = searchBox.getValue();
        String cursor = (searchBox.isFocused() && (cursorTimer / 10 % 2 == 0)) ? "_" : "";
        String full = content + cursor;
        if (font.width(full) > SEARCH_MAX_WIDTH) {
            full = font.plainSubstrByWidth(full, SEARCH_MAX_WIDTH, true);
        }
        graphics.drawString(font, full,
                panelX + SEARCH_X + SEARCH_TEXT_DX,
                panelY + SEARCH_Y + SEARCH_TEXT_DY, COLOR_INFO, true);
    }

    // ─── Ввод ───

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) return false;

        // Кнопка сброса.
        if (inRect(mouseX, mouseY, panelX + RESET_X, panelY + RESET_Y, RESET_W, RESET_H)) {
            resetPressTimer = 10;
            playClick();
            onClear.run();
            return true;
        }

        // Ползунок и рельса.
        int trackX = panelX + TRACK_X;
        int trackY = panelY + TRACK_Y;
        int thumbY = trackY + (int) (scrollAmount * (TRACK_H - THUMB_H));
        if (mouseX >= trackX && mouseX <= trackX + TRACK_W) {
            if (mouseY >= thumbY && mouseY <= thumbY + THUMB_H) {
                draggingScrollBar = true;
                return true;
            }
            if (mouseY >= trackY && mouseY <= trackY + TRACK_H) {
                scrollAmount = clampRatio((mouseY - trackY) / (double) (TRACK_H - THUMB_H));
                return true;
            }
        }

        // Слоты плашек.
        int listX = panelX + LIST_X;
        int listY = panelY + LIST_Y;
        if (mouseX >= listX && mouseX < listX + LIST_W
                && mouseY >= listY && mouseY < listY + LIST_H) {
            int col = (int) ((mouseX - listX) / SLOT_SIZE);
            int row = (int) ((mouseY - listY) / PLATE_H);
            int index = (firstVisiblePlate(totalPlates()) + row) * SLOTS_PER_PLATE + col;
            if (index >= 0 && index < displayList.size()) {
                playClick();
                onSelect.accept(displayList.get(index).id());
                return true;
            }
        }

        // Поиск.
        if (inRect(mouseX, mouseY, panelX + SEARCH_X, panelY + SEARCH_Y, SEARCH_W, SEARCH_H)) {
            searchBox.setFocused(true);
            return true;
        }

        return false;
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int maxPlate = maxScrollPlates(totalPlates());
        if (maxPlate <= 0) return false;
        scrollAmount = clampRatio(scrollAmount - delta / maxPlate);
        return true;
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button, double dx, double dy) {
        if (draggingScrollBar && button == 0) {
            int trackY = panelY + TRACK_Y;
            scrollAmount = clampRatio((mouseY - trackY) / (double) (TRACK_H - THUMB_H));
            return true;
        }
        return false;
    }

    public void mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) draggingScrollBar = false;
    }

    public boolean charTyped(char c, int modifiers) {
        return searchBox.charTyped(c, modifiers);
    }

    /** ESC не потребляется — оверлей закроет его сам, а одиночный экран — vanilla. */
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return searchBox.keyPressed(keyCode, scanCode, modifiers);
    }

    // ─── Утилиты ───

    private void tick() {
        tickCount++;
        if (tickCount % 3 == 0) {
            if (resetPressTimer > 0) resetPressTimer--;
            cursorTimer++;
        }
    }

    private int totalPlates() {
        return (displayList.size() + SLOTS_PER_PLATE - 1) / SLOTS_PER_PLATE;
    }

    private static int maxScrollPlates(int totalPlates) {
        return Math.max(0, totalPlates - VISIBLE_PLATES);
    }

    private int firstVisiblePlate(int totalPlates) {
        return Math.round(scrollAmount * maxScrollPlates(totalPlates));
    }

    private static float clampRatio(double value) {
        return (float) Math.max(0.0, Math.min(1.0, value));
    }

    private static boolean inRect(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    private static void playClick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getSoundManager() != null) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
        }
    }
}
