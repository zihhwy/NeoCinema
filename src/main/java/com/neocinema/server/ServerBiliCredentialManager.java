package com.neocinema.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.network.ModNetwork;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Manages the optional server-wide shared Bilibili HD login credential ("服主共享高清开关").
 * Stored on the server in config/neocinema-shared-bili.json and automatically pushed to online clients
 * so all players can watch 1080P / 1080P60 / 4K Bilibili streams directly from Bilibili CDN (0 FRP traffic!).
 */
public final class ServerBiliCredentialManager {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final ServerBiliCredentialManager INSTANCE = new ServerBiliCredentialManager();

    private Path saveFile;
    private boolean enabled = false;
    private String accountName = "";
    private String vipLabel = "";
    private String cookie = "";

    private ServerBiliCredentialManager() {
    }

    public static ServerBiliCredentialManager getInstance() {
        return INSTANCE;
    }

    public synchronized void load(MinecraftServer server) {
        Path configDir = server.getServerDirectory().resolve("config");
        this.saveFile = configDir.resolve("neocinema-shared-bili.json");
        this.enabled = false;
        this.accountName = "";
        this.vipLabel = "";
        this.cookie = "";

        if (!Files.isRegularFile(this.saveFile)) {
            return;
        }
        try {
            String raw = Files.readString(this.saveFile, StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
            this.enabled = obj.has("enabled") && obj.get("enabled").getAsBoolean();
            this.accountName = obj.has("accountName") ? obj.get("accountName").getAsString() : "";
            this.vipLabel = obj.has("vipLabel") ? obj.get("vipLabel").getAsString() : "";
            this.cookie = obj.has("cookie") ? obj.get("cookie").getAsString() : "";
            if (this.enabled && !this.cookie.isBlank()) {
                LOGGER.info("[NeoCinema] Loaded server-shared Bilibili HD credential (account: {}, tier: {})",
                        this.accountName, this.vipLabel);
            }
        } catch (Exception e) {
            LOGGER.warn("[NeoCinema] Failed reading neocinema-shared-bili.json", e);
        }
    }

    public synchronized void updateAndBroadcast(boolean enable, String accountName, String vipLabel, String cookie) {
        if (!NeoCinemaConfig.COMMON.allowSharedBiliCredential.get()) {
            this.enabled = false;
            this.accountName = "";
            this.vipLabel = "";
            this.cookie = "";
        } else if (enable && cookie != null && !cookie.isBlank()) {
            this.enabled = true;
            this.accountName = accountName == null ? "" : accountName;
            this.vipLabel = vipLabel == null ? "" : vipLabel;
            this.cookie = cookie.trim();
        } else {
            this.enabled = false;
            this.accountName = "";
            this.vipLabel = "";
            this.cookie = "";
        }
        saveToDisk();
        PacketDistributor.sendToAllPlayers(buildSyncPayload());
    }

    public synchronized void sendToPlayer(ServerPlayer player) {
        PacketDistributor.sendToPlayer(player, buildSyncPayload());
    }

    public synchronized ModNetwork.SharedBiliCredentialSyncPayload buildSyncPayload() {
        boolean active = this.enabled
                && NeoCinemaConfig.COMMON.allowSharedBiliCredential.get()
                && this.cookie != null
                && !this.cookie.isBlank();
        return new ModNetwork.SharedBiliCredentialSyncPayload(
                active,
                active ? this.accountName : "",
                active ? this.vipLabel : "",
                active ? this.cookie : ""
        );
    }

    public synchronized boolean isActive() {
        return this.enabled
                && NeoCinemaConfig.COMMON.allowSharedBiliCredential.get()
                && this.cookie != null
                && !this.cookie.isBlank();
    }

    public synchronized String getAccountName() {
        return this.accountName;
    }

    private void saveToDisk() {
        if (this.saveFile == null) return;
        try {
            Files.createDirectories(this.saveFile.getParent());
            JsonObject obj = new JsonObject();
            obj.addProperty("enabled", this.enabled);
            obj.addProperty("accountName", this.accountName);
            obj.addProperty("vipLabel", this.vipLabel);
            obj.addProperty("cookie", this.cookie);
            Files.writeString(this.saveFile, GSON.toJson(obj), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.error("[NeoCinema] Failed saving neocinema-shared-bili.json", e);
        }
    }
}
