package com.neocinema.client.video;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.mojang.logging.LogUtils;
import com.neocinema.client.ClientCinemaManager;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Handles in-game Bilibili official Passport QR Code login (zero Chromium required!),
 * local client credential persistence, server-shared HD credential fallback,
 * and live injection into WATERMeDIA 3.0 (WaterMediaConfig.platforms.biliBiliCookie) & LiveStreamResolver.
 */
public final class ClientBiliAuthManager {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String PASSPORT_GENERATE_URL = "https://passport.bilibili.com/x/passport-login/web/qrcode/generate";
    private static final String PASSPORT_POLL_URL = "https://passport.bilibili.com/x/passport-login/web/qrcode/poll?qrcode_key=";
    private static final String NAV_USER_URL = "https://api.bilibili.com/x/web-interface/nav";

    private static final ExecutorService AUTH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "neocinema-bili-auth");
        t.setDaemon(true);
        return t;
    });

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public enum QrState {
        IDLE,
        LOADING_QR,
        WAITING_SCAN,
        SCANNED_WAIT_CONFIRM,
        SUCCESS,
        EXPIRED,
        ERROR
    }

    // Personal local login (saved in .minecraft/config/neocinema-client-bili.json)
    private static volatile String localAccountName = "";
    private static volatile String localVipLabel = "";
    private static volatile String localCookie = "";

    // Server-shared HD login pushed by current server (in-memory only, wiped on disconnect)
    private static volatile boolean serverSharedActive = false;
    private static volatile String serverSharedAccountName = "";
    private static volatile String serverSharedVipLabel = "";
    private static volatile String serverSharedCookie = "";

    // Active QR code session state
    private static volatile QrState qrState = QrState.IDLE;
    private static volatile String qrStatusMessage = "点击“生成二维码”使用手机 B站 扫码登录";
    private static volatile String activeQrKey = "";
    private static volatile boolean[][] qrMatrix = null;
    private static volatile long lastPollWallMs = 0L;
    private static volatile boolean pollInFlight = false;

    private ClientBiliAuthManager() {
    }

    public static void loadLocalFromDisk() {
        try {
            Path file = getLocalSavePath();
            if (Files.isRegularFile(file)) {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
                localAccountName = getStr(obj, "accountName", "");
                localVipLabel = getStr(obj, "vipLabel", "");
                localCookie = getStr(obj, "cookie", "");
            }
        } catch (Exception e) {
            LOGGER.warn("[NeoCinema] Failed loading local Bilibili auth file", e);
        }
        applyEffectiveCookieToEngines(false);
    }

    private static void saveLocalToDisk() {
        try {
            Path file = getLocalSavePath();
            Files.createDirectories(file.getParent());
            JsonObject obj = new JsonObject();
            obj.addProperty("accountName", localAccountName);
            obj.addProperty("vipLabel", localVipLabel);
            obj.addProperty("cookie", localCookie);
            Files.writeString(file, GSON.toJson(obj), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOGGER.error("[NeoCinema] Failed saving local Bilibili auth file", e);
        }
    }

    private static Path getLocalSavePath() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("neocinema-client-bili.json");
    }

    public static void onServerSharedSync(boolean active, String accountName, String vipLabel, String cookie) {
        boolean changed = (serverSharedActive != active)
                || ! (cookie == null ? "" : cookie).equals(serverSharedCookie);
        serverSharedActive = active;
        serverSharedAccountName = accountName == null ? "" : accountName;
        serverSharedVipLabel = vipLabel == null ? "" : vipLabel;
        serverSharedCookie = cookie == null ? "" : cookie;
        applyEffectiveCookieToEngines(changed);
    }

    public static void clearServerSharedOnLogout() {
        serverSharedActive = false;
        serverSharedAccountName = "";
        serverSharedVipLabel = "";
        serverSharedCookie = "";
        applyEffectiveCookieToEngines(false);
    }

    public static void logoutLocal() {
        localAccountName = "";
        localVipLabel = "";
        localCookie = "";
        qrState = QrState.IDLE;
        qrMatrix = null;
        activeQrKey = "";
        qrStatusMessage = "已退出本机 B站账号";
        saveLocalToDisk();
        applyEffectiveCookieToEngines(true);
    }

    public static boolean hasLocalLogin() {
        return localCookie != null && !localCookie.isBlank();
    }

    public static String getLocalAccountName() {
        return localAccountName;
    }

    public static String getLocalVipLabel() {
        return localVipLabel;
    }

    public static String getLocalCookie() {
        return localCookie;
    }

    public static boolean isServerSharedActive() {
        return serverSharedActive && serverSharedCookie != null && !serverSharedCookie.isBlank();
    }

    public static String getServerSharedAccountName() {
        return serverSharedAccountName;
    }

    public static String getServerSharedVipLabel() {
        return serverSharedVipLabel;
    }

    public static String getEffectiveCookie() {
        if (hasLocalLogin()) {
            return localCookie;
        }
        if (isServerSharedActive()) {
            return serverSharedCookie;
        }
        return "";
    }

    public static String getShortBadgeText() {
        if (hasLocalLogin()) {
            return "§a📱B站: " + (localAccountName.isBlank() ? "已登录" : clip(localAccountName, 6));
        }
        if (isServerSharedActive()) {
            return "§b📱B站: 全服高清";
        }
        return "§e📱B站扫码超清";
    }

    /**
     * Pushes the effective Bilibili cookie into WATERMeDIA 3.0 and LiveStreamResolver,
     * and optionally reloads active Bilibili screens so they immediately switch to 1080P/4K!
     */
    public static void applyEffectiveCookieToEngines(boolean reloadActiveStreams) {
        String effective = getEffectiveCookie();
        LiveStreamResolver.setAuthCookie(effective);

        if (ModList.get().isLoaded("watermedia")) {
            WaterMediaCookieInjector.inject(effective);
        }
        if (reloadActiveStreams) {
            Minecraft.getInstance().execute(ClientCinemaManager.INSTANCE::reloadAllActiveStreams);
        }
    }

    // --- QR Code Generation & Polling ---

    public static QrState getQrState() {
        return qrState;
    }

    public static String getQrStatusMessage() {
        return qrStatusMessage;
    }

    public static boolean[][] getQrMatrix() {
        return qrMatrix;
    }

    public static void startNewQrLogin() {
        qrState = QrState.LOADING_QR;
        qrStatusMessage = "⏳ 正在获取 B站官方登录二维码...";
        qrMatrix = null;
        activeQrKey = "";
        lastPollWallMs = System.currentTimeMillis();

        CompletableFuture.runAsync(() -> {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(PASSPORT_GENERATE_URL))
                        .timeout(Duration.ofSeconds(10))
                        .header("User-Agent", LiveStreamResolver.BROWSER_UA)
                        .header("Referer", "https://www.bilibili.com/")
                        .GET()
                        .build();
                HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (getInt(root, "code", -1) != 0 || !root.has("data")) {
                    qrState = QrState.ERROR;
                    qrStatusMessage = "获取二维码失败: " + getStr(root, "message", "HTTP " + resp.statusCode());
                    return;
                }
                JsonObject data = root.getAsJsonObject("data");
                String qrUrl = getStr(data, "url", "");
                String qrKey = getStr(data, "qrcode_key", "");
                if (qrUrl.isBlank() || qrKey.isBlank()) {
                    qrState = QrState.ERROR;
                    qrStatusMessage = "B站返回的二维码数据为空";
                    return;
                }

                Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
                hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
                hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
                hints.put(EncodeHintType.MARGIN, 1);

                BitMatrix bitMatrix = new QRCodeWriter().encode(qrUrl, BarcodeFormat.QR_CODE, 0, 0, hints);
                int w = bitMatrix.getWidth();
                int h = bitMatrix.getHeight();
                boolean[][] matrix = new boolean[h][w];
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        matrix[y][x] = bitMatrix.get(x, y);
                    }
                }

                activeQrKey = qrKey;
                qrMatrix = matrix;
                qrState = QrState.WAITING_SCAN;
                qrStatusMessage = "请打开手机 B站 App 扫描左侧二维码";
                lastPollWallMs = System.currentTimeMillis();
            } catch (Exception e) {
                LOGGER.warn("[NeoCinema] Failed generating Bilibili QR code", e);
                qrState = QrState.ERROR;
                qrStatusMessage = "网络请求失败: " + e.getMessage();
            }
        }, AUTH_EXECUTOR);
    }

    public static void pollQrIfNeeded() {
        QrState st = qrState;
        if (st != QrState.WAITING_SCAN && st != QrState.SCANNED_WAIT_CONFIRM) {
            return;
        }
        String key = activeQrKey;
        if (key == null || key.isBlank() || pollInFlight) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastPollWallMs < 2000L) {
            return;
        }
        lastPollWallMs = now;
        pollInFlight = true;

        AUTH_EXECUTOR.execute(() -> {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(PASSPORT_POLL_URL + key))
                        .timeout(Duration.ofSeconds(10))
                        .header("User-Agent", LiveStreamResolver.BROWSER_UA)
                        .header("Referer", "https://www.bilibili.com/")
                        .GET()
                        .build();
                HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (!root.has("data") || !root.get("data").isJsonObject()) {
                    return;
                }
                JsonObject data = root.getAsJsonObject("data");
                int pollCode = getInt(data, "code", -1);

                if (pollCode == 86101) {
                    qrState = QrState.WAITING_SCAN;
                    qrStatusMessage = "请使用手机 B站 App 扫描二维码";
                } else if (pollCode == 86090) {
                    qrState = QrState.SCANNED_WAIT_CONFIRM;
                    qrStatusMessage = "§a✔ 已扫码！请在手机上点击“确认登录”";
                } else if (pollCode == 86038) {
                    qrState = QrState.EXPIRED;
                    qrStatusMessage = "§e二维码已过期，请点击“刷新二维码”";
                } else if (pollCode == 0) {
                    // Login succeeded! Extract cookies from Set-Cookie headers AND crossDomain URL params
                    Map<String, String> cookieMap = new LinkedHashMap<>();
                    List<String> setCookies = resp.headers().allValues("set-cookie");
                    for (String sc : setCookies) {
                        int semi = sc.indexOf(';');
                        String pair = semi > 0 ? sc.substring(0, semi).trim() : sc.trim();
                        int eq = pair.indexOf('=');
                        if (eq > 0) {
                            cookieMap.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                        }
                    }

                    String crossUrl = getStr(data, "url", "");
                    if (!crossUrl.isBlank()) {
                        try {
                            String query = URI.create(crossUrl).getRawQuery();
                            if (query != null) {
                                for (String part : query.split("&")) {
                                    int eq = part.indexOf('=');
                                    if (eq > 0) {
                                        String k = part.substring(0, eq);
                                        String v = URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
                                        if (k.equals("SESSDATA") || k.equals("bili_jct")
                                                || k.equals("DedeUserID") || k.equals("DedeUserID__ckMd5") || k.equals("sid")) {
                                            cookieMap.putIfAbsent(k, v);
                                        }
                                    }
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }

                    // Append device fingerprint buvid3/buvid4 so WBI & DASH endpoints work reliably
                    String fp = LiveStreamResolver.fetchFingerprintCookiePair();
                    if (!fp.isBlank()) {
                        for (String part : fp.split(";")) {
                            String trimmed = part.trim();
                            int eq = trimmed.indexOf('=');
                            if (eq > 0) {
                                cookieMap.putIfAbsent(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
                            }
                        }
                    }

                    StringBuilder cookieBuilder = new StringBuilder();
                    for (Map.Entry<String, String> e : cookieMap.entrySet()) {
                        if (!cookieBuilder.isEmpty()) cookieBuilder.append("; ");
                        cookieBuilder.append(e.getKey()).append('=').append(e.getValue());
                    }
                    String finalCookie = cookieBuilder.toString();
                    if (!cookieMap.containsKey("SESSDATA")) {
                        qrState = QrState.ERROR;
                        qrStatusMessage = "未提取到 SESSDATA 凭证，请重试";
                        return;
                    }

                    // Fetch user nickname & VIP status
                    String uname = cookieMap.getOrDefault("DedeUserID", "B站用户");
                    String vipText = "1080P 高清";
                    try {
                        HttpRequest navReq = HttpRequest.newBuilder(URI.create(NAV_USER_URL))
                                .timeout(Duration.ofSeconds(8))
                                .header("User-Agent", LiveStreamResolver.BROWSER_UA)
                                .header("Referer", "https://www.bilibili.com/")
                                .header("Cookie", finalCookie)
                                .GET()
                                .build();
                        HttpResponse<String> navResp = HTTP.send(navReq, HttpResponse.BodyHandlers.ofString());
                        JsonObject navRoot = JsonParser.parseString(navResp.body()).getAsJsonObject();
                        if (navRoot.has("data") && navRoot.get("data").isJsonObject()) {
                            JsonObject navData = navRoot.getAsJsonObject("data");
                            uname = getStr(navData, "uname", uname);
                            int vipStatus = getInt(navData, "vipStatus", 0);
                            vipText = (vipStatus == 1) ? "大会员 (1080P60/4K)" : "普通账号 (1080P)";
                        }
                    } catch (Exception ignored) {
                    }

                    localAccountName = uname;
                    localVipLabel = vipText;
                    localCookie = finalCookie;
                    activeQrKey = "";
                    qrState = QrState.SUCCESS;
                    qrStatusMessage = "§a🎉 登录成功: " + uname + " [" + vipText + "]";

                    saveLocalToDisk();
                    applyEffectiveCookieToEngines(true);
                }
            } catch (Exception e) {
                LOGGER.warn("[NeoCinema] QR poll warning: {}", e.toString());
            } finally {
                pollInFlight = false;
            }
        });
    }

    private static String clip(String s, int maxChars) {
        return s.length() <= maxChars ? s : s.substring(0, maxChars) + "..";
    }

    private static String getStr(JsonObject obj, String key, String def) {
        if (obj != null && obj.has(key)) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonPrimitive()) {
                return el.getAsString();
            }
        }
        return def;
    }

    private static int getInt(JsonObject obj, String key, int def) {
        if (obj != null && obj.has(key)) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonPrimitive()) {
                try {
                    return el.getAsInt();
                } catch (Exception ignored) {
                }
            }
        }
        return def;
    }

    /**
     * Isolated helper so org.watermedia.WaterMediaConfig is only classloaded when "watermedia" mod is present.
     */
    private static final class WaterMediaCookieInjector {
        static void inject(String cookie) {
            try {
                org.watermedia.WaterMediaConfig.platforms.biliBiliCookie = (cookie == null) ? "" : cookie;
                LOGGER.info("[NeoCinema] Updated WATERMeDIA 3.0 Bilibili cookie (loggedIn={})",
                        cookie != null && !cookie.isBlank());
            } catch (Throwable t) {
                LOGGER.warn("[NeoCinema] Could not inject cookie into WaterMediaConfig", t);
            }
        }
    }
}
