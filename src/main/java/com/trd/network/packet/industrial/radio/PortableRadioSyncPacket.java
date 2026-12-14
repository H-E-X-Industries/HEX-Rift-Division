package com.trd.network.packet.industrial.radio;

import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import com.trd.main.MainRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * S2C payload synchronizing PortableRadio playback state, volume, energy, and recent URLs to nearby clients.
 */
public record PortableRadioSyncPacket(
        BlockPos pos,
        String streamUrl,
        boolean playing,
        boolean muted,
        float volume,
        int energy,
        int activeRecentIndex,
        int lowPowerLevel,
        List<String> recentUrls
) implements CustomPacketPayload {

    public static final Type<PortableRadioSyncPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "portable_radio_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PortableRadioSyncPacket> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public @NotNull PortableRadioSyncPacket decode(@NotNull RegistryFriendlyByteBuf buf) {
                    BlockPos pos = BlockPos.STREAM_CODEC.decode(buf);
                    String url = buf.readUtf(PortableRadioBlockEntity.MAX_URL_LENGTH);
                    boolean playing = buf.readBoolean();
                    boolean muted = buf.readBoolean();
                    float volume = buf.readFloat();
                    int energy = buf.readVarInt();
                    int activeRecentIndex = buf.readVarInt();
                    int lowPowerLevel = Math.max(0, Math.min(10, buf.readByte() & 0xFF));
                    int count = Math.min(PortableRadioBlockEntity.MAX_RECENT_URLS, Math.max(0, buf.readVarInt()));
                    List<String> recent = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        recent.add(buf.readUtf(PortableRadioBlockEntity.MAX_URL_LENGTH));
                    }
                    return new PortableRadioSyncPacket(pos, url, playing, muted, volume, energy, activeRecentIndex, lowPowerLevel, recent);
                }

                @Override
                public void encode(@NotNull RegistryFriendlyByteBuf buf, @NotNull PortableRadioSyncPacket pkt) {
                    BlockPos.STREAM_CODEC.encode(buf, pkt.pos);
                    buf.writeUtf(pkt.streamUrl != null ? pkt.streamUrl : "", PortableRadioBlockEntity.MAX_URL_LENGTH);
                    buf.writeBoolean(pkt.playing);
                    buf.writeBoolean(pkt.muted);
                    buf.writeFloat(pkt.volume);
                    buf.writeVarInt(pkt.energy);
                    buf.writeVarInt(pkt.activeRecentIndex);
                    buf.writeByte(Math.max(0, Math.min(10, pkt.lowPowerLevel)));
                    int count = pkt.recentUrls != null ? Math.min(PortableRadioBlockEntity.MAX_RECENT_URLS, pkt.recentUrls.size()) : 0;
                    buf.writeVarInt(count);
                    for (int i = 0; i < count; i++) {
                        String u = pkt.recentUrls.get(i);
                        buf.writeUtf(u != null ? u : "", PortableRadioBlockEntity.MAX_URL_LENGTH);
                    }
                }
            };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public void handle(IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            Level level = ctx.player().level();
            if (level != null && level.isLoaded(pos)
                    && level.getBlockEntity(pos) instanceof PortableRadioBlockEntity radio) {
                radio.applyClientSync(streamUrl, playing, muted, volume, energy, activeRecentIndex, lowPowerLevel, recentUrls);
            }
        });
    }
}
