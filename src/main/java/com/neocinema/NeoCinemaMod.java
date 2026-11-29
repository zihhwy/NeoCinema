package com.neocinema;

import com.mojang.logging.LogUtils;
import com.neocinema.command.CinemaCommand;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.network.ModNetwork;
import com.neocinema.registry.ModRegistries;
import com.neocinema.server.LocalMediaHttpServer;
import com.neocinema.server.ServerBiliCredentialManager;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;

@Mod(NeoCinemaMod.MOD_ID)
public class NeoCinemaMod {
    public static final String MOD_ID = "neocinema";
    public static final Logger LOGGER = LogUtils.getLogger();

    public NeoCinemaMod(IEventBus modEventBus, ModContainer modContainer) {
        ModRegistries.register(modEventBus);

        modContainer.registerConfig(ModConfig.Type.COMMON, NeoCinemaConfig.COMMON_SPEC);
        modContainer.registerConfig(ModConfig.Type.CLIENT, NeoCinemaConfig.CLIENT_SPEC);

        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerStarting);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedIn);
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        CinemaCommand.register(event.getDispatcher());
    }

    private void onServerStarting(ServerStartingEvent event) {
        LocalMediaHttpServer.getInstance().start(event.getServer());
        ServerBiliCredentialManager.getInstance().load(event.getServer());
    }

    private void onServerStopping(ServerStoppingEvent event) {
        LocalMediaHttpServer.getInstance().stop();
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer serverPlayer) {
            PacketDistributor.sendToPlayer(serverPlayer, new ModNetwork.ClockSyncPongPayload(
                    System.currentTimeMillis(),
                    System.currentTimeMillis()
            ));
            ServerBiliCredentialManager.getInstance().sendToPlayer(serverPlayer);
        }
    }
}
