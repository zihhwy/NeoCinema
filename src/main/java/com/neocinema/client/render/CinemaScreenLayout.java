package com.neocinema.client.render;

import com.neocinema.sync.CinemaPlaybackState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/** Canvas coordinates relative to the screen's front face, with +X to the viewer's right. */
record CinemaScreenLayout(float left, float bottom, float right, float top) {
    private static final float INSET = 0.06F;
    static final float FRONT_OFFSET = 0.46F;
    static final float VIDEO_DEPTH = 0.009F;

    static CinemaScreenLayout canvas(CinemaPlaybackState state) {
        float halfWidth = Math.max(1, state.screenWidth()) * 0.5F;
        return new CinemaScreenLayout(-halfWidth + INSET, INSET, halfWidth - INSET,
                Math.max(1, state.screenHeight()) - INSET);
    }

    CinemaScreenLayout fit(CinemaPlaybackState state, int videoWidth, int videoHeight) {
        if (!state.keepAspectRatio() || videoWidth <= 0 || videoHeight <= 0) {
            return this;
        }
        float aspect = (float) videoWidth / videoHeight;
        float width = right - left;
        float height = top - bottom;
        float padX = Math.max(0.0F, (width - height * aspect) * 0.5F);
        float padY = Math.max(0.0F, (height - width / aspect) * 0.5F);
        return new CinemaScreenLayout(left + padX, bottom + padY, right - padX, top - padY);
    }

    Vec3 worldPoint(BlockPos pos, Direction facing, int screenWidth, double u, double v) {
        Direction localX = facing.getCounterClockWise();
        double x = left + (right - left) * u + centerShift(screenWidth);
        double y = bottom + (top - bottom) * v;
        double z = FRONT_OFFSET + VIDEO_DEPTH + 0.015;
        return Vec3.atBottomCenterOf(pos).add(localX.getStepX() * x + facing.getStepX() * z, y,
                localX.getStepZ() * x + facing.getStepZ() * z);
    }

    static float centerShift(int screenWidth) {
        return screenWidth % 2 == 0 ? -0.5F : 0.0F;
    }
}
