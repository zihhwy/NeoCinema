package com.neocinema.client.video;

import com.mojang.logging.LogUtils;
import com.neocinema.NeoCinemaMod;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.network.ModNetwork;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
import com.neocinema.sync.SpeakerChannel;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.EXTEfx;
import org.slf4j.Logger;
import org.watermedia.WaterMedia;
import org.watermedia.api.codecs.CodecsAPI;
import org.watermedia.api.platform.Platform;
import org.watermedia.api.platform.PlatformAPI;
import org.watermedia.api.platform.PlatformException;
import org.watermedia.api.player.ALEngine;
import org.watermedia.api.player.MRL;
import org.watermedia.api.player.MediaPlayer;
import org.watermedia.api.player.PlayerAPI;
import org.watermedia.api.player.SFXEngine;
import org.watermedia.api.util.HttpHeaders;
import org.watermedia.api.util.MediaQuality;
import org.watermedia.api.util.MediaType;
import org.watermedia.api.util.Metadata;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
        private final AtomicBoolean spatialTaskInFlight = new AtomicBoolean(false);
        private final Map<Integer, Integer> sourceDirectFilters = new ConcurrentHashMap<>();
        private volatile int reverbEffectId = 0;
        private volatile int reverbSlotId = 0;
        private volatile float appliedReverbDecay = -1.0f;
        private volatile float appliedReverbGain = -1.0f;

        private volatile long lastBufferOrSeekWallMs = 0L;
        private volatile float currentAppliedSpeed = 1.0f;
        private volatile float lastRequestedBaseSpeed = 1.0f;
        private volatile boolean lastRepeat = false;
        private int tickThrottle = 0;
        private int spatialThrottle = 0;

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
                    // Enable ALEngine(true) spatial multi-sink mode for 3D Cinema Speakers & wall soundproofing!
                    MediaPlayer mp = PlayerAPI.player(
                            mrl,
                            () -> PlayerAPI.glEngine(finalGlThread, mc),
                            () -> PlayerAPI.alEngine(true)
                    );
                    if (mp == null) {
                        playbackError = true;
                        opening = false;
                        return;
                    }

                    applyConfiguredQuality(mp, initialState.qualityTier());
                    mp.volume(100);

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

        public void tickSyncAndAudio(CinemaPlaybackState state, List<SoundOcclusionHelper.EmitterState> emitters) {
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

            // Update 3D OpenAL multi-speaker positions, L/R/M channels & wall-occlusion filters every 2 ticks (10Hz)
            spatialThrottle++;
            if (spatialThrottle >= 2 && emitters != null && !emitters.isEmpty()
                    && spatialTaskInFlight.compareAndSet(false, true)) {
                spatialThrottle = 0;
                this.executor.execute(() -> {
                    try {
                        applySpatialEmitters(mp, emitters);
                    } catch (Throwable ignored) {
                    } finally {
                        spatialTaskInFlight.set(false);
                    }
                });
            }

            tickThrottle++;
            boolean speedChanged = Math.abs(state.effectiveSpeed() - lastRequestedBaseSpeed) > 0.005f;

            if (tickThrottle < 10 && !speedChanged && state.playing() == mp.playing()) {
                return;
            }
            tickThrottle = 0;

            if (!syncTaskInFlight.compareAndSet(false, true)) {
                return;
            }

            this.executor.execute(() -> {
                try {
                    runOffThreadSync(mp, state);
                } catch (Exception ignored) {
                } finally {
                    syncTaskInFlight.set(false);
                }
            });
        }

        private void applySpatialEmitters(MediaPlayer mp, List<SoundOcclusionHelper.EmitterState> emitters) {
            if (disposed.get() || this.player != mp || !mp.spatial() || emitters.isEmpty()) {
                return;
            }
            List<ALEngine.Sink> currentSinks = mp.sinks();
            if (currentSinks == null || currentSinks.isEmpty()) {
                return;
            }

            int desiredCount = emitters.size();
            int existingCount = currentSinks.size();

            // Release excess non-primary sinks if speakers were removed
            if (existingCount > desiredCount) {
                for (int i = existingCount - 1; i >= desiredCount; i--) {
                    ALEngine.Sink s = currentSinks.get(i);
                    if (!s.primary() && !s.released()) {
                        cleanupSourceFilter(s.source());
                        s.release();
                    }
                }
                currentSinks = mp.sinks();
            } else if (existingCount < desiredCount) {
                // Allocate additional sinks for newly placed speakers
                for (int i = existingCount; i < desiredCount; i++) {
                    mp.addSink(toAlMix(emitters.get(i).channel()));
                }
                currentSinks = mp.sinks();
            }

            int count = Math.min(currentSinks.size(), emitters.size());
            for (int i = 0; i < count; i++) {
                ALEngine.Sink sink = currentSinks.get(i);
                if (sink.released()) continue;
                SoundOcclusionHelper.EmitterState em = emitters.get(i);

                ALEngine.Mix targetMix = toAlMix(em.channel());
                if (sink.mix() != targetMix) {
                    sink.mix(targetMix);
                }

                final SoundOcclusionHelper.EmitterState emitterSnap = em;
                SFXEngine.SpatialAudio sa = new SFXEngine.SpatialAudio(
                        em.x(),
                        em.y(),
                        em.z(),
                        1.0f,
                        256.0f,
                        0.0f,
                        false,
                        new SFXEngine.SpatialAudio.Environment() {
                            @Override
                            public void process(int alSourceId, SFXEngine.SpatialAudio spatial) {
                                AL10.alSourcef(alSourceId, AL10.AL_GAIN, emitterSnap.finalGain());
                                applySpeakerDspChain(alSourceId, emitterSnap);
                            }

                            @Override
                            public void reset(int alSourceId) {
                                detachSpeakerDspChain(alSourceId);
                            }
                        }
                );
                sink.spatialAudio(sa);
            }
        }

        private void applySpeakerDspChain(int alSourceId, SoundOcclusionHelper.EmitterState em) {
            try {
                if (AL.getCapabilities() == null || !AL.getCapabilities().ALC_EXT_EFX || alSourceId <= 0) {
                    return;
                }

                // 1. Direct Crossover / Wall-Occlusion Filter (LFE Low-Pass, Main High-Pass, Center Vocal Band-Pass)
                if (em.filterMode() == SoundOcclusionHelper.FilterMode.NONE) {
                    if (sourceDirectFilters.containsKey(alSourceId)) {
                        AL10.alSourcei(alSourceId, EXTEfx.AL_DIRECT_FILTER, EXTEfx.AL_FILTER_NULL);
                    }
                } else {
                    int filterId = sourceDirectFilters.computeIfAbsent(alSourceId, src -> EXTEfx.alGenFilters());
                    switch (em.filterMode()) {
                        case SUBWOOFER_LFE, WALL_LOWPASS -> {
                            EXTEfx.alFilteri(filterId, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_LOWPASS);
                            EXTEfx.alFilterf(filterId, EXTEfx.AL_LOWPASS_GAIN, 1.0f);
                            EXTEfx.alFilterf(filterId, EXTEfx.AL_LOWPASS_GAINHF, Mth.clamp(em.filterParamHf(), 0.008f, 1.0f));
                        }
                        case MAIN_HIGHPASS -> {
                            EXTEfx.alFilteri(filterId, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_HIGHPASS);
                            EXTEfx.alFilterf(filterId, EXTEfx.AL_HIGHPASS_GAIN, 1.0f);
                            EXTEfx.alFilterf(filterId, EXTEfx.AL_HIGHPASS_GAINLF, Mth.clamp(em.filterParamLf(), 0.05f, 1.0f));
                        }
                        case CENTER_VOCAL -> {
                            EXTEfx.alFilteri(filterId, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_BANDPASS);
                            EXTEfx.alFilterf(filterId, EXTEfx.AL_BANDPASS_GAIN, 1.0f);
                            EXTEfx.alFilterf(filterId, EXTEfx.AL_BANDPASS_GAINLF, Mth.clamp(em.filterParamLf(), 0.10f, 1.0f));
                            EXTEfx.alFilterf(filterId, EXTEfx.AL_BANDPASS_GAINHF, Mth.clamp(em.filterParamHf(), 0.20f, 1.0f));
                        }
                        default -> {
                        }
                    }
                    AL10.alSourcei(alSourceId, EXTEfx.AL_DIRECT_FILTER, filterId);
                }

                // 2. Cinema Hall / Live Arena Auxiliary Reverb Send
                if (em.enableHallReverb()) {
                    ensureReverbSlotConfigured(em.reverbDecaySec(), em.reverbSlotGain());
                    if (reverbSlotId > 0) {
                        AL11.alSource3i(alSourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, reverbSlotId, 0, EXTEfx.AL_FILTER_NULL);
                    }
                } else if (reverbSlotId > 0) {
                    AL11.alSource3i(alSourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, EXTEfx.AL_EFFECTSLOT_NULL, 0, EXTEfx.AL_FILTER_NULL);
                }
            } catch (Throwable ignored) {
            }
        }

        private void ensureReverbSlotConfigured(float decaySec, float slotGain) {
            if (reverbEffectId == 0 || reverbSlotId == 0) {
                reverbEffectId = EXTEfx.alGenEffects();
                EXTEfx.alEffecti(reverbEffectId, EXTEfx.AL_EFFECT_TYPE, EXTEfx.AL_EFFECT_REVERB);
                reverbSlotId = EXTEfx.alGenAuxiliaryEffectSlots();
                appliedReverbDecay = -1.0f;
            }
            if (Math.abs(decaySec - appliedReverbDecay) > 0.05f || Math.abs(slotGain - appliedReverbGain) > 0.02f) {
                appliedReverbDecay = decaySec;
                appliedReverbGain = slotGain;
                EXTEfx.alEffectf(reverbEffectId, EXTEfx.AL_REVERB_DECAY_TIME, Mth.clamp(decaySec, 0.2f, 8.0f));
                EXTEfx.alEffectf(reverbEffectId, EXTEfx.AL_REVERB_DENSITY, 0.85f);
                EXTEfx.alEffectf(reverbEffectId, EXTEfx.AL_REVERB_DIFFUSION, 0.90f);
                EXTEfx.alEffectf(reverbEffectId, EXTEfx.AL_REVERB_GAIN, 0.32f);
                EXTEfx.alEffectf(reverbEffectId, EXTEfx.AL_REVERB_GAINHF, 0.72f);
                EXTEfx.alAuxiliaryEffectSlotf(reverbSlotId, EXTEfx.AL_EFFECTSLOT_GAIN, Mth.clamp(slotGain, 0.0f, 1.0f));
                EXTEfx.alAuxiliaryEffectSloti(reverbSlotId, EXTEfx.AL_EFFECTSLOT_EFFECT, reverbEffectId);
            }
        }

        private void detachSpeakerDspChain(int alSourceId) {
            try {
                if (AL.getCapabilities() != null && AL.getCapabilities().ALC_EXT_EFX && alSourceId > 0) {
                    AL10.alSourcei(alSourceId, EXTEfx.AL_DIRECT_FILTER, EXTEfx.AL_FILTER_NULL);
                    AL11.alSource3i(alSourceId, EXTEfx.AL_AUXILIARY_SEND_FILTER, EXTEfx.AL_EFFECTSLOT_NULL, 0, EXTEfx.AL_FILTER_NULL);
                }
            } catch (Throwable ignored) {
            }
        }

        private void cleanupSourceFilter(int alSourceId) {
            Integer fid = sourceDirectFilters.remove(alSourceId);
            if (fid != null) {
                try {
                    detachSpeakerDspChain(alSourceId);
                    EXTEfx.alDeleteFilters(fid);
                } catch (Throwable ignored) {
                }
            }
        }

        private static ALEngine.Mix toAlMix(SpeakerChannel ch) {
            if (ch == SpeakerChannel.LEFT) return ALEngine.Mix.LEFT;
            if (ch == SpeakerChannel.RIGHT) return ALEngine.Mix.RIGHT;
            return ALEngine.Mix.MONO;
        }

        private void runOffThreadSync(MediaPlayer mp, CinemaPlaybackState state) {
            if (disposed.get() || this.player != mp) {
                return;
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

        private static void applyConfiguredQuality(MediaPlayer mp, String syncedQualityTier) {
            try {
                String pref = (syncedQualityTier == null || syncedQualityTier.isBlank())
                        ? NeoCinemaConfig.CLIENT.preferredQuality.get()
                        : syncedQualityTier;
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
            if (old != null || !sourceDirectFilters.isEmpty() || reverbSlotId != 0 || reverbEffectId != 0) {
                this.executor.execute(() -> {
                    if (old != null) {
                        try {
                            old.release();
                        } catch (Exception ignored) {
                        }
                    }
                    for (Integer fid : sourceDirectFilters.values()) {
                        try {
                            EXTEfx.alDeleteFilters(fid);
                        } catch (Throwable ignored) {
                        }
                    }
                    sourceDirectFilters.clear();
                    if (reverbSlotId != 0) {
                        try {
                            EXTEfx.alAuxiliaryEffectSloti(reverbSlotId, EXTEfx.AL_EFFECTSLOT_EFFECT, EXTEfx.AL_EFFECT_NULL);
                            EXTEfx.alDeleteAuxiliaryEffectSlots(reverbSlotId);
                        } catch (Throwable ignored) {
                        }
                        reverbSlotId = 0;
                    }
                    if (reverbEffectId != 0) {
                        try {
                            EXTEfx.alDeleteEffects(reverbEffectId);
                        } catch (Throwable ignored) {
                        }
                        reverbEffectId = 0;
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
