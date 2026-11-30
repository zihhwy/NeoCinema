package com.neocinema.client;

import com.neocinema.NeoCinemaMod;
import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.client.danmaku.ScreenDanmakuManager;
import com.neocinema.client.gui.CinemaAmplifierScreen;
import com.neocinema.client.gui.CinemaControlScreen;
import com.neocinema.client.render.CinemaProjectorRenderer;
import com.neocinema.client.render.CinemaProjectorVolume;
import com.neocinema.client.render.CinemaRenderTypes;
import com.neocinema.client.render.CinemaScreenRenderer;
import com.neocinema.client.video.CinemaAudioOutput;
import com.neocinema.client.video.ClientBiliAuthManager;
import com.neocinema.client.video.ScreenVideoPlayer;
import com.neocinema.network.ClientPacketHandler;
import com.neocinema.network.ModNetwork;
import com.neocinema.registry.ModRegistries;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.sound.SoundEngineLoadEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages active client-side ScreenVideoPlayer instances, NTP clock ping bursts, and packet callbacks.
 */
public final class ClientCinemaManager implements ClientPacketHandler {
    public static final ClientCinemaManager INSTANCE = new ClientCinemaManager();

    private final Map<BlockPos, ScreenVideoPlayer> activePlayers = new ConcurrentHashMap<>();
    private int clockSyncTicks = 0;
    private int rapidCalibrationRemaining = 0;

    private ClientCinemaManager() {
    }

    public ScreenVideoPlayer getOrCreatePlayer(BlockPos pos) {
        return activePlayers.computeIfAbsent(pos.immutable(), ScreenVideoPlayer::new);
    }

    public ScreenVideoPlayer getPlayer(BlockPos pos) {
        return activePlayers.get(pos);
    }

    public void disposeAll() {
        for (ScreenVideoPlayer player : activePlayers.values()) {
            player.dispose();
        }
        activePlayers.clear();
        CinemaProjectorVolume.clear();
        ScreenDanmakuManager.INSTANCE.clearAll();
    }

    public void reloadAllActiveStreams() {
        for (ScreenVideoPlayer player : activePlayers.values()) {
            player.requestForceReload();
        }
    }

