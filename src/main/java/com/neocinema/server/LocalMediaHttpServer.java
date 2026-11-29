package com.neocinema.server;

import com.mojang.logging.LogUtils;
import com.neocinema.config.NeoCinemaConfig;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/**
 * Lightweight, high-concurrency HTTP 1.1 Range streaming server powered by JDK 21 Virtual Threads.
 * Supports RFC 7233 Partial Content (206), suffix ranges (for MP4 moov atoms), HEAD requests,
 * path-traversal protection, and HMAC-SHA256 URL tokens.
 */
public final class LocalMediaHttpServer {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final String AUTO_HOST_SCHEME = "neocinema-local://";

    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of(
            "mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "ts", "m2ts",
            "mp3", "m4a", "ogg", "opus", "flac", "wav"
    );

    private static final LocalMediaHttpServer INSTANCE = new LocalMediaHttpServer();

    private HttpServer httpServer;
    private ExecutorService executor;
    private Path mediaRoot;
    private int boundPort = -1;
    private final byte[] hmacSecret = new byte[32];

    private LocalMediaHttpServer() {
        new SecureRandom().nextBytes(hmacSecret);
    }

    public static LocalMediaHttpServer getInstance() {
        return INSTANCE;
    }

    public synchronized void start(MinecraftServer mcServer) {
        stop();
        Path serverDir = mcServer.getServerDirectory();
        String folderName = NeoCinemaConfig.COMMON.localMediaDir.get();
        if (folderName == null || folderName.isBlank()) {
            folderName = "cinema_videos";
        }
        this.mediaRoot = serverDir.resolve(folderName).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.mediaRoot);
            Path readme = this.mediaRoot.resolve("README_放视频到这里.txt");
            if (!Files.exists(readme)) {
                Files.writeString(readme,
                        """
                        === NeoCinema 服务器本地视频目录 ===
                        将需要放映的视频文件（支持 .mp4, .mkv, .webm, .mov 等）放入此文件夹或其子文件夹中。
                        在游戏内右键【放映幕布控制器】点击“浏览本地文件”，或使用指令：
                        /cinema list
                        /cinema play <x> <y> <z> local:文件名.mp4
                        即可让全服玩家同步观看！
                        """,
                        StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            LOGGER.error("[NeoCinema] Failed to initialize local media directory at {}", this.mediaRoot, e);
        }

        if (!NeoCinemaConfig.COMMON.enableHttpServer.get()) {
            LOGGER.info("[NeoCinema] Built-in HTTP media server is disabled by config.");
            return;
        }

        String bindAddr = NeoCinemaConfig.COMMON.httpBindAddress.get();
        int configuredPort = NeoCinemaConfig.COMMON.httpPort.get();
        try {
            InetSocketAddress socketAddress = new InetSocketAddress(bindAddr, configuredPort);
            this.httpServer = HttpServer.create(socketAddress, 64);
            this.executor = Executors.newVirtualThreadPerTaskExecutor();
            this.httpServer.setExecutor(this.executor);
            this.httpServer.createContext("/stream/", this::handleStreamRequest);
            this.httpServer.start();
            this.boundPort = this.httpServer.getAddress().getPort();
            LOGGER.info("[NeoCinema] Local video HTTP Range server listening on {}:{} (root: {})",
                    bindAddr, this.boundPort, this.mediaRoot);
        } catch (IOException e) {
            LOGGER.error("[NeoCinema] Failed to bind HTTP media server on {}:{}. Local file streaming will fail until port conflict is resolved.",
                    bindAddr, configuredPort, e);
            this.httpServer = null;
            this.boundPort = -1;
        }
    }

    public synchronized void stop() {
        if (this.httpServer != null) {
            try {
                this.httpServer.stop(0);
            } catch (Exception ignored) {
            }
            this.httpServer = null;
        }
        if (this.executor != null) {
            this.executor.shutdownNow();
            this.executor = null;
        }
        this.boundPort = -1;
    }

    public synchronized boolean isRunning() {
        return this.httpServer != null && this.boundPort > 0;
    }

    public synchronized Path getMediaRoot() {
        return this.mediaRoot;
    }

