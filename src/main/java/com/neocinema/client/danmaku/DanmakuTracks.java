package com.neocinema.client.danmaku;

import java.util.Arrays;

final class DanmakuTracks {
    private static final long CROSSING_MS = 8_000L;
    private static final long PIN_MS = 4_200L;
    private static final int SCROLL_GAP = 14;

    private final double pixelsPerMs;
    private final long[] scrollFreeAt;
    private final long[] clearAt;

    DanmakuTracks(float width, int lanes) {
        pixelsPerMs = width / CROSSING_MS;
        scrollFreeAt = new long[lanes];
        clearAt = new long[lanes];
    }

    Slot reserve(ScreenDanmakuManager.BulletKind kind, int textWidth, long earliest, long latest) {
        boolean scrolling = kind == ScreenDanmakuManager.BulletKind.SCROLL;
        int chosen = -1;
        long starts = Long.MAX_VALUE;
        for (int i = 0; i < clearAt.length; i++) {
            int lane = kind == ScreenDanmakuManager.BulletKind.BOTTOM ? clearAt.length - 1 - i : i;
            long available = Math.max(earliest, scrolling ? scrollFreeAt[lane] : clearAt[lane]);
            if (available < starts) {
                starts = available;
                chosen = lane;
                if (starts == earliest) {
                    break;
                }
            }
        }
        if (chosen < 0 || starts > latest) {
            return null;
        }

        long ends = starts + (scrolling ? CROSSING_MS + travelTime(textWidth) : PIN_MS);
        // Equal velocity prevents overtaking once the previous bullet's tail has cleared the entrance.
        scrollFreeAt[chosen] = scrolling ? starts + travelTime(textWidth + SCROLL_GAP) : ends;
        clearAt[chosen] = Math.max(clearAt[chosen], ends);
        return new Slot(chosen, starts, ends);
    }

    void reset() {
        Arrays.fill(scrollFreeAt, 0L);
        Arrays.fill(clearAt, 0L);
    }

    float travelPixels(long elapsed) {
        return (float) (pixelsPerMs * elapsed);
    }

    private long travelTime(int pixels) {
        return (long) Math.ceil(pixels / pixelsPerMs);
    }

    record Slot(int lane, long starts, long ends) {
    }
}
