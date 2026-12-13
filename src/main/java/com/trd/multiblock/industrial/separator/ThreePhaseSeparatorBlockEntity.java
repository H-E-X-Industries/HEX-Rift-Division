package com.trd.multiblock.industrial.separator;

import com.trd.api.capabilities.ModDataComponents;
import com.trd.api.industiral.fluids.ModFluids;
import com.trd.api.industiral.fluids.system.FluidInfoHelper;
import com.trd.api.industiral.fluids.system.FluidPropertyHelper;
import com.trd.block.entity.ModBlockEntities;
import com.trd.multiblock.system.IMultiblockFluidHandler;
import com.trd.multiblock.system.MultiblockStructureHelper;
import com.trd.multiblock.system.PartRole;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Трёхфазный сепаратор нефти (3×3×7).
 * Разделяет скважинную жидкость (минимум 100 mB за операцию) на:
 *  - Воду (20 mB) — правый верхний порт нижнего слоя (3, 0, -1)
 *  - Метан (round(80 * gasRatio) mB) — порт на крыше (0, 2, 0)
 *  - Сырую нефть (80 - метан mB) с сохранением дата-компонентов и коррозийностью
 *    на основе сернистости — левый нижний порт нижнего слоя (-3, 0, 1)
 * Вход скважинной жидкости — правый центральный порт среднего слоя (3, 1, 0).
 */
public class ThreePhaseSeparatorBlockEntity extends BlockEntity implements IMultiblockFluidHandler {

    public static final int WELLHEAD_TANK_CAPACITY = 128_000;
    public static final int CRUDE_OIL_TANK_CAPACITY = 64_000;
    public static final int WATER_TANK_CAPACITY = 4_000;
    public static final int METHANE_TANK_CAPACITY = 4_000;
    public static final int OPERATION_INPUT_MB = 100;
    public static final int OPERATION_WATER_MB = 20;
    public static final int OPERATION_HYDROCARBON_MB = OPERATION_INPUT_MB - OPERATION_WATER_MB; // 80 mB
    public static final int TICKS_PER_OPERATION = 4;

    // Локальные смещения портов относительно контроллера (0, 0, 0) при FACING == NORTH
    public static final BlockPos PORT_CRUDE_OIL_LOCAL = new BlockPos(-3, 0, 1);
    public static final BlockPos PORT_WATER_LOCAL = new BlockPos(3, 0, -1);
    public static final BlockPos PORT_WELLHEAD_IN_LOCAL = new BlockPos(3, 1, 0);
    public static final BlockPos PORT_METHANE_LOCAL = new BlockPos(0, 2, 0);

    private int operationTimer = 0;

    private final FluidTank wellheadTank = new FluidTank(WELLHEAD_TANK_CAPACITY) {
        @Override
        public boolean isFluidValid(FluidStack stack) {
            return stack.getFluid() == ModFluids.WELLHEAD_FLUID_SOURCE.get();
        }

        @Override
        public int fill(FluidStack resource, FluidAction action) {
            if (resource.isEmpty() || !isFluidValid(resource)) return 0;
            if (!fluid.isEmpty() && !FluidStack.isSameFluidSameComponents(fluid, resource)) {
                int filled = Math.min(capacity - fluid.getAmount(), resource.getAmount());
                if (action.execute() && filled > 0) {
                    setFluid(FluidInfoHelper.blendOilFluidStacks(fluid, resource, filled));
                    onContentsChanged();
                }
                return filled;
            }
            return super.fill(resource, action);
        }

        @Override
        protected void onContentsChanged() {
            setChanged();
            syncToClient();
        }
    };

    private final FluidTank crudeOilTank = new FluidTank(CRUDE_OIL_TANK_CAPACITY) {
        @Override
        public boolean isFluidValid(FluidStack stack) {
            return stack.getFluid() == ModFluids.CRUDE_OIL_SOURCE.get();
        }

        @Override
        public int fill(FluidStack resource, FluidAction action) {
            if (resource.isEmpty() || !isFluidValid(resource)) return 0;
            if (!fluid.isEmpty() && !FluidStack.isSameFluidSameComponents(fluid, resource)) {
                int filled = Math.min(capacity - fluid.getAmount(), resource.getAmount());
                if (action.execute() && filled > 0) {
                    setFluid(FluidInfoHelper.blendOilFluidStacks(fluid, resource, filled));
                    onContentsChanged();
                }
                return filled;
            }
            return super.fill(resource, action);
        }

        @Override
        protected void onContentsChanged() {
            setChanged();
            syncToClient();
        }
    };

