package com.trd.client.overlay.gui;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Одна запись универсального селектора рецептов.
 *
 * Машина adapter'ом превращает свой рецепт в эту запись: панель не знает
 * ничего о конкретных типах рецептов и работает только с ids, иконками
 * и тултипами. Иконкой может быть предмет, блок или «капля жидкости» —
 * всё это обычный {@link ItemStack}.
 */
public interface RecipeSelectorEntry {

    /** Id рецепта — используется для выделения и для отправки пакета выбора. */
    ResourceLocation id();

    /** Иконка, которая рисуется в слоте плашки и в указательном слоте. */
    ItemStack icon();

    /** Полная информация о рецепте, показываемая при наведении. */
    List<Component> tooltip();
}
