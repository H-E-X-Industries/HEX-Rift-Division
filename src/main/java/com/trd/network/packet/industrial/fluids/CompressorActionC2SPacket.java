package com.trd.network.packet.industrial.fluids;

import com.trd.main.MainRegistry;
import com.trd.multiblock.industrial.compressor.CompressorBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Пакет управления компрессором с клиента на сервер:
 * - ACTION_SET_PRESSURE_STEP (0): выбор деления давления (0..5 -> 0..250 bar)
 * - ACTION_MANUAL_START (1): ручное закрытие клапанов и старт компрессии
 */
public record CompressorActionC2SPacket(BlockPos pos, int action, int value) implements CustomPacketPayload {

    public static final int ACTION_SET_PRESSURE_STEP = 0;
    public static final int ACTION_MANUAL_START = 1;

    public static final Type<CompressorActionC2SPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "compressor_action"));

    public static final StreamCodec<FriendlyByteBuf, CompressorActionC2SPacket> STREAM_CODEC =
            StreamCodec.ofMember(CompressorActionC2SPacket::write, CompressorActionC2SPacket::new);

    public CompressorActionC2SPacket(FriendlyByteBuf buf) {
        this(buf.readBlockPos(), buf.readVarInt(), buf.readVarInt());
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeBlockPos(pos);
        buf.writeVarInt(action);
        buf.writeVarInt(value);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public void handle(IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) return;
            Level level = player.level();
            if (!level.isLoaded(pos)) return;
            if (player.distanceToSqr(pos.getCenter()) > 144.0) return;

            if (level.getBlockEntity(pos) instanceof CompressorBlockEntity compressor) {
                if (action == ACTION_SET_PRESSURE_STEP) {
                    compressor.setPressureStep(value);
                } else if (action == ACTION_MANUAL_START) {
                    compressor.triggerManualCompression();
                }
            }
        });
    }
}
