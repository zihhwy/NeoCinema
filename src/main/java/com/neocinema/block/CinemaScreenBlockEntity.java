package com.neocinema.block;

import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.network.ModNetwork;
import com.neocinema.registry.ModRegistries;
import com.neocinema.server.MediaSourceResolver;
import com.neocinema.sync.CinemaPlaybackState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Authoritative server-side playback state holder for a 3D cinema screen.
 * Supports synchronized VOD playback speed (0.25x..3.0x) and live broadcast mode (Bilibili Live, YouTube Live, HLS/RTMP).
 */
public class CinemaScreenBlockEntity extends BlockEntity {
    private CinemaPlaybackState state = CinemaPlaybackState.empty();
    private final AtomicLong resolveTaskCounter = new AtomicLong(0L);
    private int syncHeartbeatTicks = 0;
    private boolean restoredNeedsReResolve = false;
    private boolean partsInitialized = false;

    public CinemaScreenBlockEntity(BlockPos pos, BlockState blockState) {
        super(ModRegistries.CINEMA_SCREEN_BE.get(), pos, blockState);
    }

    public CinemaPlaybackState getSnapshot() {
        return this.state;
    }

    public static void serverTick(Level level, BlockPos pos, BlockState blockState, CinemaScreenBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        if (!be.partsInitialized) {
            be.partsInitialized = true;
            be.syncPartBlocks();
        }

        if (be.restoredNeedsReResolve) {
            be.restoredNeedsReResolve = false;
            if (!be.state.rawInput().isBlank()) {
                long resumePos = be.state.computePositionMs(System.currentTimeMillis());
                boolean wasPlaying = be.state.playing();
                be.reResolveRestoredSource(be.state.rawInput(), resumePos, wasPlaying);
                return;
            }
        }

        if (be.state.playing()) {
            long now = System.currentTimeMillis();
            // Auto-stop at end of VOD video when duration is known and loop is disabled (never auto-stop live streams!)
            if (!be.state.live() && !be.state.loop() && be.state.durationMs() > 0L) {
                long wallElapsed = Math.max(0L, now - be.state.anchorServerTimeMs());
                long mediaElapsed = Math.round(wallElapsed * (double) be.state.effectiveSpeed());
                long currentPos = be.state.pausedPositionMs() + mediaElapsed;
                if (currentPos >= be.state.durationMs() + 500L) {
                    be.updateState(new CinemaPlaybackState(
                            be.state.rawInput(),
                            be.state.title(),
                            be.state.streamUrl(),
                            be.state.audioSlaveUrl(),
                            be.state.httpReferer(),
                            be.state.httpUserAgent(),
                            false,
                            0L,
                            now,
                            be.state.durationMs(),
                            be.state.playbackSpeed(),
                            false,
                            false,
                            false,
                            "",
                            be.state.screenWidth(),
                            be.state.screenHeight(),
                            be.state.keepAspectRatio(),
                            be.state.volume(),
                            be.state.audioRange(),
                            be.state.revision() + 1L
                    ));
                    return;
                }
            }

            be.syncHeartbeatTicks++;
            if (be.syncHeartbeatTicks >= 100) {
                be.syncHeartbeatTicks = 0;
                be.broadcastToTracking(serverLevel);
            }
        } else {
            be.syncHeartbeatTicks = 0;
        }
    }

