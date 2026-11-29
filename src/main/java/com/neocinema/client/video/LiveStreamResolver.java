package com.neocinema.client.video;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Client-side Bilibili Live room resolver.
 * Works around WATERMeDIA 3.0's BiliBiliPlatform bug (where numeric room_id causes error 2056),
 * fetches Bilibili device fingerprint cookie (buvid3) to avoid -352/-412 risk control,
 * and prioritizes low-latency HTTP-FLV / HLS-TS H.264 streams on main bilivideo.com CDNs.
 */
public final class LiveStreamResolver {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final String BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    public static final String BILI_LIVE_REFERER = "https://live.bilibili.com/";
    public static final String INTERNAL_BILI_SCHEME_PREFIX = "https://neocinema.live/bilibili/";

    private static final Pattern ROOM_ID = Pattern.compile("/(\\d+)");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static volatile String cachedBuvidCookie = "";
    private static volatile String authCookie = "";

    private LiveStreamResolver() {
    }

    public static void setAuthCookie(String cookie) {
        authCookie = cookie == null ? "" : cookie.trim();
    }

    public static String fetchFingerprintCookiePair() {
        return ensureFingerprintCookie();
    }

    public record Result(String url, String title, String referer, String userAgent, String cookie) {
    }

    public static final class LiveResolveException extends Exception {
        public LiveResolveException(String message) {
            super(message);
        }
    }

    public static boolean isBilibiliLiveUrl(String url) {
        try {
            URI u = URI.create(url);
            String host = u.getHost();
            return host != null && (host.equalsIgnoreCase("live.bilibili.com")
                    || (host.equalsIgnoreCase("neocinema.live") && u.getPath() != null && u.getPath().startsWith("/bilibili/")));
        } catch (Exception e) {
            return false;
        }
    }

    public static String toInternalWaterMediaUri(String url) {
        String roomId = extractRoomDigits(url);
        if (roomId != null) {
            return INTERNAL_BILI_SCHEME_PREFIX + roomId;
        }
        return url;
    }

