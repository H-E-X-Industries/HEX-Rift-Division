package com.trd.menu.industrial;

import com.trd.block.entity.industrial.conveyors.ConveyorBufferBlockEntity;
import com.trd.menu.ModMenuTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.SlotItemHandler;

public class ConveyorBufferMenu extends AbstractContainerMenu {
    private final ConveyorBufferBlockEntity blockEntity;
    private final int bufferSlots;
    private final int bufferCols;
    private final int bufferX;
    private final int bufferY = 23;

    // Серверный конструктор
    public ConveyorBufferMenu(int id, Inventory playerInv, ConveyorBufferBlockEntity be) {
        super(ModMenuTypes.CONVEYOR_BUFFER_MENU.get(), id);
        this.blockEntity = be;
        boolean extractor = be != null && be.getMode() == ConveyorBufferBlockEntity.Mode.EXTRACTOR;
        this.bufferSlots = extractor ? ConveyorBufferBlockEntity.EXTRACTOR_SLOTS : ConveyorBufferBlockEntity.INSERTER_SLOTS;
        this.bufferCols = extractor ? 4 : 8;
        this.bufferX = extractor ? 11 : 17;
        initSlots(playerInv);
    }

    // Клиентский конструктор (читает BlockPos из буфера, который записал NetworkHooks.openScreen)
    public ConveyorBufferMenu(int id, Inventory playerInv, FriendlyByteBuf buf) {
        this(id, playerInv,
                playerInv.player.level().getBlockEntity(buf.readBlockPos()) instanceof ConveyorBufferBlockEntity be
                        ? be : null);
    }

    private void initSlots(Inventory playerInv) {
        var handler = blockEntity != null ? blockEntity.getInventory() : new ItemStackHandler(bufferSlots);

        // Буфер: вставщик 8×3 с (17,23), извлекатель 4×3 с (11,23)
        for (int i = 0; i < bufferSlots; i++) {
            int row = i / bufferCols;
            int col = i % bufferCols;
            addSlot(new SlotItemHandler(handler, i, bufferX + col * 18, bufferY + row * 18));
        }

        // Инвентарь игрока
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(playerInv, 9 + row * 9 + col, 8 + col * 18, 85 + row * 18));
            }
        }
        // Хотбар
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(playerInv, col, 8 + col * 18, 143));
        }
    }

    public ConveyorBufferBlockEntity getBlockEntity() {
        return blockEntity;
    }

    public ItemStack getFilter(int index) {
        return blockEntity != null ? blockEntity.getFilter(index) : ItemStack.EMPTY;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack itemstack = ItemStack.EMPTY;
        Slot slot = this.slots.get(index);
        if (slot != null && slot.hasItem()) {
            ItemStack itemstack1 = slot.getItem();
            itemstack = itemstack1.copy();
            if (index < bufferSlots) {
                if (!this.moveItemStackTo(itemstack1, bufferSlots, this.slots.size(), true)) return ItemStack.EMPTY;
            } else if (!this.moveItemStackTo(itemstack1, 0, bufferSlots, false)) {
                return ItemStack.EMPTY;
            }
            if (itemstack1.isEmpty()) slot.set(ItemStack.EMPTY);
            else slot.setChanged();
        }
        return itemstack;
    }

    @Override
    public boolean stillValid(Player player) {
        return blockEntity != null;
    }
}