    public void loadAndPlay(String rawInput) {
        if (this.level == null || this.level.isClientSide) {
            return;
        }
        String trimmed = rawInput == null ? "" : rawInput.trim();
        if (trimmed.isEmpty()) {
            stop();
            return;
        }

        long taskId = this.resolveTaskCounter.incrementAndGet();
        long now = System.currentTimeMillis();

        updateState(new CinemaPlaybackState(
                trimmed,
                "正在解析媒体源...",
                "",
                "",
                "",
                "",
                false,
                0L,
                now,
                0L,
                1.0f,
                false,
                this.state.loop(),
                true,
                "",
                this.state.screenWidth(),
                this.state.screenHeight(),
                this.state.keepAspectRatio(),
                this.state.volume(),
                this.state.audioRange(),
                this.state.revision() + 1L
        ));

        MinecraftServer server = this.level.getServer();
        MediaSourceResolver.resolveAsync(trimmed).whenComplete((result, throwable) -> {
            if (server == null) return;
            server.execute(() -> {
                if (this.isRemoved() || this.resolveTaskCounter.get() != taskId) {
                    return;
                }
                long finishNow = System.currentTimeMillis();
                if (throwable != null || result == null || !result.success()) {
                    String errMsg = throwable != null
                            ? ("解析异常: " + throwable.getMessage())
                            : (result != null ? result.errorMessage() : "未知错误");
                    updateState(new CinemaPlaybackState(
                            trimmed,
                            trimmed,
                            "",
                            "",
                            "",
                            "",
                            false,
                            0L,
                            finishNow,
                            0L,
                            1.0f,
                            false,
                            this.state.loop(),
                            false,
                            errMsg,
                            this.state.screenWidth(),
                            this.state.screenHeight(),
                            this.state.keepAspectRatio(),
                            this.state.volume(),
                            this.state.audioRange(),
                            this.state.revision() + 1L
                    ));
                    return;
                }

                updateState(new CinemaPlaybackState(
                        trimmed,
                        result.title(),
                        result.videoUrl(),
                        result.audioSlaveUrl(),
                        result.httpReferer(),
                        result.httpUserAgent(),
                        true,
                        0L,
                        finishNow,
                        result.durationMs(),
                        1.0f,
                        result.live(),
                        this.state.loop(),
                        false,
                        "",
                        this.state.screenWidth(),
                        this.state.screenHeight(),
                        this.state.keepAspectRatio(),
                        this.state.volume(),
                        this.state.audioRange(),
                        this.state.revision() + 1L
                ));
            });
        });
    }

    private void reResolveRestoredSource(String rawInput, long resumePosMs, boolean resumePlaying) {
        if (this.level == null || this.level.isClientSide) return;
        long taskId = this.resolveTaskCounter.incrementAndGet();
        MinecraftServer server = this.level.getServer();
        MediaSourceResolver.resolveAsync(rawInput).whenComplete((result, throwable) -> {
            if (server == null) return;
            server.execute(() -> {
                if (this.isRemoved() || this.resolveTaskCounter.get() != taskId || result == null || !result.success()) {
                    return;
                }
                long now = System.currentTimeMillis();
                updateState(new CinemaPlaybackState(
                        rawInput,
                        result.title(),
                        result.videoUrl(),
                        result.audioSlaveUrl(),
                        result.httpReferer(),
                        result.httpUserAgent(),
                        resumePlaying,
                        result.live() ? 0L : resumePosMs,
                        now,
                        result.durationMs() > 0 ? result.durationMs() : this.state.durationMs(),
                        result.live() ? 1.0f : this.state.effectiveSpeed(),
                        result.live(),
                        this.state.loop(),
                        false,
                        "",
                        this.state.screenWidth(),
                        this.state.screenHeight(),
                        this.state.keepAspectRatio(),
                        this.state.volume(),
                        this.state.audioRange(),
                        this.state.revision() + 1L
                ));
            });
        });
    }

    public void pause() {
        if (!this.state.playing()) return;
        long now = System.currentTimeMillis();
        long exactPos = this.state.computePositionMs(now);
        updateState(new CinemaPlaybackState(
                this.state.rawInput(),
                this.state.title(),
                this.state.streamUrl(),
                this.state.audioSlaveUrl(),
                this.state.httpReferer(),
                this.state.httpUserAgent(),
                false,
                exactPos,
                now,
                this.state.durationMs(),
                this.state.effectiveSpeed(),
                this.state.live(),
                this.state.loop(),
                false,
                this.state.errorMessage(),
                this.state.screenWidth(),
                this.state.screenHeight(),
                this.state.keepAspectRatio(),
                this.state.volume(),
                this.state.audioRange(),
                this.state.revision() + 1L
        ));
    }

