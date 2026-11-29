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
 * Per-screen LibVLC video decoder, OpenGL DynamicTexture uploader, PLL playback rate synchronizer,
 * and 3D spatial distance-attenuated audio controller.
 */
public final class ScreenVideoPlayer {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_VIDEO_WIDTH = 1920;
    private static final int MAX_VIDEO_HEIGHT = 1080;

    // Dedicated off-thread executor for blocking VLC start/stop/release calls so MC client FPS never stutters
    private static final ExecutorService MEDIA_CONTROL_EXECUTOR = Executors.newSingleThreadExecutor(
            r -> {
                Thread t = new Thread(r, "neocinema-vlc-ctl");
                t.setDaemon(true);
                return t;
            }
    );

    private final BlockPos pos;
    private EmbeddedMediaPlayer mediaPlayer;

    private final Object bufferLock = new Object();
    private ByteBuffer frontBuffer;
    private ByteBuffer backBuffer;
    private int bufferWidth = 0;
    private int bufferHeight = 0;
    private final AtomicBoolean frameDirty = new AtomicBoolean(false);

    private DynamicTexture dynamicTexture;
    private ResourceLocation textureLocation;
    private int textureWidth = 0;
    private int textureHeight = 0;

    private String loadedEffectiveUrl = "";
    private String loadedAudioSlaveUrl = "";
    private volatile boolean mediaOpened = false;
    private volatile boolean playbackError = false;
    private volatile boolean reportedDuration = false;
    private long mediaStartWallMs = 0L;
    private long lastHardSeekWallMs = 0L;
    private float currentRate = 1.0f;
    private int lastAppliedVolume = -1;
    private boolean suspendedByDistance = false;
    private volatile boolean disposed = false;

    public ScreenVideoPlayer(BlockPos pos) {
        this.pos = pos.immutable();
    }

