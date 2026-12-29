package com.trd.menu.industrial;

import com.trd.api.capabilities.ModCapabilities;
import com.trd.api.industiral.energy.ILongEnergyMenu;
import com.trd.item.industrial.energy.EnergyCellItem;
import com.trd.item.industrial.energy.ModBatteryItem;
import com.trd.item.industrial.fluids.FluidIdentifierItem;
import com.trd.item.industrial.fluids.InfiniteFluidBarrelItem;
import com.trd.menu.ModMenuTypes;
import com.trd.multiblock.industrial.compressor.CompressorBlock;
import com.trd.multiblock.industrial.compressor.CompressorBlockEntity;
import com.trd.network.packet.industrial.energy.PacketSyncEnergy;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidUtil;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.SlotItemHandler;
import net.neoforged.neoforge.network.PacketDistributor;

public class CompressorMenu extends AbstractContainerMenu implements ILongEnergyMenu {

    public static final int MACHINE_SLOTS = CompressorBlockEntity.TOTAL_SLOTS; // 6
    private static final int INV_START = MACHINE_SLOTS;                      // 6
    private static final int INV_END = INV_START + 36;                       // 42

    // Сетка инвентаря игрока начинается с x=33, y=117
    private static final int PLAYER_INV_X = 33;
    private static final int PLAYER_INV_Y = 117;
    private static final int PLAYER_HOTBAR_Y = PLAYER_INV_Y + 3 * 18 + 4;    // 175

    public final CompressorBlockEntity blockEntity;
    private final Level level;
    private final Player player;
    private final ContainerData data;

    private long clientEnergy;
    private long clientMaxEnergy = CompressorBlockEntity.MAX_ENERGY;
    private long clientDelta;

    private long lastSyncedEnergy = -1L;
    private long lastSyncedMaxEnergy = -1L;
    private long lastSyncedDelta = Long.MIN_VALUE;

    public CompressorMenu(int containerId, Inventory inv, BlockEntity entity, ContainerData data) {
        super(ModMenuTypes.COMPRESSOR_MENU.get(), containerId);
        checkContainerDataCount(data, CompressorBlockEntity.DATA_COUNT);

        if (!(entity instanceof CompressorBlockEntity compressor)) {
            throw new IllegalArgumentException("Wrong BlockEntity type for CompressorMenu!");
        }

        this.blockEntity = compressor;
        this.level = inv.player.level();
        this.player = inv.player;
        this.data = data;

        this.clientEnergy = compressor.getEnergyStored();
        this.clientMaxEnergy = compressor.getMaxEnergyStored();
        this.clientDelta = compressor.getEnergyDelta();

        IItemHandler handler = compressor.getInventory();
        // Слот 1-го резервуара для полных жидкостных контейнеров: x34 y7
        this.addSlot(new SlotItemHandler(handler, CompressorBlockEntity.SLOT_TANK1_IN, 34, 7));
        // Слот 1-го резервуара для пустых контейнеров: x34 y87
        this.addSlot(new SlotItemHandler(handler, CompressorBlockEntity.SLOT_TANK1_OUT, 34, 87));
        // Слот идентификатора: x55 y87
        this.addSlot(new SlotItemHandler(handler, CompressorBlockEntity.SLOT_IDENTIFIER, 55, 87));
        // Слот 2-го резервуара для пустых контейнеров: x152 y7
        this.addSlot(new SlotItemHandler(handler, CompressorBlockEntity.SLOT_TANK2_IN, 152, 7));
        // Слот 2-го резервуара для полных контейнеров: x152 y87
        this.addSlot(new SlotItemHandler(handler, CompressorBlockEntity.SLOT_TANK2_OUT, 152, 87));
        // Слот аккумулятора: x228 y83
        this.addSlot(new SlotItemHandler(handler, CompressorBlockEntity.SLOT_BATTERY, 228, 83));

        addPlayerInventory(inv);
        addPlayerHotbar(inv);
        addDataSlots(data);
    }

    public CompressorMenu(int containerId, Inventory inv, FriendlyByteBuf extraData) {
        this(containerId, inv,
                inv.player.level().getBlockEntity(extraData.readBlockPos()),
                new SimpleContainerData(CompressorBlockEntity.DATA_COUNT));
    }

    // ===================== ILongEnergyMenu =====================

    @Override
    public void setEnergy(long energy, long maxEnergy, long delta) {
        this.clientEnergy = energy;
        this.clientMaxEnergy = maxEnergy;
        this.clientDelta = delta;
    }

    @Override
    public long getEnergyStatic() {
        return blockEntity.getEnergyStored();
    }

    @Override
    public long getMaxEnergyStatic() {
        return blockEntity.getMaxEnergyStored();
    }

    @Override
    public long getEnergyDeltaStatic() {
        return blockEntity.getEnergyDelta();
    }

    public long getEnergy() {
        return (!level.isClientSide && blockEntity != null) ? blockEntity.getEnergyStored() : clientEnergy;
    }

    public long getMaxEnergy() {
        return (!level.isClientSide && blockEntity != null) ? blockEntity.getMaxEnergyStored() : clientMaxEnergy;
    }