    public void resume() {
        if (this.state.playing()) return;
        if (this.state.streamUrl().isBlank()) {
            if (!this.state.rawInput().isBlank()) {
                loadAndPlay(this.state.rawInput());
            }
            return;
        }
        long now = System.currentTimeMillis();
        long startFrom = this.state.live() ? 0L : this.state.pausedPositionMs();
        if (!this.state.live() && this.state.durationMs() > 0L && startFrom >= this.state.durationMs() - 500L) {
            startFrom = 0L;
        }
        updateState(new CinemaPlaybackState(
                this.state.rawInput(),
                this.state.title(),
                this.state.streamUrl(),
                this.state.audioSlaveUrl(),
                this.state.httpReferer(),
                this.state.httpUserAgent(),
                true,
                startFrom,
                now,
                this.state.durationMs(),
                this.state.effectiveSpeed(),
                this.state.live(),
                this.state.loop(),
                false,
                "",
                this.state.screenWidth(),
                this.state.screenHeight(),
                this.state.keepAspectRatio(),
                this.state.volume(),
                this.state.audioRange(),
                this.state.revision() + 1L
        ));
    }

    public void togglePlayPause() {
        if (this.state.playing()) {
            pause();
        } else {
            resume();
        }
    }

    public void stop() {
        this.resolveTaskCounter.incrementAndGet();
        long now = System.currentTimeMillis();
        updateState(new CinemaPlaybackState(
                this.state.rawInput(),
                "",
                "",
                "",
                "",
                "",
                false,
                0L,
                now,
                0L,
                1.0f,
                false,
                this.state.loop(),
                false,
                "",
                this.state.screenWidth(),
                this.state.screenHeight(),
                this.state.keepAspectRatio(),
                this.state.volume(),
                this.state.audioRange(),
                this.state.revision() + 1L
        ));
    }

    public void seek(long targetMs) {
        if (this.state.streamUrl().isBlank() || this.state.live()) return;
        long clamped = Math.max(0L, targetMs);
        if (this.state.durationMs() > 0L) {
            clamped = Math.min(clamped, this.state.durationMs());
        }
        long now = System.currentTimeMillis();
        updateState(new CinemaPlaybackState(
                this.state.rawInput(),
                this.state.title(),
                this.state.streamUrl(),
                this.state.audioSlaveUrl(),
                this.state.httpReferer(),
                this.state.httpUserAgent(),
                this.state.playing(),
                clamped,
                now,
                this.state.durationMs(),
                this.state.effectiveSpeed(),
                false,
                this.state.loop(),
                this.state.resolving(),
                this.state.errorMessage(),
                this.state.screenWidth(),
                this.state.screenHeight(),
                this.state.keepAspectRatio(),
                this.state.volume(),
                this.state.audioRange(),
                this.state.revision() + 1L
        ));
    }

    /**
     * Synchronously changes VOD playback speed across all viewers while re-anchoring exact current media position!
     */
    public void updatePlaybackSpeed(float newSpeed) {
        if (this.state.live()) {
            return;
        }
        float clampedSpeed = Mth.clamp(Math.round(newSpeed * 100.0f) / 100.0f, 0.25f, 3.0f);
        long now = System.currentTimeMillis();
        long exactCurrentPos = this.state.computePositionMs(now);
        updateState(new CinemaPlaybackState(
                this.state.rawInput(),
                this.state.title(),
                this.state.streamUrl(),
                this.state.audioSlaveUrl(),
                this.state.httpReferer(),
                this.state.httpUserAgent(),
                this.state.playing(),
                exactCurrentPos,
                now,
                this.state.durationMs(),
                clampedSpeed,
                false,
                this.state.loop(),
                this.state.resolving(),
                this.state.errorMessage(),
                this.state.screenWidth(),
                this.state.screenHeight(),
                this.state.keepAspectRatio(),
                this.state.volume(),
                this.state.audioRange(),
                this.state.revision() + 1L
        ));
    }

    /**
     * Reloads/resyncs live stream across all viewers to catch up to the latest live broadcast edge.
     */
    public void resyncLiveStream() {
        if (!this.state.rawInput().isBlank()) {
            loadAndPlay(this.state.rawInput());
        }
    }

