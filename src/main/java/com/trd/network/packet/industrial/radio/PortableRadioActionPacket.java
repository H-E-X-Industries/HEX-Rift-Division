package com.trd.network.packet.industrial.radio;

import com.trd.block.entity.industrial.radio.PortableRadioBlockEntity;
import com.trd.main.MainRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * C2S payload sent from PortableRadioScreen to control playback/volume/mute on the server.
 */
public record PortableRadioActionPacket(
        BlockPos pos,
        byte action,
        String url,
        float volume
) implements CustomPacketPayload {

    public static final byte ACTION_PLAY = 0;
    public static final byte ACTION_STOP = 1;
    public static final byte ACTION_SET_VOLUME = 2;
    public static final byte ACTION_TOGGLE_MUTE = 3;
    public static final byte ACTION_DELETE_RECENT = 4;

    private static final Logger LOGGER = LoggerFactory.getLogger("TRD-PortableRadio");

    public static final Type<PortableRadioActionPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(MainRegistry.MOD_ID, "portable_radio_action"));

    public static final StreamCodec<RegistryFriendlyByteBuf, PortableRadioActionPacket> STREAM_CODEC =
            StreamCodec.composite(
                    BlockPos.STREAM_CODEC, PortableRadioActionPacket::pos,
                    ByteBufCodecs.BYTE, PortableRadioActionPacket::action,
                    ByteBufCodecs.stringUtf8(PortableRadioBlockEntity.MAX_URL_LENGTH), PortableRadioActionPacket::url,
                    ByteBufCodecs.FLOAT, PortableRadioActionPacket::volume,
                    PortableRadioActionPacket::new
            );

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public void handle(IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            Player player = ctx.player();
            Level level = player.level();
            if (!level.isLoaded(pos)) {
                if (action == ACTION_PLAY) {
                    LOGGER.warn("[PortableRadio] Dropped ACTION_PLAY at {} (chunk not loaded) url='{}'", pos, url);
                }
                return;
            }
            // Server reach distance validation (8 blocks max)
            double distSq = player.distanceToSqr(Vec3.atCenterOf(pos));
            if (distSq > 64.0) {
                if (action == ACTION_PLAY) {
                    LOGGER.warn("[PortableRadio] Dropped ACTION_PLAY at {} (out of reach: distSq={}) url='{}'", pos, distSq, url);
                }
                return;
            }

            if (level.getBlockEntity(pos) instanceof PortableRadioBlockEntity radio) {
                switch (action) {
                    case ACTION_PLAY -> radio.handlePlayAction(url);
                    case ACTION_STOP -> radio.handleStopAction();
                    case ACTION_SET_VOLUME -> radio.handleSetVolumeAction(volume);
                    case ACTION_TOGGLE_MUTE -> radio.handleToggleMuteAction();
                    case ACTION_DELETE_RECENT -> radio.handleDeleteRecentAction(url);
                    default -> {}
                }
            } else if (action == ACTION_PLAY) {
                LOGGER.warn("[PortableRadio] Dropped ACTION_PLAY at {} (no PortableRadioBlockEntity found) url='{}'", pos, url);
            }
        });
    }
}
