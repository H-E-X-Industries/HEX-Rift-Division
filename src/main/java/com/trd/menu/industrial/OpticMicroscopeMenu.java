package com.trd.menu.industrial;

import com.trd.block.basic.industrial.OpticMicroscopeBlock;
import com.trd.block.entity.industrial.OpticMicroscopeBlockEntity;
import com.trd.item.ModItems;
import com.trd.item.industrial.fluids.FluidIdentifierItem;
import com.trd.menu.ModMenuTypes;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.items.SlotItemHandler;

public class OpticMicroscopeMenu extends AbstractContainerMenu {

    public static final int MACHINE_SLOTS = 4;

    public final OpticMicroscopeBlockEntity blockEntity;
    private final ContainerData data;
    private final Level level;

    public OpticMicroscopeMenu(int containerId, Inventory inv, OpticMicroscopeBlockEntity be, ContainerData data) {
        super(ModMenuTypes.OPTIC_MICROSCOPE_MENU.get(), containerId);
        checkContainerDataCount(data, 4);

        this.blockEntity = be;
        this.data = data;
        this.level = inv.player.level();
        addDataSlots(data);

        // 0 — кусок: вход и выход одновременно (80, 14)
        this.addSlot(new SlotItemHandler(be.getItemHandler(), OpticMicroscopeBlockEntity.ITEM_SLOT, 80, 14));
        // 1 — вход пипетки (48, 7)
        this.addSlot(new SlotItemHandler(be.getItemHandler(), OpticMicroscopeBlockEntity.PIPETTE_IN_SLOT, 48, 7) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.is(ModItems.PIPETTE.get());
            }
        });
        // 2 — пустая пипетка (48, 26)
        this.addSlot(new SlotItemHandler(be.getItemHandler(), OpticMicroscopeBlockEntity.PIPETTE_OUT_SLOT, 48, 26) {
            @Override
            public boolean mayPlace(ItemStack stack) { return false; }
        });
        // 3 — жидкостный идентификатор (112, 41)
        this.addSlot(new SlotItemHandler(be.getItemHandler(), OpticMicroscopeBlockEntity.IDENTIFIER_SLOT, 112, 41) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.getItem() instanceof FluidIdentifierItem;
            }
        });

        // Инвентарь игрока
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(inv, col + row * 9 + 9, 8 + col * 18, 76 + row * 18));
            }
        }
        // Хотбар
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(inv, col, 8 + col * 18, 134));
        }
    }

    public OpticMicroscopeMenu(int containerId, Inventory inv, FriendlyByteBuf buf) {
        this(containerId, inv,
                (OpticMicroscopeBlockEntity) inv.player.level().getBlockEntity(buf.readBlockPos()),
                new SimpleContainerData(4));
    }

    /** Фактический тип и количество жидкости в буфере (тип приходит в update-теге BE). */
    public FluidStack getFluid() {
        if (blockEntity != null) {
            FluidStack fluid = blockEntity.fluidTank.getFluid();
            if (!fluid.isEmpty()) return fluid;
        }
        return FluidStack.EMPTY;
    }

    /** Жидкость, выбранная идентификатором (для подсказки при пустом буфере). */
    public Fluid getTargetFluid() {
        return blockEntity != null ? blockEntity.getTargetFluid() : Fluids.EMPTY;
    }

    public int getCapacity() {
        return data.get(3);
    }

    public int getFluidAmount() {
        return data.get(2);
    }

    public int getProgress() {
        return data.get(0);
    }

    public int getMaxProgress() {
        return data.get(1);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;

        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();

        if (index < MACHINE_SLOTS) {
            // Из машины в инвентарь игрока
            if (!moveItemStackTo(stack, MACHINE_SLOTS, MACHINE_SLOTS + 36, true)) return ItemStack.EMPTY;
        } else {
            // Из инвентаря в машину
            if (stack.is(ModItems.PIPETTE.get())) {
                if (!moveItemStackTo(stack, OpticMicroscopeBlockEntity.PIPETTE_IN_SLOT,
                        OpticMicroscopeBlockEntity.PIPETTE_IN_SLOT + 1, false)) return ItemStack.EMPTY;
            } else if (stack.is(ModItems.FLUID_IDENTIFIER.get())) {
                if (!moveItemStackTo(stack, OpticMicroscopeBlockEntity.IDENTIFIER_SLOT,
                        OpticMicroscopeBlockEntity.IDENTIFIER_SLOT + 1, false)) return ItemStack.EMPTY;
            } else if (stack.is(ModItems.CONGLOMERATE_CHUNK.get()) || stack.is(ModItems.OIL_ROCK_CHUNK.get())) {
                if (!moveItemStackTo(stack, OpticMicroscopeBlockEntity.ITEM_SLOT,
                        OpticMicroscopeBlockEntity.ITEM_SLOT + 1, false)) return ItemStack.EMPTY;
            } else {
                return ItemStack.EMPTY;
            }
        }

        if (stack.isEmpty()) slot.set(ItemStack.EMPTY);
        else slot.setChanged();

        return copy;
    }

    @Override
    public boolean stillValid(Player player) {
        return ContainerLevelAccess.create(level, blockEntity.getBlockPos()).evaluate((lvl, pos) ->
                lvl.getBlockState(pos).getBlock() instanceof OpticMicroscopeBlock
                        && player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= 64.0, true);
    }
}
