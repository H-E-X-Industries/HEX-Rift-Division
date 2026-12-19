package com.trd.block.entity.industrial;

import com.trd.item.ModItems;
import com.trd.item.industrial.fluids.FluidIdentifierItem;
import com.trd.item.nature.conglomerates.ConglomerateItem;
import com.trd.item.nature.oil.OilRockChunkItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidUtil;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.fluids.capability.templates.FluidTank;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * BlockEntity оптического микроскопа.
 *
 * <p>Слоты:
 * {@code 0} — кусок (вход и выход одновременно: после анализа он же становится результатом);
 * {@code 1} — входная пипетка; {@code 2} — пустая пипетка; {@code 3} — жидкостный идентификатор.
 *
 * <p>Жидкость берётся только из пипетки и только того типа, который выставлен
 * в идентификаторе и используется каким-либо рецептом анализа.
 */
public class OpticMicroscopeBlockEntity extends BlockEntity {

    public static final int TOTAL_SLOTS = 4;
    /** Один слот: и вход, и выход. */
    public static final int ITEM_SLOT = 0;
    public static final int PIPETTE_IN_SLOT = 1;
    public static final int PIPETTE_OUT_SLOT = 2;
    public static final int IDENTIFIER_SLOT = 3;

    public static final int TANK_CAPACITY = 100;

    /** Запомненный тип жидкости (копируется с идентификатора). */
    private String storedFluidId = "";
    /** Подавляем побочные эффекты при чтении/миграции NBT. */
    private boolean loadingFromNbt = false;

