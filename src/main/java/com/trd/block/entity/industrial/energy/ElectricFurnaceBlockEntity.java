package com.trd.block.entity.industrial.energy;

import com.trd.api.nature.climate.system.IHeatSource;
import com.trd.api.industiral.energy.IEnergyConnector;
import com.trd.api.industiral.energy.IEnergyReceiver;
import com.trd.block.basic.industrial.ElectricFurnaceBlock;
import com.trd.block.entity.ModBlockEntities;
import com.trd.item.industrial.energy.EnergyCellItem;
import com.trd.item.industrial.energy.ModBatteryItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.items.ItemStackHandler;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

public class ElectricFurnaceBlockEntity extends BlockEntity implements IEnergyReceiver, IEnergyConnector, IHeatSource {

    public static final long MAX_ENERGY = 10_000L;
    public static final long RECEIVE_SPEED = 1_000L;
    public static final int ENERGY_PER_TICK = 5; // 100 JE/s

    private long energyStored = 0L;
    private int progress = 0;
    private int maxProgress = 0;
    private float experience = 0f;

    private SmeltingRecipe cachedRecipe = null;
    private ItemStack lastInput = ItemStack.EMPTY;

    // --- Инвентарь: 0=input, 1=output, 2=battery ---
    private final ItemStackHandler itemHandler = new ItemStackHandler(3) {
        @Override
        protected void onContentsChanged(int slot) {
            setChanged();
            if (slot == 0) {
                cachedRecipe = null;
                lastInput = ItemStack.EMPTY;
            }
        }

        @Override
        public boolean isItemValid(int slot, @NotNull ItemStack stack) {
            return switch (slot) {
                case 0 -> true;
                case 1 -> false;
                case 2 -> stack.getCapability(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.ITEM) != null
                        || stack.getItem() instanceof ModBatteryItem
                        || stack.getItem() instanceof EnergyCellItem;
                default -> false;
            };
        }
    };

    public final ContainerData dataAccess = new ContainerData() {
        @Override
        public int get(int index) {
            return switch (index) {
                case 0 -> progress;
                case 1 -> maxProgress;
                case 2 -> (int) energyStored;
                case 3 -> (int) MAX_ENERGY;
                default -> 0;
            };
        }

        @Override
        public void set(int index, int value) {
            if (index == 0) progress = value;
            else if (index == 1) maxProgress = value;
        }

        @Override
        public int getCount() { return 4; }
    };