    public void updateScreenGeometry(int width, int height, boolean keepAspect) {
        int maxW = NeoCinemaConfig.COMMON.maxScreenWidth.get();
        int maxH = NeoCinemaConfig.COMMON.maxScreenHeight.get();
        int clampedW = Mth.clamp(width, 1, maxW);
        int clampedH = Mth.clamp(height, 1, maxH);
        int oldW = this.state.screenWidth();
        int oldH = this.state.screenHeight();
        updateState(new CinemaPlaybackState(
                this.state.rawInput(),
                this.state.title(),
                this.state.streamUrl(),
                this.state.audioSlaveUrl(),
                this.state.httpReferer(),
                this.state.httpUserAgent(),
                this.state.playing(),
                this.state.pausedPositionMs(),
                this.state.anchorServerTimeMs(),
                this.state.durationMs(),
                this.state.effectiveSpeed(),
                this.state.live(),
                this.state.loop(),
                this.state.resolving(),
                this.state.errorMessage(),
                clampedW,
                clampedH,
                keepAspect,
                this.state.volume(),
                this.state.audioRange(),
                this.state.revision() + 1L
        ));
        if (oldW != clampedW || oldH != clampedH) {
            clearPartBlocksInBounds(oldW, oldH);
            syncPartBlocks();
        }
    }

    public void updateAudioAndLoop(float volume, int audioRange, boolean loop) {
        float clampedVol = Mth.clamp(volume, 0.0f, 2.0f);
        int clampedRange = Mth.clamp(audioRange, 4, 128);
        updateState(new CinemaPlaybackState(
                this.state.rawInput(),
                this.state.title(),
                this.state.streamUrl(),
                this.state.audioSlaveUrl(),
                this.state.httpReferer(),
                this.state.httpUserAgent(),
                this.state.playing(),
                this.state.pausedPositionMs(),
                this.state.anchorServerTimeMs(),
                this.state.durationMs(),
                this.state.effectiveSpeed(),
                this.state.live(),
                loop,
                this.state.resolving(),
                this.state.errorMessage(),
                this.state.screenWidth(),
                this.state.screenHeight(),
                this.state.keepAspectRatio(),
                clampedVol,
                clampedRange,
                this.state.revision() + 1L
        ));
    }

    public void onClientReportedDuration(long reportedDurationMs) {
        if (this.state.live() || reportedDurationMs <= 0L || reportedDurationMs > 86_400_000L * 7L) {
            return;
        }
        if (this.state.durationMs() <= 0L && !this.state.streamUrl().isBlank()) {
            updateState(new CinemaPlaybackState(
                    this.state.rawInput(),
                    this.state.title(),
                    this.state.streamUrl(),
                    this.state.audioSlaveUrl(),
                    this.state.httpReferer(),
                    this.state.httpUserAgent(),
                    this.state.playing(),
                    this.state.pausedPositionMs(),
                    this.state.anchorServerTimeMs(),
                    reportedDurationMs,
                    this.state.effectiveSpeed(),
                    false,
                    this.state.loop(),
                    this.state.resolving(),
                    this.state.errorMessage(),
                    this.state.screenWidth(),
                    this.state.screenHeight(),
                    this.state.keepAspectRatio(),
                    this.state.volume(),
                    this.state.audioRange(),
                    this.state.revision() + 1L
            ));
        }
    }

    public void onClientReportedLive() {
        if (!this.state.live() && !this.state.streamUrl().isBlank()) {
            String updatedTitle = this.state.title().startsWith("[直播]")
                    ? this.state.title()
                    : ("[直播] " + this.state.title());
            updateState(new CinemaPlaybackState(
                    this.state.rawInput(),
                    updatedTitle,
                    this.state.streamUrl(),
                    this.state.audioSlaveUrl(),
                    this.state.httpReferer(),
                    this.state.httpUserAgent(),
                    this.state.playing(),
                    0L,
                    System.currentTimeMillis(),
                    0L,
                    1.0f,
                    true,
                    false,
                    this.state.resolving(),
                    this.state.errorMessage(),
                    this.state.screenWidth(),
                    this.state.screenHeight(),
                    this.state.keepAspectRatio(),
                    this.state.volume(),
                    this.state.audioRange(),
                    this.state.revision() + 1L
            ));
        }
    }