    public static String extractRoomDigits(String url) {
        try {
            String path = URI.create(url).getPath();
            Matcher m = ROOM_ID.matcher(path == null ? "" : path);
            String last = null;
            while (m.find()) {
                last = m.group(1);
            }
            return last;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Blocking resolve; call only from a background thread.
     */
    public static Result resolveBilibiliRoom(String urlOrInternalUri) throws LiveResolveException {
        String shortId = extractRoomDigits(urlOrInternalUri);
        if (shortId == null) {
            throw new LiveResolveException("无法从链接识别 B站直播间号");
        }

        String fpCookie = ensureFingerprintCookie();
        String cookie = (authCookie != null && !authCookie.isBlank())
                ? (authCookie.contains("buvid3=") || fpCookie.isBlank() ? authCookie : (authCookie + "; " + fpCookie))
                : fpCookie;

        // 1. Query get_info / room_init to get real numeric room_id and live_status
        long roomId = Long.parseLong(shortId);
        int liveStatus = 1;
        String roomTitle = "B站直播 " + shortId;

        try {
            JsonObject init = getJson("https://api.live.bilibili.com/room/v1/Room/get_info?room_id=" + shortId, cookie);
            if (init != null && numInt(init, "code", -1) == 0) {
                JsonObject data = obj(init, "data");
                if (data != null) {
                    roomId = numLong(data, "room_id", roomId);
                    liveStatus = numInt(data, "live_status", 1);
                    String t = str(data, "title");
                    if (t != null && !t.isBlank()) {
                        roomTitle = t;
                    }
                }
            } else {
                JsonObject fallbackInit = getJson("https://api.live.bilibili.com/room/v1/Room/room_init?id=" + shortId, cookie);
                if (fallbackInit == null || numInt(fallbackInit, "code", -1) != 0) {
                    throw new LiveResolveException("B站直播间 " + shortId + " 不存在");
                }
                JsonObject data = obj(fallbackInit, "data");
                if (data != null) {
                    roomId = numLong(data, "room_id", roomId);
                    liveStatus = numInt(data, "live_status", 1);
                }
            }
        } catch (LiveResolveException e) {
            throw e;
        } catch (Exception e) {
            LOGGER.warn("[NeoCinema] Room info lookup warning for {}: {}", shortId, e.toString());
        }

        if (liveStatus != 1) {
            String stateText = (liveStatus == 2) ? "当前正在轮播，未正式开播" : "主播当前未开播";
            throw new LiveResolveException(stateText + " (房间 " + roomId + ")");
        }

        // 2. Primary: xlive v2 getRoomPlayInfo — prefer HTTP-FLV (http_stream/flv) then HLS-TS (http_hls/ts) in AVC
        String streamUrl = null;
        try {
            JsonObject info = getJson("https://api.live.bilibili.com/xlive/web-room/v2/index/getRoomPlayInfo?room_id="
                    + roomId + "&protocol=0,1&format=0,1,2&codec=0,1&qn=10000&platform=web&ptype=8&no_playurl=0", cookie);
            streamUrl = pickFromPlayInfo(info);
        } catch (Exception e) {
            LOGGER.warn("[NeoCinema] getRoomPlayInfo failed for room {}: {}", roomId, e.toString());
        }

        // 3. Fallback: xlive v1 playUrl (returns direct FLV/HLS durl list)
        if (streamUrl == null) {
            for (String platform : List.of("web", "h5")) {
                try {
                    JsonObject legacy = getJson("https://api.live.bilibili.com/xlive/web-room/v1/playUrl/playUrl?cid="
                            + roomId + "&platform=" + platform + "&qn=10000", cookie);
                    JsonObject data = obj(legacy, "data");
                    JsonArray durl = data == null ? null : arr(data, "durl");
                    if (durl != null) {
                        for (JsonElement el : durl) {
                            String u = str(el.getAsJsonObject(), "url");
                            if (u != null && !u.isBlank()) {
                                streamUrl = u;
                                if (!u.contains("mcdn")) break;
                            }
                        }
                    }
                } catch (Exception e) {
                    LOGGER.warn("[NeoCinema] xlive v1 playUrl ({}) failed for room {}: {}", platform, roomId, e.toString());
                }
                if (streamUrl != null) break;
            }
        }

        if (streamUrl == null) {
            throw new LiveResolveException("未能获取 B站直播流地址 (房间 " + roomId + ")");
        }
        LOGGER.info("[NeoCinema] Resolved Bilibili live room {} ('{}') -> {}", roomId, roomTitle, streamUrl);
        return new Result(streamUrl, roomTitle, BILI_LIVE_REFERER, BROWSER_UA, cookie);
    }

    private static String pickFromPlayInfo(JsonObject root) {
        JsonObject data = obj(root, "data");
        JsonObject playurlInfo = data == null ? null : obj(data, "playurl_info");
        JsonObject playurl = playurlInfo == null ? null : obj(playurlInfo, "playurl");
        JsonArray streams = playurl == null ? null : arr(playurl, "stream");
        if (streams == null) {
            return null;
        }
        // HTTP-FLV is the most reliable format for FFmpeg libavformat on Bilibili Live, followed by HLS-TS
        String[][] preference = {
                {"http_stream", "flv"},
                {"http_hls", "ts"},
                {"http_hls", "fmp4"}
        };
        for (String codecPref : List.of("avc", "hevc")) {
            for (String[] pref : preference) {
                for (JsonElement sEl : streams) {
                    JsonObject s = sEl.getAsJsonObject();
                    if (!pref[0].equals(str(s, "protocol_name"))) continue;
                    JsonArray formats = arr(s, "format");
                    if (formats == null) continue;
                    for (JsonElement fEl : formats) {
                        JsonObject f = fEl.getAsJsonObject();
                        if (!pref[1].equals(str(f, "format_name"))) continue;
                        JsonArray codecs = arr(f, "codec");
                        if (codecs == null) continue;
                        for (JsonElement cEl : codecs) {
                            JsonObject c = cEl.getAsJsonObject();
                            if (!codecPref.equals(str(c, "codec_name"))) continue;
                            String baseUrl = str(c, "base_url");
                            JsonArray infos = arr(c, "url_info");
                            if (baseUrl == null || infos == null || infos.isEmpty()) continue;
                            String mcdnFallback = null;
                            for (JsonElement iEl : infos) {
                                JsonObject i = iEl.getAsJsonObject();
                                String host = nz(str(i, "host"));
                                String full = host + baseUrl + nz(str(i, "extra"));
                                if (!host.contains("mcdn") && !full.contains(".mcdn.")) {
                                    return full;
                                }
                                if (mcdnFallback == null) mcdnFallback = full;
                            }
                            if (mcdnFallback != null) return mcdnFallback;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static String ensureFingerprintCookie() {
        String existing = cachedBuvidCookie;
        if (existing != null && !existing.isEmpty()) {
            return existing;
        }
        try {
            JsonObject spi = getJson("https://api.bilibili.com/x/frontend/finger/spi", "");
            JsonObject data = obj(spi, "data");
            if (data != null) {
                String b3 = str(data, "b_3");
                String b4 = str(data, "b_4");
                if (b3 != null && !b3.isBlank()) {
                    cachedBuvidCookie = (b4 != null && !b4.isBlank())
                            ? ("buvid3=" + b3 + "; buvid4=" + b4)
                            : ("buvid3=" + b3);
                    return cachedBuvidCookie;
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static JsonObject getJson(String url, String cookie) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("User-Agent", BROWSER_UA)
                .header("Referer", BILI_LIVE_REFERER)
                .header("Origin", "https://live.bilibili.com")
                .header("Accept", "application/json, text/plain, */*");
        if (cookie != null && !cookie.isBlank()) {
            builder.header("Cookie", cookie);
        }
        HttpResponse<String> resp = HTTP.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + resp.statusCode());
        }
        return JsonParser.parseString(resp.body()).getAsJsonObject();
    }

    private static JsonObject obj(JsonObject o, String key) {
        if (o == null) return null;
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static JsonArray arr(JsonObject o, String key) {
        if (o == null) return null;
        JsonElement e = o.get(key);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : null;
    }

    private static String str(JsonObject o, String key) {
        if (o == null) return null;
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static int numInt(JsonObject o, String key, int def) {
        if (o == null) return def;
        JsonElement e = o.get(key);
        if (e != null && e.isJsonPrimitive()) {
            try {
                return e.getAsInt();
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    private static long numLong(JsonObject o, String key, long def) {
        if (o == null) return def;
        JsonElement e = o.get(key);
        if (e != null && e.isJsonPrimitive()) {
            try {
                return e.getAsLong();
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