    private final FluidTank waterTank = new FluidTank(WATER_TANK_CAPACITY) {
        @Override
        public boolean isFluidValid(FluidStack stack) {
            return stack.getFluid() == Fluids.WATER;
        }

        @Override
        protected void onContentsChanged() {
            setChanged();
            syncToClient();
        }
    };

    private final FluidTank methaneTank = new FluidTank(METHANE_TANK_CAPACITY) {
        @Override
        public boolean isFluidValid(FluidStack stack) {
            return stack.getFluid() == ModFluids.METHANE_SOURCE.get();
        }

        @Override
        protected void onContentsChanged() {
            setChanged();
            syncToClient();
        }
    };

    /** Порт 2-го слоя: ТОЛЬКО принимает скважинную жидкость. */
    private final IFluidHandler wellheadInputHandler = new IFluidHandler() {
        @Override public int getTanks() { return 1; }
        @Override public @NotNull FluidStack getFluidInTank(int tank) { return wellheadTank.getFluidInTank(tank); }
        @Override public int getTankCapacity(int tank) { return wellheadTank.getTankCapacity(tank); }
        @Override public boolean isFluidValid(int tank, @NotNull FluidStack stack) { return wellheadTank.isFluidValid(stack); }

        @Override
        public int fill(@NotNull FluidStack resource, FluidAction action) {
            return wellheadTank.fill(resource, action);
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

    /** Левый нижний порт 1-го слоя: ТОЛЬКО отдаёт сырую нефть. */
    private final IFluidHandler crudeOilOutputHandler = createOutputOnlyHandler(crudeOilTank);

    /** Правый верхний порт 1-го слоя: ТОЛЬКО отдаёт воду. */
    private final IFluidHandler waterOutputHandler = createOutputOnlyHandler(waterTank);

    /** Порт на крыше 3-го слоя: ТОЛЬКО отдаёт метан. */
    private final IFluidHandler methaneOutputHandler = createOutputOnlyHandler(methaneTank);

    private static IFluidHandler createOutputOnlyHandler(FluidTank tank) {
        return new IFluidHandler() {
            @Override public int getTanks() { return 1; }
            @Override public @NotNull FluidStack getFluidInTank(int t) { return tank.getFluidInTank(t); }
            @Override public int getTankCapacity(int t) { return tank.getTankCapacity(t); }
            @Override public boolean isFluidValid(int t, @NotNull FluidStack stack) { return false; }

            @Override
            public int fill(@NotNull FluidStack resource, FluidAction action) {
                return 0;
            }

            @Override
            public @NotNull FluidStack drain(@NotNull FluidStack resource, FluidAction action) {
                if (resource.isEmpty() || tank.isEmpty()) return FluidStack.EMPTY;
                if (tank.getFluid().getFluid() != resource.getFluid()) return FluidStack.EMPTY;
                return tank.drain(resource.getAmount(), action);
            }

            @Override
            public @NotNull FluidStack drain(int maxDrain, FluidAction action) {
                return tank.drain(maxDrain, action);
            }
        };
    }

    public ThreePhaseSeparatorBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.THREE_PHASE_SEPARATOR_BE.get(), pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, ThreePhaseSeparatorBlockEntity be) {
        if (level.isClientSide) return;
        if (++be.operationTimer < TICKS_PER_OPERATION) return;
        be.operationTimer = 0;
        be.trySeparate();
    }

    private void trySeparate() {
        if (wellheadTank.getFluidAmount() < OPERATION_INPUT_MB) return;

        FluidStack inputFluid = wellheadTank.getFluid();
        ModDataComponents.WellheadFluidData data = inputFluid.get(ModDataComponents.WELLHEAD_FLUID_DATA.get());
        if (data == null) {
            data = ModDataComponents.WellheadFluidData.DEFAULT;
        }

        int waterMb = OPERATION_WATER_MB;
        float gasRatio = Math.max(0.0f, Math.min(1.0f, data.gasRatio()));
        int methaneMb = Math.round(OPERATION_HYDROCARBON_MB * gasRatio);
        int crudeOilMb = OPERATION_HYDROCARBON_MB - methaneMb;

        if (waterTank.getSpace() < waterMb) return;
        if (methaneMb > 0 && methaneTank.getSpace() < methaneMb) return;
        if (crudeOilMb > 0 && crudeOilTank.getSpace() < crudeOilMb) return;

        FluidStack drained = wellheadTank.drain(OPERATION_INPUT_MB, IFluidHandler.FluidAction.EXECUTE);
        if (drained.getAmount() < OPERATION_INPUT_MB) return;

        waterTank.fill(new FluidStack(Fluids.WATER, waterMb), IFluidHandler.FluidAction.EXECUTE);

        if (methaneMb > 0) {
            methaneTank.fill(new FluidStack(ModFluids.METHANE_SOURCE.get(), methaneMb), IFluidHandler.FluidAction.EXECUTE);
        }

        if (crudeOilMb > 0) {
            FluidStack crudeOil = new FluidStack(ModFluids.CRUDE_OIL_SOURCE.get(), crudeOilMb);
            crudeOil.set(ModDataComponents.WELLHEAD_FLUID_DATA.get(), data);
            int corrosivity = Math.round(data.corrosivenessPercent());
            FluidPropertyHelper.setProperties(crudeOil, corrosivity, 20);
            crudeOilTank.fill(crudeOil, IFluidHandler.FluidAction.EXECUTE);
        }
    }

    public Direction getFacing() {
        BlockState state = getBlockState();
        return state.hasProperty(ThreePhaseSeparatorBlock.FACING)
                ? state.getValue(ThreePhaseSeparatorBlock.FACING)
                : Direction.NORTH;
    }

    @Override
    @Nullable
    public IFluidHandler getCapabilityForPart(@Nullable Direction side, PartRole role, BlockPos partPos) {
        if (role != PartRole.FLUID_CONNECTOR) return null;

        Direction facing = getFacing();
        Direction eastEnd = facing.getClockWise();
        Direction westEnd = facing.getCounterClockWise();

        if (matchesPort(partPos, PORT_WELLHEAD_IN_LOCAL, facing)) {
            return (side == null || side == eastEnd) ? wellheadInputHandler : null;
        }
        if (matchesPort(partPos, PORT_CRUDE_OIL_LOCAL, facing)) {
            return (side == null || side == westEnd) ? crudeOilOutputHandler : null;
        }
        if (matchesPort(partPos, PORT_WATER_LOCAL, facing)) {
            return (side == null || side == eastEnd) ? waterOutputHandler : null;
        }
        if (matchesPort(partPos, PORT_METHANE_LOCAL, facing)) {
            return (side == null || side == Direction.UP) ? methaneOutputHandler : null;
        }
        return null;
    }

    private boolean matchesPort(BlockPos partWorldPos, BlockPos localPortOffset, Direction facing) {
        BlockPos expectedWorldPos = worldPosition.offset(MultiblockStructureHelper.rotate(localPortOffset, facing));
        return partWorldPos.equals(expectedWorldPos);
    }

    public FluidTank getWellheadTank() { return wellheadTank; }
    public FluidTank getCrudeOilTank() { return crudeOilTank; }
    public FluidTank getWaterTank() { return waterTank; }
    public FluidTank getMethaneTank() { return methaneTank; }

    private void syncToClient() {
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);
        tag.put("WellheadTank", wellheadTank.writeToNBT(provider, new CompoundTag()));
        tag.put("CrudeOilTank", crudeOilTank.writeToNBT(provider, new CompoundTag()));
        tag.put("WaterTank", waterTank.writeToNBT(provider, new CompoundTag()));
        tag.put("MethaneTank", methaneTank.writeToNBT(provider, new CompoundTag()));
        tag.putInt("OperationTimer", operationTimer);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        if (tag.contains("WellheadTank")) wellheadTank.readFromNBT(provider, tag.getCompound("WellheadTank"));
        if (tag.contains("CrudeOilTank")) crudeOilTank.readFromNBT(provider, tag.getCompound("CrudeOilTank"));
        if (tag.contains("WaterTank")) waterTank.readFromNBT(provider, tag.getCompound("WaterTank"));
        if (tag.contains("MethaneTank")) methaneTank.readFromNBT(provider, tag.getCompound("MethaneTank"));
        operationTimer = tag.getInt("OperationTimer");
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
