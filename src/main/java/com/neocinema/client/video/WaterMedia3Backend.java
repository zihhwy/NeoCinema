package com.neocinema.client.video;

import com.mojang.logging.LogUtils;
import com.neocinema.NeoCinemaMod;
import com.neocinema.network.ModNetwork;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.watermedia.WaterMedia;
import org.watermedia.api.codecs.CodecsAPI;
import org.watermedia.api.player.MRL;
import org.watermedia.api.player.MediaPlayer;
import org.watermedia.api.player.PlayerAPI;
import org.watermedia.api.util.MediaQuality;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native WATERMeDIA 3.0 (FFmpeg + OpenAL + GLEngine) playback backend.
 * Optimized for smooth HTTP DASH streaming (Bilibili, YouTube, etc.) without seek-buffer stutter loops:
 * - Caps stream selection at 1080p (MediaQuality.HIGHER) & 1920x1080 downscale to avoid 4K AV1 software decode lag
 * - Respects mp.buffering() with a 5-second post-buffer stabilization window
 * - Runs all player control & sync calls asynchronously off Minecraft's client render/tick thread
 * - Uses hysteresis deadband (±500ms lock at 1.0x, ±200ms return-to-1.0x) to keep OpenAL audio clock glitch-free
 */
public final class WaterMedia3Backend {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile Thread renderThread;

    // Sync tuning constants for smooth online DASH streaming
    private static final long STABILIZE_AFTER_BUFFER_MS = 5000L;
    private static final long HARD_SEEK_COOLDOWN_MS = 6500L;
    private static final long HARD_SEEK_DRIFT_MS = 3000L;
    private static final long SOFT_NUDGE_ENTER_MS = 550L;
    private static final long SOFT_NUDGE_EXIT_MS = 180L;

    private WaterMedia3Backend() {
    }

    public static void recordRenderThread(Thread thread) {
        if (renderThread == null && thread != null) {
            renderThread = thread;
        }
    }

    public static boolean isReady() {
        try {
            return WaterMedia.loaded() && CodecsAPI.ffmpegLoaded();
        } catch (Throwable t) {
            return false;
        }
    }

    public static final class Instance {
        private final BlockPos pos;
        private final ExecutorService executor;

        private volatile MediaPlayer player;
        private ExternalGlTexture wrapperTexture;
        private ResourceLocation textureLocation;

        private volatile boolean opening = false;
        private volatile boolean playbackError = false;
        private volatile boolean reportedDuration = false;
        private final AtomicBoolean disposed = new AtomicBoolean(false);
        private final AtomicBoolean syncTaskInFlight = new AtomicBoolean(false);

        private volatile long lastBufferOrSeekWallMs = 0L;
        private volatile float currentSpeed = 1.0f;
        private volatile int lastVolume = -1;
        private volatile boolean lastRepeat = false;
        private int tickThrottle = 0;

        public Instance(BlockPos pos, ExecutorService executor) {
            this.pos = pos;
            this.executor = executor;
        }