    public ElectricFurnaceBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.ELECTRIC_FURNACE_BE.get(), pos, state);
    }

    // ===================== CAPABILITIES =====================

    @Nullable
    public net.neoforged.neoforge.items.IItemHandler getItemHandler(@Nullable Direction side) {
        if (side == Direction.DOWN) {
            return new ExtractOnlySlotHandler(itemHandler, 1);
        }
        if (side != null) {
            return new SmartInputHandler(itemHandler);
        }
        return itemHandler;
    }

    @Nullable
    public IEnergyReceiver getEnergyReceiver(@Nullable Direction side) {
        if (side == null || side == getBackSide()) {
            return this;
        }
        return null;
    }

    @Nullable
    public IEnergyConnector getEnergyConnector(@Nullable Direction side) {
        if (side == null || side == getBackSide()) {
            return this;
        }
        return null;
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel serverLevel) {
            com.trd.api.industiral.energy.EnergyNetworkManager.get(serverLevel).refreshNode(getBlockPos());
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.invalidateCapabilities(getBlockPos());
            com.trd.api.industiral.energy.EnergyNetworkManager.get(serverLevel).removeNode(getBlockPos());
        }
    }

    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        if (level != null && !level.isClientSide) {
            com.trd.api.industiral.energy.EnergyNetworkManager.get((ServerLevel) level).removeNode(getBlockPos());
        }
    }

    // ===================== ENERGY =====================

    @Override
    public long getEnergyStored() { return energyStored; }

    @Override
    public long getMaxEnergyStored() { return MAX_ENERGY; }

    @Override
    public void setEnergyStored(long energy) {
        this.energyStored = Math.max(0, Math.min(energy, MAX_ENERGY));
    }

    @Override
    public long getReceiveSpeed() { return RECEIVE_SPEED; }

    @Override
    public IEnergyReceiver.Priority getPriority() { return IEnergyReceiver.Priority.NORMAL; }

    @Override
    public long receiveEnergy(long maxReceive, boolean simulate) {
        if (maxReceive <= 0 || energyStored >= MAX_ENERGY) return 0;
        long can = Math.min(MAX_ENERGY - energyStored, Math.min(maxReceive, RECEIVE_SPEED));
        if (can <= 0) return 0;
        if (!simulate) {
            energyStored += can;
            setChanged();
        }
        return can;
    }

    @Override
    public boolean canReceive() { return energyStored < MAX_ENERGY; }

    public boolean canConnectEnergy(Direction side) { return side == getBackSide(); }

    private Direction getBackSide() {
        BlockState state = getBlockState();
        if (!state.hasProperty(ElectricFurnaceBlock.FACING)) return Direction.NORTH;
        return state.getValue(ElectricFurnaceBlock.FACING).getOpposite();
    }

    public ItemStackHandler getItemHandler() { return itemHandler; }

    // ===================== IHeatSource =====================

    @Override
    public String getHeatSourceId() { return "trd:electro_furnace"; }

    /** Температурной шкалы нет: «горит» по состоянию LIT (реестр трактует 1.0 как полную мощность). */
    @Override
    public float getSourceTemperature() {
        return getBlockState().getValue(ElectricFurnaceBlock.LIT) ? 1.0f : 0.0f;
    }

    @Override
    public boolean isHeatActive() {
        return getBlockState().getValue(ElectricFurnaceBlock.LIT);
    }

    // ===================== TICK =====================

    public void serverTick(ServerLevel level) {
        boolean changed = tryChargeFromBattery();

        Optional<SmeltingRecipe> recipeOpt = getRecipe();
        boolean recipeValid = recipeOpt.isPresent() && canProcess(recipeOpt.get());
        boolean hasEnergy = energyStored >= ENERGY_PER_TICK;

        if (recipeValid && hasEnergy) {
            if (maxProgress == 0) {
                maxProgress = Math.max(1, (int) (recipeOpt.get().getCookingTime() * 0.7f));
            }
            energyStored -= ENERGY_PER_TICK;
            progress++;
            changed = true;

            if (progress >= maxProgress) {
                finishRecipe(recipeOpt.get());
                progress = 0;
                maxProgress = 0;
                changed = true;
                // Пересчитываем рецепт для следующего предмета в очереди
                recipeOpt = getRecipe();
                recipeValid = recipeOpt.isPresent() && canProcess(recipeOpt.get());
            }
        } else {
            if (progress > 0 || maxProgress > 0) {
                progress = 0;
                maxProgress = 0;
                changed = true;
            }
        }

        // === LIT: горит если активно плавит ИЛИ может начать плавку следующего предмета ===
        BlockState state = getBlockState();
        boolean wasLit = state.getValue(ElectricFurnaceBlock.LIT);
        boolean isLit = (progress > 0 && maxProgress > 0) ||
                (recipeOpt.isPresent() && canProcess(recipeOpt.get()) && energyStored >= ENERGY_PER_TICK);

        if (wasLit != isLit) {
            level.setBlock(getBlockPos(), state.setValue(ElectricFurnaceBlock.LIT, isLit), 3);
            changed = true;
        }

        if (changed) {
            setChanged();
            level.sendBlockUpdated(getBlockPos(), getBlockState(), getBlockState(), 3);
        }
    }

    // ===================== RECIPE LOGIC =====================

    private Optional<SmeltingRecipe> getRecipe() {
        ItemStack input = itemHandler.getStackInSlot(0);
        if (input.isEmpty()) {
            cachedRecipe = null;
            lastInput = ItemStack.EMPTY;
            return Optional.empty();
        }
        if (!ItemStack.matches(input, lastInput)) {
            lastInput = input.copy();
            SimpleContainer container = new SimpleContainer(1);
            container.setItem(0, input);
            cachedRecipe = level.getRecipeManager()
                    .getRecipeFor(RecipeType.SMELTING, new net.minecraft.world.item.crafting.SingleRecipeInput(container.getItem(0)), level)
                    .map(net.minecraft.world.item.crafting.RecipeHolder::value).orElse(null);
        }
        return Optional.ofNullable(cachedRecipe);
    }

    private boolean canProcess(SmeltingRecipe recipe) {
        ItemStack result = recipe.getResultItem(level.registryAccess());
        ItemStack output = itemHandler.getStackInSlot(1);
        if (output.isEmpty()) return true;
        return ItemStack.isSameItemSameComponents(output, result)
                && output.getCount() + result.getCount() <= output.getMaxStackSize();
    }

    private void finishRecipe(SmeltingRecipe recipe) {
        ItemStack result = recipe.getResultItem(level.registryAccess());
        ItemStack output = itemHandler.getStackInSlot(1);
        if (output.isEmpty()) {
            itemHandler.setStackInSlot(1, result.copy());
        } else {
            output.grow(result.getCount());
        }
        itemHandler.getStackInSlot(0).shrink(1);
        this.experience += recipe.getExperience();
        cachedRecipe = null;
        lastInput = ItemStack.EMPTY;
    }

    // ===================== BATTERY CHARGE =====================

    private boolean tryChargeFromBattery() {
        ItemStack battery = itemHandler.getStackInSlot(2);
        if (battery.isEmpty() || energyStored >= MAX_ENERGY) return false;

        boolean[] changed = {false};

        IEnergyStorage storage = battery.getCapability(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.ITEM);
        if (storage != null) {
            if (storage.canExtract()) {
                int max = (int) Math.min(MAX_ENERGY - energyStored, RECEIVE_SPEED);
                int extracted = storage.extractEnergy(max, false);
                if (extracted > 0) {
                    energyStored += extracted;
                    changed[0] = true;
                }
            }
        }

        return changed[0];
    }

    // ===================== EXPERIENCE =====================

    public void awardExperience(Player player) {
        if (level instanceof ServerLevel serverLevel && this.experience > 0) {
            int xp = (int) this.experience;
            this.experience -= xp;
            if (xp > 0) {
                ExperienceOrb.award(serverLevel, player.position(), xp);
            }
        }
    }

    // ===================== NBT =====================

    @Override
    protected void saveAdditional(CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);
        tag.put("Inventory", itemHandler.serializeNBT(provider));
        tag.putLong("Energy", energyStored);
        tag.putInt("Progress", progress);
        tag.putInt("MaxProgress", maxProgress);
        tag.putFloat("Experience", experience);
    }

    @Override
    public void loadAdditional(CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        if (tag.contains("Inventory")) itemHandler.deserializeNBT(provider, tag.getCompound("Inventory"));
        energyStored = tag.getLong("Energy");
        progress = tag.getInt("Progress");
        maxProgress = tag.getInt("MaxProgress");
        experience = tag.getFloat("Experience");
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag(net.minecraft.core.HolderLookup.Provider provider) {
        CompoundTag tag = new CompoundTag();
        saveAdditional(tag, provider);
        return tag;
    }

    /** Только извлечение из указанного слота */
    private static class ExtractOnlySlotHandler implements net.neoforged.neoforge.items.IItemHandler {
        private final ItemStackHandler wrapped;
        private final int slot;

        ExtractOnlySlotHandler(ItemStackHandler wrapped, int slot) {
            this.wrapped = wrapped;
            this.slot = slot;
        }

        @Override public int getSlots() { return 1; }

        @Override
        public ItemStack getStackInSlot(int index) {
            return wrapped.getStackInSlot(slot);
        }

        @Override
        public ItemStack insertItem(int index, ItemStack stack, boolean simulate) {
            return stack; // нельзя класть
        }

        @Override
        public ItemStack extractItem(int index, int amount, boolean simulate) {
            return wrapped.extractItem(slot, amount, simulate);
        }

        @Override public int getSlotLimit(int index) { return wrapped.getSlotLimit(slot); }
        @Override public boolean isItemValid(int index, ItemStack stack) { return false; }
    }

    /**
     * Автоматизация печи со стороны: вставка (вход/батареи) + извлечение.
     * Задача: извлекатель забирает ВСЁ, кроме входного слота и заряженных аккумуляторов.
     * Виртуальные слоты: 0=вход(real 0), 1=батарея(real 2), 2=выход(real 1).
     */
    private class SmartInputHandler implements net.neoforged.neoforge.items.IItemHandler {
        private final ItemStackHandler wrapped;

        SmartInputHandler(ItemStackHandler wrapped) {
            this.wrapped = wrapped;
        }

        @Override public int getSlots() { return 3; } // виртуальные слоты: 0=вход, 1=батарея, 2=выход

        private int virtualToReal(int index) {
            return switch (index) {
                case 1 -> 2;  // батарея
                case 2 -> 1;  // выход
                default -> 0; // вход
            };
        }

        @Override
        public ItemStack getStackInSlot(int index) {
            return wrapped.getStackInSlot(virtualToReal(index));
        }

        @Override
        public ItemStack insertItem(int index, ItemStack stack, boolean simulate) {
            if (stack.isEmpty()) return ItemStack.EMPTY;

            boolean isBattery = stack.getCapability(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.ITEM) != null
                    || stack.getItem() instanceof ModBatteryItem
                    || stack.getItem() instanceof EnergyCellItem;

            int targetSlot = isBattery ? 2 : 0;

            // Если index указан явно и не совпадает — перенаправляем
            if (index == 1 && !isBattery) {
                // Пытались положить не-батарею в батарейный слот → в входной
                return wrapped.insertItem(0, stack, simulate);
            }
            if (index == 0 && isBattery) {
                // Пытались положить батарею во входной слот → в батарейный
                return wrapped.insertItem(2, stack, simulate);
            }

            // В выходной слот класть нельзя никогда
            if (index == 2) {
                return isBattery ? wrapped.insertItem(2, stack, simulate) : wrapped.insertItem(0, stack, simulate);
            }

            return wrapped.insertItem(targetSlot, stack, simulate);
        }

        @Override
        public ItemStack extractItem(int index, int amount, boolean simulate) {
            int realSlot = virtualToReal(index);
            // Входной слот (0) не забираем — оттуда предметы только расходуются
            if (realSlot == 0) return ItemStack.EMPTY;
            // Заряженный аккумулятор не забираем
            if (realSlot == 2 && hasStoredEnergy(wrapped.getStackInSlot(2))) return ItemStack.EMPTY;
            return wrapped.extractItem(realSlot, amount, simulate);
        }

        @Override
        public int getSlotLimit(int index) {
            return wrapped.getSlotLimit(virtualToReal(index));
        }

        @Override
        public boolean isItemValid(int index, ItemStack stack) {
            boolean isBattery = stack.getCapability(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.ITEM) != null
                    || stack.getItem() instanceof ModBatteryItem
                    || stack.getItem() instanceof EnergyCellItem;
            // Выходной виртуальный слот (2) — вставка запрещена
            if (index == 2) return false;
            if (index == 1) return isBattery; // батарейный виртуальный слот
            return !isBattery; // входной виртуальный слот — всё кроме батарей
        }
    }

    /** Есть ли в предмете извлекаемая энергия (не отдаём такие аккумуляторы автоматике). */
    private static boolean hasStoredEnergy(ItemStack stack) {
        if (stack.isEmpty()) return false;
        IEnergyStorage storage = stack.getCapability(net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.ITEM);
        return storage != null && storage.canExtract() && storage.getEnergyStored() > 0;
    }
}
