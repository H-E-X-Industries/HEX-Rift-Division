package com.trd.client.audio;

import net.minecraft.core.BlockPos;

/**
 * Isolated client-only bridge called from common BlockEntity/Packet code strictly behind Dist.CLIENT guards.
 */
public final class PortableRadioClientHooks {
    private PortableRadioClientHooks() {}

    public static void onRadioLoadedOrSynced(BlockPos pos) {
        PortableRadioAudioManager.trackRadio(pos);
    }

    public static void onRadioRemoved(BlockPos pos) {
        PortableRadioAudioManager.untrackRadio(pos);
    }
}