    @Override
    public void onStateSync(BlockPos pos, CinemaPlaybackState state, long serverNowMs) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && mc.level.getBlockEntity(pos) instanceof CinemaScreenBlockEntity screenBe) {
            screenBe.applyClientState(state);
        }
        ScreenDanmakuManager.INSTANCE.tickScreen(pos, state);
        if (mc.screen instanceof CinemaControlScreen gui && gui.getScreenPos().equals(pos)) {
            gui.onStateUpdated(state);
        }
    }

    @Override
    public void onOpenGui(BlockPos pos, CinemaPlaybackState state, List<String> localFiles) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && mc.level.getBlockEntity(pos) instanceof CinemaScreenBlockEntity screenBe) {
            screenBe.applyClientState(state);
        }
        ScreenDanmakuManager.INSTANCE.tickScreen(pos, state);
        mc.setScreen(new CinemaControlScreen(pos, state, localFiles));
    }

    @Override
    public void onOpenAmplifierGui(BlockPos ampPos, boolean hasScreen, BlockPos screenPos,
                                   com.neocinema.sync.AmplifierProfile profile,
                                   List<com.neocinema.sync.SpeakerBinding> speakers) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof CinemaAmplifierScreen ampGui && ampGui.getAmpPos().equals(ampPos)) {
            ampGui.updateFromServer(hasScreen, screenPos, profile, speakers);
        } else {
            mc.setScreen(new CinemaAmplifierScreen(ampPos, hasScreen, screenPos, profile, speakers));
        }
    }

    @Override
    public void onLocalFilesList(BlockPos pos, List<String> localFiles) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof CinemaControlScreen gui && gui.getScreenPos().equals(pos)) {
            gui.onLocalFilesUpdated(localFiles);
        }
    }

    @Override
    public void onSharedBiliSync(boolean active, String accountName, String vipLabel, String cookie) {
        ClientBiliAuthManager.onServerSharedSync(active, accountName, vipLabel, cookie);
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof CinemaControlScreen gui) {
            gui.onAuthUpdated();
        }
    }

    @Override
    public void onBroadcastDanmaku(BlockPos pos, String senderName, String content, int rgbColor) {
        ScreenDanmakuManager.INSTANCE.addPlayerDanmaku(pos, senderName, content, rgbColor);
    }

    private void onClientTick() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null || mc.getConnection() == null) {
            return;
        }

        // NTP-style clock calibration: 4 rapid samples on server join, then every 300 ticks (15s)
        clockSyncTicks++;
        if (rapidCalibrationRemaining > 0 && clockSyncTicks >= 20) {
            clockSyncTicks = 0;
            rapidCalibrationRemaining--;
            PacketDistributor.sendToServer(new ModNetwork.ClockSyncPingPayload(System.currentTimeMillis()));
        } else if (clockSyncTicks >= 300) {
            clockSyncTicks = 0;
            PacketDistributor.sendToServer(new ModNetwork.ClockSyncPingPayload(System.currentTimeMillis()));
        }

        // Tick all active video players and prune unloaded/broken screen blocks
        Iterator<Map.Entry<BlockPos, ScreenVideoPlayer>> it = activePlayers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, ScreenVideoPlayer> entry = it.next();
            BlockPos pos = entry.getKey();
            ScreenVideoPlayer videoPlayer = entry.getValue();

            if (!level.isLoaded(pos)) {
                videoPlayer.dispose();
                ScreenDanmakuManager.INSTANCE.removeScreen(pos);
                it.remove();
                continue;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (!(be instanceof CinemaScreenBlockEntity screenBe)) {
                videoPlayer.dispose();
                ScreenDanmakuManager.INSTANCE.removeScreen(pos);
                it.remove();
                continue;
            }
            BlockState blockState = screenBe.getBlockState();
            Direction facing = blockState.hasProperty(CinemaScreenBlock.FACING)
                    ? blockState.getValue(CinemaScreenBlock.FACING)
                    : Direction.NORTH;
            CinemaPlaybackState snap = screenBe.getSnapshot();
            videoPlayer.tick(snap, facing);
            ScreenDanmakuManager.INSTANCE.tickScreen(pos, snap);
        }
    }

    @EventBusSubscriber(modid = NeoCinemaMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModBusEvents {
        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event) {
            ModNetwork.setClientHandler(INSTANCE);
            event.enqueueWork(ClientBiliAuthManager::loadLocalFromDisk);
        }

        @SubscribeEvent
        public static void onSoundEngineLoad(SoundEngineLoadEvent event) {
            CinemaAudioOutput.onSoundEngineLoad();
        }

        @SubscribeEvent
        public static void onRegisterShaders(RegisterShadersEvent event) {
            CinemaRenderTypes.registerShaders(event);
        }

        @SubscribeEvent
        public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
            event.registerBlockEntityRenderer(ModRegistries.CINEMA_SCREEN_BE.get(), CinemaScreenRenderer::new);
            event.registerBlockEntityRenderer(ModRegistries.CINEMA_PROJECTOR_BE.get(), CinemaProjectorRenderer::new);
        }
    }

    @EventBusSubscriber(modid = NeoCinemaMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
    public static final class GameBusEvents {
        @SubscribeEvent
        public static void onRenderLevelStage(RenderLevelStageEvent event) {
            CinemaProjectorVolume.render(event);
        }

        @SubscribeEvent
        public static void onClientTick(ClientTickEvent.Post event) {
            INSTANCE.onClientTick();
        }

        @SubscribeEvent
        public static void onPlayerLogin(ClientPlayerNetworkEvent.LoggingIn event) {
            ClientClockSync.reset();
            INSTANCE.clockSyncTicks = 18;
            INSTANCE.rapidCalibrationRemaining = 4;
        }

        @SubscribeEvent
        public static void onPlayerLogout(ClientPlayerNetworkEvent.LoggingOut event) {
            INSTANCE.disposeAll();
            ClientClockSync.reset();
            ClientBiliAuthManager.clearServerSharedOnLogout();
        }

        @SubscribeEvent
        public static void onLevelUnload(LevelEvent.Unload event) {
            if (event.getLevel().isClientSide()) {
                INSTANCE.disposeAll();
            }
        }
    }
}
