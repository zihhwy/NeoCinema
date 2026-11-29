package com.neocinema.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.neocinema.config.NeoCinemaConfig;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Resolves user media inputs into client-playable streams:
 * 1) Server local files ("local:movie.mp4" or bare filename inside cinema_videos/)
 * 2) Direct HTTP/HTTPS/RTSP/RTMP media streams (.mp4, .m3u8, .mkv, .webm, etc.)
 * 3) External video platforms (Bilibili, YouTube, Twitch, etc.) via server-side yt-dlp JSON extraction,
 *    including DASH dual-stream (video + audio slave) and Referer/User-Agent headers.
 */
public final class MediaSourceResolver {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Set<String> DIRECT_MEDIA_EXTS = Set.of(
            ".mp4", ".m4v", ".mkv", ".webm", ".mov", ".avi", ".flv", ".ts", ".m2ts",
            ".m3u8", ".mpd", ".mp3", ".m4a", ".aac", ".ogg", ".opus", ".flac", ".wav"
    );

    private static final ExecutorService RESOLVER_EXECUTOR = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("neocinema-resolver-", 0).factory()
    );

    private MediaSourceResolver() {
    }

    public record ResolvedMedia(
            boolean success,
            String title,
            String videoUrl,
            String audioSlaveUrl,
            String httpReferer,
            String httpUserAgent,
            long durationMs,
            String errorMessage
    ) {
        public static ResolvedMedia ok(String title, String videoUrl, String audioSlaveUrl,
                                       String httpReferer, String httpUserAgent, long durationMs) {
            return new ResolvedMedia(true, title, videoUrl,
                    audioSlaveUrl == null ? "" : audioSlaveUrl,
                    httpReferer == null ? "" : httpReferer,
                    httpUserAgent == null ? "" : httpUserAgent,
                    Math.max(0L, durationMs), "");
        }

        public static ResolvedMedia fail(String errorMessage) {
            return new ResolvedMedia(false, "", "", "", "", "", 0L, errorMessage);
        }
    }

    public static CompletableFuture<ResolvedMedia> resolveAsync(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            return CompletableFuture.completedFuture(ResolvedMedia.fail("未输入视频地址或本地文件名"));
        }
        String input = rawInput.trim();

        // 1. Check explicit "local:" prefix or bare filename matching server local video directory
        if (input.regionMatches(true, 0, "local:", 0, 6)) {
            String relPath = input.substring(6).trim();
            return CompletableFuture.completedFuture(resolveLocalFile(relPath));
        }
        if (!input.contains("://")) {
            return CompletableFuture.completedFuture(resolveLocalFile(input));
        }

        // 2. Validate & sanitize URL (strip noisy tracking query params from Bilibili / YouTube URLs)
        final String cleanInput = sanitizePlatformUrl(input);
        URI uri;
        try {
            uri = URI.create(cleanInput);
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(ResolvedMedia.fail("无效的链接格式: " + e.getMessage()));
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (scheme.equals("rtmp") || scheme.equals("rtmps") || scheme.equals("rtsp") || scheme.equals("mms")) {
            return CompletableFuture.completedFuture(
                    ResolvedMedia.ok(extractUrlDisplayName(uri, cleanInput), cleanInput, "", "", "", 0L)
            );
        }

        if (!scheme.equals("http") && !scheme.equals("https")) {
            return CompletableFuture.completedFuture(ResolvedMedia.fail("不支持的协议: " + scheme));
        }

        // 3. Direct HTTP/HTTPS stream check
        if (isDirectMediaUrl(uri) || !NeoCinemaConfig.COMMON.enableYtDlp.get()) {
            String title = extractUrlDisplayName(uri, cleanInput);
            return CompletableFuture.completedFuture(ResolvedMedia.ok(title, cleanInput, "", "", "", 0L));
        }

        // 4. Platform URL -> resolve asynchronously via yt-dlp on server
        return CompletableFuture.supplyAsync(() -> resolveWithYtDlp(cleanInput, uri), RESOLVER_EXECUTOR);
    }

    private static ResolvedMedia resolveLocalFile(String relativePath) {
        LocalMediaHttpServer server = LocalMediaHttpServer.getInstance();
        if (!server.isRunning()) {
            return ResolvedMedia.fail("服务端内置 HTTP 流媒体服务未启动，请检查端口配置 ("
                    + NeoCinemaConfig.COMMON.httpPort.get() + ")");
        }
        Path safeFile = server.resolveSafeFile(relativePath);
        if (safeFile == null) {
            return ResolvedMedia.fail("服务器本地未找到视频文件: " + relativePath
                    + "（请放入服务端 " + NeoCinemaConfig.COMMON.localMediaDir.get() + " 目录）");
        }
        String streamUrl = server.buildStreamUrl(relativePath);
        if (streamUrl == null) {
            return ResolvedMedia.fail("无法生成本地视频流地址: " + relativePath);
        }
        String fileName = safeFile.getFileName().toString();
        return ResolvedMedia.ok("[本地] " + fileName, streamUrl, "", "", "", 0L);
    }

    private static String sanitizePlatformUrl(String rawUrl) {
        try {
            URI u = URI.create(rawUrl);
            String host = u.getHost();
            if (host == null) return rawUrl;
            String lowerHost = host.toLowerCase(Locale.ROOT);
            if (lowerHost.contains("bilibili.com") && u.getRawQuery() != null) {
                // Keep only essential pagination parameter (?p=N), strip tracking clutter (trackid, spm_id_from, vd_source, etc.)
                StringBuilder cleanQuery = new StringBuilder();
                for (String param : u.getRawQuery().split("&")) {
                    if (param.startsWith("p=")) {
                        if (!cleanQuery.isEmpty()) cleanQuery.append('&');
                        cleanQuery.append(param);
                    }
                }
                String basePath = u.getRawPath();
                if (basePath != null && basePath.endsWith("/") && basePath.length() > 1) {
                    basePath = basePath.substring(0, basePath.length() - 1);
                }
                return u.getScheme() + "://" + u.getAuthority() + (basePath == null ? "" : basePath)
                        + (cleanQuery.isEmpty() ? "" : "?" + cleanQuery);
            }
        } catch (Exception ignored) {
        }
        return rawUrl;
    }

    private static boolean isDirectMediaUrl(URI uri) {
        String path = uri.getPath();
        if (path == null || path.isEmpty()) {
            return false;
        }
        String lowerPath = path.toLowerCase(Locale.ROOT);
        for (String ext : DIRECT_MEDIA_EXTS) {
            if (lowerPath.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static String extractUrlDisplayName(URI uri, String fallback) {
        String path = uri.getPath();
        if (path != null && !path.isBlank() && !path.equals("/")) {
            int lastSlash = path.lastIndexOf('/');
            String name = lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
            if (!name.isBlank()) {
                return name;
            }
        }
        return fallback.length() > 48 ? fallback.substring(0, 48) + "..." : fallback;
    }

    private static ResolvedMedia resolveWithYtDlp(String url, URI uri) {
        String ytDlpExec = NeoCinemaConfig.COMMON.ytDlpExecutable.get();
        String format = NeoCinemaConfig.COMMON.ytDlpFormat.get();
        String extraArgs = NeoCinemaConfig.COMMON.ytDlpExtraArgs.get();
        int timeoutSec = NeoCinemaConfig.COMMON.ytDlpTimeoutSeconds.get();

        List<String> command = new ArrayList<>();
        command.add(ytDlpExec);
        command.add("--no-playlist");
        command.add("--no-warnings");
        command.add("--dump-single-json");
        if (format != null && !format.isBlank()) {
            command.add("-f");
            command.add(format.trim());
        }
        if (extraArgs != null && !extraArgs.isBlank()) {
            for (String token : extraArgs.trim().split("\\s+")) {
                if (!token.isBlank()) {
                    command.add(token);
                }
            }
        }
        command.add(url);

        LOGGER.info("[NeoCinema] Resolving external URL via yt-dlp: {}", url);
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(false);
            process = pb.start();

            Process finalProcess = process;
            CompletableFuture<String> stdoutFuture = CompletableFuture.supplyAsync(() -> {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(finalProcess.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                } catch (Exception ignored) {
                }
                return sb.toString();
            }, RESOLVER_EXECUTOR);

            CompletableFuture<String> stderrFuture = CompletableFuture.supplyAsync(() -> {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(finalProcess.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                } catch (Exception ignored) {
                }
                return sb.toString();
            }, RESOLVER_EXECUTOR);

            boolean finished = process.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return ResolvedMedia.fail("外链解析超时 (" + timeoutSec + "s)，请检查服务端网络或视频链接");
            }

            int exitCode = process.exitValue();
            String stdout = stdoutFuture.get(3, TimeUnit.SECONDS).trim();
            String stderr = stderrFuture.get(3, TimeUnit.SECONDS).trim();

            if (exitCode != 0 || stdout.isEmpty()) {
                LOGGER.warn("[NeoCinema] yt-dlp failed (exit={}): {}", exitCode, stderr);
                String shortErr = stderr.isEmpty() ? ("exit code " + exitCode) : firstLine(stderr);
                return ResolvedMedia.fail("外链解析失败: " + shortErr);
            }

            JsonObject root = JsonParser.parseString(stdout).getAsJsonObject();
            String title = getJsonString(root, "title", extractUrlDisplayName(uri, url));
            long durationMs = 0L;
            if (root.has("duration") && !root.get("duration").isJsonNull()) {
                try {
                    durationMs = Math.round(root.get("duration").getAsDouble() * 1000.0D);
                } catch (Exception ignored) {
                }
            }

            String videoUrl = "";
            String audioUrl = "";
            String referer = "";
            String userAgent = "";

            if (root.has("http_headers") && root.get("http_headers").isJsonObject()) {
                JsonObject headers = root.getAsJsonObject("http_headers");
                referer = getJsonString(headers, "Referer", "");
                userAgent = getJsonString(headers, "User-Agent", "");
            }

            // Check requested_formats first (used when video + audio are separate DASH streams, e.g. Bilibili / YouTube 1080p)
            if (root.has("requested_formats") && root.get("requested_formats").isJsonArray()) {
                JsonArray reqFormats = root.getAsJsonArray("requested_formats");
                for (JsonElement elem : reqFormats) {
                    if (!elem.isJsonObject()) continue;
                    JsonObject fmt = elem.getAsJsonObject();
                    String fmtUrl = getJsonString(fmt, "url", "");
                    if (fmtUrl.isBlank()) continue;

                    String vcodec = getJsonString(fmt, "vcodec", "none");
                    String acodec = getJsonString(fmt, "acodec", "none");
                    if (!"none".equalsIgnoreCase(vcodec) && videoUrl.isEmpty()) {
                        videoUrl = fmtUrl;
                        if (fmt.has("http_headers") && fmt.get("http_headers").isJsonObject()) {
                            JsonObject h = fmt.getAsJsonObject("http_headers");
                            if (referer.isEmpty()) referer = getJsonString(h, "Referer", "");
                            if (userAgent.isEmpty()) userAgent = getJsonString(h, "User-Agent", "");
                        }
                    } else if (!"none".equalsIgnoreCase(acodec) && audioUrl.isEmpty()) {
                        audioUrl = fmtUrl;
                    }
                }
            }

            if (videoUrl.isEmpty()) {
                videoUrl = getJsonString(root, "url", "");
            }

            if (videoUrl.isEmpty()) {
                return ResolvedMedia.fail("解析结果中未找到可播放的视频流直链");
            }

            if (referer.isEmpty() && uri.getHost() != null && uri.getHost().toLowerCase(Locale.ROOT).contains("bilibili")) {
                referer = "https://www.bilibili.com/";
            }

            LOGGER.info("[NeoCinema] Resolved '{}' (duration={}ms, separateAudio={})",
                    title, durationMs, !audioUrl.isEmpty());
            return ResolvedMedia.ok(title, videoUrl, audioUrl, referer, userAgent, durationMs);
        } catch (IOException e) {
            // Server does not have yt-dlp installed: pass original URL through so clients with WATERMeDIA 3.0
            // can resolve web platforms directly using WATERMeDIA's built-in extractors!
            LOGGER.info("[NeoCinema] Server yt-dlp not found ('{}'); forwarding raw URL to clients for client-side WATERMeDIA resolution: {}",
                    ytDlpExec, url);
            return ResolvedMedia.ok(extractUrlDisplayName(uri, url), url, "", "", "", 0L);
        } catch (Exception e) {
            LOGGER.error("[NeoCinema] Unexpected error resolving external URL {}", url, e);
            return ResolvedMedia.fail("解析外链出错: " + e.getMessage());
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static String getJsonString(JsonObject obj, String key, String defaultVal) {
        if (obj != null && obj.has(key) && !obj.get(key).isJsonNull()) {
            try {
                return obj.get(key).getAsString();
            } catch (Exception ignored) {
            }
        }
        return defaultVal;
    }

    private static String firstLine(String text) {
        int nl = text.indexOf('\n');
        String line = nl >= 0 ? text.substring(0, nl).trim() : text.trim();
        return line.length() > 120 ? line.substring(0, 120) + "..." : line;
    }
}