    private void ensurePlayerCreated() {
        if (disposed || mediaPlayer != null) {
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
                playbackError = true;
                LOGGER.warn("[NeoCinema] VLC playback error at {} for URL {}", pos, loadedEffectiveUrl);
            }

            @Override
            public void playing(MediaPlayer mp) {
                mediaOpened = true;
                playbackError = false;
            }
        });
        this.mediaPlayer = player;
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

        // Check max decode distance to save CPU/GPU when player walks far away from the cinema
        double distToScreen = computeDistanceToScreen(player.getEyePosition(), facing, state.screenWidth(), state.screenHeight());
        int maxDist = NeoCinemaConfig.CLIENT.maxDecodeDistance.get();
        if (distToScreen > maxDist) {
            if (!suspendedByDistance && !loadedEffectiveUrl.isEmpty()) {
                suspendedByDistance = true;
                stopInternalAsync();
            }
            return;
        }
        if (suspendedByDistance) {
            suspendedByDistance = false;
            loadedEffectiveUrl = ""; // Trigger clean reload synced to current server timestamp!
        }

        if (!state.hasPlayableStream()) {
            if (!loadedEffectiveUrl.isEmpty()) {
                loadedEffectiveUrl = "";
                loadedAudioSlaveUrl = "";
                stopInternalAsync();
            }
            return;
        }

        if (!VlcRuntimeManager.isAvailable()) {
            return;
        }

        String effectiveUrl = resolveClientUrl(state.streamUrl());
        if (effectiveUrl.isBlank()) {
            return;
        }

        // Load or switch stream if URL changed
        if (!effectiveUrl.equals(loadedEffectiveUrl) || !state.audioSlaveUrl().equals(loadedAudioSlaveUrl)) {
            loadedEffectiveUrl = effectiveUrl;
            loadedAudioSlaveUrl = state.audioSlaveUrl();
            reportedDuration = false;
            playbackError = false;
            mediaOpened = false;
            currentRate = 1.0f;
            lastAppliedVolume = -1;

            long initialTargetMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            startStreamAsync(effectiveUrl, state, initialTargetMs);
            return;
        }

        EmbeddedMediaPlayer mp = this.mediaPlayer;
        if (mp == null) {
            return;
        }

        // Update 3D spatial audio volume every tick
        updateSpatialVolume(mp, state, distToScreen);

        if (!mediaOpened) {
            return;
        }

        // Report video duration to server once known (for local MP4s / direct links without yt-dlp metadata)
        long lengthMs = mp.status().length();
        if (!reportedDuration && lengthMs > 0L && state.durationMs() <= 0L) {
            reportedDuration = true;
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.reportDuration(pos, lengthMs));
        }

        long nowWall = System.currentTimeMillis();
        long targetMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
        boolean vlcIsPlaying = mp.status().isPlaying();

        if (!state.playing()) {
            if (vlcIsPlaying) {
                MEDIA_CONTROL_EXECUTOR.execute(() -> {
                    if (!disposed && mediaPlayer != null) {
                        mediaPlayer.controls().setPause(true);
                        if (Math.abs(mediaPlayer.status().time() - targetMs) > 250L) {
                            mediaPlayer.controls().setTime(targetMs);
                        }
                    }
                });
            } else if (nowWall - lastHardSeekWallMs > 1500L && Math.abs(mp.status().time() - targetMs) > 400L) {
                lastHardSeekWallMs = nowWall;
                MEDIA_CONTROL_EXECUTOR.execute(() -> {
                    if (!disposed && mediaPlayer != null) {
                        mediaPlayer.controls().setTime(targetMs);
                    }
                });
            }
            return;
        }

        // State IS playing: ensure VLC is unpaused and tightly synchronized!
        if (!vlcIsPlaying && nowWall - mediaStartWallMs > 1500L && !playbackError) {
            MEDIA_CONTROL_EXECUTOR.execute(() -> {
                if (!disposed && mediaPlayer != null) {
                    // Handle loop restart if VLC reached end-of-stream slightly before next cycle
                    if (state.loop()) {
                        mediaPlayer.controls().play();
                        mediaPlayer.controls().setTime(targetMs);
                    } else if (lengthMs <= 0L || targetMs < lengthMs - 800L) {
                        mediaPlayer.controls().play();
                    }
                }
            });
            return;
        }

        // Allow 1.5s initial buffering grace period before drift controller engages
        if (nowWall - mediaStartWallMs < 1500L) {
            return;
        }

        long actualMs = mp.status().time();
        if (actualMs < 0L) {
            return;
        }

        long driftMs = actualMs - targetMs; // >0 means client is ahead, <0 means client is behind
        int softThreshold = NeoCinemaConfig.CLIENT.softSyncDriftMs.get();
        int hardThreshold = NeoCinemaConfig.CLIENT.hardSeekDriftMs.get();

        if (Math.abs(driftMs) > hardThreshold) {
            if (nowWall - lastHardSeekWallMs >= 2500L) {
                lastHardSeekWallMs = nowWall;
                setPlaybackRateIfNeeded(1.0f);
                MEDIA_CONTROL_EXECUTOR.execute(() -> {
                    if (!disposed && mediaPlayer != null && mediaPlayer.status().isSeekable()) {
                        mediaPlayer.controls().setTime(targetMs);
                    }
                });
            }
        } else if (driftMs < -softThreshold) {
            // Client is slightly behind server -> gently accelerate (1.05x) to catch up seamlessly without audio pop
            setPlaybackRateIfNeeded(1.05f);
        } else if (driftMs > softThreshold) {
            // Client is slightly ahead of server -> gently decelerate (0.95x) to align seamlessly
            setPlaybackRateIfNeeded(0.95f);
        } else {
            // Locked within ±120ms across all players!
            setPlaybackRateIfNeeded(1.0f);
        }
    }

    private void setPlaybackRateIfNeeded(float desiredRate) {
        if (Math.abs(this.currentRate - desiredRate) > 0.005f) {
            this.currentRate = desiredRate;
            MEDIA_CONTROL_EXECUTOR.execute(() -> {
                if (!disposed && mediaPlayer != null) {
                    mediaPlayer.controls().setRate(desiredRate);
                }
            });
        }
    }

    private void startStreamAsync(String effectiveUrl, CinemaPlaybackState state, long startPosMs) {
        this.mediaStartWallMs = System.currentTimeMillis();
        this.lastHardSeekWallMs = this.mediaStartWallMs;
        MEDIA_CONTROL_EXECUTOR.execute(() -> {
            if (disposed) return;
            ensurePlayerCreated();
            if (mediaPlayer == null) return;

            List<String> options = new ArrayList<>();
            int caching = NeoCinemaConfig.CLIENT.networkCachingMs.get();
            options.add(":network-caching=" + caching);
            if (startPosMs > 500L) {
                // VLC :start-time takes seconds (supports decimals)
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

            if (state.playing()) {
                mediaPlayer.media().play(effectiveUrl, options.toArray(String[]::new));
            } else {
                mediaPlayer.media().startPaused(effectiveUrl, options.toArray(String[]::new));
            }
        });
    }

    private void stopInternalAsync() {
        MEDIA_CONTROL_EXECUTOR.execute(() -> {
            if (mediaPlayer != null) {
                try {
                    mediaPlayer.controls().stop();
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void updateSpatialVolume(EmbeddedMediaPlayer mp, CinemaPlaybackState state, double distance) {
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

        int vlcVol = state.playing()
                ? Math.round(Mth.clamp(state.volume() * clientMult * mcMaster * mcRecords * attenuation, 0.0f, 1.5f) * 100.0f)
                : 0;

        if (Math.abs(vlcVol - lastAppliedVolume) >= 2 || (vlcVol == 0 && lastAppliedVolume != 0)) {
            lastAppliedVolume = vlcVol;
            final int targetVol = vlcVol;
            MEDIA_CONTROL_EXECUTOR.execute(() -> {
                if (!disposed && mediaPlayer != null) {
                    mediaPlayer.audio().setVolume(targetVol);
                }
            });
        }
    }

    /**
     * Uploads any newly decoded video frame to the GPU DynamicTexture on the Render Thread
     * using zero-loop DMA glTexSubImage2D, and returns the bound ResourceLocation.
     */
    public ResourceLocation uploadAndGetTexture() {
        if (disposed) {
            return null;
        }
        synchronized (bufferLock) {
            if (bufferWidth <= 0 || bufferHeight <= 0 || frontBuffer == null) {
                return textureLocation;
            }
            if (dynamicTexture == null || textureWidth != bufferWidth || textureHeight != bufferHeight) {
                releaseTextureOnRenderThread();
                textureWidth = bufferWidth;
                textureHeight = bufferHeight;
                dynamicTexture = new DynamicTexture(textureWidth, textureHeight, false);
                textureLocation = Minecraft.getInstance().getTextureManager().register(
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
        return textureLocation;
    }

    public int getVideoWidth() {
        return textureWidth;
    }

    public int getVideoHeight() {
        return textureHeight;
    }

    public boolean hasPlaybackError() {
        return playbackError;
    }

    public boolean isSuspendedByDistance() {
        return suspendedByDistance;
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;

        Minecraft.getInstance().execute(this::releaseTextureOnRenderThread);

        EmbeddedMediaPlayer playerToRelease = this.mediaPlayer;
        this.mediaPlayer = null;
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

    private void releaseTextureOnRenderThread() {
        if (textureLocation != null) {
            try {
                Minecraft.getInstance().getTextureManager().release(textureLocation);
            } catch (Exception ignored) {
            }
            textureLocation = null;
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

    /**
     * Resolves neocinema-local://<port>/stream/... into http://<connectedServerHost>:<port>/stream/...
     */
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
            host = "[" + host + "]"; // IPv6 literal formatting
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
                // Strip ":port" from IPv4 or domain if present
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

    /**
     * Computes exact shortest Euclidean distance from listener eye position to the 3D rectangular screen plane.
     */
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

        // Project delta onto screen basis (right, up, normal)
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
            if (targetW > MAX_VIDEO_WIDTH || targetH > MAX_VIDEO_HEIGHT) {
                double scale = Math.min((double) MAX_VIDEO_WIDTH / targetW, (double) MAX_VIDEO_HEIGHT / targetH);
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
            // Request RGBA directly from LibVLC swscale so glTexSubImage2D(GL_RGBA) uploads with zero CPU swizzling!
            return new BufferFormat("RGBA", targetW, targetH, new int[]{targetW * 4}, new int[]{targetH});
        }

        @Override
        public void allocatedBuffers(ByteBuffer[] buffers) {
        }
    }

    private final class RgbaRenderCallback implements RenderCallback {
        @Override
        public void display(MediaPlayer mediaPlayer, ByteBuffer[] nativeBuffers, BufferFormat bufferFormat) {
            if (disposed || nativeBuffers == null || nativeBuffers.length == 0 || nativeBuffers[0] == null) {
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
