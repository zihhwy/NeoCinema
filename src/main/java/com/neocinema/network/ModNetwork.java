package com.neocinema.network;

import com.neocinema.NeoCinemaMod;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.server.LocalMediaHttpServer;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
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
                    case REQUEST_LOCAL_FILES -> PacketDistributor.sendToPlayer(
                            player,
                            new LocalFilesListPayload(payload.pos, LocalMediaHttpServer.getInstance().listAvailableVideos())
                    );
                    default -> {
                    }
                }
            });
        }
    }
}
