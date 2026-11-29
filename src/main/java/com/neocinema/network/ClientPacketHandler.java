package com.neocinema.network;

import com.neocinema.sync.CinemaPlaybackState;
import net.minecraft.core.BlockPos;

import java.util.List;

/**
 * Dist-safe callback interface registered on the physical client during client initialization.
 * Keeps all net.minecraft.client.* imports out of common/server packet classes.
 */
public interface ClientPacketHandler {
    void onStateSync(BlockPos pos, CinemaPlaybackState state, long serverNowMs);

    void onOpenGui(BlockPos pos, CinemaPlaybackState state, List<String> localFiles);

    void onLocalFilesList(BlockPos pos, List<String> localFiles);

    void onSharedBiliSync(boolean active, String accountName, String vipLabel, String cookie);

    void onBroadcastDanmaku(BlockPos pos, String senderName, String content, int rgbColor);
}
