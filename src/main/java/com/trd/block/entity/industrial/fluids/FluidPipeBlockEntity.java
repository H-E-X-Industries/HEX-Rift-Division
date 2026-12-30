package com.trd.block.entity.industrial.fluids;

import com.trd.api.industiral.fluids.system.FluidNetworkManager;
import com.trd.block.entity.ModBlockEntities;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.client.model.data.ModelProperty;

public class FluidPipeBlockEntity extends BlockEntity {

    public static final ModelProperty<Fluid> FLUID_PROP = new ModelProperty<>();
    private Fluid filterFluid = Fluids.EMPTY;
    private boolean hasFlowed = false;
    /** 6-битная маска отключённых отвёрткой сторон трубы (бит 1 << Direction.ordinal()). */
    private byte blockedSides = 0;

    public FluidPipeBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.FLUID_PIPE_BE.get(), pos, state);
    }

    // Позволяет подклассам (напр. PaintablePipeBlockEntity) задать свой тип BE,
    // сохраняя всю логику жидкостной сети и коннектов.
    protected FluidPipeBlockEntity(net.minecraft.world.level.block.entity.BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    // ==========================================
    // ЛОГИКА ЖИДКОСТНОЙ СЕТИ (БЕЗ ТИКОВ!)
    // ==========================================
    @Override
    public void onLoad() {
        super.onLoad();
        if (this.level != null && !this.level.isClientSide) {
            FluidNetworkManager manager = FluidNetworkManager.get((ServerLevel) this.level);
            // reanchorNode вместо ensureNodeConnected: узел мог быть привязан к
            // устаревшей сети, собранной rebuildAllNetworks при выгруженном чанке.
            // ensureNodeConnected налепил бы на сеть network != null, а пересоединить
            // не стал бы. Перестройка при каждой загрузке чанка даёт строго
            // актуальные соединения по соседям и фильтрам.
            manager.reanchorNode(this.getBlockPos());
        }
    }

    // ==========================================
    // ЛОГИКА ФИЛЬТРА И РЕНДЕРА
    // ==========================================
    public void setFilterFluid(Fluid fluid) {
        this.filterFluid = fluid;
        this.setChanged();
        this.requestModelDataUpdate();
        if (this.level != null && !this.level.isClientSide) {
            this.level.sendBlockUpdated(this.getBlockPos(), this.getBlockState(), this.getBlockState(), 3);
        }
    }

    public Fluid getFilterFluid() {
        return filterFluid;
    }

    @Override
    public ModelData getModelData() {
        return ModelData.builder()
                .with(FLUID_PROP, this.filterFluid)
                .build();
    }

    public boolean hasFlowed() {
        return hasFlowed;
    }

    public void setHasFlowed(boolean hasFlowed) {
        if (this.hasFlowed != hasFlowed) {
            this.hasFlowed = hasFlowed;
            this.setChanged();
            if (this.level != null && !this.level.isClientSide) {
                // Отправляем пакет клиенту, чтобы он начал рисовать пузырьки
                this.level.sendBlockUpdated(this.getBlockPos(), this.getBlockState(), this.getBlockState(), 3);
            }
        }
    }

    // ==========================================
    // БЛОКИРОВКА СТОРОН ОТВЁРТКОЙ
    // ==========================================
    public boolean isSideBlocked(Direction dir) {
        if (dir == null) return false;
        return (this.blockedSides & (1 << dir.ordinal())) != 0;
    }

    public void setSideBlocked(Direction dir, boolean blocked) {
        if (dir == null) return;
        byte next = blocked
                ? (byte) (this.blockedSides | (1 << dir.ordinal()))
                : (byte) (this.blockedSides & ~(1 << dir.ordinal()));
        if (next != this.blockedSides) {
            this.blockedSides = next;
            this.setChanged();
            if (this.level != null && !this.level.isClientSide) {
                this.level.sendBlockUpdated(this.getBlockPos(), this.getBlockState(), this.getBlockState(), 3);
            }
        }
    }

    public boolean hasBlockedSides() {
        return this.blockedSides != 0;
    }

    public void clearBlockedSides() {
        if (this.blockedSides != 0) {
            this.blockedSides = 0;
            this.setChanged();
            if (this.level != null && !this.level.isClientSide) {
                this.level.sendBlockUpdated(this.getBlockPos(), this.getBlockState(), this.getBlockState(), 3);
            }
        }
    }

    public byte getBlockedSidesMask() {
        return this.blockedSides;
    }

    // ==========================================
    // СОХРАНЕНИЕ И ПАКЕТЫ (NBT)
    // ==========================================
    @Override
    protected void saveAdditional(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);
        net.minecraft.resources.ResourceLocation fluidKey = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(filterFluid);
        tag.putString("FilterFluid", fluidKey == null ? "minecraft:empty" : fluidKey.toString());
        tag.putBoolean("HasFlowed", this.hasFlowed);
        if (this.blockedSides != 0) {
            tag.putByte("BlockedSides", this.blockedSides);
        }
    }

    @Override
    protected void loadAdditional(net.minecraft.nbt.CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);
        if (tag.contains("FilterFluid")) {
            net.minecraft.resources.ResourceLocation fluidKey = net.minecraft.resources.ResourceLocation.tryParse(tag.getString("FilterFluid"));
            this.filterFluid = fluidKey != null ? net.minecraft.core.registries.BuiltInRegistries.FLUID.get(fluidKey) : Fluids.EMPTY;
            if (this.filterFluid == null) this.filterFluid = Fluids.EMPTY;
        } else {
            this.filterFluid = Fluids.EMPTY;
        }
        this.hasFlowed = tag.getBoolean("HasFlowed");
        this.blockedSides = tag.contains("BlockedSides") ? tag.getByte("BlockedSides") : 0;
        this.requestModelDataUpdate();
    }

    @Override
    public CompoundTag getUpdateTag(net.minecraft.core.HolderLookup.Provider provider) {
        CompoundTag tag = super.getUpdateTag(provider);
        saveAdditional(tag, provider);
        return tag;
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public void onDataPacket(Connection connection, ClientboundBlockEntityDataPacket pkt, net.minecraft.core.HolderLookup.Provider provider) {
        super.onDataPacket(connection, pkt, provider);
        CompoundTag tag = pkt.getTag();
        if (tag != null) {
            loadAdditional(tag, provider);
        }
        if (this.level != null && this.level.isClientSide) {
            this.requestModelDataUpdate();
            this.level.sendBlockUpdated(this.getBlockPos(), this.getBlockState(), this.getBlockState(), 11);
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc.levelRenderer != null) {
                    mc.levelRenderer.setSectionDirtyWithNeighbors(
                            SectionPos.blockToSectionCoord(getBlockPos().getX()),
                            SectionPos.blockToSectionCoord(getBlockPos().getY()),
                            SectionPos.blockToSectionCoord(getBlockPos().getZ())
                    );
                }
            } catch (Throwable ignored) {}
        }
    }

    @Override
    public void handleUpdateTag(CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        super.handleUpdateTag(tag, provider);
        loadAdditional(tag, provider);
        if (this.level != null && this.level.isClientSide) {
            this.requestModelDataUpdate();
            this.level.sendBlockUpdated(this.getBlockPos(), this.getBlockState(), this.getBlockState(), 11);
            try {
                Minecraft mc = Minecraft.getInstance();
                if (mc.levelRenderer != null) {
                    mc.levelRenderer.setSectionDirtyWithNeighbors(
                            SectionPos.blockToSectionCoord(getBlockPos().getX()),
                            SectionPos.blockToSectionCoord(getBlockPos().getY()),
                            SectionPos.blockToSectionCoord(getBlockPos().getZ())
                    );
                }
            } catch (Throwable ignored) {}
        }
    }
}
