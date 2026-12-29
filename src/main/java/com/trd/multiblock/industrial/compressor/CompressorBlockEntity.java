package com.trd.multiblock.industrial.compressor;

import com.trd.api.capabilities.ModCapabilities;
import com.trd.api.industiral.energy.IEnergyConnector;
import com.trd.api.industiral.energy.IEnergyProvider;
import com.trd.api.industiral.energy.IEnergyReceiver;
import com.trd.api.industiral.fluids.system.FluidInfoHelper;
import com.trd.block.entity.ModBlockEntities;
import com.trd.item.industrial.energy.EnergyCellItem;
import com.trd.item.industrial.energy.ModBatteryItem;
import com.trd.item.industrial.fluids.FluidIdentifierItem;
import com.trd.item.industrial.fluids.InfiniteFluidBarrelItem;
import com.trd.menu.industrial.CompressorMenu;
import com.trd.multiblock.system.IMultiblockFluidHandler;
import com.trd.multiblock.system.MultiblockStructureHelper;
import com.trd.multiblock.system.PartRole;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidUtil;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
import net.neoforged.neoforge.items.ItemStackHandler;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Логика промышленного компрессора:
 * - Два бака по 32 000 mB: входной (inputTank) и выходной (outputTank).
 * - Принимает любую жидкость, выбранную через FluidIdentifier (слот или Shift+ПКМ).
 * - Увеличивает DataComponent давления жидкости (ModDataComponents.FLUID_PRESSURE) на выбранное число бар (0..250, шаг 50).
 * - Каждые 50 бар добавляют 2 секунды (40 тиков) работы; потребление фиксированное: 10 000 JE/с (500 JE/тик).
 * - Авто-режим (по умолчанию): ждёт заполнения входного буфера до 32 000 mB, закрывает клапаны и компрессирует.
 * - Ручной запуск: клик по клапану в GUI принудительно закрывает клапаны и запускает компрессию с текущим объёмом
 *   во входном баке; после завершения автоматически возвращается в режим АВТО.
 */
