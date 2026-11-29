package com.neocinema.sync;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * NTP-style client-to-server clock offset estimator.
 * Filters ping/pong samples by minimum RTT to eliminate network jitter and system clock skew across players.
 */
public final class ClientClockSync {
    private static final int MAX_SAMPLES = 8;

    private record Sample(long rttMs, long offsetMs) {
    }

    private static final Deque<Sample> SAMPLES = new ArrayDeque<>();
    private static volatile long estimatedOffsetMs = 0L;
    private static volatile long bestRttMs = -1L;
    private static volatile boolean calibrated = false;

    private ClientClockSync() {
    }

    public static synchronized void reset() {
        SAMPLES.clear();
        estimatedOffsetMs = 0L;
        bestRttMs = -1L;
        calibrated = false;
    }

    public static synchronized void recordPong(long clientSendMs, long serverNowMs, long clientReceiveMs) {
        long rtt = Math.max(0L, clientReceiveMs - clientSendMs);
        long oneWay = rtt / 2L;
        long sampleOffset = (serverNowMs + oneWay) - clientReceiveMs;

        if (SAMPLES.size() >= MAX_SAMPLES) {
            SAMPLES.removeFirst();
        }
        SAMPLES.addLast(new Sample(rtt, sampleOffset));

        Sample best = null;
        for (Sample s : SAMPLES) {
            if (best == null || s.rttMs < best.rttMs) {
                best = s;
            }
        }
        if (best != null) {
            bestRttMs = best.rttMs;
            if (!calibrated || Math.abs(best.offsetMs - estimatedOffsetMs) > 500L) {
                estimatedOffsetMs = best.offsetMs;
            } else {
                // Smooth update (70% previous + 30% new best) to prevent micro-oscillation
                estimatedOffsetMs = Math.round(estimatedOffsetMs * 0.7D + best.offsetMs * 0.3D);
            }
            calibrated = true;
        }
    }

    /**
     * Fallback coarse initialization from a state packet before the first ping/pong completes.
     */
    public static synchronized void recordOneWayServerTimestamp(long serverNowMs) {
        if (!calibrated && serverNowMs > 0L) {
            estimatedOffsetMs = serverNowMs - System.currentTimeMillis();
        }
    }

    public static long estimatedServerTimeMs() {
        return System.currentTimeMillis() + estimatedOffsetMs;
    }

    public static long getOffsetMs() {
        return estimatedOffsetMs;
    }

    public static long getBestRttMs() {
        return bestRttMs;
    }

    public static boolean isCalibrated() {
        return calibrated;
    }
}
