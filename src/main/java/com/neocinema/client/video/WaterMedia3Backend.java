package com.neocinema.client.video;

import com.mojang.logging.LogUtils;
import com.neocinema.NeoCinemaMod;
import com.neocinema.config.NeoCinemaConfig;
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

import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native WATERMeDIA 3.0 (FFmpeg + OpenAL + GLEngine) playback backend.
 * Zero VLC installation required on client PCs — works out-of-the-box with WATERMeDIA 3.0 + WATERMeDIA: Binaries.
 * Isolated in its own class so NeoCinema only loads org.watermedia.* classes when ModList reports "watermedia" loaded.
 */
public final class WaterMedia3Backend {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile Thread renderThread;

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

        private long startWallMs = 0L;
        private long lastHardSeekWallMs = 0L;
        private float currentSpeed = 1.0f;
        private int lastVolume = -1;

        public Instance(BlockPos pos, ExecutorService executor) {
            this.pos = pos;
            this.executor = executor;
        }

        public void openAsync(String effectiveUrl, CinemaPlaybackState state, long initialTargetMs) {
            closeCurrentAsync();
            this.opening = true;
            this.playbackError = false;
            this.reportedDuration = false;
            this.currentSpeed = 1.0f;
            this.lastVolume = -1;
            this.startWallMs = System.currentTimeMillis();
            this.lastHardSeekWallMs = this.startWallMs;

            this.executor.execute(() -> {
                if (disposed.get()) return;
                try {
                    Thread glThread = renderThread;
                    if (glThread == null) {
                        // Fallback: capture render thread via Minecraft.getInstance().execute
                        Minecraft mc = Minecraft.getInstance();
                        mc.submit(() -> renderThread = Thread.currentThread()).join();
                        glThread = renderThread;
                    }
                    final Thread finalGlThread = glThread;

                    MRL mrl = PlayerAPI.mrl(effectiveUrl);
                    mrl.await(20_000L);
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

                    mp.repeat(state.loop());
                    if (state.playing()) {
                        mp.start();
                    } else {
                        mp.startPaused();
                    }
                    if (initialTargetMs > 400L && mp.canSeek()) {
                        mp.seek(initialTargetMs);
                    }
                    this.player = mp;
                    this.startWallMs = System.currentTimeMillis();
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

            // Apply 3D spatial attenuated volume (0..100)
            int clampedVol = Mth.clamp(targetVolumePercent, 0, 100);
            if (Math.abs(clampedVol - lastVolume) >= 2 || (clampedVol == 0 && lastVolume != 0)) {
                lastVolume = clampedVol;
                mp.volume(clampedVol);
            }

            mp.repeat(state.loop());

            if (mp.waiting() || mp.loading()) {
                return;
            }

            long dur = mp.duration();
            if (!reportedDuration && dur > 0L && dur != MediaPlayer.NO_DURATION && state.durationMs() <= 0L && !mp.live()) {
                reportedDuration = true;
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.reportDuration(pos, dur));
            }

            long nowWall = System.currentTimeMillis();
            long targetMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());

            if (!state.playing()) {
                if (mp.playing()) {
                    mp.pause(true);
                }
                if (mp.canSeek() && nowWall - lastHardSeekWallMs > 1200L && Math.abs(mp.time() - targetMs) > 300L) {
                    lastHardSeekWallMs = nowWall;
                    mp.seek(targetMs);
                }
                return;
            }

            // State is playing
            if (mp.paused() || mp.ended() || mp.stopped()) {
                if (state.loop() && mp.ended()) {
                    mp.seek(targetMs);
                    mp.resume();
                } else if (dur <= 0L || dur == MediaPlayer.NO_DURATION || targetMs < dur - 600L) {
                    mp.pause(false);
                    mp.resume();
                }
                return;
            }

            if (mp.live() || !mp.canSeek() || nowWall - startWallMs < 1200L) {
                return;
            }

            long actualMs = mp.time();
            if (actualMs < 0L) {
                return;
            }

            long driftMs = actualMs - targetMs;
            int softThreshold = NeoCinemaConfig.CLIENT.softSyncDriftMs.get();
            int hardThreshold = NeoCinemaConfig.CLIENT.hardSeekDriftMs.get();

            if (Math.abs(driftMs) > hardThreshold) {
                if (nowWall - lastHardSeekWallMs >= 2200L) {
                    lastHardSeekWallMs = nowWall;
                    applySpeed(mp, 1.0f);
                    mp.seek(targetMs);
                }
            } else if (driftMs < -softThreshold && mp.canSpeed()) {
                applySpeed(mp, 1.05f);
            } else if (driftMs > softThreshold && mp.canSpeed()) {
                applySpeed(mp, 0.95f);
            } else {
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
