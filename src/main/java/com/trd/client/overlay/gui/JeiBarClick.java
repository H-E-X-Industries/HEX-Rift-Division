package com.trd.client.overlay.gui;

import com.trd.api.capabilities.compat.jei.trdJeiPlugin;
import com.trd.main.MainRegistry;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * Клик по прогрессбару GUI машины: открывает вкладки JEI с рецептами машины.
 * Флаг available выставляет JEI-плагин — если JEI не загружен, класс плагина не трогаем.
 */
public final class JeiBarClick {
    private static boolean available = false;

    private JeiBarClick() {}

    public static void setAvailable(boolean value) { available = value; }

    /**
     * @param bx/by/bw/bh — прямоугольник прогрессбара в координатах GUI (без leftPos/topPos)
     * @param categoryPaths — пути UID категорий JEI в неймспейсе мода
     * @return true, если клик попал по полосе и вкладка открыта
     */
    public static boolean handle(double mouseX, double mouseY, int button,
                                 int left, int top, int bx, int by, int bw, int bh,
                                 String... categoryPaths) {
        if (!available || (button != 0 && button != 1)) return false;

        double rx = mouseX - left;
        double ry = mouseY - top;
        if (rx < bx || rx > bx + bw || ry < by || ry > by + bh) return false;

        List<ResourceLocation> uids = new ArrayList<>();
        for (String path : categoryPaths) {
            uids.add(ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, path));
        }
        return trdJeiPlugin.showCategories(uids.toArray(new ResourceLocation[0]));
    }
}
