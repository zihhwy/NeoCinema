package com.neocinema.client.video;

import com.mojang.logging.LogUtils;
import com.neocinema.NeoCinemaMod;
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
import java.util.concurrent.Executors;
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
    private static final AtomicBoolean LIVE_PLATFORM_REGISTERED = new AtomicBoolean(false);
    private static volatile String lastPlatformError = "";

    private static final long STABILIZE_AFTER_BUFFER_MS = 5000L;
    private static final long HARD_SEEK_COOLDOWN_MS = 6500L;
    private static final long HARD_SEEK_DRIFT_MS = 3000L;
    private static final long SOFT_NUDGE_ENTER_MS = 550L;
    private static final long SOFT_NUDGE_EXIT_MS = 180L;

    private WaterMedia3Backend() {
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
        private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "neocinema-watermedia");
            thread.setDaemon(true);
            return thread;
        });

        private volatile MediaPlayer player;
        private volatile long requestId;
        private volatile AudioContext activeAudio;
        private volatile boolean pendingInitialSeek;
        private volatile boolean preparingPausedFrame;
        private volatile boolean pausedFrameDecoded;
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

        private static final class AudioContext {
            private final long revision;
            private final long handle;
            private ALEngine engine;

            private AudioContext(long revision, long handle) {
                this.revision = revision;
                this.handle = handle;
            }

            ALEngine attach() {
                engine = CinemaAudioOutput.attach(revision, handle, () -> PlayerAPI.alEngine(true), ALEngine::release);
                return engine;
            }

            void detach() {
                CinemaAudioOutput.detach(engine);
            }

            boolean isCurrent() {
                return CinemaAudioOutput.isCurrent(revision, handle);
            }
        }

        public Instance(BlockPos pos) {
            this.pos = pos;
        }

        public String getErrorDetail() {
            return errorDetail;
        }

        public synchronized void openAsync(String effectiveUrl, CinemaPlaybackState initialState,
                                           boolean forceReloadCache, long audioRevision) {
            closeCurrentAsync();
            long request = requestId;
            Thread glThread = Thread.currentThread();
            opening = true;
            playbackError = false;
            errorDetail = "";
            executor.execute(() -> open(request, glThread, audioRevision, effectiveUrl, initialState, forceReloadCache));
        }

        private void open(long request, Thread glThread, long audioRevision, String effectiveUrl,
                          CinemaPlaybackState state, boolean forceReloadCache) {
            AudioContext audio = new AudioContext(audioRevision, CinemaAudioOutput.context());
            MediaPlayer candidate = null;
            try {
                if (!isOpenRequested(request) || audio.revision != CinemaAudioOutput.revision()) {
                    return;
                }
                String targetMrlInput = LiveStreamResolver.isBilibiliLiveUrl(effectiveUrl)
                        ? LiveStreamResolver.toInternalWaterMediaUri(effectiveUrl)
                        : effectiveUrl;
                MRL mrl = PlayerAPI.mrl(targetMrlInput);
                if ((forceReloadCache || state.live() || LiveStreamResolver.isBilibiliLiveUrl(effectiveUrl))
                        && mrl.status() != MRL.Status.FETCHING) {
                    mrl = mrl.reload();
                }
                mrl.await(25_000L);
                if (!isOpenRequested(request) || audio.revision != CinemaAudioOutput.revision()) {
                    return;
                }
                if (mrl.sourceCount() <= 0) {
                    Throwable cause = mrl.exception();
                    String detail = !LiveStreamResolver.isBilibiliLiveUrl(effectiveUrl) || lastPlatformError.isBlank()
                            ? "解码器无法解析该链接" + (cause != null && cause.getMessage() != null ? ": " + cause.getMessage() : "")
                            : lastPlatformError;
                    failOpen(request, detail);
                    return;
                }

                candidate = PlayerAPI.player(mrl, () -> PlayerAPI.glEngine(glThread, Minecraft.getInstance()), audio::attach);
                if (candidate == null) {
                    audio.detach();
                    failOpen(request, "无法创建视频播放器");
                    return;
                }
                applyConfiguredQuality(candidate, state.qualityTier());
                boolean live = state.live() || candidate.live();
                if (!live) {
                    candidate.repeat(state.loop());
                }
                float baseSpeed = live ? 1.0F : state.effectiveSpeed();
                float appliedSpeed = 1.0F;
                if (Math.abs(baseSpeed - 1.0F) > 0.01F && candidate.canSpeed()) {
                    candidate.speed(baseSpeed);
                    appliedSpeed = baseSpeed;
                }

                // Wait for a seekable frame before restoring the current server position.
                boolean seekOnReady = !live && state.computePositionMs(ClientClockSync.estimatedServerTimeMs()) > 350L;
                if (!isOpenRequested(request) || audio.revision != CinemaAudioOutput.revision()) {
                    return;
                }
                boolean previewPausedFrame = !state.playing();
                if (previewPausedFrame) {
                    // A player started paused can seek without ever presenting the first video frame.
                    candidate.mute(true);
                }
                boolean started = previewPausedFrame || !seekOnReady ? candidate.start() : candidate.startPaused();
                if (!started) {
                    failOpen(request, "无法启动视频播放器");
                    return;
                }

                synchronized (this) {
                    if (!isOpenRequested(request) || audio.revision != CinemaAudioOutput.revision()) {
                        return;
                    }
                    activeAudio = audio;
                    pendingInitialSeek = seekOnReady;
                    preparingPausedFrame = previewPausedFrame;
                    pausedFrameDecoded = false;
                    reportedDuration = false;
                    reportedLive = state.live();
                    currentAppliedSpeed = appliedSpeed;
                    lastRequestedBaseSpeed = baseSpeed;
                    lastRepeat = state.loop();
                    lastBufferOrSeekWallMs = System.currentTimeMillis();
                    player = candidate;
                    opening = false;
                    candidate = null;
                }
            } catch (Exception | LinkageError ex) {
                if (isOpenRequested(request) && audio.revision == CinemaAudioOutput.revision()) {
                    LOGGER.warn("[NeoCinema] WATERMeDIA failed to open the screen at {}", pos, ex);
                    failOpen(request, "无法启动视频播放器");
                }
            } finally {
                if (candidate != null) {
                    releasePlayer(candidate, audio);
                }
            }
        }

        private boolean isOpenRequested(long request) {
            return !disposed.get() && request == requestId;
        }

        private synchronized void failOpen(long request, String detail) {
            if (isOpenRequested(request)) {
                errorDetail = detail;
                playbackError = true;
                opening = false;
            }
        }

        private MediaPlayer currentPlayer() {
            MediaPlayer current = player;
            AudioContext audio = activeAudio;
            return audio != null && audio.revision == CinemaAudioOutput.revision() ? current : null;
        }

        public void tickSyncAndAudio(CinemaPlaybackState state, List<SoundOcclusionHelper.EmitterState> emitters) {
            if (disposed.get() || opening) {
                return;
            }
            MediaPlayer mp = currentPlayer();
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
            if (!preparingPausedFrame && spatialThrottle >= 2 && emitters != null && !emitters.isEmpty()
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
            AudioContext audio = activeAudio;
            if (disposed.get() || currentPlayer() != mp || audio == null || !audio.isCurrent()
                    || preparingPausedFrame || !mp.spatial() || emitters.isEmpty()) {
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
                                if (audio.isCurrent()) {
                                    AL10.alSourcef(alSourceId, AL10.AL_GAIN, emitterSnap.finalGain());
                                    applySpeakerDspChain(alSourceId, emitterSnap);
                                }
                            }

                            @Override
                            public void reset(int alSourceId) {
                                if (audio.isCurrent()) {
                                    detachSpeakerDspChain(alSourceId);
                                }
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
            if (disposed.get() || currentPlayer() != mp) {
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

            if (pendingInitialSeek) {
                if (isLive) {
                    pendingInitialSeek = false;
                } else if (mp.canSeek()) {
                    long targetMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
                    long durationMs = mp.duration();
                    if (durationMs > 0L && durationMs != MediaPlayer.NO_DURATION) {
                        targetMs = Math.min(targetMs, durationMs - 1L);
                    }
                    if (Math.abs(mp.time() - targetMs) > 120L && !mp.seek(targetMs)) {
                        return;
                    }
                    lastBufferOrSeekWallMs = nowWall;
                    pendingInitialSeek = false;
                    if (!preparingPausedFrame) {
                        mp.pause(!state.playing());
                    }
                    return;
                } else {
                    return;
                }
            }

            if (preparingPausedFrame) {
                if (!state.playing() && !pausedFrameDecoded) {
                    return;
                }
                mp.pause(!state.playing());
                mp.mute(false);
                preparingPausedFrame = false;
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
                VideoQualityTier tier = VideoQualityTier.resolve(syncedQualityTier);
                mp.quality(switch (tier) {
                    case HD -> MediaQuality.MEDIUM;
                    case FULL_HD -> MediaQuality.HIGH;
                    case UHD -> MediaQuality.HIGHEST;
                });
                mp.scale(tier.maxWidth, tier.maxHeight);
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
            MediaPlayer mp = currentPlayer();
            if (mp == null || pendingInitialSeek) {
                return null;
            }
            long texId = mp.texture();
            if (texId == MediaPlayer.NO_TEXTURE || texId <= 0L) {
                return null;
            }
            if (preparingPausedFrame) {
                if (!mp.waiting() && !mp.loading() && !mp.buffering()) {
                    pausedFrameDecoded = true;
                }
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
            MediaPlayer mp = currentPlayer();
            if (mp == null || mp.width() <= 0) return 0;
            return mp.sourceWidth() > 0 ? mp.sourceWidth() : mp.width();
        }

        public int getVideoHeight() {
            MediaPlayer mp = currentPlayer();
            if (mp == null || mp.height() <= 0) return 0;
            return mp.sourceHeight() > 0 ? mp.sourceHeight() : mp.height();
        }

        public boolean hasError() {
            return playbackError;
        }

        public synchronized void closeCurrentAsync() {
            requestId++;
            MediaPlayer old = player;
            AudioContext audio = activeAudio;
            player = null;
            activeAudio = null;
            opening = false;
            pendingInitialSeek = false;
            preparingPausedFrame = false;
            pausedFrameDecoded = false;
            if (old != null) {
                executor.execute(() -> {
                    try {
                        releasePlayer(old, audio);
                    } finally {
                        clearDsp(audio);
                    }
                });
            }
        }

        private void releasePlayer(MediaPlayer old, AudioContext audio) {
            audio.detach();
            try {
                old.release();
            } catch (RuntimeException ex) {
                // ALEngine rejects its stale context. Minecraft already destroyed its OpenAL objects.
                if (audio.isCurrent()) {
                    LOGGER.debug("[NeoCinema] Failed to release the screen at {}", pos, ex);
                }
            }
        }

        private void clearDsp(AudioContext audio) {
            try {
                if (audio.isCurrent()) {
                    for (int filter : sourceDirectFilters.values()) {
                        EXTEfx.alDeleteFilters(filter);
                    }
                    if (reverbSlotId != 0) {
                        EXTEfx.alDeleteAuxiliaryEffectSlots(reverbSlotId);
                    }
                    if (reverbEffectId != 0) {
                        EXTEfx.alDeleteEffects(reverbEffectId);
                    }
                }
            } catch (IllegalStateException ignored) {
                // A sound reload can invalidate the context during cleanup.
            } finally {
                sourceDirectFilters.clear();
                reverbSlotId = 0;
                reverbEffectId = 0;
                appliedReverbDecay = -1.0f;
                appliedReverbGain = -1.0f;
            }
        }

        public void dispose() {
            if (!disposed.compareAndSet(false, true)) {
                return;
            }
            closeCurrentAsync();
            executor.shutdown();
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