    public boolean coversBlockPos(BlockPos candidate) {
        BlockState bs = getBlockState();
        if (!bs.hasProperty(CinemaScreenBlock.FACING)) return false;
        Direction facing = bs.getValue(CinemaScreenBlock.FACING);
        Direction rightDir = facing.getCounterClockWise();

        int w = Math.max(1, this.state.screenWidth());
        int h = Math.max(1, this.state.screenHeight());
        int minDx = -(w / 2);
        int maxDx = minDx + w - 1;

        int relX = candidate.getX() - this.worldPosition.getX();
        int relY = candidate.getY() - this.worldPosition.getY();
        int relZ = candidate.getZ() - this.worldPosition.getZ();

        if (relY < 0 || relY >= h) return false;
        int projRight = relX * rightDir.getStepX() + relZ * rightDir.getStepZ();
        int projNormal = relX * facing.getStepX() + relZ * facing.getStepZ();
        return projNormal == 0 && projRight >= minDx && projRight <= maxDx;
    }

    public void syncPartBlocks() {
        if (this.level == null || this.level.isClientSide) return;
        BlockState bs = getBlockState();
        if (!bs.hasProperty(CinemaScreenBlock.FACING)) return;
        Direction facing = bs.getValue(CinemaScreenBlock.FACING);
        Direction rightDir = facing.getCounterClockWise();

        int w = Math.max(1, this.state.screenWidth());
        int h = Math.max(1, this.state.screenHeight());
        int minDx = -(w / 2);
        int maxDx = minDx + w - 1;

        BlockState partState = ModRegistries.CINEMA_SCREEN_PART_BLOCK.get()
                .defaultBlockState()
                .setValue(CinemaScreenPartBlock.FACING, facing);

        for (int dy = 0; dy < h; dy++) {
            for (int dx = minDx; dx <= maxDx; dx++) {
                BlockPos target = this.worldPosition.offset(rightDir.getStepX() * dx, dy, rightDir.getStepZ() * dx);
                if (target.equals(this.worldPosition)) continue;
                if (this.level.isLoaded(target) && this.level.getBlockState(target).isAir()) {
                    this.level.setBlock(target, partState, Block.UPDATE_ALL);
                }
            }
        }
    }

    public void clearPartBlocks() {
        clearPartBlocksInBounds(this.state.screenWidth(), this.state.screenHeight());
    }

