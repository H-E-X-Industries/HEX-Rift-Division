package com.trd.network.packet.industrial.conveyor;

import com.trd.block.entity.industrial.conveyors.ConveyorBufferBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Клик по фантомному слоту фильтра конвейерного извлекателя. */
public record UpdateConveyorBufferFilterC2SPacket(BlockPos pos, int filterIndex)
        implements net.minecraft.network.protocol.common.custom.CustomPacketPayload {

    public static final net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<UpdateConveyorBufferFilterC2SPacket> TYPE =
            new net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<>(
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(com.trd.main.MainRegistry.MOD_ID,
                            "update_conveyor_buffer_filter"));

    public static final net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, UpdateConveyorBufferFilterC2SPacket> STREAM_CODEC =
            net.minecraft.network.codec.StreamCodec.ofMember(UpdateConveyorBufferFilterC2SPacket::write,
                    UpdateConveyorBufferFilterC2SPacket::new);

    public UpdateConveyorBufferFilterC2SPacket(net.minecraft.network.RegistryFriendlyByteBuf buf) {
        this(buf.readBlockPos(), buf.readInt());
    }

    public void write(net.minecraft.network.RegistryFriendlyByteBuf buf) {
        buf.writeBlockPos(pos);
        buf.writeInt(filterIndex);
    }

    @Override
    public net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<? extends net.minecraft.network.protocol.common.custom.CustomPacketPayload> type() {
        return TYPE;
    }

    public void handle(IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer serverPlayer)) return;
            if (!(serverPlayer.level().getBlockEntity(pos) instanceof ConveyorBufferBlockEntity buffer)) return;
            if (buffer.getMode() != ConveyorBufferBlockEntity.Mode.EXTRACTOR) return;
            if (filterIndex < 0 || filterIndex >= ConveyorBufferBlockEntity.TOTAL_FILTER_SLOTS) return;
            if (serverPlayer.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > 64.0) return;

            ItemStack carried = serverPlayer.containerMenu.getCarried();
            if (!carried.isEmpty()) {
                buffer.setFilter(filterIndex, carried);
            } else {
                buffer.clearFilter(filterIndex);
            }
        });
    }
}
