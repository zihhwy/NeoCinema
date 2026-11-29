package com.neocinema.client.danmaku;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.neocinema.client.video.ClientBiliAuthManager;
import com.neocinema.client.video.LiveStreamResolver;
import com.neocinema.sync.CinemaPlaybackState;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Manages Bilibili VOD/Bangumi timeline-synced XML danmaku, Bilibili Live real-time room danmaku,
 * and multiplayer in-game player bullet comments across all active 3D Cinema Screens.
 */
public final class ScreenDanmakuManager {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final ScreenDanmakuManager INSTANCE = new ScreenDanmakuManager();

    public static final long SCROLL_DURATION_MS = 8000L;
    public static final long PIN_DURATION_MS = 4200L;
    public static final int HALF_SCREEN_LANES = 7;
    public static final int FULL_SCREEN_LANES = 12;
    private static final int MAX_VISIBLE_VOD_BULLETS = 48;
    private static final int MAX_ACTIVE_REALTIME_BULLETS = 64;
    private static final long LIVE_POLL_INTERVAL_MS = 2500L;

    private static final Pattern BVID_PATTERN = Pattern.compile("(BV[0-9A-Za-z]{10})");
    private static final Pattern AVID_PATTERN = Pattern.compile("(?:^|/|\\?)av(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EP_PATTERN = Pattern.compile("/ep(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SS_PATTERN = Pattern.compile("/ss(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAGE_PATTERN = Pattern.compile("[?&]p=(\\d+)");
    private static final Pattern LIVE_ROOM_PATTERN = Pattern.compile("live\\.bilibili\\.com/(?:blanc/|h5/)?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_DANMAKU_PATTERN = Pattern.compile("<d\\s+p=\"([^\"]+)\"[^>]*>(.*?)</d>", Pattern.DOTALL);

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .build();

    private static final ExecutorService DANMAKU_EXECUTOR = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("neocinema-danmaku-", 0).factory()
    );

    private final Map<BlockPos, ScreenSession> sessions = new ConcurrentHashMap<>();

    private ScreenDanmakuManager() {
    }

    public enum BulletKind {
        SCROLL,
        TOP,
        BOTTOM
    }

    /**
     * Render-ready snapshot of a single active danmaku item at the current frame.
     */
    public record RenderBullet(
            String text,
            int rgbColor,
            BulletKind kind,
            int laneHalf,
            int laneFull,
            float progress,
            boolean playerSent
    ) {
    }

    private record VodBullet(
            long appearMs,
            BulletKind kind,
            int rgbColor,
            String text,
            int laneHalf,
            int laneFull
    ) {
        long durationMs() {
            return kind == BulletKind.SCROLL ? SCROLL_DURATION_MS : PIN_DURATION_MS;
        }
    }

    private record RealtimeBullet(
            long spawnWallMs,
            long durationMs,
            String text,
            int rgbColor,
            int laneHalf,
            int laneFull,
            boolean playerSent
    ) {
    }

    public void removeScreen(BlockPos pos) {
        ScreenSession s = sessions.remove(pos);
        if (s != null) {
            s.dispose();
        }
    }

    public void clearAll() {
        for (ScreenSession s : sessions.values()) {
            s.dispose();
        }
        sessions.clear();
    }

    /**
     * Called on the client when a multiplayer in-game danmaku broadcast arrives for a screen.
     */
    public void addPlayerDanmaku(BlockPos pos, String senderName, String content, int rgbColor) {
        if (content == null || content.isBlank()) {
            return;
        }
        ScreenSession session = sessions.computeIfAbsent(pos.immutable(), ScreenSession::new);
        String formatted = (senderName == null || senderName.isBlank())
                ? content.trim()
                : ("「" + senderName.trim() + "」" + content.trim());
        int safeColor = (rgbColor & 0xFFFFFF) == 0 ? 0x55EEFF : (rgbColor & 0xFFFFFF);
        session.enqueueRealtimeBullet(formatted, safeColor, true, 0L);
    }

    /**
     * Updates source tracking / live polling for a screen on client tick.
     */
    public void tickScreen(BlockPos pos, CinemaPlaybackState state) {
        if (state == null || (!state.hasPlayableStream() && !state.resolving())) {
            ScreenSession existing = sessions.get(pos);
            if (existing != null) {
                existing.resetMediaSource("");
            }
            return;
        }
        ScreenSession session = sessions.computeIfAbsent(pos.immutable(), ScreenSession::new);
        String candidateUrl = pickBilibiliSourceUrl(state);
        session.tick(candidateUrl, state.playing());
    }

    /**
     * Collects all currently visible VOD + Live + Player danmaku items for rendering on the 3D screen.
     */
    public List<RenderBullet> collectVisibleBullets(BlockPos pos, CinemaPlaybackState state,
                                                    long currentMediaMs, boolean fullScreenMode) {
        ScreenSession session = sessions.get(pos);
        if (session == null) {
            return List.of();
        }
        return session.collectVisible(state, currentMediaMs, fullScreenMode);
    }

    public int getLoadedVodCount(BlockPos pos) {
        ScreenSession s = sessions.get(pos);
        return s == null ? 0 : s.vodBullets.size();
    }

    private static String pickBilibiliSourceUrl(CinemaPlaybackState state) {
        String raw = state.rawInput() == null ? "" : state.rawInput().trim();
        if (looksLikeBilibili(raw)) {
            return raw;
        }
        String stream = state.streamUrl() == null ? "" : state.streamUrl().trim();
        if (looksLikeBilibili(stream)) {
            return stream;
        }
        return "";
    }

    private static boolean looksLikeBilibili(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains("bilibili.com") || lower.contains("b23.tv");
    }

    // --- Per-Screen Session ---

    private static final class ScreenSession {
        private final BlockPos pos;
        private volatile boolean disposed = false;

        private volatile String activeSourceUrl = "";
        private volatile boolean isLiveRoom = false;
        private volatile long resolvedLiveRoomId = 0L;
        private volatile boolean loadingVodOrRoom = false;
        private volatile List<VodBullet> vodBullets = List.of();

        // Live polling state
        private volatile long lastLivePollMs = 0L;
        private volatile boolean livePollInFlight = false;
        private volatile boolean firstLiveBatch = true;
        private final LinkedHashSet<String> seenLiveKeys = new LinkedHashSet<>();

        // Real-time bullets (Bilibili Live + In-Game Player Danmaku)
        private final List<RealtimeBullet> realtimeBullets = new ArrayList<>();
        private final long[] rtFreeHalf = new long[HALF_SCREEN_LANES];
        private final long[] rtFreeFull = new long[FULL_SCREEN_LANES];

        ScreenSession(BlockPos pos) {
            this.pos = pos;
        }

        void dispose() {
            this.disposed = true;
            synchronized (realtimeBullets) {
                realtimeBullets.clear();
            }
            this.vodBullets = List.of();
        }

        void resetMediaSource(String newSource) {
            if (!newSource.equals(this.activeSourceUrl)) {
                this.activeSourceUrl = newSource;
                this.isLiveRoom = false;
                this.resolvedLiveRoomId = 0L;
                this.vodBullets = List.of();
                this.firstLiveBatch = true;
                synchronized (seenLiveKeys) {
                    seenLiveKeys.clear();
                }
            }
        }

        void tick(String bilibiliUrl, boolean playing) {
            if (disposed) return;

            if (!bilibiliUrl.equals(this.activeSourceUrl)) {
                this.activeSourceUrl = bilibiliUrl;
                this.vodBullets = List.of();
                this.isLiveRoom = LiveStreamResolver.isBilibiliLiveUrl(bilibiliUrl);
                this.resolvedLiveRoomId = 0L;
                this.firstLiveBatch = true;
                this.lastLivePollMs = 0L;
                synchronized (seenLiveKeys) {
                    seenLiveKeys.clear();
                }

                if (!bilibiliUrl.isEmpty()) {
                    if (this.isLiveRoom) {
                        resolveLiveRoomIdAsync(bilibiliUrl);
                    } else {
                        loadVodDanmakuAsync(bilibiliUrl);
                    }
                }
            }

            if (this.isLiveRoom && playing && this.resolvedLiveRoomId > 0L && !this.livePollInFlight) {
                long now = System.currentTimeMillis();
                if (now - this.lastLivePollMs >= LIVE_POLL_INTERVAL_MS) {
                    this.lastLivePollMs = now;
                    pollLiveDanmakuAsync(this.activeSourceUrl, this.resolvedLiveRoomId);
                }
            }
        }

        void enqueueRealtimeBullet(String text, int rgbColor, boolean playerSent, long delayOffsetMs) {
            long now = System.currentTimeMillis() + Math.max(0L, delayOffsetMs);
            long gapMs = Math.min(3400L, 1250L + text.length() * 65L);
            int laneH;
            int laneF;
            synchronized (realtimeBullets) {
                // Prune expired first
                long wallNow = System.currentTimeMillis();
                realtimeBullets.removeIf(b -> wallNow - b.spawnWallMs > b.durationMs + 500L);
                if (realtimeBullets.size() >= MAX_ACTIVE_REALTIME_BULLETS && !playerSent) {
                    return;
                }
                laneH = pickRealtimeLane(rtFreeHalf, now, gapMs);
                laneF = pickRealtimeLane(rtFreeFull, now, gapMs);
                realtimeBullets.add(new RealtimeBullet(
                        now, SCROLL_DURATION_MS, text, rgbColor, laneH, laneF, playerSent
                ));
            }
        }

        private static int pickRealtimeLane(long[] laneFreeAt, long spawnMs, long gapMs) {
            int bestLane = 0;
            long earliest = Long.MAX_VALUE;
            for (int i = 0; i < laneFreeAt.length; i++) {
                if (laneFreeAt[i] <= spawnMs) {
                    laneFreeAt[i] = spawnMs + gapMs;
                    return i;
                }
                if (laneFreeAt[i] < earliest) {
                    earliest = laneFreeAt[i];
                    bestLane = i;
                }
            }
            laneFreeAt[bestLane] = spawnMs + gapMs;
            return bestLane;
        }

        List<RenderBullet> collectVisible(CinemaPlaybackState state, long currentMediaMs, boolean fullScreenMode) {
            List<RenderBullet> out = new ArrayList<>();

            // 1. Timeline-synchronized VOD / Bangumi danmaku
            List<VodBullet> vod = this.vodBullets;
            if (!state.live() && !vod.isEmpty()) {
                long lookbackStart = currentMediaMs - SCROLL_DURATION_MS;
                int startIdx = lowerBoundAppearMs(vod, lookbackStart);
                int count = 0;
                for (int i = startIdx; i < vod.size(); i++) {
                    VodBullet b = vod.get(i);
                    if (b.appearMs > currentMediaMs) {
                        break;
                    }
                    // In subtitle-safe HALF mode, skip bottom-pinned bullets so movie subtitles remain 100% clear!
                    if (!fullScreenMode && b.kind == BulletKind.BOTTOM) {
                        continue;
                    }
                    long elapsed = currentMediaMs - b.appearMs;
                    long dur = b.durationMs();
                    if (elapsed >= 0L && elapsed <= dur) {
                        float progress = (float) elapsed / (float) dur;
                        out.add(new RenderBullet(
                                b.text, b.rgbColor, b.kind, b.laneHalf, b.laneFull, progress, false
                        ));
                        count++;
                        if (count >= MAX_VISIBLE_VOD_BULLETS) {
                            break;
                        }
                    }
                }
            }

            // 2. Real-time Bilibili Live & In-Game Player Danmaku (wall-clock driven)
            long wallNow = System.currentTimeMillis();
            synchronized (realtimeBullets) {
                Iterator<RealtimeBullet> it = realtimeBullets.iterator();
                while (it.hasNext()) {
                    RealtimeBullet rb = it.next();
                    long elapsed = wallNow - rb.spawnWallMs;
                    if (elapsed > rb.durationMs) {
                        it.remove();
                        continue;
                    }
                    if (elapsed < 0L) {
                        // Staggered future bullet waiting a few hundred ms to enter smoothly
                        continue;
                    }
                    float progress = (float) elapsed / (float) rb.durationMs;
                    out.add(new RenderBullet(
                            rb.text, rb.rgbColor, BulletKind.SCROLL,
                            rb.laneHalf, rb.laneFull, progress, rb.playerSent
                    ));
                }
            }

            return out;
        }

        private static int lowerBoundAppearMs(List<VodBullet> list, long minAppearMs) {
            int low = 0;
            int high = list.size() - 1;
            int ans = list.size();
            while (low <= high) {
                int mid = (low + high) >>> 1;
                if (list.get(mid).appearMs >= minAppearMs) {
                    ans = mid;
                    high = mid - 1;
                } else {
                    low = mid + 1;
                }
            }
            return ans == list.size() ? 0 : ans;
        }

        // --- Async Loaders ---

        private void loadVodDanmakuAsync(String targetUrl) {
            if (loadingVodOrRoom) return;
            loadingVodOrRoom = true;
            DANMAKU_EXECUTOR.execute(() -> {
                try {
                    String expanded = expandShortUrlIfNeeded(targetUrl);
                    if (disposed || !targetUrl.equals(this.activeSourceUrl)) return;

                    // If b23.tv redirected to live.bilibili.com, switch seamlessly to Live Danmaku mode!
                    if (LiveStreamResolver.isBilibiliLiveUrl(expanded)) {
                        this.isLiveRoom = true;
                        resolveLiveRoomIdInternal(targetUrl, expanded);
                        return;
                    }

                    long cid = resolveVodOrBangumiCid(expanded);
                    if (cid <= 0L || disposed || !targetUrl.equals(this.activeSourceUrl)) {
                        return;
                    }

                    List<VodBullet> parsed = fetchAndParseBiliXmlDanmaku(cid);
                    if (!disposed && targetUrl.equals(this.activeSourceUrl)) {
                        this.vodBullets = parsed;
                        LOGGER.info("[NeoCinema] Loaded {} Bilibili danmaku items for cid={} ({})",
                                parsed.size(), cid, pos.toShortString());
                    }
                } catch (Exception e) {
                    LOGGER.warn("[NeoCinema] Failed loading Bilibili VOD danmaku for {}: {}", targetUrl, e.getMessage());
                } finally {
                    loadingVodOrRoom = false;
                }
            });
        }

        private void resolveLiveRoomIdAsync(String targetUrl) {
            DANMAKU_EXECUTOR.execute(() -> resolveLiveRoomIdInternal(targetUrl, targetUrl));
        }

        private void resolveLiveRoomIdInternal(String sourceKey, String liveUrl) {
            try {
                Matcher m = LIVE_ROOM_PATTERN.matcher(liveUrl);
                if (!m.find()) return;
                String shortOrReal = m.group(1);
                long realId = Long.parseLong(shortOrReal);

                JsonObject initJson = fetchJson("https://api.live.bilibili.com/room/v1/Room/room_init?id=" + shortOrReal,
                        "https://live.bilibili.com/" + shortOrReal);
                if (initJson != null && getInt(initJson, "code", -1) == 0 && initJson.has("data") && initJson.get("data").isJsonObject()) {
                    long r = getLong(initJson.getAsJsonObject("data"), "room_id", realId);
                    if (r > 0L) {
                        realId = r;
                    }
                }
                if (!disposed && sourceKey.equals(this.activeSourceUrl)) {
                    this.resolvedLiveRoomId = realId;
                    LOGGER.info("[NeoCinema] Connected Bilibili Live danmaku poller to room_id={}", realId);
                }
            } catch (Exception e) {
                LOGGER.warn("[NeoCinema] Failed resolving Bilibili live room id for danmaku: {}", e.getMessage());
            }
        }

        private void pollLiveDanmakuAsync(String expectedSource, long roomId) {
            this.livePollInFlight = true;
            DANMAKU_EXECUTOR.execute(() -> {
                try {
                    String apiUrl = "https://api.live.bilibili.com/xlive/web-room/v1/dM/gethistory?roomid=" + roomId;
                    JsonObject root = fetchJson(apiUrl, "https://live.bilibili.com/" + roomId);
                    if (disposed || !expectedSource.equals(this.activeSourceUrl) || root == null) {
                        return;
                    }
                    if (getInt(root, "code", -1) != 0 || !root.has("data") || !root.get("data").isJsonObject()) {
                        return;
                    }
                    JsonObject data = root.getAsJsonObject("data");
                    JsonArray roomArr = data.has("room") && data.get("room").isJsonArray()
                            ? data.getAsJsonArray("room") : null;
                    if (roomArr == null || roomArr.isEmpty()) {
                        this.firstLiveBatch = false;
                        return;
                    }

                    List<LiveItem> unseen = new ArrayList<>();
                    synchronized (seenLiveKeys) {
                        for (JsonElement el : roomArr) {
                            if (!el.isJsonObject()) continue;
                            JsonObject item = el.getAsJsonObject();
                            String text = getStr(item, "text", "").trim();
                            if (text.isEmpty()) continue;
                            String idStr = getStr(item, "id_str", "");
                            String timeline = getStr(item, "timeline", "");
                            String nick = getStr(item, "nickname", "");
                            String dedupKey = !idStr.isEmpty() ? idStr : (timeline + "|" + nick + "|" + text);
                            if (seenLiveKeys.add(dedupKey)) {
                                int color = getInt(item, "color", 0xFFFFFF);
                                unseen.add(new LiveItem(text, color <= 0 ? 0xFFFFFF : (color & 0xFFFFFF)));
                            }
                        }
                        while (seenLiveKeys.size() > 320) {
                            Iterator<String> it = seenLiveKeys.iterator();
                            if (it.hasNext()) {
                                it.next();
                                it.remove();
                            }
                        }
                    }

                    if (this.firstLiveBatch) {
                        this.firstLiveBatch = false;
                        // On initial connect, only display the latest 3 comments staggered gently
                        int start = Math.max(0, unseen.size() - 3);
                        long stagger = 0L;
                        for (int i = start; i < unseen.size(); i++) {
                            LiveItem li = unseen.get(i);
                            enqueueRealtimeBullet(li.text, li.color, false, stagger);
                            stagger += 480L;
                        }
                    } else {
                        long stagger = 0L;
                        for (LiveItem li : unseen) {
                            enqueueRealtimeBullet(li.text, li.color, false, stagger);
                            stagger += 240L;
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    this.livePollInFlight = false;
                }
            });
        }

        private record LiveItem(String text, int color) {
        }
    }

    // --- Static Bilibili CID & XML Helpers ---

    private static String expandShortUrlIfNeeded(String url) {
        try {
            URI u = URI.create(url);
            if (u.getHost() != null && u.getHost().equalsIgnoreCase("b23.tv")) {
                HttpRequest req = HttpRequest.newBuilder(u)
                        .timeout(Duration.ofSeconds(8))
                        .header("User-Agent", LiveStreamResolver.BROWSER_UA)
                        .GET()
                        .build();
                HttpResponse<Void> resp = HTTP.send(req, HttpResponse.BodyHandlers.discarding());
                return resp.uri().toString();
            }
        } catch (Exception ignored) {
        }
        return url;
    }

    private static long resolveVodOrBangumiCid(String url) {
        int page = 1;
        Matcher pm = PAGE_PATTERN.matcher(url);
        if (pm.find()) {
            try {
                page = Math.max(1, Integer.parseInt(pm.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }

        // 1. Check Bangumi / Movie (/ep... or /ss...)
        Matcher epM = EP_PATTERN.matcher(url);
        Matcher ssM = SS_PATTERN.matcher(url);
        String epId = epM.find() ? epM.group(1) : null;
        String ssId = ssM.find() ? ssM.group(1) : null;
        if (epId != null || ssId != null) {
            String api = epId != null
                    ? ("https://api.bilibili.com/pgc/view/web/season?ep_id=" + epId)
                    : ("https://api.bilibili.com/pgc/view/web/season?season_id=" + ssId);
            JsonObject root = fetchJson(api, "https://www.bilibili.com/");
            if (root != null && getInt(root, "code", -1) == 0 && root.has("result") && root.get("result").isJsonObject()) {
                JsonObject res = root.getAsJsonObject("result");
                long cid = findBangumiEpisodeCid(res, epId, page);
                if (cid > 0L) {
                    return cid;
                }
            }
        }

        // 2. Check BV or av video
        Matcher bvM = BVID_PATTERN.matcher(url);
        String viewApi = null;
        if (bvM.find()) {
            viewApi = "https://api.bilibili.com/x/web-interface/view?bvid=" + bvM.group(1);
        } else {
            Matcher avM = AVID_PATTERN.matcher(url);
            if (avM.find()) {
                viewApi = "https://api.bilibili.com/x/web-interface/view?aid=" + avM.group(1);
            }
        }

        if (viewApi != null) {
            JsonObject root = fetchJson(viewApi, "https://www.bilibili.com/");
            if (root != null && getInt(root, "code", -1) == 0 && root.has("data") && root.get("data").isJsonObject()) {
                JsonObject data = root.getAsJsonObject("data");
                if (data.has("pages") && data.get("pages").isJsonArray()) {
                    JsonArray pages = data.getAsJsonArray("pages");
                    int idx = (page >= 1 && page <= pages.size()) ? (page - 1) : 0;
                    if (!pages.isEmpty() && pages.get(idx).isJsonObject()) {
                        long pageCid = getLong(pages.get(idx).getAsJsonObject(), "cid", 0L);
                        if (pageCid > 0L) {
                            return pageCid;
                        }
                    }
                }
                return getLong(data, "cid", 0L);
            }
        }
        return 0L;
    }

    private static long findBangumiEpisodeCid(JsonObject result, String targetEpId, int page) {
        List<JsonObject> allEpisodes = new ArrayList<>();
        if (result.has("episodes") && result.get("episodes").isJsonArray()) {
            for (JsonElement e : result.getAsJsonArray("episodes")) {
                if (e.isJsonObject()) allEpisodes.add(e.getAsJsonObject());
            }
        }
        // Also search section[].episodes (covers dubbed versions, extra chapters, specials!)
        if (result.has("section") && result.get("section").isJsonArray()) {
            for (JsonElement sec : result.getAsJsonArray("section")) {
                if (sec.isJsonObject()) {
                    JsonObject secObj = sec.getAsJsonObject();
                    if (secObj.has("episodes") && secObj.get("episodes").isJsonArray()) {
                        for (JsonElement e : secObj.getAsJsonArray("episodes")) {
                            if (e.isJsonObject()) allEpisodes.add(e.getAsJsonObject());
                        }
                    }
                }
            }
        }
        if (allEpisodes.isEmpty()) {
            return 0L;
        }
        if (targetEpId != null) {
            for (JsonObject ep : allEpisodes) {
                String id = String.valueOf(getLong(ep, "id", 0L));
                String epIdField = String.valueOf(getLong(ep, "ep_id", 0L));
                if (targetEpId.equals(id) || targetEpId.equals(epIdField)) {
                    return getLong(ep, "cid", 0L);
                }
            }
        }
        int idx = (page >= 1 && page <= allEpisodes.size()) ? (page - 1) : 0;
        return getLong(allEpisodes.get(idx), "cid", 0L);
    }

    private static List<VodBullet> fetchAndParseBiliXmlDanmaku(long cid) throws Exception {
        byte[] rawBytes = fetchRawBytes("https://api.bilibili.com/x/v1/dm/list.so?oid=" + cid, "https://www.bilibili.com/");
        if (rawBytes == null || rawBytes.length == 0) {
            rawBytes = fetchRawBytes("https://comment.bilibili.com/" + cid + ".xml", "https://www.bilibili.com/");
        }
        if (rawBytes == null || rawBytes.length == 0) {
            return List.of();
        }

        String xml = decompressBiliXmlBytes(rawBytes);
        if (xml.isBlank()) {
            return List.of();
        }

        record RawEntry(long appearMs, BulletKind kind, int rgbColor, String text) {
        }
        List<RawEntry> rawList = new ArrayList<>();

        Matcher m = XML_DANMAKU_PATTERN.matcher(xml);
        while (m.find()) {
            String attr = m.group(1);
            String body = unescapeXml(m.group(2)).replace('\r', ' ').replace('\n', ' ').trim();
            if (body.isEmpty() || body.length() > 90) {
                continue;
            }
            String[] parts = attr.split(",");
            if (parts.length < 4) {
                continue;
            }
            try {
                double sec = Double.parseDouble(parts[0]);
                int mode = Integer.parseInt(parts[1]);
                int color = (int) Long.parseLong(parts[3]) & 0xFFFFFF;

                BulletKind kind;
                if (mode == 1 || mode == 2 || mode == 3) {
                    kind = BulletKind.SCROLL;
                } else if (mode == 5) {
                    kind = BulletKind.TOP;
                } else if (mode == 4) {
                    kind = BulletKind.BOTTOM;
                } else {
                    // Skip mode 7/8 advanced BAS/script danmaku
                    continue;
                }

                if (color == 0) {
                    color = 0xFFFFFF;
                }
                long appearMs = Math.max(0L, Math.round(sec * 1000.0D));
                rawList.add(new RawEntry(appearMs, kind, color, body));
            } catch (NumberFormatException ignored) {
            }
        }

        if (rawList.isEmpty()) {
            return List.of();
        }

        rawList.sort(Comparator.comparingLong(RawEntry::appearMs));

        // Deterministic anti-overlap lane assignment so all players see identical bullet lanes at any timestamp
        long[] scrollFreeHalf = new long[HALF_SCREEN_LANES];
        long[] scrollFreeFull = new long[FULL_SCREEN_LANES];
        long[] topFreeHalf = new long[Math.max(3, HALF_SCREEN_LANES - 2)];
        long[] topFreeFull = new long[Math.max(4, FULL_SCREEN_LANES / 2)];
        long[] botFreeFull = new long[Math.max(4, FULL_SCREEN_LANES / 2)];

        List<VodBullet> assigned = new ArrayList<>(rawList.size());
        for (RawEntry r : rawList) {
            int laneH;
            int laneF;
            if (r.kind == BulletKind.SCROLL) {
                long gapMs = Math.min(3500L, 1200L + r.text.length() * 65L);
                laneH = assignLane(scrollFreeHalf, r.appearMs, gapMs);
                laneF = assignLane(scrollFreeFull, r.appearMs, gapMs);
            } else if (r.kind == BulletKind.TOP) {
                laneH = assignLane(topFreeHalf, r.appearMs, PIN_DURATION_MS);
                laneF = assignLane(topFreeFull, r.appearMs, PIN_DURATION_MS);
            } else {
                laneH = 0;
                laneF = assignLane(botFreeFull, r.appearMs, PIN_DURATION_MS);
            }
            assigned.add(new VodBullet(r.appearMs, r.kind, r.rgbColor, r.text, laneH, laneF));
        }

        return Collections.unmodifiableList(assigned);
    }

    private static int assignLane(long[] freeAt, long appearMs, long occupyMs) {
        int best = 0;
        long earliest = Long.MAX_VALUE;
        for (int i = 0; i < freeAt.length; i++) {
            if (freeAt[i] <= appearMs) {
                freeAt[i] = appearMs + occupyMs;
                return i;
            }
            if (freeAt[i] < earliest) {
                earliest = freeAt[i];
                best = i;
            }
        }
        freeAt[best] = appearMs + occupyMs;
        return best;
    }

    private static String decompressBiliXmlBytes(byte[] data) {
        if (data == null || data.length == 0) return "";

        // 1. Check plain uncompressed XML
        int firstNonWs = 0;
        while (firstNonWs < data.length && (data[firstNonWs] == ' ' || data[firstNonWs] == '\t'
                || data[firstNonWs] == '\r' || data[firstNonWs] == '\n' || (data[firstNonWs] & 0xFF) == 0xEF
                || (data[firstNonWs] & 0xFF) == 0xBB || (data[firstNonWs] & 0xFF) == 0xBF)) {
            firstNonWs++;
        }
        if (firstNonWs < data.length && data[firstNonWs] == '<') {
            return new String(data, StandardCharsets.UTF_8);
        }

        // 2. Check GZIP magic (1F 8B)
        if (data.length >= 2 && (data[0] & 0xFF) == 0x1F && (data[1] & 0xFF) == 0x8B) {
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
                return new String(readAll(in), StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
        }

        // 3. Raw Deflate (nowrap = true) — standard for api.bilibili.com/x/v1/dm/list.so
        Inflater rawInflater = new Inflater(true);
        try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(data), rawInflater)) {
            byte[] out = readAll(in);
            if (out.length > 0) {
                return new String(out, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
        } finally {
            rawInflater.end();
        }

        // 4. Zlib-wrapped Deflate (nowrap = false) fallback
        Inflater zlibInflater = new Inflater(false);
        try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(data), zlibInflater)) {
            byte[] out = readAll(in);
            if (out.length > 0) {
                return new String(out, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
        } finally {
            zlibInflater.end();
        }

        return new String(data, StandardCharsets.UTF_8);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(32768);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            bos.write(buf, 0, n);
            if (bos.size() > 16 * 1024 * 1024) {
                break;
            }
        }
        return bos.toByteArray();
    }

    private static String unescapeXml(String s) {
        if (s == null || s.indexOf('&') < 0) {
            return s == null ? "" : s;
        }
        return s.replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    private static JsonObject fetchJson(String url, String referer) {
        try {
            byte[] bytes = fetchRawBytes(url, referer);
            if (bytes == null || bytes.length == 0) return null;
            String text = decompressBiliXmlBytes(bytes);
            return JsonParser.parseString(text).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] fetchRawBytes(String url, String referer) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", LiveStreamResolver.BROWSER_UA)
                    .header("Referer", referer)
                    .header("Accept", "*/*");
            String cookie = ClientBiliAuthManager.getEffectiveCookie();
            if (cookie != null && !cookie.isBlank()) {
                b.header("Cookie", cookie);
            }
            HttpResponse<byte[]> resp = HTTP.send(b.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return resp.body();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static int getInt(JsonObject obj, String key, int def) {
        if (obj != null && obj.has(key) && !obj.get(key).isJsonNull()) {
            try {
                return obj.get(key).getAsInt();
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    private static long getLong(JsonObject obj, String key, long def) {
        if (obj != null && obj.has(key) && !obj.get(key).isJsonNull()) {
            try {
                return obj.get(key).getAsLong();
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    private static String getStr(JsonObject obj, String key, String def) {
        if (obj != null && obj.has(key) && !obj.get(key).isJsonNull()) {
            try {
                return obj.get(key).getAsString();
            } catch (Exception ignored) {
            }
        }
        return def;
    }
}
