package com.neocinema.client.video;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.logging.LogUtils;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.network.ModNetwork;
import com.neocinema.server.LocalMediaHttpServer;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import uk.co.caprica.vlcj.factory.MediaPlayerFactory;
import uk.co.caprica.vlcj.player.base.MediaPlayer;
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter;
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer;
import uk.co.caprica.vlcj.player.embedded.videosurface.CallbackVideoSurface;
import uk.co.caprica.vlcj.player.embedded.videosurface.VideoSurfaceAdapters;
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat;
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback;
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dual-backend per-screen video player, PLL playback rate synchronizer, and 3D spatial audio controller:
 * - Primary backend (Zero VLC install): WATERMeDIA 3.0 + WATERMeDIA: Binaries (FFmpeg + GLEngine + ALEngine)
 * - Fallback backend: System LibVLC via VLCJ
 */
public final class ScreenVideoPlayer {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final ExecutorService MEDIA_CONTROL_EXECUTOR = Executors.newSingleThreadExecutor(
            r -> {
                Thread t = new Thread(r, "neocinema-media-ctl");
                t.setDaemon(true);
                return t;
            }
    );

    private final BlockPos pos;

    // Primary backend: WATERMeDIA 3.0 (used automatically whenever "watermedia" mod is loaded)
    private WaterMedia3Backend.Instance wm3Instance;

    // Fallback backend: LibVLC
    private volatile EmbeddedMediaPlayer vlcPlayer;
    private volatile VideoQualityTier vlcQuality = VideoQualityTier.FULL_HD;
    private VideoQualityTier requestedVlcQuality;
    private final Object bufferLock = new Object();
    private ByteBuffer frontBuffer;
    private ByteBuffer backBuffer;
    private int bufferWidth = 0;
    private int bufferHeight = 0;
    private final AtomicBoolean frameDirty = new AtomicBoolean(false);
    private DynamicTexture dynamicTexture;
    private ResourceLocation vlcTextureLocation;
    private int textureWidth = 0;
    private int textureHeight = 0;

    private String loadedEffectiveUrl = "";
    private String loadedAudioSlaveUrl = "";
    private String loadedQualityTier = "";
    private long loadedLiveAnchorMs = -1L;
    private long loadedAudioOutputRevision = -1L;
    private volatile boolean forceReloadNextTick = false;

    public void requestForceReload() {
        this.forceReloadNextTick = true;
    }
    private volatile boolean vlcMediaOpened = false;
    private volatile boolean vlcPlaybackError = false;
    private volatile String vlcErrorDetail = "";
    private volatile boolean vlcReportedDuration = false;
    private long mediaStartWallMs = 0L;
    private long lastHardSeekWallMs = 0L;
    private float currentRate = 1.0f;
    private int lastAppliedVolume = -1;
    private boolean suspendedByDistance = false;
    private volatile boolean disposed = false;

    public ScreenVideoPlayer(BlockPos pos) {
        this.pos = pos.immutable();
    }

    public static boolean isWaterMedia3Available() {
        return ModList.get().isLoaded("watermedia") && WaterMedia3Backend.isReady();
    }

    public static boolean isAnyBackendAvailable() {
        return isWaterMedia3Available() || VlcRuntimeManager.isAvailable();
    }