        public void openAsync(String effectiveUrl, CinemaPlaybackState initialState, long ignoredInitialMs) {
            closeCurrentAsync();
            this.opening = true;
            this.playbackError = false;
            this.reportedDuration = false;
            this.currentSpeed = 1.0f;
            this.lastVolume = -1;
            this.lastRepeat = initialState.loop();
            this.lastBufferOrSeekWallMs = System.currentTimeMillis();

            this.executor.execute(() -> {
                if (disposed.get()) return;
                try {
                    Thread glThread = renderThread;
                    if (glThread == null) {
                        Minecraft mc = Minecraft.getInstance();
                        mc.submit(() -> renderThread = Thread.currentThread()).join();
                        glThread = renderThread;
                    }
                    final Thread finalGlThread = glThread;

                    MRL mrl = PlayerAPI.mrl(effectiveUrl);
                    mrl.await(25_000L);
                    if (disposed.get()) return;

                    if (mrl.sourceCount() <= 0) {
                        LOGGER.warn("[NeoCinema] WATERMeDIA 3.0 could not find playable sources for {}", effectiveUrl);
                        playbackError = true;
                        opening = false;
                        return;
                    }

                    Minecraft mc = Minecraft.getInstance();
                    MediaPlayer mp = PlayerAPI.player(
                            mrl,
                            () -> PlayerAPI.glEngine(finalGlThread, mc),
                            PlayerAPI::alEngine
                    );
                    if (mp == null) {
                        playbackError = true;
                        opening = false;
                        return;
                    }

                    // Prefer 1080p max quality & cap decode buffer at 1920x1080 to avoid 4K/AV1 decode lag on Bilibili/YouTube
                    try {
                        mp.quality(MediaQuality.HIGHER);
                        mp.scale(1920, 1080);
                    } catch (Exception ignored) {
                    }

                    mp.repeat(initialState.loop());

                    // Recompute fresh target timestamp AFTER MRL resolution finished!
                    long freshTargetMs = initialState.computePositionMs(ClientClockSync.estimatedServerTimeMs());
                    if (initialState.playing()) {
                        mp.start();
                    } else {
                        mp.startPaused();
                    }

                    // Only seek on initial start if the stream has already been playing for > 4 seconds (late joiner / mid-video).
                    // When everyone starts a fresh video together, skipping an immediate HTTP Range re-seek prevents a 2s startup stall!
                    if (freshTargetMs > 4000L && mp.canSeek() && !mp.live()) {
                        mp.seek(freshTargetMs);
                    }

                    this.lastBufferOrSeekWallMs = System.currentTimeMillis();
                    this.player = mp;
                    this.opening = false;
                } catch (Throwable t) {
                    LOGGER.error("[NeoCinema] WATERMeDIA 3.0 failed opening {}", effectiveUrl, t);
                    this.playbackError = true;
                    this.opening = false;
                }
            });
        }

        public void tickSyncAndAudio(CinemaPlaybackState state, int targetVolumePercent) {
            if (disposed.get() || opening) {
                return;
            }
            MediaPlayer mp = this.player;
            if (mp == null) {
                return;
            }
            if (mp.error()) {
                this.playbackError = true;
                return;
            }

            // Throttle sync checks to once every 10 ticks (0.5s) and run off-thread so client FPS stays 100% smooth
            tickThrottle++;
            int clampedVol = Mth.clamp(targetVolumePercent, 0, 100);
            boolean volChanged = Math.abs(clampedVol - lastVolume) >= 2 || (clampedVol == 0 && lastVolume != 0);

            if (tickThrottle < 10 && !volChanged && state.playing() == mp.playing()) {
                return;
            }
            tickThrottle = 0;

            if (!syncTaskInFlight.compareAndSet(false, true)) {
                return;
            }

            this.executor.execute(() -> {
                try {
                    runOffThreadSync(mp, state, clampedVol);
                } catch (Exception ignored) {
                } finally {
                    syncTaskInFlight.set(false);
                }
            });
        }

        private void runOffThreadSync(MediaPlayer mp, CinemaPlaybackState state, int clampedVol) {
            if (disposed.get() || this.player != mp) {
                return;
            }

            if (Math.abs(clampedVol - lastVolume) >= 2 || (clampedVol == 0 && lastVolume != 0)) {
                lastVolume = clampedVol;
                mp.volume(clampedVol);
            }

            if (state.loop() != lastRepeat) {
                lastRepeat = state.loop();
                mp.repeat(state.loop());
            }

            long nowWall = System.currentTimeMillis();

            // CRITICAL: Never disturb FFmpeg while it is opening, waiting, or buffering network packets!
            if (mp.waiting() || mp.loading() || mp.buffering()) {
                lastBufferOrSeekWallMs = nowWall;
                return;
            }

            long dur = mp.duration();
            if (!reportedDuration && dur > 0L && dur != MediaPlayer.NO_DURATION && state.durationMs() <= 0L && !mp.live()) {
                reportedDuration = true;
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.reportDuration(pos, dur));
            }

            long targetMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());

            if (!state.playing()) {
                if (mp.playing()) {
                    applySpeed(mp, 1.0f);
                    mp.pause(true);
                }
                if (mp.canSeek() && !mp.live()
                        && nowWall - lastBufferOrSeekWallMs > 2000L
                        && Math.abs(mp.time() - targetMs) > 600L) {
                    lastBufferOrSeekWallMs = nowWall;
                    mp.seek(targetMs);
                }
                return;
            }