    public List<String> listAvailableVideos() {
        Path root = getMediaRoot();
        if (root == null || !Files.isDirectory(root)) {
            return List.of();
        }
        List<String> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root, 4)) {
            stream.filter(Files::isRegularFile)
                    .forEach(p -> {
                        String fileName = p.getFileName().toString();
                        int dot = fileName.lastIndexOf('.');
                        if (dot > 0) {
                            String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
                            if (SUPPORTED_EXTENSIONS.contains(ext)) {
                                String rel = root.relativize(p).toString().replace('\\', '/');
                                files.add(rel);
                            }
                        }
                    });
        } catch (IOException e) {
            LOGGER.warn("[NeoCinema] Failed listing local media files", e);
        }
        files.sort(Comparator.naturalOrder());
        return files;
    }

    public Path resolveSafeFile(String relativePath) {
        Path root = getMediaRoot();
        if (root == null || relativePath == null || relativePath.isBlank()) {
            return null;
        }
        String sanitized = relativePath.replace('\\', '/').trim();
        while (sanitized.startsWith("/")) {
            sanitized = sanitized.substring(1);
        }
        if (sanitized.contains("..")) {
            return null;
        }
        try {
            Path rootReal = root.toRealPath();
            Path candidate = rootReal.resolve(sanitized).normalize();
            if (!Files.isRegularFile(candidate)) {
                return null;
            }
            Path candidateReal = candidate.toRealPath();
            if (!candidateReal.startsWith(rootReal)) {
                return null;
            }
            return candidateReal;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Builds the stream URL to distribute to clients for a verified local relative path.
     * Uses publicBaseUrl if configured, otherwise emits neocinema-local://<port>/stream/... so each
     * client automatically substitutes the server IP it used to join Minecraft.
     */
    public synchronized String buildStreamUrl(String relativePath) {
        if (!isRunning()) {
            return null;
        }
        String normalized = relativePath.replace('\\', '/').trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        Path verified = resolveSafeFile(normalized);
        if (verified == null) {
            return null;
        }

        String token = NeoCinemaConfig.COMMON.requireStreamToken.get() ? computeToken(normalized) : "public";
        String[] segments = normalized.split("/");
        StringBuilder encodedPath = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                encodedPath.append('/');
            }
            encodedPath.append(URLEncoder.encode(segments[i], StandardCharsets.UTF_8).replace("+", "%20"));
        }

        String publicBase = NeoCinemaConfig.COMMON.publicBaseUrl.get();
        if (publicBase != null && !publicBase.isBlank()) {
            String base = publicBase.trim();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            return base + "/stream/" + token + "/" + encodedPath;
        }
        return AUTO_HOST_SCHEME + this.boundPort + "/stream/" + token + "/" + encodedPath;
    }

    private String computeToken(String normalizedRelativePath) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(this.hmacSecret, "HmacSHA256"));
            byte[] digest = mac.doFinal(normalizedRelativePath.getBytes(StandardCharsets.UTF_8));
            // 16 bytes (32 hex chars) is compact and unguessable
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (Exception e) {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(normalizedRelativePath.getBytes(StandardCharsets.UTF_8));
        }
    }

    private boolean verifyToken(String providedToken, String normalizedRelativePath) {
        if (!NeoCinemaConfig.COMMON.requireStreamToken.get()) {
            return true;
        }
        if (providedToken == null || providedToken.isBlank()) {
            return false;
        }
        String expected = computeToken(normalizedRelativePath);
        return MessageDigest.isEqual(
                providedToken.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8)
        );
    }

    private void handleStreamRequest(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
            Headers responseHeaders = exchange.getResponseHeaders();
            responseHeaders.set("Access-Control-Allow-Origin", "*");
            responseHeaders.set("Accept-Ranges", "bytes");
            responseHeaders.set("Cache-Control", "no-cache");

            if ("OPTIONS".equals(method)) {
                responseHeaders.set("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
                responseHeaders.set("Access-Control-Allow-Headers", "Range, Content-Type");
                exchange.sendResponseHeaders(204, -1);
                return;
            }

            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }

            String rawPath = exchange.getRequestURI().getRawPath();
            // Expected format: /stream/<token>/<relative/path...>
            String prefix = "/stream/";
            if (rawPath == null || !rawPath.startsWith(prefix)) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }

            String remainder = rawPath.substring(prefix.length());
            int slashIdx = remainder.indexOf('/');
            if (slashIdx <= 0 || slashIdx >= remainder.length() - 1) {
                exchange.sendResponseHeaders(400, -1);
                return;
            }

            String token = remainder.substring(0, slashIdx);
            String encodedRelPath = remainder.substring(slashIdx + 1);
            String decodedRelPath = URLDecoder.decode(encodedRelPath, StandardCharsets.UTF_8)
                    .replace('\\', '/');
            while (decodedRelPath.startsWith("/")) {
                decodedRelPath = decodedRelPath.substring(1);
            }

            if (!verifyToken(token, decodedRelPath)) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }

            Path file = resolveSafeFile(decodedRelPath);
            if (file == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }

            long fileSize = Files.size(file);
            responseHeaders.set("Content-Type", guessMimeType(file.getFileName().toString()));

            String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
            long start = 0;
            long end = fileSize - 1;
            boolean isPartial = false;

            if (rangeHeader != null && rangeHeader.startsWith("bytes=") && fileSize > 0) {
                String spec = rangeHeader.substring("bytes=".length()).trim();
                int commaIdx = spec.indexOf(',');
                if (commaIdx > 0) {
                    spec = spec.substring(0, commaIdx).trim();
                }
                int dashIdx = spec.indexOf('-');
                if (dashIdx >= 0) {
                    try {
                        String startPart = spec.substring(0, dashIdx).trim();
                        String endPart = spec.substring(dashIdx + 1).trim();
                        if (startPart.isEmpty()) {
                            // Suffix range: bytes=-N (last N bytes)
                            long suffixLength = Long.parseLong(endPart);
                            if (suffixLength <= 0) {
                                sendRangeNotSatisfiable(exchange, fileSize);
                                return;
                            }
                            start = Math.max(0, fileSize - suffixLength);
                            end = fileSize - 1;
                        } else {
                            start = Long.parseLong(startPart);
                            end = endPart.isEmpty() ? (fileSize - 1) : Math.min(fileSize - 1, Long.parseLong(endPart));
                        }
                        if (start < 0 || start >= fileSize || start > end) {
                            sendRangeNotSatisfiable(exchange, fileSize);
                            return;
                        }
                        isPartial = true;
                    } catch (NumberFormatException e) {
                        sendRangeNotSatisfiable(exchange, fileSize);
                        return;
                    }
                }
            }

            long contentLength = (fileSize == 0) ? 0 : (end - start + 1);
            if (isPartial) {
                responseHeaders.set("Content-Range", "bytes " + start + "-" + end + "/" + fileSize);
            }

            if ("HEAD".equals(method)) {
                responseHeaders.set("Content-Length", Long.toString(contentLength));
                exchange.sendResponseHeaders(isPartial ? 206 : 200, -1);
                return;
            }

            exchange.sendResponseHeaders(isPartial ? 206 : 200, contentLength == 0 ? -1 : contentLength);
            if (contentLength <= 0) {
                return;
            }

            try (SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ);
                 OutputStream out = exchange.getResponseBody()) {
                channel.position(start);
                ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
                long remaining = contentLength;
                while (remaining > 0) {
                    buffer.clear();
                    if (remaining < buffer.capacity()) {
                        buffer.limit((int) remaining);
                    }
                    int read = channel.read(buffer);
                    if (read <= 0) {
                        break;
                    }
                    out.write(buffer.array(), 0, read);
                    remaining -= read;
                }
                out.flush();
            } catch (IOException ignored) {
                // Client media player closed connection during seek/stop; completely normal for HTTP Range video streaming.
            }
        }
    }

    private void sendRangeNotSatisfiable(HttpExchange exchange, long fileSize) throws IOException {
        exchange.getResponseHeaders().set("Content-Range", "bytes */" + fileSize);
        exchange.sendResponseHeaders(416, -1);
    }

    private static String guessMimeType(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".avi")) return "video/x-msvideo";
        if (lower.endsWith(".flv")) return "video/x-flv";
        if (lower.endsWith(".ts") || lower.endsWith(".m2ts")) return "video/mp2t";
        if (lower.endsWith(".m3u8")) return "application/vnd.apple.mpegurl";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".ogg") || lower.endsWith(".opus")) return "audio/ogg";
        if (lower.endsWith(".flac")) return "audio/flac";
        if (lower.endsWith(".wav")) return "audio/wav";
        return "application/octet-stream";
    }
}