    public void tick(CinemaPlaybackState state, Direction facing) {
        if (disposed || !NeoCinemaConfig.CLIENT.enableRendering.get()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) {
            return;
        }

        Vec3 earPos = player.getEyePosition();
        double distToScreen = computeDistanceToScreen(earPos, facing, state.screenWidth(), state.screenHeight());
        double distToSpeakers = SoundOcclusionHelper.minDistanceToAnyEmitter(pos, state, earPos);
        int maxDist = NeoCinemaConfig.CLIENT.maxDecodeDistance.get();
        if (Math.min(distToScreen, distToSpeakers) > maxDist) {
            if (!suspendedByDistance && !loadedEffectiveUrl.isEmpty()) {
                suspendedByDistance = true;
                stopInternalAsync();
            }
            return;
        }
        if (suspendedByDistance) {
            suspendedByDistance = false;
            loadedEffectiveUrl = "";
        }

        if (!state.hasPlayableStream()) {
            if (!loadedEffectiveUrl.isEmpty()) {
                loadedEffectiveUrl = "";
                loadedAudioSlaveUrl = "";
                stopInternalAsync();
            }
            return;
        }

        String effectiveUrl = resolveClientUrl(state.streamUrl());
        if (effectiveUrl.isBlank()) {
            return;
        }

        long audioOutputRevision = CinemaAudioOutput.revision();
        boolean audioOutputChanged = loadedAudioOutputRevision != audioOutputRevision;

        // --- Backend 1: Native WATERMeDIA 3.0 (No VLC required!) ---
        if (isWaterMedia3Available()) {
            if (wm3Instance == null) {
                wm3Instance = new WaterMedia3Backend.Instance(pos);
            }
            boolean liveReloadRequested = state.live() && state.playing()
                    && loadedLiveAnchorMs > 0L && loadedLiveAnchorMs != state.anchorServerTimeMs();
            boolean qualityChanged = !loadedQualityTier.isEmpty() && !loadedQualityTier.equalsIgnoreCase(state.qualityTier());
            boolean forceReload = this.forceReloadNextTick || qualityChanged;
            if (!effectiveUrl.equals(loadedEffectiveUrl) || liveReloadRequested || forceReload || audioOutputChanged) {
                this.forceReloadNextTick = false;
                loadedEffectiveUrl = effectiveUrl;
                loadedAudioSlaveUrl = state.audioSlaveUrl();
                loadedQualityTier = state.qualityTier();
                loadedLiveAnchorMs = state.anchorServerTimeMs();
                loadedAudioOutputRevision = audioOutputRevision;
                wm3Instance.openAsync(effectiveUrl, state, forceReload || liveReloadRequested, audioOutputRevision);
                return;
            }
            List<SoundOcclusionHelper.EmitterState> emitters = SoundOcclusionHelper.buildEmitters(
                    mc.level, pos, facing, state, earPos
            );
            wm3Instance.tickSyncAndAudio(state, emitters);
            return;
        }

        int spatialVolPercent = computeSpatialVolumePercent(state, distToScreen);

        // --- Backend 2: Fallback VLCJ ---
        if (!VlcRuntimeManager.isAvailable()) {
            return;
        }

        VideoQualityTier quality = VideoQualityTier.resolve(state.qualityTier());
        if (!effectiveUrl.equals(loadedEffectiveUrl) || !state.audioSlaveUrl().equals(loadedAudioSlaveUrl)
                || audioOutputChanged || requestedVlcQuality != quality) {
            requestedVlcQuality = quality;
            boolean reopenVlcOutput = audioOutputChanged && loadedAudioOutputRevision >= 0L;
            loadedAudioOutputRevision = audioOutputRevision;
            loadedEffectiveUrl = effectiveUrl;
            loadedAudioSlaveUrl = state.audioSlaveUrl();
            vlcReportedDuration = false;
            vlcPlaybackError = false;
            vlcMediaOpened = false;
            currentRate = 1.0f;
            lastAppliedVolume = -1;

            long initialTargetMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            startVlcStreamAsync(effectiveUrl, state, initialTargetMs, reopenVlcOutput, quality);
            return;
        }

        EmbeddedMediaPlayer mp = this.vlcPlayer;
        if (mp == null) {
            return;
        }

        updateVlcVolume(spatialVolPercent);

        if (!vlcMediaOpened) {
            return;
        }

        long lengthMs = mp.status().length();
        if (!vlcReportedDuration && lengthMs > 0L && state.durationMs() <= 0L) {
            vlcReportedDuration = true;
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.reportDuration(pos, lengthMs));
        }

        long nowWall = System.currentTimeMillis();
        long targetMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
        boolean vlcIsPlaying = mp.status().isPlaying();

        if (!state.playing()) {
            if (vlcIsPlaying) {
                MEDIA_CONTROL_EXECUTOR.execute(() -> {
                    if (!disposed && vlcPlayer != null) {
                        vlcPlayer.controls().setPause(true);
                        if (Math.abs(vlcPlayer.status().time() - targetMs) > 250L) {
                            vlcPlayer.controls().setTime(targetMs);
                        }
                    }
                });
            } else if (nowWall - lastHardSeekWallMs > 1500L && Math.abs(mp.status().time() - targetMs) > 400L) {
                lastHardSeekWallMs = nowWall;
                MEDIA_CONTROL_EXECUTOR.execute(() -> {
                    if (!disposed && vlcPlayer != null) {
                        vlcPlayer.controls().setTime(targetMs);
                    }
                });
            }
            return;
        }

