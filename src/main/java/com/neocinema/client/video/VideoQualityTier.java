package com.neocinema.client.video;

import com.neocinema.config.NeoCinemaConfig;

enum VideoQualityTier {
    HD(1280, 720),
    FULL_HD(1920, 1080),
    UHD(3840, 2160);

    final int maxWidth;
    final int maxHeight;

    VideoQualityTier(int maxWidth, int maxHeight) {
        this.maxWidth = maxWidth;
        this.maxHeight = maxHeight;
    }

    static VideoQualityTier resolve(String syncedTier) {
        String tier = syncedTier == null || syncedTier.isBlank()
                ? NeoCinemaConfig.CLIENT.preferredQuality.get() : syncedTier;
        if ("720P".equalsIgnoreCase(tier)) {
            return HD;
        }
        return "4K".equalsIgnoreCase(tier) ? UHD : FULL_HD;
    }
}
