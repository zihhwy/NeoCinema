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
import org.watermedia.api.platform.Platform;
import org.watermedia.api.platform.PlatformAPI;
import org.watermedia.api.platform.PlatformException;
import org.watermedia.api.player.MRL;
import org.watermedia.api.player.MediaPlayer;
import org.watermedia.api.player.PlayerAPI;
import org.watermedia.api.util.HttpHeaders;
import org.watermedia.api.util.MediaQuality;
import org.watermedia.api.util.MediaType;
import org.watermedia.api.util.Metadata;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Native WATERMeDIA 3.0 (FFmpeg + OpenAL + GLEngine) playback backend.
 * Supports:
 * - Bilibili Live, YouTube Live, Twitch, HLS (.m3u8) & RTMP live broadcasts
 * - Synchronized multi-player playback speed (0.25x .. 3.0x) with relative ±3% PLL drift nudging
 * - Smooth buffering-aware VOD playback without seek stutter loops
 */
public final class WaterMedia3Backend {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static volatile Thread renderThread;
    private static final AtomicBoolean LIVE_PLATFORM_REGISTERED = new AtomicBoolean(false);
    private static volatile String lastPlatformError = "";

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
            boolean ok = WaterMedia.loaded() && CodecsAPI.ffmpegLoaded();
            if (ok && LIVE_PLATFORM_REGISTERED.compareAndSet(false, true)) {
                registerNeoCinemaLivePlatform();
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Registers a custom WATERMeDIA Platform for https://neocinema.live/bilibili/<roomId> so that
     * Bilibili Live streams receive mandatory Referer + User-Agent + Cookie headers inside FFDecoder!
     */
    private static void registerNeoCinemaLivePlatform() {
        try {
            PlatformAPI.register(new Platform() {
                @Override
                public String name() {
                    return "NeoCinemaBiliLive";
                }

                @Override
                public Resolution resolve(URI uri) throws PlatformException {
                    if (uri == null || uri.getHost() == null || !uri.getHost().equalsIgnoreCase("neocinema.live")) {
                        return null;
                    }
                    try {
                        lastPlatformError = "";
                        LiveStreamResolver.Result r = LiveStreamResolver.resolveBilibiliRoom(uri.toString());
                        HttpHeaders headers = new HttpHeaders()
                                .set("User-Agent", r.userAgent())
                                .set("Referer", r.referer())
                                .set("Origin", "https://live.bilibili.com")
                                .set("Accept", "*/*");
                        if (r.cookie() != null && !r.cookie().isBlank()) {
                            headers.set("Cookie", r.cookie());
                        }
                        Source source = new Source(
                                MediaType.VIDEO,
                                null,
                                new Metadata(r.title(), null, null, 0L, null),
                                headers,
                                List.of(new Quality(URI.create(r.url()), 1920, 1080)),
                                null,
                                null
                        );
                        return new Resolution(Instant.now().plus(Duration.ofMinutes(5)), source);
                    } catch (LiveStreamResolver.LiveResolveException e) {
                        lastPlatformError = e.getMessage();
                        throw new PlatformException("NeoCinemaBiliLive", e.getMessage());
                    } catch (Exception e) {
                        lastPlatformError = "B站直播解析异常: " + e.getMessage();
                        throw new PlatformException("NeoCinemaBiliLive", lastPlatformError);
                    }
                }
            });
            LOGGER.info("[NeoCinema] Registered NeoCinemaBiliLive platform with HTTP header injection into WATERMeDIA 3.0");
        } catch (Throwable t) {
            LOGGER.warn("[NeoCinema] Failed to register NeoCinemaBiliLive platform", t);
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
        private volatile String errorDetail = "";
        private volatile boolean reportedDuration = false;
        private volatile boolean reportedLive = false;
        private final AtomicBoolean disposed = new AtomicBoolean(false);
        private final AtomicBoolean syncTaskInFlight = new AtomicBoolean(false);

        private volatile long lastBufferOrSeekWallMs = 0L;
        private volatile float currentAppliedSpeed = 1.0f;
        private volatile float lastRequestedBaseSpeed = 1.0f;
        private volatile int lastVolume = -1;
        private volatile boolean lastRepeat = false;
        private int tickThrottle = 0;

        public Instance(BlockPos pos, ExecutorService executor) {
            this.pos = pos;
            this.executor = executor;
        }

        public String getErrorDetail() {
            return errorDetail;
        }

        public void openAsync(String effectiveUrl, CinemaPlaybackState initialState, boolean forceReloadCache) {
            closeCurrentAsync();
            this.opening = true;
            this.playbackError = false;
            this.errorDetail = "";
            this.reportedDuration = false;
            this.reportedLive = initialState.live();
            this.currentAppliedSpeed = 1.0f;
            this.lastRequestedBaseSpeed = initialState.effectiveSpeed();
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

                    // Route live.bilibili.com through NeoCinemaBiliLive Platform so FFDecoder gets Referer + User-Agent + Cookie headers!
                    isReady();
                    String targetMrlInput = LiveStreamResolver.isBilibiliLiveUrl(effectiveUrl)
                            ? LiveStreamResolver.toInternalWaterMediaUri(effectiveUrl)
                            : effectiveUrl;
                    if (disposed.get()) return;

                    MRL mrl = PlayerAPI.mrl(targetMrlInput);
                    // Reload cached MRL when live stream or after Bilibili login/quality upgrade so 1080P60/4K streams are freshly fetched!
                    if ((forceReloadCache || initialState.live() || LiveStreamResolver.isBilibiliLiveUrl(effectiveUrl))
                            && mrl.status() != MRL.Status.FETCHING) {
                        mrl = mrl.reload();
                    }
                    mrl.await(25_000L);
                    if (disposed.get()) return;

                    if (mrl.sourceCount() <= 0) {
                        LOGGER.warn("[NeoCinema] WATERMeDIA 3.0 could not find playable sources for {}", targetMrlInput);
                        if (lastPlatformError != null && !lastPlatformError.isBlank()) {
                            errorDetail = lastPlatformError;
                        } else {
                            Throwable ex = mrl.exception();
                            errorDetail = "解码器无法解析该链接" + (ex != null && ex.getMessage() != null ? ": " + ex.getMessage() : "");
                        }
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

                    applyConfiguredQuality(mp);

                    boolean isLiveStream = initialState.live() || mp.live();
                    if (!isLiveStream) {
                        mp.repeat(initialState.loop());
                    }

                    if (initialState.playing()) {
                        mp.start();
                    } else {
                        mp.startPaused();
                    }

                    float baseSpeed = isLiveStream ? 1.0f : initialState.effectiveSpeed();
                    if (!isLiveStream && Math.abs(baseSpeed - 1.0f) > 0.01f && mp.canSpeed()) {
                        mp.speed(baseSpeed);
                        this.currentAppliedSpeed = baseSpeed;
                    }

                    long freshTargetMs = initialState.computePositionMs(ClientClockSync.estimatedServerTimeMs());
                    if (!isLiveStream && freshTargetMs > 4000L && mp.canSeek()) {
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
                if (!this.playbackError) {
                    Throwable ex = mp.exception();
                    this.errorDetail = state.live()
                            ? "直播流播放中断，可点“追上实时”重连"
                            : ("视频流解码失败" + (ex != null && ex.getMessage() != null ? ": " + ex.getMessage() : ""));
                }
                this.playbackError = true;
                return;
            }

            tickThrottle++;
            int clampedVol = Mth.clamp(targetVolumePercent, 0, 100);
            boolean volChanged = Math.abs(clampedVol - lastVolume) >= 2 || (clampedVol == 0 && lastVolume != 0);
            boolean speedChanged = Math.abs(state.effectiveSpeed() - lastRequestedBaseSpeed) > 0.005f;

            if (tickThrottle < 10 && !volChanged && !speedChanged && state.playing() == mp.playing()) {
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

            boolean isLive = state.live() || mp.live();
            if (mp.live() && !state.live() && !reportedLive) {
                reportedLive = true;
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.reportLive(pos));
            }

            if (!isLive && state.loop() != lastRepeat) {
                lastRepeat = state.loop();
                mp.repeat(state.loop());
            }

            // Apply explicit user speed changes immediately without waiting for post-buffer cooldown
            float baseSpeed = isLive ? 1.0f : state.effectiveSpeed();
            if (Math.abs(baseSpeed - lastRequestedBaseSpeed) > 0.005f) {
                lastRequestedBaseSpeed = baseSpeed;
                if (!isLive && mp.canSpeed()) {
                    applySpeed(mp, baseSpeed);
                } else {
                    applySpeed(mp, 1.0f);
                }
            }

            long nowWall = System.currentTimeMillis();

            if (mp.waiting() || mp.loading() || mp.buffering()) {
                lastBufferOrSeekWallMs = nowWall;
                return;
            }

            if (!isLive) {
                long dur = mp.duration();
                if (!reportedDuration && dur > 0L && dur != MediaPlayer.NO_DURATION && state.durationMs() <= 0L) {
                    reportedDuration = true;
                    PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.reportDuration(pos, dur));
                }
            }

            // Live Stream Playback Control (no timeline seeking, lock 1.0x real-time)
            if (isLive) {
                if (!state.playing()) {
                    if (mp.playing()) {
                        mp.pause(true);
                    }
                } else if (mp.paused() || mp.stopped()) {
                    mp.pause(false);
                    mp.resume();
                }
                return;
            }

            // VOD Playback & Synchronized Speed Control
            long targetMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            long dur = mp.duration();

            if (!state.playing()) {
                if (mp.playing()) {
                    applySpeed(mp, baseSpeed);
                    mp.pause(true);
                }
                if (mp.canSeek()
                        && nowWall - lastBufferOrSeekWallMs > 2000L
                        && Math.abs(mp.time() - targetMs) > 600L) {
                    lastBufferOrSeekWallMs = nowWall;
                    mp.seek(targetMs);
                }
                return;
            }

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

            if (!mp.canSeek() || nowWall - lastBufferOrSeekWallMs < STABILIZE_AFTER_BUFFER_MS) {
                if (mp.canSpeed()) {
                    applySpeed(mp, baseSpeed);
                }
                return;
            }

            long actualMs = mp.time();
            if (actualMs < 0L) {
                return;
            }

            long driftMs = actualMs - targetMs;
            long absDrift = Math.abs(driftMs);
            // Scale drift thresholds slightly at higher speeds (e.g. at 2x speed, 1 real second = 2 media seconds)
            long effectiveSoftEnter = Math.round(SOFT_NUDGE_ENTER_MS * Math.max(1.0f, baseSpeed));
            long effectiveSoftExit = Math.round(SOFT_NUDGE_EXIT_MS * Math.max(1.0f, baseSpeed));
            long effectiveHardDrift = Math.round(HARD_SEEK_DRIFT_MS * Math.max(1.0f, baseSpeed));

            if (absDrift > effectiveHardDrift) {
                if (nowWall - lastBufferOrSeekWallMs >= HARD_SEEK_COOLDOWN_MS) {
                    lastBufferOrSeekWallMs = nowWall;
                    if (mp.canSpeed()) {
                        applySpeed(mp, baseSpeed);
                    }
                    mp.seek(targetMs);
                }
            } else if (absDrift > effectiveSoftEnter && mp.canSpeed()) {
                float nudged = Mth.clamp(baseSpeed * (driftMs < 0 ? 1.03f : 0.97f), 0.25f, 3.0f);
                applySpeed(mp, nudged);
            } else if (absDrift <= effectiveSoftExit && mp.canSpeed()) {
                applySpeed(mp, baseSpeed);
            }
        }

        private static void applyConfiguredQuality(MediaPlayer mp) {
            try {
                String pref = NeoCinemaConfig.CLIENT.preferredQuality.get();
                if ("720P".equalsIgnoreCase(pref)) {
                    mp.quality(MediaQuality.MEDIUM); // height=720
                    mp.scale(1280, 720);
                } else if ("4K".equalsIgnoreCase(pref)) {
                    mp.quality(MediaQuality.HIGHEST); // height=2160 (falls back to 1080P60/1080P+ when video is 1080p)
                    mp.scale(3840, 2160);
                } else {
                    mp.quality(MediaQuality.HIGH); // height=1080 (1080P / 1080P60)
                    mp.scale(1920, 1080);
                }
            } catch (Exception ignored) {
            }
        }

        private void applySpeed(MediaPlayer mp, float desired) {
            if (Math.abs(currentAppliedSpeed - desired) > 0.005f) {
                currentAppliedSpeed = desired;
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