            // State is playing
            if (mp.paused() || mp.ended() || mp.stopped()) {
                if (state.loop() && mp.ended()) {
                    lastBufferOrSeekWallMs = nowWall;
                    mp.seek(targetMs);
                    mp.resume();
                } else if (dur <= 0L || dur == MediaPlayer.NO_DURATION || targetMs < dur - 800L) {
                    lastBufferOrSeekWallMs = nowWall;
                    mp.pause(false);
                    mp.resume();
                }
                return;
            }

            // Let stream play completely untouched at 1.0x during the 5s post-buffer stabilization window!
            if (mp.live() || !mp.canSeek() || nowWall - lastBufferOrSeekWallMs < STABILIZE_AFTER_BUFFER_MS) {
                return;
            }

            long actualMs = mp.time();
            if (actualMs < 0L) {
                return;
            }

            long driftMs = actualMs - targetMs; // >0 client ahead, <0 client behind
            long absDrift = Math.abs(driftMs);

            if (absDrift > HARD_SEEK_DRIFT_MS) {
                if (nowWall - lastBufferOrSeekWallMs >= HARD_SEEK_COOLDOWN_MS) {
                    lastBufferOrSeekWallMs = nowWall;
                    applySpeed(mp, 1.0f);
                    mp.seek(targetMs);
                }
            } else if (absDrift > SOFT_NUDGE_ENTER_MS && mp.canSpeed()) {
                // Very gentle ±3% rate adjustment (imperceptible pitch/audio shift, zero stutter)
                applySpeed(mp, driftMs < 0 ? 1.03f : 0.97f);
            } else if (absDrift <= SOFT_NUDGE_EXIT_MS) {
                applySpeed(mp, 1.0f);
            }
        }

        private void applySpeed(MediaPlayer mp, float desired) {
            if (Math.abs(currentSpeed - desired) > 0.005f) {
                currentSpeed = desired;
                mp.speed(desired);
            }
        }

        public ResourceLocation updateAndGetTextureOnRenderThread() {
            if (disposed.get()) {
                return null;
            }
            MediaPlayer mp = this.player;
            if (mp == null) {
                return null;
            }
            mp.displayTime(System.nanoTime());
            long texId = mp.texture();
            if (texId == MediaPlayer.NO_TEXTURE || texId <= 0L) {
                return null;
            }
            if (wrapperTexture == null || textureLocation == null) {
                wrapperTexture = new ExternalGlTexture();
                ResourceLocation loc = ResourceLocation.fromNamespaceAndPath(
                        NeoCinemaMod.MOD_ID,
                        "wm_screen_" + Long.toUnsignedString(pos.asLong(), 16)
                );
                Minecraft.getInstance().getTextureManager().register(loc, wrapperTexture);
                textureLocation = loc;
            }
            wrapperTexture.bindExternalId((int) texId);
            return textureLocation;
        }

        public int getVideoWidth() {
            MediaPlayer mp = this.player;
            if (mp == null) return 0;
            int w = mp.width();
            return w > 0 ? w : 0;
        }

        public int getVideoHeight() {
            MediaPlayer mp = this.player;
            if (mp == null) return 0;
            int h = mp.height();
            return h > 0 ? h : 0;
        }

        public boolean hasError() {
            return playbackError;
        }

        public void closeCurrentAsync() {
            MediaPlayer old = this.player;
            this.player = null;
            this.opening = false;
            if (old != null) {
                this.executor.execute(() -> {
                    try {
                        old.release();
                    } catch (Exception ignored) {
                    }
                });
            }
        }

        public void dispose() {
            if (!disposed.compareAndSet(false, true)) {
                return;
            }
            closeCurrentAsync();
            Minecraft.getInstance().execute(() -> {
                if (textureLocation != null) {
                    try {
                        Minecraft.getInstance().getTextureManager().release(textureLocation);
                    } catch (Exception ignored) {
                    }
                    textureLocation = null;
                }
                if (wrapperTexture != null) {
                    wrapperTexture.close();
                    wrapperTexture = null;
                }
            });
        }
    }
}