public class CompressorBlockEntity extends BlockEntity
        implements MenuProvider, IMultiblockFluidHandler, IEnergyReceiver, IEnergyConnector {

    public static final int TANK_CAPACITY = 32_000;

    public static final long MAX_ENERGY = 200_000L;
    public static final long RECEIVE_SPEED = 2_000L;
    public static final long ENERGY_PER_TICK = 500L; // 10 000 JE/сек

    public static final int BAR_PER_STEP = 50;
    public static final int MAX_PRESSURE_STEP = 5; // 0, 50, 100, 150, 200, 250 bar
    public static final int TICKS_PER_STEP = 40;   // 2.0 сек = длина цикла piston animation

    // Локальные смещения портов относительно контроллера @ (0, 0, 0) при FACING == NORTH:
    // слой 1: "##%$$#" (z=-1), "#####@" (z=0)
    public static final BlockPos PORT_ENERGY_LOCAL = new BlockPos(-3, 0, -1);
    public static final BlockPos PORT_FLUID_OUT_LOCAL = new BlockPos(-2, 0, -1); // левее — выход
    public static final BlockPos PORT_FLUID_IN_LOCAL = new BlockPos(-1, 0, -1);  // правее — только вход

    public static final int TOTAL_SLOTS = 6;
    public static final int SLOT_TANK1_IN = 0;    // полные контейнеры -> входной бак 1
    public static final int SLOT_TANK1_OUT = 1;   // пустые контейнеры <- входной бак 1
    public static final int SLOT_IDENTIFIER = 2;  // жидкостный идентификатор
    public static final int SLOT_TANK2_IN = 3;    // пустые контейнеры -> выходной бак 2
    public static final int SLOT_TANK2_OUT = 4;   // полные контейнеры <- выходной бак 2
    public static final int SLOT_BATTERY = 5;     // аккумулятор

    public static final int DATA_COUNT = 5;
    public static final int FLAG_COMPRESSING = 1;
    public static final int FLAG_MANUAL_MODE = 2;
    public static final int FLAG_ACTIVELY_WORKING = 4;

    private String fluidFilter = "none";

    private long energyStored = 0L;
    private long lastTickEnergy = 0L;
    private long energyDelta = 0L;

    private int pressureStep = 0;     // 0..5 (0..250 bar)
    private boolean compressing = false;
    private boolean manualMode = false;
    private boolean activelyWorking = false;
    private int progress = 0;
    private int maxProgress = 0;
    private int activeTargetBar = 0;

    // Клиентское состояние анимаций (поршни + пропеллер с плавным затуханием оборотов)
    private float clientPistonTicks = 0.0f;
    private float prevClientPistonTicks = 0.0f;
    private float propellerTimeSec = 0.0f;
    private float prevPropellerTimeSec = 0.0f;
    private float propellerSpeed = 0.0f;

    private final FluidTank inputTank = new FluidTank(TANK_CAPACITY) {
        @Override
        protected void onContentsChanged() {
            setChanged();
            syncToClient();
        }

        @Override
        public boolean isFluidValid(FluidStack stack) {
            if (fluidFilter == null || fluidFilter.equals("none")) return false;
            ResourceLocation loc = BuiltInRegistries.FLUID.getKey(stack.getFluid());
            if (loc == null || !loc.toString().equals(fluidFilter)) return false;
            return super.isFluidValid(stack);
        }

        @Override
        public int fill(FluidStack resource, FluidAction action) {
            if (resource.isEmpty() || !isFluidValid(resource)) return 0;
            if (!fluid.isEmpty()
                    && fluid.getFluid() == resource.getFluid()
                    && FluidInfoHelper.isBlendableOilFluid(fluid.getFluid())
                    && !FluidStack.isSameFluidSameComponents(fluid, resource)) {
                int filled = Math.min(capacity - fluid.getAmount(), resource.getAmount());
                if (action.execute() && filled > 0) {
                    setFluid(FluidInfoHelper.blendOilFluidStacks(fluid, resource, filled));
                    onContentsChanged();
                }
                return filled;
            }
            return super.fill(resource, action);
        }
    };

    private final FluidTank outputTank = new FluidTank(TANK_CAPACITY) {
        @Override
        protected void onContentsChanged() {
            setChanged();
            syncToClient();
        }
    };

    /** Правый $ порт: ТОЛЬКО вход жидкости (перекрывается при закрытых клапанах). */
    private final IFluidHandler inputPortHandler = new IFluidHandler() {
        @Override public int getTanks() { return 1; }
        @Override public @NotNull FluidStack getFluidInTank(int tank) { return inputTank.getFluidInTank(tank); }
        @Override public int getTankCapacity(int tank) { return inputTank.getTankCapacity(tank); }
        @Override public boolean isFluidValid(int tank, @NotNull FluidStack stack) { return !compressing && inputTank.isFluidValid(stack); }

        @Override
        public int fill(@NotNull FluidStack resource, FluidAction action) {
            if (compressing) return 0;
            return inputTank.fill(resource, action);
        }

        @Override
        public @NotNull FluidStack drain(@NotNull FluidStack resource, FluidAction action) {
            return FluidStack.EMPTY;
        }

        @Override
        public @NotNull FluidStack drain(int maxDrain, FluidAction action) {
            return FluidStack.EMPTY;
        }
    };

    /** Левый $ порт: ТОЛЬКО выход сжатой жидкости (перекрывается при закрытых клапанах). */
    private final IFluidHandler outputPortHandler = new IFluidHandler() {
        @Override public int getTanks() { return 1; }
        @Override public @NotNull FluidStack getFluidInTank(int tank) { return outputTank.getFluidInTank(tank); }
        @Override public int getTankCapacity(int tank) { return outputTank.getTankCapacity(tank); }
        @Override public boolean isFluidValid(int tank, @NotNull FluidStack stack) { return false; }

        @Override
        public int fill(@NotNull FluidStack resource, FluidAction action) {
            return 0;
        }

        @Override
        public @NotNull FluidStack drain(@NotNull FluidStack resource, FluidAction action) {
            if (compressing) return FluidStack.EMPTY;
            return outputTank.drain(resource, action);
        }

        @Override
        public @NotNull FluidStack drain(int maxDrain, FluidAction action) {
            if (compressing) return FluidStack.EMPTY;
            return outputTank.drain(maxDrain, action);
        }
    };

    private final ItemStackHandler itemHandler = new ItemStackHandler(TOTAL_SLOTS) {
        @Override
        protected void onContentsChanged(int slot) {
            setChanged();
        }

        @Override
        public boolean isItemValid(int slot, @NotNull ItemStack stack) {
            return switch (slot) {
                case SLOT_TANK1_IN -> stack.getItem() instanceof InfiniteFluidBarrelItem
                        || FluidUtil.getFluidHandler(stack).isPresent();
                case SLOT_IDENTIFIER -> stack.getItem() instanceof FluidIdentifierItem;
                case SLOT_TANK2_IN -> FluidUtil.getFluidHandler(stack).isPresent();
                case SLOT_BATTERY -> stack.getCapability(ModCapabilities.ENERGY_PROVIDER_ITEM) != null
                        || stack.getCapability(Capabilities.EnergyStorage.ITEM) != null
                        || stack.getItem() instanceof ModBatteryItem
                        || stack.getItem() instanceof EnergyCellItem;
                case SLOT_TANK1_OUT, SLOT_TANK2_OUT -> false;
                default -> false;
            };
        }

        @Override
        public void deserializeNBT(HolderLookup.Provider provider, CompoundTag nbt) {
            super.deserializeNBT(provider, nbt);
            if (this.getSlots() != TOTAL_SLOTS) {
                this.setSize(TOTAL_SLOTS);
            }
        }
    };

    public final ContainerData dataAccess = new ContainerData() {
        @Override
        public int get(int index) {
            return switch (index) {
                case 0 -> progress;
                case 1 -> maxProgress;
                case 2 -> pressureStep;
                case 3 -> activeTargetBar;
                case 4 -> (compressing ? FLAG_COMPRESSING : 0)
                        | (manualMode ? FLAG_MANUAL_MODE : 0)
                        | (activelyWorking ? FLAG_ACTIVELY_WORKING : 0);
                default -> 0;
            };
        }

        @Override
        public void set(int index, int value) {
            switch (index) {
                case 0 -> progress = value;
                case 1 -> maxProgress = value;
                case 2 -> pressureStep = Mth.clamp(value, 0, MAX_PRESSURE_STEP);
                case 3 -> activeTargetBar = Math.max(0, value);
                case 4 -> {
                    compressing = (value & FLAG_COMPRESSING) != 0;
                    manualMode = (value & FLAG_MANUAL_MODE) != 0;
                    activelyWorking = (value & FLAG_ACTIVELY_WORKING) != 0;
                }
            }
        }

        @Override
        public int getCount() {
            return DATA_COUNT;
        }
    };

    public CompressorBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.COMPRESSOR_BE.get(), pos, state);
    }

    // ===================== TICK =====================

    public static void serverTick(Level level, BlockPos pos, BlockState state, CompressorBlockEntity be) {
        if (level.isClientSide) return;

        be.chargeFromBatterySlot();
        be.updateIdentifierFromSlot();

        boolean stateChangedForSync = false;

        if (!be.compressing) {
            be.processContainers();

            // Автоматический запуск при полном входном буфере (32 000 mB)
            if (be.canStartCompression(false)) {
                be.startCompression(false);
                stateChangedForSync = true;
            }
        } else {
            boolean wasWorking = be.activelyWorking;
            if (be.energyStored >= ENERGY_PER_TICK) {
                be.energyStored -= ENERGY_PER_TICK;
                be.progress++;
                be.activelyWorking = true;
                be.setChanged();

                if (be.progress >= be.maxProgress) {
                    be.finishCompression();
                    stateChangedForSync = true;
                }
            } else {
                be.activelyWorking = false;
            }

            if (wasWorking != be.activelyWorking) {
                stateChangedForSync = true;
            }
        }

        be.energyDelta = be.energyStored - be.lastTickEnergy;
        be.lastTickEnergy = be.energyStored;

        if (stateChangedForSync) {
            be.setChanged();
            be.syncToClient();
        }
    }

    public static void clientTick(Level level, BlockPos pos, BlockState state, CompressorBlockEntity be) {
        be.prevClientPistonTicks = be.clientPistonTicks;
        be.prevPropellerTimeSec = be.propellerTimeSec;

        if (be.compressing) {
            if (be.activelyWorking) {
                be.clientPistonTicks += 1.0f;
            }
        } else {
            be.clientPistonTicks = 0.0f;
            be.prevClientPistonTicks = 0.0f;
        }

        // Пропеллер электромотора: быстрый разгон при работе и плавное затухание оборотов после окончания
        if (be.activelyWorking) {
            be.propellerSpeed = Math.min(1.0f, be.propellerSpeed + 0.12f);
        } else if (be.propellerSpeed > 0.0f) {
            be.propellerSpeed *= 0.94f;
            if (be.propellerSpeed < 0.005f) {
                be.propellerSpeed = 0.0f;
            }
        }

        if (be.propellerSpeed > 0.0f) {
            be.propellerTimeSec += be.propellerSpeed * (1.0f / 20.0f);
        }
    }

    // ===================== COMPRESSION STATE MACHINE =====================

    public int getTargetPressureBar() {
        return pressureStep * BAR_PER_STEP;
    }

    public boolean canStartCompression(boolean isManual) {
        if (compressing) return false;
        int targetBar = getTargetPressureBar();
        if (targetBar <= 0) return false;
        if (inputTank.isEmpty()) return false;
        if (!isManual && inputTank.getFluidAmount() < TANK_CAPACITY) return false;
        if (energyStored < ENERGY_PER_TICK) return false;

        FluidStack preview = buildCompressedStack(inputTank.getFluid(), targetBar);
        if (preview.isEmpty()) return false;

        if (outputTank.isEmpty()) {
            return preview.getAmount() <= outputTank.getCapacity();
        }
        return FluidStack.isSameFluidSameComponents(outputTank.getFluid(), preview)
                && outputTank.getSpace() >= preview.getAmount();
    }

    private void startCompression(boolean isManual) {
        int step = this.pressureStep;
        this.activeTargetBar = step * BAR_PER_STEP;
        this.maxProgress = step * TICKS_PER_STEP;
        this.progress = 0;
        this.compressing = true;
        this.manualMode = isManual;
        this.activelyWorking = (this.energyStored >= ENERGY_PER_TICK);
        setChanged();
    }

    private void finishCompression() {
        FluidStack input = inputTank.getFluid();
        if (!input.isEmpty() && activeTargetBar > 0) {
            FluidStack compressed = buildCompressedStack(input, activeTargetBar);
            int filled = outputTank.fill(compressed, IFluidHandler.FluidAction.EXECUTE);
            if (filled >= input.getAmount()) {
                inputTank.setFluid(FluidStack.EMPTY);
            } else if (filled > 0) {
                inputTank.drain(filled, IFluidHandler.FluidAction.EXECUTE);
            }
        }
        this.compressing = false;
        this.manualMode = false;
        this.activelyWorking = false;
        this.progress = 0;
        this.maxProgress = 0;
        this.activeTargetBar = 0;
        setChanged();
    }

    private static FluidStack buildCompressedStack(FluidStack source, int deltaBar) {
        if (source.isEmpty()) return FluidStack.EMPTY;
        FluidStack copy = source.copy();
        FluidInfoHelper.addPressure(copy, deltaBar);
        return copy;
    }

    /** Вызывается из C2S пакета при перетаскивании ползунка давления (0..5). */
    public void setPressureStep(int step) {
        if (compressing) return;
        int clamped = Mth.clamp(step, 0, MAX_PRESSURE_STEP);
        if (this.pressureStep != clamped) {
            this.pressureStep = clamped;
            setChanged();
            syncToClient();
        }
    }

    /** Вызывается из C2S пакета при клике игрока по одному из клапанов в GUI. */
    public boolean triggerManualCompression() {
        if (!canStartCompression(true)) {
            return false;
        }
        startCompression(true);
        syncToClient();
        return true;
    }

    // ===================== FLUID IDENTIFIER & CONTAINERS =====================

    private void updateIdentifierFromSlot() {
        if (compressing) return;
        ItemStack idStack = itemHandler.getStackInSlot(SLOT_IDENTIFIER);
        if (idStack.isEmpty() || !(idStack.getItem() instanceof FluidIdentifierItem)) return;
        String selected = FluidIdentifierItem.getSelectedFluid(idStack);
        if (selected == null || selected.isEmpty() || selected.equals("none")) return;
        if (!selected.equals(fluidFilter)) {
            setFilter(selected);
        }
    }

    public void setFilter(String newFilter) {
        if (compressing) return;
        String next = (newFilter == null || newFilter.isEmpty()) ? "none" : newFilter;
        this.fluidFilter = next;
        if (!inputTank.isEmpty()) {
            if (next.equals("none")) {
                inputTank.setFluid(FluidStack.EMPTY);
            } else {
                ResourceLocation cur = BuiltInRegistries.FLUID.getKey(inputTank.getFluid().getFluid());
                if (cur == null || !cur.toString().equals(next)) {
                    inputTank.setFluid(FluidStack.EMPTY);
                }
            }
        }
        setChanged();
        syncToClient();
    }

    private void processContainers() {
        // --- Бак 1: слив из полных контейнеров (SLOT_TANK1_IN -> SLOT_TANK1_OUT) ---
        ItemStack drainIn = itemHandler.getStackInSlot(SLOT_TANK1_IN);
        if (!drainIn.isEmpty() && inputTank.getSpace() > 0) {
            if (drainIn.getItem() instanceof InfiniteFluidBarrelItem) {
                if (!fluidFilter.equals("none")) {
                    ResourceLocation rl = ResourceLocation.tryParse(fluidFilter);
                    Fluid filterFluid = rl != null ? BuiltInRegistries.FLUID.get(rl) : null;
                    if (filterFluid != null && filterFluid != Fluids.EMPTY) {
                        inputTank.fill(new FluidStack(filterFluid, inputTank.getSpace()), IFluidHandler.FluidAction.EXECUTE);
                    }
                }
            } else {
                ItemStack single = drainIn.copyWithCount(1);
                var sim = FluidUtil.tryEmptyContainer(single, inputTank, inputTank.getSpace(), null, false);
                if (sim.isSuccess()) {
                    ItemStack simResult = sim.getResult();
                    FluidStack remaining = FluidUtil.getFluidContained(simResult).orElse(FluidStack.EMPTY);
                    if (remaining.isEmpty()) {
                        if (canInsert(SLOT_TANK1_OUT, simResult)) {
                            var exec = FluidUtil.tryEmptyContainer(single, inputTank, inputTank.getSpace(), null, true);
                            if (exec.isSuccess()) {
                                insertOrMerge(SLOT_TANK1_OUT, exec.getResult());
                                drainIn.shrink(1);
                                setChanged();
                            }
                        }
                    } else if (drainIn.getCount() == 1) {
                        var exec = FluidUtil.tryEmptyContainer(single, inputTank, inputTank.getSpace(), null, true);
                        if (exec.isSuccess()) {
                            itemHandler.setStackInSlot(SLOT_TANK1_IN, exec.getResult());
                            setChanged();
                        }
                    }
                }
            }
        }

        // --- Бак 2: наполнение пустых контейнеров (SLOT_TANK2_IN -> SLOT_TANK2_OUT) ---
        if (!outputTank.isEmpty()) {
            ItemStack fillIn = itemHandler.getStackInSlot(SLOT_TANK2_IN);
            if (!fillIn.isEmpty()) {
                ItemStack single = fillIn.copyWithCount(1);
                var sim = FluidUtil.tryFillContainer(single, outputTank, outputTank.getFluidAmount(), null, false);
                if (sim.isSuccess()) {
                    ItemStack simFilled = sim.getResult();
                    if (canInsert(SLOT_TANK2_OUT, simFilled)) {
                        var exec = FluidUtil.tryFillContainer(single, outputTank, outputTank.getFluidAmount(), null, true);
                        if (exec.isSuccess()) {
                            insertOrMerge(SLOT_TANK2_OUT, exec.getResult());
                            fillIn.shrink(1);
                            setChanged();
                        }
                    }
                }
            }
        }
    }

    private boolean canInsert(int slot, ItemStack stack) {
        if (stack.isEmpty()) return true;
        ItemStack existing = itemHandler.getStackInSlot(slot);
        if (existing.isEmpty()) return true;
        return ItemStack.isSameItemSameComponents(existing, stack)
                && existing.getCount() + stack.getCount() <= existing.getMaxStackSize();
    }

    private void insertOrMerge(int slot, ItemStack stack) {
        if (stack.isEmpty()) return;
        ItemStack existing = itemHandler.getStackInSlot(slot);
        if (existing.isEmpty()) {
            itemHandler.setStackInSlot(slot, stack.copy());
        } else if (ItemStack.isSameItemSameComponents(existing, stack)
                && existing.getCount() + stack.getCount() <= existing.getMaxStackSize()) {
            existing.grow(stack.getCount());
        }
    }

    private void chargeFromBatterySlot() {
        if (energyStored >= MAX_ENERGY) return;
        ItemStack battery = itemHandler.getStackInSlot(SLOT_BATTERY);
        if (battery.isEmpty()) return;

        long maxPull = Math.min(MAX_ENERGY - energyStored, RECEIVE_SPEED);
        if (maxPull <= 0) return;

        IEnergyProvider itemProvider = battery.getCapability(ModCapabilities.ENERGY_PROVIDER_ITEM);
        if (itemProvider != null && itemProvider.canExtract()) {
            long pulled = itemProvider.extractEnergy(maxPull, false);
            if (pulled > 0) {
                energyStored += pulled;
                setChanged();
                return;
            }
        }

        IEnergyStorage feStorage = battery.getCapability(Capabilities.EnergyStorage.ITEM);
        if (feStorage != null && feStorage.canExtract()) {
            int pulled = feStorage.extractEnergy((int) Math.min(Integer.MAX_VALUE, maxPull), false);
            if (pulled > 0) {
                energyStored += pulled;
                setChanged();
            }
        }
    }

    // ===================== MULTIBLOCK PORTS =====================

    public Direction getFacing() {
        BlockState state = getBlockState();
        return state.hasProperty(CompressorBlock.FACING)
                ? state.getValue(CompressorBlock.FACING)
                : Direction.NORTH;
    }

    private boolean matchesPort(BlockPos partWorldPos, BlockPos localPortOffset, Direction facing) {
        BlockPos expectedWorldPos = worldPosition.offset(MultiblockStructureHelper.rotate(localPortOffset, facing));
        return partWorldPos.equals(expectedWorldPos);
    }

    @Override
    @Nullable
    public IFluidHandler getCapabilityForPart(@Nullable Direction side, PartRole role, BlockPos partPos) {
        if (role != PartRole.FLUID_CONNECTOR) return null;
        Direction facing = getFacing();
        if (side != null && side != facing) return null;

        if (matchesPort(partPos, PORT_FLUID_IN_LOCAL, facing)) {
            return inputPortHandler;
        }
        if (matchesPort(partPos, PORT_FLUID_OUT_LOCAL, facing)) {
            return outputPortHandler;
        }
        return null;
    }

    @Nullable
    public IEnergyReceiver getEnergyReceiverForPart(@Nullable Direction side, PartRole role, BlockPos partPos) {
        if (role != PartRole.ENERGY_CONNECTOR) return null;
        Direction facing = getFacing();
        if (!matchesPort(partPos, PORT_ENERGY_LOCAL, facing)) return null;
        return (side == null || side == facing) ? this : null;
    }

    @Nullable
    public IEnergyConnector getEnergyConnectorForPart(@Nullable Direction side, PartRole role, BlockPos partPos) {
        if (role != PartRole.ENERGY_CONNECTOR) return null;
        Direction facing = getFacing();
        if (!matchesPort(partPos, PORT_ENERGY_LOCAL, facing)) return null;
        return (side == null || side == facing) ? this : null;
    }

    // ===================== IEnergyReceiver / IEnergyConnector =====================

    @Override
    public long getEnergyStored() {
        return energyStored;
    }

    @Override
    public long getMaxEnergyStored() {
        return MAX_ENERGY;
    }

    @Override
    public void setEnergyStored(long energy) {
        this.energyStored = Math.max(0L, Math.min(energy, MAX_ENERGY));
        setChanged();
    }

    @Override
    public long getReceiveSpeed() {
        return RECEIVE_SPEED;
    }

    @Override
    public Priority getPriority() {
        return Priority.NORMAL;
    }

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
    public boolean canReceive() {
        return energyStored < MAX_ENERGY;
    }

    @Override
    public boolean canConnectEnergy(@Nullable Direction side) {
        return side == null || side == getFacing();
    }

    // ===================== GETTERS =====================

    public FluidTank getInputTank() { return inputTank; }
    public FluidTank getOutputTank() { return outputTank; }
    public ItemStackHandler getInventory() { return itemHandler; }
    public String getFluidFilter() { return fluidFilter; }
    public long getEnergyDelta() { return energyDelta; }
    public int getPressureStep() { return pressureStep; }
    public boolean isCompressing() { return compressing; }
    public boolean isManualMode() { return manualMode; }
    public boolean isActivelyWorking() { return activelyWorking; }
    public int getProgress() { return progress; }
    public int getMaxProgress() { return maxProgress; }
    public int getActiveTargetBar() { return activeTargetBar; }

    public float getClientPistonTicks(float partialTick) {
        return Mth.lerp(partialTick, prevClientPistonTicks, clientPistonTicks);
    }

    public float getPropellerTimeSec(float partialTick) {
        return Mth.lerp(partialTick, prevPropellerTimeSec, propellerTimeSec);
    }

    public float getPropellerSpeed() {
        return propellerSpeed;
    }

    // ===================== MENU =====================

    @Override
    public Component getDisplayName() {
        return Component.translatable("block.trd.compressor");
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
        return new CompressorMenu(id, inv, this, this.dataAccess);
    }

    // ===================== NBT & SYNC =====================

    private void syncToClient() {
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);
        tag.put("InputTank", inputTank.writeToNBT(provider, new CompoundTag()));
        tag.put("OutputTank", outputTank.writeToNBT(provider, new CompoundTag()));
        tag.put("Inventory", itemHandler.serializeNBT(provider));
        tag.putString("FluidFilter", fluidFilter);
        tag.putLong("Energy", energyStored);
        tag.putInt("PressureStep", pressureStep);
        tag.putBoolean("Compressing", compressing);
        tag.putBoolean("ManualMode", manualMode);
        tag.putBoolean("ActivelyWorking", activelyWorking);
        tag.putInt("Progress", progress);
        tag.putInt("MaxProgress", maxProgress);
        tag.putInt("ActiveTargetBar", activeTargetBar);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        boolean wasCompressing = this.compressing;

        if (tag.contains("InputTank")) inputTank.readFromNBT(provider, tag.getCompound("InputTank"));
        if (tag.contains("OutputTank")) outputTank.readFromNBT(provider, tag.getCompound("OutputTank"));
        if (tag.contains("Inventory")) itemHandler.deserializeNBT(provider, tag.getCompound("Inventory"));
        if (tag.contains("FluidFilter")) fluidFilter = tag.getString("FluidFilter");
        energyStored = Math.max(0L, Math.min(MAX_ENERGY, tag.getLong("Energy")));
        pressureStep = Mth.clamp(tag.getInt("PressureStep"), 0, MAX_PRESSURE_STEP);
        compressing = tag.getBoolean("Compressing");
        manualMode = tag.getBoolean("ManualMode");
        activelyWorking = tag.getBoolean("ActivelyWorking");
        progress = tag.getInt("Progress");
        maxProgress = tag.getInt("MaxProgress");
        activeTargetBar = tag.getInt("ActiveTargetBar");

        // Синхронизируем фазу поршней при старте компрессии или загрузке чанка
        if (compressing && !wasCompressing) {
            clientPistonTicks = progress;
            prevClientPistonTicks = progress;
        } else if (!compressing) {
            clientPistonTicks = 0.0f;
            prevClientPistonTicks = 0.0f;
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider provider) {
        CompoundTag tag = super.getUpdateTag(provider);
        saveAdditional(tag, provider);
        return tag;
    }

    @Override
    public void handleUpdateTag(CompoundTag tag, HolderLookup.Provider provider) {
        super.handleUpdateTag(tag, provider);
        loadAdditional(tag, provider);
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public void onDataPacket(Connection net, ClientboundBlockEntityDataPacket pkt, HolderLookup.Provider provider) {
        if (pkt.getTag() != null) {
            handleUpdateTag(pkt.getTag(), provider);
        }
    }
}
