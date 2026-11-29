package com.neocinema.network;

import com.neocinema.NeoCinemaMod;
import com.neocinema.block.CinemaAmplifierBlockEntity;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.server.LocalMediaHttpServer;
import com.neocinema.server.ServerBiliCredentialManager;
import com.neocinema.sync.AmplifierProfile;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
import com.neocinema.sync.DspPreset;
import com.neocinema.sync.SpeakerBinding;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayList;
import java.util.List;

@EventBusSubscriber(modid = NeoCinemaMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
public final class ModNetwork {
    private static volatile ClientPacketHandler clientHandler;

    private ModNetwork() {
    }

    public static void setClientHandler(ClientPacketHandler handler) {
        clientHandler = handler;
    }

    @SubscribeEvent
    public static void registerPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");

        registrar.playToServer(ClockSyncPingPayload.TYPE, ClockSyncPingPayload.STREAM_CODEC, ClockSyncPingPayload::handle);
        registrar.playToClient(ClockSyncPongPayload.TYPE, ClockSyncPongPayload.STREAM_CODEC, ClockSyncPongPayload::handle);
        registrar.playToClient(CinemaStateSyncPayload.TYPE, CinemaStateSyncPayload.STREAM_CODEC, CinemaStateSyncPayload::handle);
        registrar.playToClient(OpenCinemaGuiPayload.TYPE, OpenCinemaGuiPayload.STREAM_CODEC, OpenCinemaGuiPayload::handle);
        registrar.playToClient(LocalFilesListPayload.TYPE, LocalFilesListPayload.STREAM_CODEC, LocalFilesListPayload::handle);
        registrar.playToServer(CinemaControlActionPayload.TYPE, CinemaControlActionPayload.STREAM_CODEC, CinemaControlActionPayload::handle);
        registrar.playToClient(SharedBiliCredentialSyncPayload.TYPE, SharedBiliCredentialSyncPayload.STREAM_CODEC, SharedBiliCredentialSyncPayload::handle);
        registrar.playToServer(UpdateSharedBiliCredentialPayload.TYPE, UpdateSharedBiliCredentialPayload.STREAM_CODEC, UpdateSharedBiliCredentialPayload::handle);
        registrar.playToServer(SendDanmakuPayload.TYPE, SendDanmakuPayload.STREAM_CODEC, SendDanmakuPayload::handle);
        registrar.playToClient(BroadcastDanmakuPayload.TYPE, BroadcastDanmakuPayload.STREAM_CODEC, BroadcastDanmakuPayload::handle);
        registrar.playToClient(OpenAmplifierGuiPayload.TYPE, OpenAmplifierGuiPayload.STREAM_CODEC, OpenAmplifierGuiPayload::handle);
        registrar.playToServer(UpdateAmplifierActionPayload.TYPE, UpdateAmplifierActionPayload.STREAM_CODEC, UpdateAmplifierActionPayload::handle);
    }

    public static void broadcastScreenDanmaku(net.minecraft.server.level.ServerLevel level, BlockPos pos,
                                              String senderName, String content, int rgbColor) {
        if (content == null) return;
        String clean = content.replace('\r', ' ').replace('\n', ' ').trim();
        if (clean.isEmpty()) return;
        if (clean.length() > 72) {
            clean = clean.substring(0, 72);
        }
        int color = (rgbColor & 0xFFFFFF) == 0 ? 0x55EEFF : (rgbColor & 0xFFFFFF);
        BroadcastDanmakuPayload pkt = new BroadcastDanmakuPayload(pos, senderName == null ? "" : senderName, clean, color);
        PacketDistributor.sendToPlayersNear(level, null, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D, 192.0D, pkt);
    }

    // 1. Clock Sync Ping (Client -> Server)
    public record ClockSyncPingPayload(long clientSendMs) implements CustomPacketPayload {
        public static final Type<ClockSyncPingPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "clock_ping"));
        public static final StreamCodec<ByteBuf, ClockSyncPingPayload> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, ClockSyncPingPayload::clientSendMs,
                ClockSyncPingPayload::new
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(ClockSyncPingPayload payload, IPayloadContext context) {
            if (context.player() instanceof ServerPlayer serverPlayer) {
                long serverNow = System.currentTimeMillis();
                PacketDistributor.sendToPlayer(serverPlayer, new ClockSyncPongPayload(payload.clientSendMs(), serverNow));
            }
        }
    }

    // 2. Clock Sync Pong (Server -> Client)
    public record ClockSyncPongPayload(long clientSendMs, long serverNowMs) implements CustomPacketPayload {
        public static final Type<ClockSyncPongPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "clock_pong"));
        public static final StreamCodec<ByteBuf, ClockSyncPongPayload> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_LONG, ClockSyncPongPayload::clientSendMs,
                ByteBufCodecs.VAR_LONG, ClockSyncPongPayload::serverNowMs,
                ClockSyncPongPayload::new
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(ClockSyncPongPayload payload, IPayloadContext context) {
            long receiveMs = System.currentTimeMillis();
            ClientClockSync.recordPong(payload.clientSendMs(), payload.serverNowMs(), receiveMs);
        }
    }

    // 3. Authoritative Screen State Sync (Server -> Client)
    public record CinemaStateSyncPayload(BlockPos pos, CinemaPlaybackState state, long serverNowMs) implements CustomPacketPayload {
        public static final Type<CinemaStateSyncPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "state_sync"));
        public static final StreamCodec<ByteBuf, CinemaStateSyncPayload> STREAM_CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, CinemaStateSyncPayload::pos,
                CinemaPlaybackState.STREAM_CODEC, CinemaStateSyncPayload::state,
                ByteBufCodecs.VAR_LONG, CinemaStateSyncPayload::serverNowMs,
                CinemaStateSyncPayload::new
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(CinemaStateSyncPayload payload, IPayloadContext context) {
            ClientClockSync.recordOneWayServerTimestamp(payload.serverNowMs());
            context.enqueueWork(() -> {
                ClientPacketHandler h = clientHandler;
                if (h != null) {
                    h.onStateSync(payload.pos(), payload.state(), payload.serverNowMs());
                }
            });
        }
    }

    // 4. Open Cinema Console GUI (Server -> Client)
    public record OpenCinemaGuiPayload(BlockPos pos, CinemaPlaybackState state, List<String> localFiles) implements CustomPacketPayload {
        public static final Type<OpenCinemaGuiPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "open_gui"));
        public static final StreamCodec<ByteBuf, OpenCinemaGuiPayload> STREAM_CODEC = StreamCodec.of(
                OpenCinemaGuiPayload::encode,
                OpenCinemaGuiPayload::decode
        );

        private static void encode(ByteBuf raw, OpenCinemaGuiPayload payload) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBlockPos(payload.pos);
            CinemaPlaybackState.STREAM_CODEC.encode(raw, payload.state);
            List<String> list = payload.localFiles == null ? List.of() : payload.localFiles;
            int count = Math.min(list.size(), 500);
            buf.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                buf.writeUtf(list.get(i), 512);
            }
        }

        private static OpenCinemaGuiPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            BlockPos pos = buf.readBlockPos();
            CinemaPlaybackState state = CinemaPlaybackState.STREAM_CODEC.decode(raw);
            int count = buf.readVarInt();
            List<String> files = new ArrayList<>(Math.min(count, 500));
            for (int i = 0; i < count; i++) {
                files.add(buf.readUtf(512));
            }
            return new OpenCinemaGuiPayload(pos, state, files);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(OpenCinemaGuiPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                ClientPacketHandler h = clientHandler;
                if (h != null) {
                    h.onOpenGui(payload.pos(), payload.state(), payload.localFiles());
                }
            });
        }
    }

    // 5. Refresh Local Files List (Server -> Client)
    public record LocalFilesListPayload(BlockPos pos, List<String> localFiles) implements CustomPacketPayload {
        public static final Type<LocalFilesListPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "local_files"));
        public static final StreamCodec<ByteBuf, LocalFilesListPayload> STREAM_CODEC = StreamCodec.of(
                LocalFilesListPayload::encode,
                LocalFilesListPayload::decode
        );

        private static void encode(ByteBuf raw, LocalFilesListPayload payload) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBlockPos(payload.pos);
            List<String> list = payload.localFiles == null ? List.of() : payload.localFiles;
            int count = Math.min(list.size(), 500);
            buf.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                buf.writeUtf(list.get(i), 512);
            }
        }

        private static LocalFilesListPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            BlockPos pos = buf.readBlockPos();
            int count = buf.readVarInt();
            List<String> files = new ArrayList<>(Math.min(count, 500));
            for (int i = 0; i < count; i++) {
                files.add(buf.readUtf(512));
            }
            return new LocalFilesListPayload(pos, files);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(LocalFilesListPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                ClientPacketHandler h = clientHandler;
                if (h != null) {
                    h.onLocalFilesList(payload.pos(), payload.localFiles());
                }
            });
        }
    }

    // 6. Control Action (Client -> Server)
    public enum ActionType {
        LOAD_SOURCE,
        TOGGLE_PLAY_PAUSE,
        STOP,
        SEEK,
        SET_SPEED,
        RESYNC_LIVE,
        UPDATE_SCREEN,
        UPDATE_AUDIO_LOOP,
        UPDATE_DISPLAY_PREFS,
        REPORT_DURATION,
        REPORT_LIVE,
        REQUEST_LOCAL_FILES
    }

    public record CinemaControlActionPayload(
            BlockPos pos,
            ActionType action,
            String stringArg,
            long longArg,
            int intArg1,
            int intArg2,
            float floatArg,
            boolean boolArg
    ) implements CustomPacketPayload {
        public static final Type<CinemaControlActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "control_action"));
        public static final StreamCodec<ByteBuf, CinemaControlActionPayload> STREAM_CODEC = StreamCodec.of(
                CinemaControlActionPayload::encode,
                CinemaControlActionPayload::decode
        );

        public static CinemaControlActionPayload loadSource(BlockPos pos, String source) {
            return new CinemaControlActionPayload(pos, ActionType.LOAD_SOURCE, source, 0L, 0, 0, 0f, false);
        }

        public static CinemaControlActionPayload togglePlayPause(BlockPos pos) {
            return new CinemaControlActionPayload(pos, ActionType.TOGGLE_PLAY_PAUSE, "", 0L, 0, 0, 0f, false);
        }

        public static CinemaControlActionPayload stop(BlockPos pos) {
            return new CinemaControlActionPayload(pos, ActionType.STOP, "", 0L, 0, 0, 0f, false);
        }

        public static CinemaControlActionPayload seek(BlockPos pos, long targetMs) {
            return new CinemaControlActionPayload(pos, ActionType.SEEK, "", targetMs, 0, 0, 0f, false);
        }

        public static CinemaControlActionPayload setSpeed(BlockPos pos, float speed) {
            return new CinemaControlActionPayload(pos, ActionType.SET_SPEED, "", 0L, 0, 0, speed, false);
        }

        public static CinemaControlActionPayload resyncLive(BlockPos pos) {
            return new CinemaControlActionPayload(pos, ActionType.RESYNC_LIVE, "", 0L, 0, 0, 0f, false);
        }

        public static CinemaControlActionPayload updateScreen(BlockPos pos, int width, int height, boolean keepAspect) {
            return new CinemaControlActionPayload(pos, ActionType.UPDATE_SCREEN, "", 0L, width, height, 0f, keepAspect);
        }

        public static CinemaControlActionPayload updateAudioLoop(BlockPos pos, float volume, int range, boolean loop) {
            return new CinemaControlActionPayload(pos, ActionType.UPDATE_AUDIO_LOOP, "", 0L, range, 0, volume, loop);
        }

        public static CinemaControlActionPayload updateDisplayPrefs(BlockPos pos, String qualityTier, String danmakuMode) {
            String combined = (qualityTier == null ? "1080P" : qualityTier) + "|" + (danmakuMode == null ? "HALF" : danmakuMode);
            return new CinemaControlActionPayload(pos, ActionType.UPDATE_DISPLAY_PREFS, combined, 0L, 0, 0, 0f, false);
        }

        public static CinemaControlActionPayload reportDuration(BlockPos pos, long durationMs) {
            return new CinemaControlActionPayload(pos, ActionType.REPORT_DURATION, "", durationMs, 0, 0, 0f, false);
        }

        public static CinemaControlActionPayload reportLive(BlockPos pos) {
            return new CinemaControlActionPayload(pos, ActionType.REPORT_LIVE, "", 0L, 0, 0, 0f, false);
        }

        public static CinemaControlActionPayload requestLocalFiles(BlockPos pos) {
            return new CinemaControlActionPayload(pos, ActionType.REQUEST_LOCAL_FILES, "", 0L, 0, 0, 0f, false);
        }

        private static void encode(ByteBuf raw, CinemaControlActionPayload p) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBlockPos(p.pos);
            buf.writeEnum(p.action);
            buf.writeUtf(p.stringArg == null ? "" : p.stringArg, 4096);
            buf.writeLong(p.longArg);
            buf.writeVarInt(p.intArg1);
            buf.writeVarInt(p.intArg2);
            buf.writeFloat(p.floatArg);
            buf.writeBoolean(p.boolArg);
        }

        private static CinemaControlActionPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            return new CinemaControlActionPayload(
                    buf.readBlockPos(),
                    buf.readEnum(ActionType.class),
                    buf.readUtf(4096),
                    buf.readLong(),
                    buf.readVarInt(),
                    buf.readVarInt(),
                    buf.readFloat(),
                    buf.readBoolean()
            );
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(CinemaControlActionPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                if (!(context.player() instanceof ServerPlayer player)) {
                    return;
                }
                if (!player.level().isLoaded(payload.pos) || player.distanceToSqr(payload.pos.getCenter()) > 512.0D * 512.0D) {
                    return;
                }
                BlockEntity be = player.level().getBlockEntity(payload.pos);
                if (!(be instanceof CinemaScreenBlockEntity screen)) {
                    return;
                }

                // Duration & live-mode metadata reporting is allowed from any viewer
                if (payload.action == ActionType.REPORT_DURATION) {
                    screen.onClientReportedDuration(payload.longArg);
                    return;
                }
                if (payload.action == ActionType.REPORT_LIVE) {
                    screen.onClientReportedLive();
                    return;
                }

                int requiredPerm = NeoCinemaConfig.COMMON.controlPermissionLevel.get();
                if (!player.hasPermissions(requiredPerm)) {
                    player.displayClientMessage(
                            net.minecraft.network.chat.Component.literal("§c[NeoCinema] 你没有操作此放映幕布的权限！"),
                            true
                    );
                    return;
                }

                switch (payload.action) {
                    case LOAD_SOURCE -> screen.loadAndPlay(payload.stringArg);
                    case TOGGLE_PLAY_PAUSE -> screen.togglePlayPause();
                    case STOP -> screen.stop();
                    case SEEK -> screen.seek(payload.longArg);
                    case SET_SPEED -> screen.updatePlaybackSpeed(payload.floatArg);
                    case RESYNC_LIVE -> screen.resyncLiveStream();
                    case UPDATE_SCREEN -> screen.updateScreenGeometry(payload.intArg1, payload.intArg2, payload.boolArg);
                    case UPDATE_AUDIO_LOOP -> screen.updateAudioAndLoop(payload.floatArg, payload.intArg1, payload.boolArg);
                    case UPDATE_DISPLAY_PREFS -> {
                        String raw = payload.stringArg == null ? "" : payload.stringArg;
                        int sep = raw.indexOf('|');
                        String q = sep >= 0 ? raw.substring(0, sep) : raw;
                        String dm = sep >= 0 ? raw.substring(sep + 1) : "HALF";
                        screen.updateDisplayPreferences(q, dm);
                    }
                    case REQUEST_LOCAL_FILES -> PacketDistributor.sendToPlayer(
                            player,
                            new LocalFilesListPayload(payload.pos, LocalMediaHttpServer.getInstance().listAvailableVideos())
                    );
                    default -> {
                    }
                }
                // Always echo authoritative state directly back to the acting player too (covers remote users up to 512 blocks away!)
                if (payload.action != ActionType.REQUEST_LOCAL_FILES) {
                    PacketDistributor.sendToPlayer(
                            player,
                            new CinemaStateSyncPayload(payload.pos, screen.getSnapshot(), System.currentTimeMillis())
                    );
                }
            });
        }
    }

    // 7. Server -> Client Shared Bilibili HD Credential Sync
    public record SharedBiliCredentialSyncPayload(
            boolean active,
            String accountName,
            String vipLabel,
            String cookie
    ) implements CustomPacketPayload {
        public static final Type<SharedBiliCredentialSyncPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "shared_bili_sync"));
        public static final StreamCodec<ByteBuf, SharedBiliCredentialSyncPayload> STREAM_CODEC = StreamCodec.of(
                SharedBiliCredentialSyncPayload::encode,
                SharedBiliCredentialSyncPayload::decode
        );

        private static void encode(ByteBuf raw, SharedBiliCredentialSyncPayload p) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBoolean(p.active);
            buf.writeUtf(p.accountName == null ? "" : p.accountName, 256);
            buf.writeUtf(p.vipLabel == null ? "" : p.vipLabel, 256);
            buf.writeUtf(p.cookie == null ? "" : p.cookie, 8192);
        }

        private static SharedBiliCredentialSyncPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            return new SharedBiliCredentialSyncPayload(
                    buf.readBoolean(),
                    buf.readUtf(256),
                    buf.readUtf(256),
                    buf.readUtf(8192)
            );
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(SharedBiliCredentialSyncPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                ClientPacketHandler h = clientHandler;
                if (h != null) {
                    h.onSharedBiliSync(payload.active(), payload.accountName(), payload.vipLabel(), payload.cookie());
                }
            });
        }
    }

    // 8. Client -> Server Toggle/Upload Server-Wide Shared Bilibili HD Credential
    public record UpdateSharedBiliCredentialPayload(
            boolean enable,
            String accountName,
            String vipLabel,
            String cookie
    ) implements CustomPacketPayload {
        public static final Type<UpdateSharedBiliCredentialPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "update_shared_bili"));
        public static final StreamCodec<ByteBuf, UpdateSharedBiliCredentialPayload> STREAM_CODEC = StreamCodec.of(
                UpdateSharedBiliCredentialPayload::encode,
                UpdateSharedBiliCredentialPayload::decode
        );

        private static void encode(ByteBuf raw, UpdateSharedBiliCredentialPayload p) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBoolean(p.enable);
            buf.writeUtf(p.accountName == null ? "" : p.accountName, 256);
            buf.writeUtf(p.vipLabel == null ? "" : p.vipLabel, 256);
            buf.writeUtf(p.cookie == null ? "" : p.cookie, 8192);
        }

        private static UpdateSharedBiliCredentialPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            return new UpdateSharedBiliCredentialPayload(
                    buf.readBoolean(),
                    buf.readUtf(256),
                    buf.readUtf(256),
                    buf.readUtf(8192)
            );
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(UpdateSharedBiliCredentialPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                if (!(context.player() instanceof ServerPlayer player)) {
                    return;
                }
                if (!NeoCinemaConfig.COMMON.allowSharedBiliCredential.get()) {
                    player.displayClientMessage(
                            net.minecraft.network.chat.Component.literal("§c[NeoCinema] 服务端配置已禁用全服共享 B站高清功能！"),
                            false
                    );
                    return;
                }
                int reqPerm = NeoCinemaConfig.COMMON.sharedBiliPermissionLevel.get();
                boolean isHost = player.server != null && player.server.isSingleplayerOwner(player.getGameProfile());
                if (!isHost && !player.hasPermissions(reqPerm)) {
                    player.displayClientMessage(
                            net.minecraft.network.chat.Component.literal("§c[NeoCinema] 仅服主/OP 可开关全服共享高清（服务端后台输入 /op "
                                    + player.getGameProfile().getName() + " 即可授权）"),
                            false
                    );
                    return;
                }
                ServerBiliCredentialManager.getInstance().updateAndBroadcast(
                        payload.enable(),
                        payload.accountName(),
                        payload.vipLabel(),
                        payload.cookie()
                );
                String tip = payload.enable()
                        ? ("§a[NeoCinema] 已开启全服共享 B站超清凭证 (账号: " + payload.accountName() + ")，全服玩家现可直接观看 1080P/4K！")
                        : "§e[NeoCinema] 已关闭并清除服务端共享 B站凭证。";
                player.displayClientMessage(net.minecraft.network.chat.Component.literal(tip), false);
            });
        }
    }

    // 9. Client -> Server Send In-Game Player Danmaku (allowed for all viewers near the screen!)
    private static final java.util.Map<java.util.UUID, Long> LAST_DANMAKU_MS = new java.util.concurrent.ConcurrentHashMap<>();

    public record SendDanmakuPayload(BlockPos pos, String content, int rgbColor) implements CustomPacketPayload {
        public static final Type<SendDanmakuPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "send_danmaku"));
        public static final StreamCodec<ByteBuf, SendDanmakuPayload> STREAM_CODEC = StreamCodec.of(
                SendDanmakuPayload::encode,
                SendDanmakuPayload::decode
        );

        private static void encode(ByteBuf raw, SendDanmakuPayload p) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBlockPos(p.pos);
            buf.writeUtf(p.content == null ? "" : p.content, 128);
            buf.writeInt(p.rgbColor);
        }

        private static SendDanmakuPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            return new SendDanmakuPayload(buf.readBlockPos(), buf.readUtf(128), buf.readInt());
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(SendDanmakuPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                if (!(context.player() instanceof ServerPlayer player)) {
                    return;
                }
                if (!(player.level() instanceof net.minecraft.server.level.ServerLevel serverLevel)) {
                    return;
                }
                if (!serverLevel.isLoaded(payload.pos) || player.distanceToSqr(payload.pos.getCenter()) > 512.0D * 512.0D) {
                    return;
                }
                if (!(serverLevel.getBlockEntity(payload.pos) instanceof CinemaScreenBlockEntity)) {
                    return;
                }
                long now = System.currentTimeMillis();
                Long prev = LAST_DANMAKU_MS.put(player.getUUID(), now);
                if (prev != null && now - prev < 400L) {
                    return;
                }
                broadcastScreenDanmaku(serverLevel, payload.pos, player.getGameProfile().getName(), payload.content(), payload.rgbColor());
            });
        }
    }

    // 10. Server -> Client Broadcast In-Game Player Danmaku
    public record BroadcastDanmakuPayload(BlockPos pos, String senderName, String content, int rgbColor) implements CustomPacketPayload {
        public static final Type<BroadcastDanmakuPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "broadcast_danmaku"));
        public static final StreamCodec<ByteBuf, BroadcastDanmakuPayload> STREAM_CODEC = StreamCodec.of(
                BroadcastDanmakuPayload::encode,
                BroadcastDanmakuPayload::decode
        );

        private static void encode(ByteBuf raw, BroadcastDanmakuPayload p) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBlockPos(p.pos);
            buf.writeUtf(p.senderName == null ? "" : p.senderName, 64);
            buf.writeUtf(p.content == null ? "" : p.content, 128);
            buf.writeInt(p.rgbColor);
        }

        private static BroadcastDanmakuPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            return new BroadcastDanmakuPayload(buf.readBlockPos(), buf.readUtf(64), buf.readUtf(128), buf.readInt());
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(BroadcastDanmakuPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                ClientPacketHandler h = clientHandler;
                if (h != null) {
                    h.onBroadcastDanmaku(payload.pos(), payload.senderName(), payload.content(), payload.rgbColor());
                }
            });
        }
    }

    // 11. Server -> Client Open AV Amplifier Mixer GUI
    public record OpenAmplifierGuiPayload(
            BlockPos ampPos,
            boolean hasScreen,
            BlockPos screenPos,
            AmplifierProfile profile,
            List<SpeakerBinding> speakers
    ) implements CustomPacketPayload {
        public static final Type<OpenAmplifierGuiPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "open_amp_gui"));
        public static final StreamCodec<ByteBuf, OpenAmplifierGuiPayload> STREAM_CODEC = StreamCodec.of(
                OpenAmplifierGuiPayload::encode,
                OpenAmplifierGuiPayload::decode
        );

        private static void encode(ByteBuf raw, OpenAmplifierGuiPayload p) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBlockPos(p.ampPos);
            buf.writeBoolean(p.hasScreen);
            buf.writeBlockPos(p.screenPos == null ? BlockPos.ZERO : p.screenPos);
            p.profile.encode(buf);
            List<SpeakerBinding> sp = p.speakers == null ? List.of() : p.speakers;
            int n = Math.min(sp.size(), CinemaPlaybackState.MAX_SPEAKERS);
            buf.writeVarInt(n);
            for (int i = 0; i < n; i++) {
                sp.get(i).encode(buf);
            }
        }

        private static OpenAmplifierGuiPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            BlockPos ampPos = buf.readBlockPos();
            boolean hasScreen = buf.readBoolean();
            BlockPos screenPos = buf.readBlockPos();
            AmplifierProfile profile = AmplifierProfile.decode(buf);
            int n = Math.min(buf.readVarInt(), CinemaPlaybackState.MAX_SPEAKERS);
            List<SpeakerBinding> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                list.add(SpeakerBinding.decode(buf));
            }
            return new OpenAmplifierGuiPayload(ampPos, hasScreen, screenPos, profile, list);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(OpenAmplifierGuiPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                ClientPacketHandler h = clientHandler;
                if (h != null) {
                    h.onOpenAmplifierGui(payload.ampPos(), payload.hasScreen(), payload.screenPos(),
                            payload.profile(), payload.speakers());
                }
            });
        }
    }

    // 12. Client -> Server Update AV Amplifier DSP Parameters
    public record UpdateAmplifierActionPayload(
            BlockPos ampPos,
            float masterGain,
            float subwooferGain,
            float centerVocalGain,
            DspPreset dspPreset
    ) implements CustomPacketPayload {
        public static final Type<UpdateAmplifierActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "update_amp"));
        public static final StreamCodec<ByteBuf, UpdateAmplifierActionPayload> STREAM_CODEC = StreamCodec.of(
                UpdateAmplifierActionPayload::encode,
                UpdateAmplifierActionPayload::decode
        );

        private static void encode(ByteBuf raw, UpdateAmplifierActionPayload p) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            buf.writeBlockPos(p.ampPos);
            buf.writeFloat(p.masterGain);
            buf.writeFloat(p.subwooferGain);
            buf.writeFloat(p.centerVocalGain);
            buf.writeEnum(p.dspPreset);
        }

        private static UpdateAmplifierActionPayload decode(ByteBuf raw) {
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            return new UpdateAmplifierActionPayload(
                    buf.readBlockPos(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readEnum(DspPreset.class)
            );
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public static void handle(UpdateAmplifierActionPayload payload, IPayloadContext context) {
            context.enqueueWork(() -> {
                if (!(context.player() instanceof ServerPlayer player)) {
                    return;
                }
                if (!player.level().isLoaded(payload.ampPos) || player.distanceToSqr(payload.ampPos.getCenter()) > 128.0D * 128.0D) {
                    return;
                }
                int reqPerm = NeoCinemaConfig.COMMON.controlPermissionLevel.get();
                if (!player.hasPermissions(reqPerm)) {
                    return;
                }
                if (player.level().getBlockEntity(payload.ampPos) instanceof CinemaAmplifierBlockEntity ampBe) {
                    ampBe.updateParameters(payload.masterGain(), payload.subwooferGain(), payload.centerVocalGain(), payload.dspPreset());
                    BlockPos scr = ampBe.getBoundScreenPos();
                    PacketDistributor.sendToPlayer(player, new OpenAmplifierGuiPayload(
                            payload.ampPos,
                            scr != null,
                            scr == null ? BlockPos.ZERO : scr,
                            ampBe.buildProfile(),
                            ampBe.getSpeakers()
                    ));
                }
            });
        }
    }
}