    public long getEnergyDelta() {
        return (!level.isClientSide && blockEntity != null) ? blockEntity.getEnergyDelta() : clientDelta;
    }

    // ===================== FLUID & STATE GETTERS =====================

    public FluidStack getInputFluid() {
        return blockEntity.getInputTank().getFluid();
    }

    public FluidStack getOutputFluid() {
        return blockEntity.getOutputTank().getFluid();
    }

    public int getTankCapacity() {
        return CompressorBlockEntity.TANK_CAPACITY;
    }

    public int getProgress() {
        return data.get(0);
    }

    public int getMaxProgress() {
        return data.get(1);
    }

    public int getPressureStep() {
        return data.get(2);
    }

    public int getActiveTargetBar() {
        return data.get(3);
    }

    public boolean isCompressing() {
        return (data.get(4) & CompressorBlockEntity.FLAG_COMPRESSING) != 0;
    }

    public boolean isManualMode() {
        return (data.get(4) & CompressorBlockEntity.FLAG_MANUAL_MODE) != 0;
    }

    public boolean isActivelyWorking() {
        return (data.get(4) & CompressorBlockEntity.FLAG_ACTIVELY_WORKING) != 0;
    }

    // ===================== SYNC =====================

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();

        if (!this.level.isClientSide && this.player instanceof ServerPlayer serverPlayer && blockEntity != null) {
            long curEnergy = blockEntity.getEnergyStored();
            long curMax = blockEntity.getMaxEnergyStored();
            long curDelta = blockEntity.getEnergyDelta();

            if (curEnergy != lastSyncedEnergy || curMax != lastSyncedMaxEnergy || curDelta != lastSyncedDelta) {
                PacketDistributor.sendToPlayer(
                        serverPlayer,
                        new PacketSyncEnergy(this.containerId, curEnergy, curMax, curDelta, 0L, 0L, 0)
                );
                lastSyncedEnergy = curEnergy;
                lastSyncedMaxEnergy = curMax;
                lastSyncedDelta = curDelta;
            }
        }
    }

    // ===================== SLOTS & QUICK MOVE =====================

    private void addPlayerInventory(Inventory playerInventory) {
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(playerInventory, col + row * 9 + 9,
                        PLAYER_INV_X + col * 18, PLAYER_INV_Y + row * 18));
            }
        }
    }

    private void addPlayerHotbar(Inventory playerInventory) {
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(playerInventory, col,
                    PLAYER_INV_X + col * 18, PLAYER_HOTBAR_Y));
        }
    }

    @Override
    public boolean stillValid(Player player) {
        if (blockEntity.getLevel() == null) return false;
        BlockPos pos = blockEntity.getBlockPos();
        // Мультиблок 6x2x4: запас радиуса 12 блоков, чтобы GUI не закрывалось с дальнего края электромотора
        return blockEntity.getLevel().getBlockState(pos).getBlock() instanceof CompressorBlock
                && player.distanceToSqr(pos.getCenter()) <= 144.0;
    }

    @Override
    public ItemStack quickMoveStack(Player playerIn, int index) {
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) return ItemStack.EMPTY;

        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();

        if (index < MACHINE_SLOTS) {
            if (!this.moveItemStackTo(stack, INV_START, INV_END, true)) {
                return ItemStack.EMPTY;
            }
        } else {
            boolean moved = false;
            if (stack.getItem() instanceof FluidIdentifierItem) {
                moved = this.moveItemStackTo(stack, CompressorBlockEntity.SLOT_IDENTIFIER,
                        CompressorBlockEntity.SLOT_IDENTIFIER + 1, false);
            } else if (stack.getCapability(ModCapabilities.ENERGY_PROVIDER_ITEM) != null
                    || stack.getCapability(Capabilities.EnergyStorage.ITEM) != null
                    || stack.getItem() instanceof ModBatteryItem
                    || stack.getItem() instanceof EnergyCellItem) {
                moved = this.moveItemStackTo(stack, CompressorBlockEntity.SLOT_BATTERY,
                        CompressorBlockEntity.SLOT_BATTERY + 1, false);
            } else if (stack.getItem() instanceof InfiniteFluidBarrelItem) {
                moved = this.moveItemStackTo(stack, CompressorBlockEntity.SLOT_TANK1_IN,
                        CompressorBlockEntity.SLOT_TANK1_IN + 1, false);
            } else if (FluidUtil.getFluidHandler(stack).isPresent()) {
                FluidStack contained = FluidUtil.getFluidContained(stack).orElse(FluidStack.EMPTY);
                if (!contained.isEmpty()) {
                    moved = this.moveItemStackTo(stack, CompressorBlockEntity.SLOT_TANK1_IN,
                            CompressorBlockEntity.SLOT_TANK1_IN + 1, false);
                } else {
                    moved = this.moveItemStackTo(stack, CompressorBlockEntity.SLOT_TANK2_IN,
                            CompressorBlockEntity.SLOT_TANK2_IN + 1, false);
                }
            }
            if (!moved) {
                return ItemStack.EMPTY;
            }
        }

        if (stack.isEmpty()) {
            slot.set(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        slot.onTake(playerIn, stack);
        return copy;
    }
}
