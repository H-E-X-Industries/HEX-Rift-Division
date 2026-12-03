package com.trd.block.basic.industrial.lighting;

import com.trd.api.components.LampComponent;
import com.trd.api.capabilities.ModDataComponents;
import com.trd.item.ModItems;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * Tube types supported by the 2-block T8 Linear Tube Light Fixtures.
 */
public enum LinearTubeType {
    NONE(0, 0L, 0.0f),
    FLUORESCENT(1, 3L, 0.002f),
    LED(2, 1L, 0.0f);

    private final int id;
    private final long consumptionPerTick;
    private final float wearPerRandomTick;

    LinearTubeType(int id, long consumptionPerTick, float wearPerRandomTick) {
        this.id = id;
        this.consumptionPerTick = consumptionPerTick;
        this.wearPerRandomTick = wearPerRandomTick;
    }

    public int getId() {
        return id;
    }

    public long getConsumptionPerTick() {
        return consumptionPerTick;
    }

    public float getWearPerRandomTick() {
        return wearPerRandomTick;
    }

    public boolean isEmpty() {
        return this == NONE;
    }

    @Nullable
    public Item getItem() {
        return switch (this) {
            case FLUORESCENT -> ModItems.FLUORESCENT_TUBE.get();
            case LED -> ModItems.LED_TUBE.get();
            case NONE -> null;
        };
    }

    public ItemStack createStack() {
        Item item = getItem();
        return item != null ? new ItemStack(item) : ItemStack.EMPTY;
    }

    /**
     * Creates a tube ItemStack preserving runtime durability and broken state via {@link LampComponent}.
     * Untouched full-durability tubes omit the component so they stack cleanly with newly crafted tubes.
     */
    public ItemStack createStack(float durability, boolean broken) {
        Item item = getItem();
        if (item == null) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = new ItemStack(item);
        float clamped = Math.max(0.0f, Math.min(1.0f, durability));
        boolean isBroken = broken || clamped <= 0.0f;
        if (isBroken || clamped < 0.9999f) {
            stack.set(ModDataComponents.LAMP_DATA.get(), new LampComponent(isBroken ? 0.0f : clamped, isBroken));
        }
        return stack;
    }

    public static LinearTubeType fromId(int id) {
        for (LinearTubeType type : values()) {
            if (type.id == id) {
                return type;
            }
        }
        return NONE;
    }
}
