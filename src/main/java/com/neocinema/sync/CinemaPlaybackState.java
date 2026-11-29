package com.neocinema.sync;

import io.netty.buffer.ByteBuf;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.Mth;

/**
 * Immutable snapshot of a CinemaScreenBlockEntity's synchronized media timeline, playback speed, live mode, and screen geometry.
 */
public record CinemaPlaybackState(
        String rawInput,
        String title,
        String streamUrl,
        String audioSlaveUrl,
        String httpReferer,
        String httpUserAgent,
        boolean playing,
        long pausedPositionMs,
        long anchorServerTimeMs,
        long durationMs,
        float playbackSpeed,
        boolean live,
        boolean loop,
        boolean resolving,
        String errorMessage,
        int screenWidth,
        int screenHeight,
        boolean keepAspectRatio,
        float volume,
        int audioRange,
        long revision
) {
    public static final StreamCodec<ByteBuf, CinemaPlaybackState> STREAM_CODEC = StreamCodec.of(
            CinemaPlaybackState::encode,
            CinemaPlaybackState::decode
    );

    public static CinemaPlaybackState empty() {
        return new CinemaPlaybackState(
                "", "", "", "", "", "",
                false, 0L, 0L, 0L, 1.0f, false, false, false, "",
                5, 3, true, 1.0f, 32, 0L
        );
    }

    public float effectiveSpeed() {
        if (live) {
            return 1.0f;
        }
        return playbackSpeed > 0.1f ? Mth.clamp(playbackSpeed, 0.25f, 3.0f) : 1.0f;
    }

    /**
     * Computes exact target playback position in milliseconds at the given server wall-clock timestamp,
     * factoring in synchronized playbackSpeed.
     */
    public long computePositionMs(long serverNowMs) {
        if (live) {
            return 0L;
        }
        if (!playing) {
            return Math.max(0L, pausedPositionMs);
        }
        long wallElapsed = Math.max(0L, serverNowMs - anchorServerTimeMs);
        long mediaElapsed = Math.round(wallElapsed * (double) effectiveSpeed());
        long pos = Math.max(0L, pausedPositionMs) + mediaElapsed;
        if (durationMs > 0L) {
            if (loop) {
                pos = pos % durationMs;
            } else if (pos > durationMs) {
                pos = durationMs;
            }
        }
        return pos;
    }

    public boolean hasPlayableStream() {
        return streamUrl != null && !streamUrl.isBlank() && !resolving && (errorMessage == null || errorMessage.isBlank());
    }

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putString("RawInput", rawInput == null ? "" : rawInput);
        tag.putString("Title", title == null ? "" : title);
        tag.putString("StreamUrl", streamUrl == null ? "" : streamUrl);
        tag.putString("AudioSlaveUrl", audioSlaveUrl == null ? "" : audioSlaveUrl);
        tag.putString("HttpReferer", httpReferer == null ? "" : httpReferer);
        tag.putString("HttpUserAgent", httpUserAgent == null ? "" : httpUserAgent);
        tag.putBoolean("Playing", playing);
        tag.putLong("PausedPositionMs", pausedPositionMs);
        tag.putLong("AnchorServerTimeMs", anchorServerTimeMs);
        tag.putLong("DurationMs", durationMs);
        tag.putFloat("PlaybackSpeed", effectiveSpeed());
        tag.putBoolean("Live", live);
        tag.putBoolean("Loop", loop);
        tag.putBoolean("Resolving", resolving);
        tag.putString("ErrorMessage", errorMessage == null ? "" : errorMessage);
        tag.putInt("ScreenWidth", screenWidth);
        tag.putInt("ScreenHeight", screenHeight);
        tag.putBoolean("KeepAspectRatio", keepAspectRatio);
        tag.putFloat("Volume", volume);
        tag.putInt("AudioRange", audioRange);
        tag.putLong("Revision", revision);
        return tag;
    }

    public static CinemaPlaybackState fromNbt(CompoundTag tag) {
        return new CinemaPlaybackState(
                tag.getString("RawInput"),
                tag.getString("Title"),
                tag.getString("StreamUrl"),
                tag.getString("AudioSlaveUrl"),
                tag.getString("HttpReferer"),
                tag.getString("HttpUserAgent"),
                tag.getBoolean("Playing"),
                tag.getLong("PausedPositionMs"),
                tag.getLong("AnchorServerTimeMs"),
                tag.getLong("DurationMs"),
                tag.contains("PlaybackSpeed") ? Mth.clamp(tag.getFloat("PlaybackSpeed"), 0.25f, 3.0f) : 1.0f,
                tag.getBoolean("Live"),
                tag.getBoolean("Loop"),
                tag.getBoolean("Resolving"),
                tag.getString("ErrorMessage"),
                tag.contains("ScreenWidth") ? Math.max(1, tag.getInt("ScreenWidth")) : 5,
                tag.contains("ScreenHeight") ? Math.max(1, tag.getInt("ScreenHeight")) : 3,
                !tag.contains("KeepAspectRatio") || tag.getBoolean("KeepAspectRatio"),
                tag.contains("Volume") ? tag.getFloat("Volume") : 1.0f,
                tag.contains("AudioRange") ? Math.max(4, tag.getInt("AudioRange")) : 32,
                tag.getLong("Revision")
        );
    }

    private static void encode(ByteBuf rawBuf, CinemaPlaybackState state) {
        FriendlyByteBuf buf = new FriendlyByteBuf(rawBuf);
        buf.writeUtf(state.rawInput == null ? "" : state.rawInput, 4096);
        buf.writeUtf(state.title == null ? "" : state.title, 1024);
        buf.writeUtf(state.streamUrl == null ? "" : state.streamUrl, 8192);
        buf.writeUtf(state.audioSlaveUrl == null ? "" : state.audioSlaveUrl, 8192);
        buf.writeUtf(state.httpReferer == null ? "" : state.httpReferer, 1024);
        buf.writeUtf(state.httpUserAgent == null ? "" : state.httpUserAgent, 1024);
        buf.writeBoolean(state.playing);
        buf.writeLong(state.pausedPositionMs);
        buf.writeLong(state.anchorServerTimeMs);
        buf.writeLong(state.durationMs);
        buf.writeFloat(state.effectiveSpeed());
        buf.writeBoolean(state.live);
        buf.writeBoolean(state.loop);
        buf.writeBoolean(state.resolving);
        buf.writeUtf(state.errorMessage == null ? "" : state.errorMessage, 1024);
        buf.writeVarInt(state.screenWidth);
        buf.writeVarInt(state.screenHeight);
        buf.writeBoolean(state.keepAspectRatio);
        buf.writeFloat(state.volume);
        buf.writeVarInt(state.audioRange);
        buf.writeLong(state.revision);
    }

    private static CinemaPlaybackState decode(ByteBuf rawBuf) {
        FriendlyByteBuf buf = new FriendlyByteBuf(rawBuf);
        return new CinemaPlaybackState(
                buf.readUtf(4096),
                buf.readUtf(1024),
                buf.readUtf(8192),
                buf.readUtf(8192),
                buf.readUtf(1024),
                buf.readUtf(1024),
                buf.readBoolean(),
                buf.readLong(),
                buf.readLong(),
                buf.readLong(),
                buf.readFloat(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readUtf(1024),
                buf.readVarInt(),
                buf.readVarInt(),
                buf.readBoolean(),
                buf.readFloat(),
                buf.readVarInt(),
                buf.readLong()
        );
    }
}