    private final ItemStackHandler itemHandler = new ItemStackHandler(TOTAL_SLOTS) {
        @Override
        protected void onContentsChanged(int slot) {
            if (loadingFromNbt) return;
            setChanged();
            if (slot == ITEM_SLOT) resetProgress();
        }

        @Override
        public boolean isItemValid(int slot, @NotNull ItemStack stack) {
            return switch (slot) {
                case ITEM_SLOT -> stack.is(ModItems.CONGLOMERATE_CHUNK.get()) || stack.is(ModItems.OIL_ROCK_CHUNK.get());
                case PIPETTE_IN_SLOT -> stack.is(ModItems.PIPETTE.get());
                case IDENTIFIER_SLOT -> stack.getItem() instanceof FluidIdentifierItem;
                default -> false;
            };
        }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            // В слот куска ничего не добавляем, пока он занят
            if (slot == ITEM_SLOT && !getStackInSlot(slot).isEmpty()) return stack;
            return super.insertItem(slot, stack, simulate);
        }
    };

    public final FluidTank fluidTank = new FluidTank(TANK_CAPACITY) {
        @Override
        protected void onContentsChanged() {
            setChanged();
            if (level != null && !level.isClientSide) {
                level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
            }
        }

        @Override
        public boolean isFluidValid(FluidStack stack) {
            return !stack.isEmpty() && isValidTargetFluid(stack.getFluid());
        }
    };

    private int progress = 0;
    private int maxProgress = 0;

    public final ContainerData dataAccess = new ContainerData() {
        @Override
        public int get(int index) {
            return switch (index) {
                case 0 -> progress;
                case 1 -> maxProgress;
                case 2 -> fluidTank.getFluidAmount();
                case 3 -> TANK_CAPACITY;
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

    public OpticMicroscopeBlockEntity(BlockPos pos, BlockState state) {
        super(com.trd.block.entity.ModBlockEntities.OPTIC_MICROSCOPE_BE.get(), pos, state);
    }

    public ItemStackHandler getItemHandler() { return itemHandler; }
    public int getProgress() { return progress; }
    public int getMaxProgress() { return maxProgress; }

    /** Тип жидкости, который буфер принимает сейчас. */
    public Fluid getTargetFluid() {
        if (storedFluidId.isEmpty()) return Fluids.EMPTY;
        try {
            ResourceLocation rl = ResourceLocation.tryParse(storedFluidId);
            if (rl == null) return Fluids.EMPTY;
            Fluid fluid = BuiltInRegistries.FLUID.get(rl);
            return fluid != null ? fluid : Fluids.EMPTY;
        } catch (Exception e) {
            return Fluids.EMPTY;
        }
    }

    private boolean isValidTargetFluid(Fluid fluid) {
        return fluid != null && fluid != Fluids.EMPTY && fluid == getTargetFluid();
    }

    /** Копируем тип жидкости с идентификатора, отклоняя жидкости не из рецептов. */
    private boolean updateStoredFluid() {
        ItemStack idStack = itemHandler.getStackInSlot(IDENTIFIER_SLOT);
        if (idStack.isEmpty() || !(idStack.getItem() instanceof FluidIdentifierItem)) return false;
        String selected = FluidIdentifierItem.getSelectedFluid(idStack);
        if (selected.isEmpty() || selected.equals("none") || selected.equals(storedFluidId)) return false;
        try {
            ResourceLocation rl = ResourceLocation.tryParse(selected);
            if (rl == null) return false;
            Fluid fluid = BuiltInRegistries.FLUID.get(rl);
            if (fluid == null || fluid == Fluids.EMPTY || !OpticMicroscopeRecipes.isFluidUsed(fluid)) return false;
            storedFluidId = selected;
            setChanged();
            if (level != null && !level.isClientSide) {
                level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    // ═══════════════════ TICK ═══════════════════

    public static void serverTick(Level level, BlockPos pos, BlockState state, OpticMicroscopeBlockEntity be) {
        be.updateStoredFluid();
        be.processPipette();
        be.processAnalysis();
    }

    /** Сливаем пипетку в буфер и кладём опустошённую на выход. */
    private void processPipette() {
        ItemStack pipetteIn = itemHandler.getStackInSlot(PIPETTE_IN_SLOT);
        if (pipetteIn.isEmpty()) return;

        var sim = FluidUtil.tryEmptyContainer(pipetteIn, fluidTank, fluidTank.getSpace(), null, false);
        if (!sim.isSuccess()) return;

        ItemStack drained = sim.getResult();
        if (!canInsert(PIPETTE_OUT_SLOT, drained)) return;

        FluidUtil.tryEmptyContainer(pipetteIn, fluidTank, fluidTank.getSpace(), null, true);
        insertOrMerge(PIPETTE_OUT_SLOT, drained);
        itemHandler.getStackInSlot(PIPETTE_IN_SLOT).shrink(1);
    }

    private static boolean isAnalyzed(ItemStack stack) {
        return stack.getItem() instanceof OilRockChunkItem
                ? OilRockChunkItem.isAnalyzed(stack)
                : ConglomerateItem.isAnalyzed(stack);
    }

    /** Анализ идёт прямо в единственном слоте: по завершении кусок заменяется проанализированным. */
    private void processAnalysis() {
        ItemStack input = itemHandler.getStackInSlot(ITEM_SLOT);
        if (input.isEmpty() || isAnalyzed(input)) {
            resetProgress();
            return;
        }

        OpticMicroscopeRecipes.Recipe recipe = OpticMicroscopeRecipes.find(input);
        if (recipe == null) {
            resetProgress();
            return;
        }

        if (maxProgress == 0) {
            if (getTargetFluid() != recipe.requiredFluid().getFluid()
                    || fluidTank.getFluidAmount() < recipe.requiredFluid().getAmount()) {
                return; // ждём жидкость нужного типа
            }
            maxProgress = recipe.processTime();
            progress = 0;
        }

        progress++;
        setChanged();

        if (progress >= maxProgress) {
            fluidTank.drain(recipe.requiredFluid().copy(), IFluidHandler.FluidAction.EXECUTE);

            ItemStack analyzed = input.copy();
            if (analyzed.getItem() instanceof OilRockChunkItem) {
                OilRockChunkItem.setAnalyzed(analyzed);
            } else {
                ConglomerateItem.setAnalyzed(analyzed);
            }
            itemHandler.setStackInSlot(ITEM_SLOT, analyzed);
            resetProgress();
        }
    }

    private void resetProgress() {
        if (progress != 0 || maxProgress != 0) {
            progress = 0;
            maxProgress = 0;
            setChanged();
        }
    }

    // ═══════════════════ HELPERS ═══════════════════

    private boolean canInsert(int slot, ItemStack stack) {
        if (stack.isEmpty()) return true;
        ItemStack existing = itemHandler.getStackInSlot(slot);
        if (existing.isEmpty()) return true;
        return ItemStack.isSameItemSameComponents(existing, stack)
                && existing.getCount() + stack.getCount() <= existing.getMaxStackSize();
    }

    private void insertOrMerge(int slot, ItemStack stack) {
        ItemStack existing = itemHandler.getStackInSlot(slot);
        if (existing.isEmpty()) {
            itemHandler.setStackInSlot(slot, stack);
        } else {
            existing.grow(stack.getCount());
        }
    }

    // ═══════════════════ CAPABILITIES ═══════════════════

    /** Null side → SmartHandler (вставка во входы, извлечение из выходов). DOWN → только извлечение. */
    @Nullable
    public IItemHandler getItemHandlerForSide(@Nullable Direction side) {
        if (side == Direction.DOWN) return new ExtractOnlyHandler(itemHandler);
        return new SmartHandler(itemHandler);
    }

    // ═══════════════════ NBT ═══════════════════

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);
        tag.put("Inventory", itemHandler.serializeNBT(provider));
        fluidTank.writeToNBT(provider, tag);
        tag.putInt("Progress", progress);
        tag.putInt("MaxProgress", maxProgress);
        tag.putString("StoredFluid", storedFluidId);
    }

    @Override
    public void loadAdditional(CompoundTag tag, HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        loadingFromNbt = true;
        try {
            boolean legacy = !tag.contains("StoredFluid");
            if (tag.contains("Inventory")) itemHandler.deserializeNBT(provider, tag.getCompound("Inventory"));
            fluidTank.readFromNBT(provider, tag);

            if (legacy) {
                // Старая раскладка: 0 — кусок, 1 — выход, 2 — пипетка, 3 — пустая пипетка
                ItemStack oldItem = itemHandler.getStackInSlot(0).copy();
                ItemStack oldResult = itemHandler.getStackInSlot(1).copy();
                ItemStack oldPipetteIn = itemHandler.getStackInSlot(2).copy();
                ItemStack oldPipetteOut = itemHandler.getStackInSlot(3).copy();
                itemHandler.setStackInSlot(ITEM_SLOT, oldItem.isEmpty() ? oldResult : oldItem);
                itemHandler.setStackInSlot(PIPETTE_IN_SLOT, oldPipetteIn);
                itemHandler.setStackInSlot(PIPETTE_OUT_SLOT, oldPipetteOut);
                itemHandler.setStackInSlot(IDENTIFIER_SLOT, ItemStack.EMPTY);
                FluidStack buffered = fluidTank.getFluid();
                if (!buffered.isEmpty()) {
                    storedFluidId = BuiltInRegistries.FLUID.getKey(buffered.getFluid()).toString();
                }
            } else {
                storedFluidId = tag.getString("StoredFluid");
            }
        } finally {
            loadingFromNbt = false;
        }
        progress = tag.getInt("Progress");
        maxProgress = tag.getInt("MaxProgress");
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider provider) {
        CompoundTag tag = super.getUpdateTag(provider);
        saveAdditional(tag, provider);
        return tag;
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    /** Извлечение снизу: проанализированный кусок и пустая пипетка. */
    private static class ExtractOnlyHandler implements IItemHandler {
        private final ItemStackHandler wrapped;

        ExtractOnlyHandler(ItemStackHandler wrapped) { this.wrapped = wrapped; }

        @Override public int getSlots() { return 2; }

        private int realSlot(int index) { return index == 0 ? ITEM_SLOT : PIPETTE_OUT_SLOT; }

        @Override
        public ItemStack getStackInSlot(int index) {
            ItemStack stack = wrapped.getStackInSlot(realSlot(index));
            if (index == 0 && (!stack.isEmpty() && !isAnalyzed(stack))) return ItemStack.EMPTY;
            return stack;
        }

        @Override public ItemStack insertItem(int index, ItemStack stack, boolean simulate) { return stack; }

        @Override
        public ItemStack extractItem(int index, int amount, boolean simulate) {
            if (index == 0) {
                ItemStack stack = wrapped.getStackInSlot(ITEM_SLOT);
                if (stack.isEmpty() || !isAnalyzed(stack)) return ItemStack.EMPTY;
            }
            return wrapped.extractItem(realSlot(index), amount, simulate);
        }

        @Override public int getSlotLimit(int index) { return wrapped.getSlotLimit(realSlot(index)); }

        @Override public boolean isItemValid(int index, ItemStack stack) { return false; }
    }

    /** Бока/верх: вставка в пустой слот куска и в пипетку, извлечение — analysed + пустая пипетка. */
    private static class SmartHandler implements IItemHandler {
        private final ItemStackHandler wrapped;

        SmartHandler(ItemStackHandler wrapped) { this.wrapped = wrapped; }

        @Override public int getSlots() { return TOTAL_SLOTS; }

        @Override public ItemStack getStackInSlot(int index) {
            ItemStack stack = wrapped.getStackInSlot(index);
            if (index == ITEM_SLOT && !stack.isEmpty() && !isAnalyzed(stack)) return ItemStack.EMPTY;
            return stack;
        }

        @Override
        public ItemStack insertItem(int index, ItemStack stack, boolean simulate) {
            if (index == ITEM_SLOT && !wrapped.getStackInSlot(ITEM_SLOT).isEmpty()) return stack;
            if (index == PIPETTE_OUT_SLOT || index == IDENTIFIER_SLOT) return stack;
            return wrapped.insertItem(index, stack, simulate);
        }

        @Override
        public ItemStack extractItem(int index, int amount, boolean simulate) {
            if (index == ITEM_SLOT) {
                ItemStack stack = wrapped.getStackInSlot(ITEM_SLOT);
                if (stack.isEmpty() || !isAnalyzed(stack)) return ItemStack.EMPTY;
            } else if (index != PIPETTE_OUT_SLOT) {
                return ItemStack.EMPTY;
            }
            return wrapped.extractItem(index, amount, simulate);
        }

        @Override public int getSlotLimit(int index) { return wrapped.getSlotLimit(index); }

        @Override
        public boolean isItemValid(int index, ItemStack stack) {
            if (index == PIPETTE_OUT_SLOT || index == IDENTIFIER_SLOT) return false;
            if (index == ITEM_SLOT && !wrapped.getStackInSlot(ITEM_SLOT).isEmpty()) return false;
            return wrapped.isItemValid(index, stack);
        }
    }
}