    private void clearPartBlocksInBounds(int w, int h) {
        if (this.level == null || this.level.isClientSide) return;
        BlockState bs = getBlockState();
        if (!bs.hasProperty(CinemaScreenBlock.FACING)) return;
        Direction facing = bs.getValue(CinemaScreenBlock.FACING);
        Direction rightDir = facing.getCounterClockWise();

        int minDx = -(Math.max(1, w) / 2);
        int maxDx = minDx + Math.max(1, w) - 1;
        for (int dy = 0; dy < Math.max(1, h); dy++) {
            for (int dx = minDx; dx <= maxDx; dx++) {
                BlockPos target = this.worldPosition.offset(rightDir.getStepX() * dx, dy, rightDir.getStepZ() * dx);
                if (target.equals(this.worldPosition)) continue;
                if (this.level.isLoaded(target) && this.level.getBlockState(target).is(ModRegistries.CINEMA_SCREEN_PART_BLOCK.get())) {
                    this.level.setBlock(target, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                }
            }
        }
    }

    public void applyClientState(CinemaPlaybackState incoming) {
        if (incoming.revision() >= this.state.revision() || this.state.revision() == 0L) {
            this.state = incoming;
        }
    }

    private void updateState(CinemaPlaybackState next) {
        CinemaPlaybackState merged = next.preserveExtrasFrom(this.state);
        updateStateRaw(merged);
    }

    private void updateStateRaw(CinemaPlaybackState next) {
        this.state = next;
        this.setChanged();
        if (this.level instanceof ServerLevel serverLevel) {
            serverLevel.sendBlockUpdated(this.worldPosition, getBlockState(), getBlockState(), Block.UPDATE_ALL);
            broadcastToTracking(serverLevel);
        }
    }

    public void updateDisplayPreferences(String qualityTier, String danmakuMode) {
        String normQ = CinemaPlaybackState.normalizeQuality(qualityTier);
        String normDm = CinemaPlaybackState.normalizeDanmakuMode(danmakuMode);
        updateStateRaw(this.state.withExtras(normQ, normDm, this.state.amplifier(), this.state.speakers(), this.state.revision() + 1L));
    }

    public void updateAmplifierAndSpeakers(com.neocinema.sync.AmplifierProfile ampProfile,
                                           java.util.List<com.neocinema.sync.SpeakerBinding> speakerList) {
        updateStateRaw(this.state.withExtras(
                this.state.qualityTier(),
                this.state.danmakuMode(),
                ampProfile == null ? com.neocinema.sync.AmplifierProfile.none() : ampProfile,
                speakerList == null ? java.util.List.of() : speakerList,
                this.state.revision() + 1L
        ));
    }

    public void detachAmplifier(BlockPos ampPos) {
        if (this.state.amplifier().active() && ampPos.equals(this.state.amplifier().amplifierPos())) {
            updateStateRaw(this.state.withExtras(
                    this.state.qualityTier(),
                    this.state.danmakuMode(),
                    com.neocinema.sync.AmplifierProfile.none(),
                    java.util.List.of(),
                    this.state.revision() + 1L
            ));
        }
    }

    public void upsertSpeaker(BlockPos speakerPos, com.neocinema.sync.SpeakerType type, com.neocinema.sync.SpeakerChannel channel) {
        if (speakerPos == null || channel == null) return;
        com.neocinema.sync.SpeakerType safeType = type == null ? com.neocinema.sync.SpeakerType.SURROUND_WALL : type;
        java.util.List<com.neocinema.sync.SpeakerBinding> list = new java.util.ArrayList<>(this.state.speakers());
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).pos().equals(speakerPos)) {
                list.set(i, new com.neocinema.sync.SpeakerBinding(speakerPos.immutable(), safeType, channel));
                replaced = true;
                break;
            }
        }
        if (!replaced && list.size() < CinemaPlaybackState.MAX_SPEAKERS) {
            list.add(new com.neocinema.sync.SpeakerBinding(speakerPos.immutable(), safeType, channel));
        }
        updateStateRaw(this.state.withExtras(this.state.qualityTier(), this.state.danmakuMode(), this.state.amplifier(), list, this.state.revision() + 1L));
    }

    public void removeSpeaker(BlockPos speakerPos) {
        if (speakerPos == null || this.state.speakers().isEmpty()) return;
        java.util.List<com.neocinema.sync.SpeakerBinding> list = new java.util.ArrayList<>(this.state.speakers());
        if (list.removeIf(sb -> sb.pos().equals(speakerPos))) {
            updateStateRaw(this.state.withExtras(this.state.qualityTier(), this.state.danmakuMode(), this.state.amplifier(), list, this.state.revision() + 1L));
        }
    }

    public void broadcastToTracking(ServerLevel serverLevel) {
        PacketDistributor.sendToPlayersTrackingChunk(
                serverLevel,
                new ChunkPos(this.worldPosition),
                new ModNetwork.CinemaStateSyncPayload(this.worldPosition, this.state, System.currentTimeMillis())
        );
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.put("CinemaState", this.state.toNbt());
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.contains("CinemaState")) {
            CinemaPlaybackState loaded = CinemaPlaybackState.fromNbt(tag.getCompound("CinemaState"));
            this.state = loaded;
            if (!loaded.rawInput().isBlank() && !loaded.streamUrl().isBlank()) {
                this.restoredNeedsReResolve = true;
            }
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = super.getUpdateTag(registries);
        tag.put("CinemaState", this.state.toNbt());
        tag.putLong("ServerNowMs", System.currentTimeMillis());
        return tag;
    }

    @Override
    public void handleUpdateTag(CompoundTag tag, HolderLookup.Provider lookupProvider) {
        super.handleUpdateTag(tag, lookupProvider);
        if (tag.contains("ServerNowMs")) {
            com.neocinema.sync.ClientClockSync.recordOneWayServerTimestamp(tag.getLong("ServerNowMs"));
        }
    }

    @Nullable
    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
