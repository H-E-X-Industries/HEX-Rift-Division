package com.trd.menu.industrial;

import com.trd.block.basic.ModBlocks;
import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import com.trd.menu.ModMenuTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.SlotItemHandler;
import org.jetbrains.annotations.NotNull;

/**
 * Container menu for Portable Radio.
 * Exact slot coordinates matched pixel-for-pixel to textures/gui/radio_gui_tech.png (256x256):
 * - Slot 0 (Battery): (154, 90) inside 18x18 slot at (153, 89)
 * - Player Main (9x3): (8 + col*18, 128 + row*18) inside 18x18 slots starting at (7, 127)
 * - Player Hotbar (9x1): (8 + col*18, 186) inside 18x18 slots starting at (7, 185)
 */
public class PortableRadioMenu extends AbstractContainerMenu {

    public static final int BATTERY_SLOT_X = 154;
    public static final int BATTERY_SLOT_Y = 90;
    public static final int PLAYER_INV_X = 8;
    public static final int PLAYER_INV_Y = 128;
    public static final int HOTBAR_Y = 186;

    private final PortableRadioBlockEntity blockEntity;
    private final BlockPos blockPos;
    private final ContainerData data;

    public PortableRadioMenu(int containerId, Inventory playerInv, FriendlyByteBuf extraData) {
        this(containerId, playerInv, resolveBlockEntity(playerInv, extraData), new SimpleContainerData(5));
    }

    public PortableRadioMenu(int containerId, Inventory playerInv, PortableRadioBlockEntity blockEntity, ContainerData data) {
        super(ModMenuTypes.PORTABLE_RADIO_MENU.get(), containerId);
        this.blockEntity = blockEntity;
        this.blockPos = blockEntity.getBlockPos();
        this.data = data;

        // Slot 0: Battery slot
        this.addSlot(new SlotItemHandler(blockEntity.getBatteryHandler(), 0, BATTERY_SLOT_X, BATTERY_SLOT_Y) {
            @Override
            public boolean mayPlace(@NotNull ItemStack stack) {
                return PortableRadioBlockEntity.isValidBatteryItem(stack);
            }

            @Override
            public int getMaxStackSize() {
                return 1;
            }
        });

        // Player inventory (9x3)
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(playerInv, col + row * 9 + 9, PLAYER_INV_X + col * 18, PLAYER_INV_Y + row * 18));
            }
        }

        // Player hotbar (9x1)
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(playerInv, col, PLAYER_INV_X + col * 18, HOTBAR_Y));
        }

        this.addDataSlots(data);
    }

    private static PortableRadioBlockEntity resolveBlockEntity(Inventory inv, FriendlyByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        BlockEntity be = inv.player.level().getBlockEntity(pos);
        if (be instanceof PortableRadioBlockEntity radio) {
            return radio;
        }
        throw new IllegalStateException("Expected PortableRadioBlockEntity at " + pos);
    }

    public PortableRadioBlockEntity getBlockEntity() { return blockEntity; }
    public BlockPos getBlockPos() { return blockPos; }

    public int getEnergyStored() { return data.get(0); }
    public int getMaxEnergy() { return Math.max(1, data.get(1)); }
    public boolean isPlaying() { return data.get(2) != 0; }
    public boolean isMuted() { return data.get(3) != 0; }
    public float getVolume() { return data.get(4) / 1000.0f; }

    @Override
    public @NotNull ItemStack quickMoveStack(@NotNull Player player, int index) {
        Slot slot = this.slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;

        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();

        if (index == 0) {
            // Move battery from radio slot -> player inventory
            if (!this.moveItemStackTo(stack, 1, 37, true)) {
                return ItemStack.EMPTY;
            }
        } else {
            // Try moving valid battery from player inventory -> slot 0
            if (PortableRadioBlockEntity.isValidBatteryItem(stack)) {
                if (!this.moveItemStackTo(stack, 0, 1, false)) {
                    return ItemStack.EMPTY;
                }
            } else if (index < 28) {
                if (!this.moveItemStackTo(stack, 28, 37, false)) {
                    return ItemStack.EMPTY;
                }
            } else {
                if (!this.moveItemStackTo(stack, 1, 28, false)) {
                    return ItemStack.EMPTY;
                }
            }
        }

        if (stack.isEmpty()) {
            slot.set(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        return copy;
    }

    @Override
    public boolean stillValid(@NotNull Player player) {
        return stillValid(ContainerLevelAccess.create(blockEntity.getLevel(), blockPos), player, ModBlocks.PORTABLE_RADIO.get());
    }
}