        if (!vlcIsPlaying && nowWall - mediaStartWallMs > 1500L && !vlcPlaybackError) {
            MEDIA_CONTROL_EXECUTOR.execute(() -> {
                if (!disposed && vlcPlayer != null) {
                    if (state.loop()) {
                        vlcPlayer.controls().play();
                        vlcPlayer.controls().setTime(targetMs);
                    } else if (lengthMs <= 0L || targetMs < lengthMs - 800L) {
                        vlcPlayer.controls().play();
                    }
                }
            });
            return;
        }

        if (nowWall - mediaStartWallMs < 1500L) {
            return;
        }

        long actualMs = mp.status().time();
        if (actualMs < 0L) {
            return;
        }

        long driftMs = actualMs - targetMs;
        float baseSpeed = state.effectiveSpeed();
        int softThreshold = Math.round(NeoCinemaConfig.CLIENT.softSyncDriftMs.get() * Math.max(1.0f, baseSpeed));
        int hardThreshold = Math.round(NeoCinemaConfig.CLIENT.hardSeekDriftMs.get() * Math.max(1.0f, baseSpeed));

        if (state.live()) {
            setVlcPlaybackRateIfNeeded(1.0f);
        } else if (Math.abs(driftMs) > hardThreshold) {
            if (nowWall - lastHardSeekWallMs >= 2500L) {
                lastHardSeekWallMs = nowWall;
                setVlcPlaybackRateIfNeeded(baseSpeed);
                MEDIA_CONTROL_EXECUTOR.execute(() -> {
                    if (!disposed && vlcPlayer != null && vlcPlayer.status().isSeekable()) {
                        vlcPlayer.controls().setTime(targetMs);
                    }
                });
            }
        } else if (driftMs < -softThreshold) {
            setVlcPlaybackRateIfNeeded(Mth.clamp(baseSpeed * 1.04f, 0.25f, 3.0f));
        } else if (driftMs > softThreshold) {
            setVlcPlaybackRateIfNeeded(Mth.clamp(baseSpeed * 0.96f, 0.25f, 3.0f));
        } else {
            setVlcPlaybackRateIfNeeded(baseSpeed);
        }
    }

    private void ensureVlcCreated() {
        if (disposed || vlcPlayer != null) {
            return;
        }
        MediaPlayerFactory factory = VlcRuntimeManager.getFactory();
        if (factory == null) {
            return;
        }
        EmbeddedMediaPlayer player = factory.mediaPlayers().newEmbeddedMediaPlayer();
        CallbackVideoSurface surface = new CallbackVideoSurface(
                new RgbaBufferFormatCallback(),
                new RgbaRenderCallback(),
                true,
                VideoSurfaceAdapters.getVideoSurfaceAdapter()
        );
        player.videoSurface().set(surface);
        player.events().addMediaPlayerEventListener(new MediaPlayerEventAdapter() {
            @Override
            public void error(MediaPlayer mp) {
                if (vlcPlayer != player) return;
                vlcPlaybackError = true;
                LOGGER.warn("[NeoCinema] VLC playback error at {} for URL {}", pos, loadedEffectiveUrl);
            }

            @Override
            public void playing(MediaPlayer mp) {
                if (vlcPlayer != player) return;
                vlcMediaOpened = true;
                vlcPlaybackError = false;
            }
        });
        this.vlcPlayer = player;
    }

    private void setVlcPlaybackRateIfNeeded(float desiredRate) {
        if (Math.abs(this.currentRate - desiredRate) > 0.005f) {
            this.currentRate = desiredRate;
            MEDIA_CONTROL_EXECUTOR.execute(() -> {
                if (!disposed && vlcPlayer != null) {
                    vlcPlayer.controls().setRate(desiredRate);
                }
            });
        }
    }

    private void startVlcStreamAsync(String effectiveUrl, CinemaPlaybackState state, long startPosMs,
                                     boolean reopenAudioOutput, VideoQualityTier quality) {
        this.mediaStartWallMs = System.currentTimeMillis();
        this.lastHardSeekWallMs = this.mediaStartWallMs;
        MEDIA_CONTROL_EXECUTOR.execute(() -> {
            if (disposed) return;
            EmbeddedMediaPlayer oldPlayer = vlcPlayer;
            if (reopenAudioOutput && oldPlayer != null) {
                vlcPlayer = null;
                try {
                    oldPlayer.release();
                } catch (RuntimeException ex) {
                    LOGGER.debug("[NeoCinema] Failed to release the previous VLC output", ex);
                }
            }
            ensureVlcCreated();
            if (vlcPlayer == null) return;

            String playUrl = effectiveUrl;
            String liveReferer = "";
            String liveUa = "";
            if (LiveStreamResolver.isBilibiliLiveUrl(effectiveUrl)) {
                try {
                    LiveStreamResolver.Result r = LiveStreamResolver.resolveBilibiliRoom(effectiveUrl);
                    playUrl = r.url();
                    liveReferer = r.referer();
                    liveUa = r.userAgent();
                } catch (LiveStreamResolver.LiveResolveException e) {
                    vlcErrorDetail = e.getMessage();
                    vlcPlaybackError = true;
                    return;
                }
            }

            List<String> options = new ArrayList<>();
            if (!liveReferer.isBlank()) {
                options.add(":http-referrer=" + liveReferer);
            }
            if (!liveUa.isBlank()) {
                options.add(":http-user-agent=" + liveUa);
            }
            int caching = NeoCinemaConfig.CLIENT.networkCachingMs.get();
            options.add(":network-caching=" + caching);
            if (!state.live() && startPosMs > 500L) {
                options.add(String.format(java.util.Locale.ROOT, ":start-time=%.2f", startPosMs / 1000.0D));
            }
            if (!state.audioSlaveUrl().isBlank()) {
                options.add(":input-slave=" + state.audioSlaveUrl());
            }
            if (!state.httpReferer().isBlank()) {
                options.add(":http-referrer=" + state.httpReferer());
            }
            if (!state.httpUserAgent().isBlank()) {
                options.add(":http-user-agent=" + state.httpUserAgent());
            }
            if (state.loop()) {
                options.add(":input-repeat=65535");
            }

            vlcQuality = quality;
            if (state.playing()) {
                vlcPlayer.media().play(playUrl, options.toArray(String[]::new));
            } else {
                vlcPlayer.media().startPaused(playUrl, options.toArray(String[]::new));
            }
        });
    }

    private void stopInternalAsync() {
        if (wm3Instance != null) {
            wm3Instance.closeCurrentAsync();
        }
        MEDIA_CONTROL_EXECUTOR.execute(() -> {
            if (vlcPlayer != null) {
                try {
                    vlcPlayer.controls().stop();
                } catch (Exception ignored) {
                }
            }
        });
    }

    private static int computeSpatialVolumePercent(CinemaPlaybackState state, double distance) {
        if (!state.playing()) {
            return 0;
        }
        Minecraft mc = Minecraft.getInstance();
        float range = Math.max(4.0f, state.audioRange());
        float attenuation;
        if (distance >= range) {
            attenuation = 0.0f;
        } else if (distance <= range * 0.2f) {
            attenuation = 1.0f;
        } else {
            float t = (float) ((distance - range * 0.2f) / (range * 0.8f));
            attenuation = (1.0f - t) * (1.0f - t * 0.35f);
        }

        float mcMaster = mc.options.getSoundSourceVolume(SoundSource.MASTER);
        float mcRecords = mc.options.getSoundSourceVolume(SoundSource.RECORDS);
        float clientMult = NeoCinemaConfig.CLIENT.clientVolumeMultiplier.get().floatValue();

        return Math.round(Mth.clamp(state.volume() * clientMult * mcMaster * mcRecords * attenuation, 0.0f, 1.5f) * 100.0f);
    }

    private void updateVlcVolume(int vlcVol) {
        if (Math.abs(vlcVol - lastAppliedVolume) >= 2 || (vlcVol == 0 && lastAppliedVolume != 0)) {
            lastAppliedVolume = vlcVol;
            MEDIA_CONTROL_EXECUTOR.execute(() -> {
                if (!disposed && vlcPlayer != null) {
                    vlcPlayer.audio().setVolume(vlcVol);
                }
            });
        }
    }

    public ResourceLocation uploadAndGetTexture() {
        if (disposed) {
            return null;
        }
        if (wm3Instance != null) {
            return wm3Instance.updateAndGetTextureOnRenderThread();
        }
        synchronized (bufferLock) {
            if (bufferWidth <= 0 || bufferHeight <= 0 || frontBuffer == null) {
                return vlcTextureLocation;
            }
            if (dynamicTexture == null || textureWidth != bufferWidth || textureHeight != bufferHeight) {
                releaseVlcTextureOnRenderThread();
                textureWidth = bufferWidth;
                textureHeight = bufferHeight;
                dynamicTexture = new DynamicTexture(textureWidth, textureHeight, false);
                vlcTextureLocation = Minecraft.getInstance().getTextureManager().register(
                        "neocinema_screen_" + pos.getX() + "_" + pos.getY() + "_" + pos.getZ(),
                        dynamicTexture
                );
                frameDirty.set(true);
            }

            if (frameDirty.compareAndSet(true, false)) {
                GlStateManager._bindTexture(dynamicTexture.getId());
                GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
                frontBuffer.position(0);
                GL11.glTexSubImage2D(
                        GL11.GL_TEXTURE_2D,
                        0,
                        0,
                        0,
                        textureWidth,
                        textureHeight,
                        GL11.GL_RGBA,
                        GL11.GL_UNSIGNED_BYTE,
                        frontBuffer
                );
            }
        }
        return vlcTextureLocation;
    }

    public int getVideoWidth() {
        if (wm3Instance != null) {
            return wm3Instance.getVideoWidth();
        }
        return textureWidth;
    }

    public int getVideoHeight() {
        if (wm3Instance != null) {
            return wm3Instance.getVideoHeight();
        }
        return textureHeight;
    }

    public String getErrorDetail() {
        if (wm3Instance != null) {
            return wm3Instance.getErrorDetail();
        }
        return vlcErrorDetail;
    }

    public boolean hasPlaybackError() {
        if (wm3Instance != null) {
            return wm3Instance.hasError();
        }
        return vlcPlaybackError;
    }

    public boolean isSuspendedByDistance() {
        return suspendedByDistance;
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;

        if (wm3Instance != null) {
            wm3Instance.dispose();
            wm3Instance = null;
        }

        Minecraft.getInstance().execute(this::releaseVlcTextureOnRenderThread);

        EmbeddedMediaPlayer playerToRelease = this.vlcPlayer;
        this.vlcPlayer = null;
        MEDIA_CONTROL_EXECUTOR.execute(() -> {
            if (playerToRelease != null) {
                try {
                    playerToRelease.controls().stop();
                    playerToRelease.release();
                } catch (Exception ignored) {
                }
            }
            synchronized (bufferLock) {
                if (frontBuffer != null) {
                    MemoryUtil.memFree(frontBuffer);
                    frontBuffer = null;
                }
                if (backBuffer != null) {
                    MemoryUtil.memFree(backBuffer);
                    backBuffer = null;
                }
                bufferWidth = 0;
                bufferHeight = 0;
            }
        });
    }

    private void releaseVlcTextureOnRenderThread() {
        if (vlcTextureLocation != null) {
            try {
                Minecraft.getInstance().getTextureManager().release(vlcTextureLocation);
            } catch (Exception ignored) {
            }
            vlcTextureLocation = null;
        }
        if (dynamicTexture != null) {
            try {
                dynamicTexture.close();
            } catch (Exception ignored) {
            }
            dynamicTexture = null;
        }
        textureWidth = 0;
        textureHeight = 0;
    }

    private static String resolveClientUrl(String rawStreamUrl) {
        if (rawStreamUrl == null || rawStreamUrl.isBlank()) {
            return "";
        }
        if (!rawStreamUrl.startsWith(LocalMediaHttpServer.AUTO_HOST_SCHEME)) {
            return rawStreamUrl;
        }
        String rest = rawStreamUrl.substring(LocalMediaHttpServer.AUTO_HOST_SCHEME.length());
        String host = inferConnectedServerHost();
        if (host.contains(":") && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        return "http://" + host + ":" + rest;
    }

    private static String inferConnectedServerHost() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.hasSingleplayerServer()) {
            return "127.0.0.1";
        }
        ClientPacketListener conn = mc.getConnection();
        if (conn != null) {
            ServerData serverData = conn.getServerData();
            if (serverData != null && serverData.ip != null && !serverData.ip.isBlank()) {
                String ip = serverData.ip.trim();
                if (ip.startsWith("[")) {
                    int closeBracket = ip.indexOf(']');
                    if (closeBracket > 0) {
                        return ip.substring(0, closeBracket + 1);
                    }
                } else {
                    int colon = ip.indexOf(':');
                    if (colon > 0) {
                        return ip.substring(0, colon);
                    }
                }
                return ip;
            }
            SocketAddress remote = conn.getConnection().getRemoteAddress();
            if (remote instanceof InetSocketAddress inet) {
                return inet.getHostString();
            }
        }
        return "127.0.0.1";
    }

    private double computeDistanceToScreen(Vec3 eyePos, Direction facing, int widthBlocks, int heightBlocks) {
        double cx = pos.getX() + 0.5D + facing.getStepX() * 0.51D;
        double cy = pos.getY() + heightBlocks * 0.5D;
        double cz = pos.getZ() + 0.5D + facing.getStepZ() * 0.51D;

        Direction rightDir = facing.getCounterClockWise();
        double halfW = widthBlocks * 0.5D;
        double halfH = heightBlocks * 0.5D;

        double dx = eyePos.x - cx;
        double dy = eyePos.y - cy;
        double dz = eyePos.z - cz;

        double projRight = dx * rightDir.getStepX() + dz * rightDir.getStepZ();
        double projUp = dy;
        double projNormal = dx * facing.getStepX() + dz * facing.getStepZ();

        double clampedRight = Mth.clamp(projRight, -halfW, halfW);
        double clampedUp = Mth.clamp(projUp, -halfH, halfH);

        double diffRight = projRight - clampedRight;
        double diffUp = projUp - clampedUp;
        return Math.sqrt(diffRight * diffRight + diffUp * diffUp + projNormal * projNormal);
    }

    private final class RgbaBufferFormatCallback implements BufferFormatCallback {
        @Override
        public BufferFormat getBufferFormat(int sourceWidth, int sourceHeight) {
            int targetW = sourceWidth;
            int targetH = sourceHeight;
            VideoQualityTier quality = vlcQuality;
            if (targetW > quality.maxWidth || targetH > quality.maxHeight) {
                double scale = Math.min((double) quality.maxWidth / targetW, (double) quality.maxHeight / targetH);
                targetW = Math.max(2, ((int) Math.round(targetW * scale)) & ~1);
                targetH = Math.max(2, ((int) Math.round(targetH * scale)) & ~1);
            }
            int byteSize = targetW * targetH * 4;
            synchronized (bufferLock) {
                if (bufferWidth != targetW || bufferHeight != targetH || frontBuffer == null || backBuffer == null) {
                    if (frontBuffer != null) MemoryUtil.memFree(frontBuffer);
                    if (backBuffer != null) MemoryUtil.memFree(backBuffer);
                    frontBuffer = MemoryUtil.memCalloc(byteSize);
                    backBuffer = MemoryUtil.memCalloc(byteSize);
                    bufferWidth = targetW;
                    bufferHeight = targetH;
                }
            }
            return new BufferFormat("RGBA", targetW, targetH, new int[]{targetW * 4}, new int[]{targetH});
        }

        @Override
        public void allocatedBuffers(ByteBuffer[] buffers) {
        }
    }

    private final class RgbaRenderCallback implements RenderCallback {
        @Override
        public void display(MediaPlayer mediaPlayer, ByteBuffer[] nativeBuffers, BufferFormat bufferFormat) {
            if (disposed || !vlcMediaOpened || mediaPlayer != vlcPlayer || nativeBuffers == null
                    || nativeBuffers.length == 0 || nativeBuffers[0] == null) {
                return;
            }
            ByteBuffer src = nativeBuffers[0];
            synchronized (bufferLock) {
                if (backBuffer == null || frontBuffer == null) {
                    return;
                }
                int bytesToCopy = Math.min(src.capacity(), backBuffer.capacity());
                MemoryUtil.memCopy(MemoryUtil.memAddress(src), MemoryUtil.memAddress(backBuffer), bytesToCopy);
                ByteBuffer tmp = frontBuffer;
                frontBuffer = backBuffer;
                backBuffer = tmp;
                frameDirty.set(true);
            }
        }
    }
}
