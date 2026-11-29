package com.neocinema.sync;

import io.netty.buffer.ByteBuf;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable snapshot of a CinemaScreenBlockEntity's synchronized media timeline, playback speed, live mode,
 * screen geometry, unified remote display settings, AV Amplifier DSP profile, and bound 3D speaker array.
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
        String qualityTier,
        String danmakuMode,
        AmplifierProfile amplifier,
        List<SpeakerBinding> speakers,
        long revision
) {
    public static final int MAX_SPEAKERS = 32;

    public static final StreamCodec<ByteBuf, CinemaPlaybackState> STREAM_CODEC = StreamCodec.of(
            CinemaPlaybackState::encode,
            CinemaPlaybackState::decode
    );

    public CinemaPlaybackState {
        qualityTier = normalizeQuality(qualityTier);
        danmakuMode = normalizeDanmakuMode(danmakuMode);
        amplifier = (amplifier == null) ? AmplifierProfile.none() : amplifier;
        speakers = (speakers == null || speakers.isEmpty()) ? List.of() : List.copyOf(speakers);
    }

    public CinemaPlaybackState(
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
        this(rawInput, title, streamUrl, audioSlaveUrl, httpReferer, httpUserAgent,
                playing, pausedPositionMs, anchorServerTimeMs, durationMs, playbackSpeed,
                live, loop, resolving, errorMessage, screenWidth, screenHeight, keepAspectRatio,
                volume, audioRange, "1080P", "HALF", AmplifierProfile.none(), List.of(), revision);
    }

    public static CinemaPlaybackState empty() {
        return new CinemaPlaybackState(
                "", "", "", "", "", "",
                false, 0L, 0L, 0L, 1.0f, false, false, false, "",
                5, 3, true, 1.0f, 32, "1080P", "HALF", AmplifierProfile.none(), List.of(), 0L
        );
    }

    public CinemaPlaybackState withExtras(String newQualityTier, String newDanmakuMode,
                                          AmplifierProfile newAmp, List<SpeakerBinding> newSpeakers, long newRevision) {
        return new CinemaPlaybackState(
                rawInput, title, streamUrl, audioSlaveUrl, httpReferer, httpUserAgent,
                playing, pausedPositionMs, anchorServerTimeMs, durationMs, playbackSpeed,
                live, loop, resolving, errorMessage, screenWidth, screenHeight, keepAspectRatio,
                volume, audioRange, newQualityTier, newDanmakuMode, newAmp, newSpeakers, newRevision
        );
    }

    public CinemaPlaybackState preserveExtrasFrom(CinemaPlaybackState prev) {
        if (prev == null) return this;
        return withExtras(prev.qualityTier(), prev.danmakuMode(), prev.amplifier(), prev.speakers(), this.revision);
    }

    public static String normalizeQuality(String q) {
        if ("4K".equalsIgnoreCase(q)) return "4K";
        if ("720P".equalsIgnoreCase(q)) return "720P";
        return "1080P";
    }

    public static String normalizeDanmakuMode(String dm) {
        if ("FULL".equalsIgnoreCase(dm)) return "FULL";
        if ("OFF".equalsIgnoreCase(dm)) return "OFF";
        return "HALF";
    }

    public float effectiveSpeed() {
        if (live) {
            return 1.0f;
        }
        return playbackSpeed > 0.1f ? Mth.clamp(playbackSpeed, 0.25f, 3.0f) : 1.0f;
    }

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

    public boolean hasSubwoofer() {
        for (SpeakerBinding sb : speakers) {
            if (sb.type() == SpeakerType.SUBWOOFER || sb.channel() == SpeakerChannel.SUBWOOFER) {
                return true;
            }
        }
        return false;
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
        tag.putString("QualityTier", qualityTier);
        tag.putString("DanmakuMode", danmakuMode);
        tag.put("Amplifier", amplifier.toNbt());
        if (!speakers.isEmpty()) {
            ListTag spList = new ListTag();
            for (SpeakerBinding sb : speakers) {
                spList.add(sb.toNbt());
            }
            tag.put("Speakers", spList);
        }
        tag.putLong("Revision", revision);
        return tag;
    }

    public static CinemaPlaybackState fromNbt(CompoundTag tag) {
        List<SpeakerBinding> sp = new ArrayList<>();
        if (tag.contains("Speakers", Tag.TAG_LIST)) {
            ListTag list = tag.getList("Speakers", Tag.TAG_COMPOUND);
            int limit = Math.min(list.size(), MAX_SPEAKERS);
            for (int i = 0; i < limit; i++) {
                sp.add(SpeakerBinding.fromNbt(list.getCompound(i)));
            }
        }
        AmplifierProfile amp = tag.contains("Amplifier", Tag.TAG_COMPOUND)
                ? AmplifierProfile.fromNbt(tag.getCompound("Amplifier"))
                : AmplifierProfile.none();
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
                tag.contains("QualityTier") ? tag.getString("QualityTier") : "1080P",
                tag.contains("DanmakuMode") ? tag.getString("DanmakuMode") : "HALF",
                amp,
                sp,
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
        buf.writeUtf(state.qualityTier, 32);
        buf.writeUtf(state.danmakuMode, 32);
        state.amplifier.encode(buf);
        int spCount = Math.min(state.speakers.size(), MAX_SPEAKERS);
        buf.writeVarInt(spCount);
        for (int i = 0; i < spCount; i++) {
            state.speakers.get(i).encode(buf);
        }
        buf.writeLong(state.revision);
    }

    private static CinemaPlaybackState decode(ByteBuf rawBuf) {
        FriendlyByteBuf buf = new FriendlyByteBuf(rawBuf);
        String rawInput = buf.readUtf(4096);
        String title = buf.readUtf(1024);
        String streamUrl = buf.readUtf(8192);
        String audioSlaveUrl = buf.readUtf(8192);
        String httpReferer = buf.readUtf(1024);
        String httpUserAgent = buf.readUtf(1024);
        boolean playing = buf.readBoolean();
        long pausedPositionMs = buf.readLong();
        long anchorServerTimeMs = buf.readLong();
        long durationMs = buf.readLong();
        float playbackSpeed = buf.readFloat();
        boolean live = buf.readBoolean();
        boolean loop = buf.readBoolean();
        boolean resolving = buf.readBoolean();
        String errorMessage = buf.readUtf(1024);
        int screenWidth = buf.readVarInt();
        int screenHeight = buf.readVarInt();
        boolean keepAspectRatio = buf.readBoolean();
        float volume = buf.readFloat();
        int audioRange = buf.readVarInt();
        String qualityTier = buf.readUtf(32);
        String danmakuMode = buf.readUtf(32);
        AmplifierProfile amp = AmplifierProfile.decode(buf);
        int spCount = Math.min(buf.readVarInt(), MAX_SPEAKERS);
        List<SpeakerBinding> sp = new ArrayList<>(spCount);
        for (int i = 0; i < spCount; i++) {
            sp.add(SpeakerBinding.decode(buf));
        }
        long revision = buf.readLong();
        return new CinemaPlaybackState(
                rawInput, title, streamUrl, audioSlaveUrl, httpReferer, httpUserAgent,
                playing, pausedPositionMs, anchorServerTimeMs, durationMs, playbackSpeed,
                live, loop, resolving, errorMessage, screenWidth, screenHeight, keepAspectRatio,
                volume, audioRange, qualityTier, danmakuMode, amp, Collections.unmodifiableList(sp), revision
        );
    }
}
