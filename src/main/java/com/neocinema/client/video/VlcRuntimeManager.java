package com.neocinema.client.video;

import com.mojang.logging.LogUtils;
import com.neocinema.config.NeoCinemaConfig;
import com.sun.jna.NativeLibrary;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import uk.co.caprica.vlcj.binding.support.runtime.RuntimeUtil;
import uk.co.caprica.vlcj.factory.MediaPlayerFactory;
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Discovers LibVLC native libraries across standard OS install paths, custom client config path,
 * and WATERMeDIA extracted native directories, then manages the shared MediaPlayerFactory.
 */
public final class VlcRuntimeManager {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static boolean initialized = false;
    private static boolean available = false;
    private static String statusMessage = "未初始化";
    private static MediaPlayerFactory factory;

    private VlcRuntimeManager() {
    }

    public static synchronized boolean ensureInitialized() {
        if (initialized) {
            return available;
        }
        initialized = true;

        try {
            registerCandidateSearchPaths();
            boolean discovered = new NativeDiscovery().discover();
            int cachingMs = NeoCinemaConfig.CLIENT.networkCachingMs.get();

            List<String> args = new ArrayList<>();
            args.add("--no-video-title-show");
            args.add("--no-stats");
            args.add("--no-osd");
            args.add("--no-snapshot-preview");
            args.add("--quiet");
            args.add("--http-reconnect");
            args.add("--network-caching=" + cachingMs);
            args.add("--file-caching=" + Math.min(cachingMs, 1000));

            factory = new MediaPlayerFactory(args);
            available = true;
            statusMessage = "LibVLC 就绪" + (discovered ? "" : " (自定义路径)");
            LOGGER.info("[NeoCinema] LibVLC initialized successfully ({})", factory.application().version());
        } catch (Throwable t) {
            available = false;
            factory = null;
            statusMessage = "未检测到 64位 VLC 播放器或 WATERMeDIA 解码库";
            LOGGER.warn("[NeoCinema] LibVLC native libraries not found. Install 64-bit VLC Media Player or WATERMeDIA mod to watch videos. Cause: {}",
                    t.getMessage());
        }
        return available;
    }

    public static synchronized MediaPlayerFactory getFactory() {
        ensureInitialized();
        return factory;
    }

    public static boolean isAvailable() {
        return ensureInitialized();
    }

    public static String getStatusMessage() {
        ensureInitialized();
        return statusMessage;
    }

    private static void registerCandidateSearchPaths() {
        String libName = RuntimeUtil.getLibVlcLibraryName();
        String coreName = RuntimeUtil.getLibVlcCoreLibraryName();
        List<Path> candidates = new ArrayList<>();

        // 1. User-configured custom path
        String custom = NeoCinemaConfig.CLIENT.customLibVlcPath.get();
        if (custom != null && !custom.isBlank()) {
            candidates.add(Path.of(custom.trim()));
        }

        // 2. Standard OS VLC installations
        String envVlc = System.getenv("VLC_PLUGIN_PATH");
        if (envVlc != null && !envVlc.isBlank()) {
            Path p = Path.of(envVlc);
            if (p.getParent() != null) {
                candidates.add(p.getParent());
            }
        }
        candidates.add(Path.of("C:\\Program Files\\VideoLAN\\VLC"));
        candidates.add(Path.of("D:\\Program Files\\VideoLAN\\VLC"));
        candidates.add(Path.of("C:\\Program Files (x86)\\VideoLAN\\VLC"));
        candidates.add(Path.of("/Applications/VLC.app/Contents/MacOS/lib"));
        candidates.add(Path.of("/usr/lib"));
        candidates.add(Path.of("/usr/lib/x86_64-linux-gnu"));
        candidates.add(Path.of("/usr/lib64"));

        // 3. WATERMeDIA extracted native cache directories (if player installed WATERMeDIA)
        try {
            String tmpDir = System.getProperty("java.io.tmpdir");
            if (tmpDir != null) {
                scanWaterMediaDirs(Path.of(tmpDir, "watermedia"), candidates);
            }
            Path gameDir = Minecraft.getInstance().gameDirectory.toPath();
            scanWaterMediaDirs(gameDir.resolve("watermedia"), candidates);
            String userHome = System.getProperty("user.home");
            if (userHome != null) {
                scanWaterMediaDirs(Path.of(userHome, ".watermedia"), candidates);
            }
        } catch (Exception ignored) {
        }

        for (Path dir : candidates) {
            try {
                if (dir != null && Files.isDirectory(dir)) {
                    if (containsLibVlc(dir)) {
                        String abs = dir.toAbsolutePath().toString();
                        NativeLibrary.addSearchPath(libName, abs);
                        NativeLibrary.addSearchPath(coreName, abs);
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void scanWaterMediaDirs(Path baseDir, List<Path> out) {
        if (baseDir == null || !Files.isDirectory(baseDir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(baseDir, 4)) {
            walk.filter(Files::isDirectory)
                    .filter(VlcRuntimeManager::containsLibVlc)
                    .forEach(out::add);
        } catch (Exception ignored) {
        }
    }

    private static boolean containsLibVlc(Path dir) {
        return Files.isRegularFile(dir.resolve("libvlc.dll"))
                || Files.isRegularFile(dir.resolve("libvlc.so"))
                || Files.isRegularFile(dir.resolve("libvlc.dylib"))
                || Files.isRegularFile(dir.resolve("libvlc.so.5"));
    }
}
