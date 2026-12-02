package com.trd.block.entity.industrial.energy;

import com.trd.api.energy.ConnectorTier;
import com.trd.api.energy.IEnergyConnector;
import com.trd.block.basic.industrial.energy.ConnectorBlock;
import com.trd.block.entity.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public class ConnectorBlockEntity extends BlockEntity implements IEnergyConnector {

    private final Set<BlockPos> connections = new HashSet<>();

    public ConnectorBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.CONNECTOR_BE.get(), pos, state);
    }

    public ConnectorTier getTier() {
        if (getBlockState().getBlock() instanceof ConnectorBlock cb) return cb.tier;
        // Резервный вариант, если что-то пошло не так
        return new ConnectorTier(16, 1, 0.03125f, 4, 6);
    }

    // ========== МНОЖЕСТВЕННЫЕ СОЕДИНЕНИЯ ==========

    public Set<BlockPos> getConnections() {
        return Collections.unmodifiableSet(connections);
    }

    public boolean canConnect(BlockPos other) {
        if (connections.contains(other)) return false; // Уже подключен
        return connections.size() < getTier().maxConnections();
    }

    public void connectTo(BlockPos other) {
        if (!canConnect(other)) return;
        this.connections.add(other);
        setChanged();
        syncToClient();

        if (level != null && !level.isClientSide) {
            com.trd.api.energy.EnergyNetworkManager manager = com.trd.api.energy.EnergyNetworkManager.get((net.minecraft.server.level.ServerLevel) level);
            manager.addNode(worldPosition);
            manager.mergeP2PConnections(worldPosition, this.connections);
        }
    }

    public void disconnect(BlockPos other) {
        if (this.connections.remove(other)) {
            setChanged();
            syncToClient();

            if (level != null && !level.isClientSide) {
                com.trd.api.energy.EnergyNetworkManager manager = com.trd.api.energy.EnergyNetworkManager.get((net.minecraft.server.level.ServerLevel) level);
                manager.removeNode(worldPosition);
                manager.addNode(worldPosition);

                manager.removeNode(other);
                manager.addNode(other);
            }
        }
    }

    public void onRemoved() {
        if (level != null && !level.isClientSide) {
            // Копируем сет, чтобы избежать ConcurrentModificationException
            Set<BlockPos> copies = new HashSet<>(connections);
            for (BlockPos otherPos : copies) {
                BlockEntity otherBe = level.getBlockEntity(otherPos);
                if (otherBe instanceof ConnectorBlockEntity otherConn) {
                    otherConn.disconnect(this.worldPosition); // Отключаем тот конец от нас
                }
            }
            connections.clear();
        }
    }

    // ========== ТОЧКА КРЕПЛЕНИЯ ПРОВОДА ==========

    public Vec3 getWireAttachmentPoint() {
        Direction facing = getBlockState().getValue(ConnectorBlock.FACING);
        double heightOffset = getTier().height() / 16.0;
        double offsetFromCenter = 0.5 - heightOffset;

        // Сдвигаем точку контакта внутрь коннектора: 1.5 пикселя для малого, 2 пикселя для среднего/большого
        double outwardOffset;
        if (getTier().maxLength() <= 16) {
            outwardOffset = -(1.5 / 16.0) - 0.01; // Малый коннектор
        } else {
            outwardOffset = -(2.0 / 16.0); // Средний и большой
        }

        double lx = 0.5 - offsetFromCenter * facing.getStepX() + outwardOffset * facing.getStepX();
        double ly = 0.5 - offsetFromCenter * facing.getStepY() + outwardOffset * facing.getStepY();
        double lz = 0.5 - offsetFromCenter * facing.getStepZ() + outwardOffset * facing.getStepZ();

        return new Vec3(
                worldPosition.getX() + lx,
                worldPosition.getY() + ly,
                worldPosition.getZ() + lz
        );
    }

    // ========== IEnergyConnector ==========

    @Override
    public boolean canConnectEnergy(Direction side) {
        BlockState state = getBlockState();
        if (!state.hasProperty(ConnectorBlock.FACING)) return false;
        Direction facing = state.getValue(ConnectorBlock.FACING);
        return side == facing.getOpposite();
    }

    // ========== Capabilities ==========
    @Nullable
    public IEnergyConnector getEnergyConnector(@Nullable Direction side) {
        if (side == null || canConnectEnergy(side)) {
            return this;
        }
        return null;
    }


    // ========== NBT & RenderBox ==========

    @Override
    protected void saveAdditional(CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        super.saveAdditional(tag, provider);

        ListTag connectionsList = new ListTag();
        for (BlockPos pos : connections) {
            CompoundTag posTag = new CompoundTag();
            posTag.putInt("X", pos.getX());
            posTag.putInt("Y", pos.getY());
            posTag.putInt("Z", pos.getZ());
            connectionsList.add(posTag);
        }
        tag.put("Connections", connectionsList);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, net.minecraft.core.HolderLookup.Provider provider) {
        super.loadAdditional(tag, provider);

        connections.clear();
        if (tag.contains("Connections", 9)) {
            ListTag connectionsList = tag.getList("Connections", 10);
            for (int i = 0; i < connectionsList.size(); i++) {
                CompoundTag posTag = connectionsList.getCompound(i);
                connections.add(new BlockPos(
                        posTag.getInt("X"),
                        posTag.getInt("Y"),
                        posTag.getInt("Z")
                ));
            }
        }
    }

    public AABB getRenderBoundingBox() {
        if (!connections.isEmpty()) {
            AABB box = new AABB(worldPosition);
            for (BlockPos pos : connections) {
                box = box.minmax(new AABB(pos));
            }
            return box.inflate(1.0);
        }
        return new AABB(worldPosition);
    }

    // ========== Синхронизация с клиентом ==========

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

    private void syncToClient() {
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }

    // ========== Интеграция с сетью ==========

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && !level.isClientSide) {
            com.trd.api.energy.EnergyNetworkManager manager = com.trd.api.energy.EnergyNetworkManager.get(
                    (net.minecraft.server.level.ServerLevel) level);
            manager.refreshNode(worldPosition);
            manager.mergeP2PConnections(worldPosition, this.connections);
        }
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level != null && !level.isClientSide) {
            level.invalidateCapabilities(worldPosition);
            com.trd.api.energy.EnergyNetworkManager.get(
                    (net.minecraft.server.level.ServerLevel) level).removeNode(worldPosition);
        }
    }
}
