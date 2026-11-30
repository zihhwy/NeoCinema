package com.neocinema.config;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class NeoCinemaConfig {
    public static final ModConfigSpec COMMON_SPEC;
    public static final Common COMMON;

    public static final ModConfigSpec CLIENT_SPEC;
    public static final Client CLIENT;

    static {
        ModConfigSpec.Builder commonBuilder = new ModConfigSpec.Builder();
        COMMON = new Common(commonBuilder);
        COMMON_SPEC = commonBuilder.build();

        ModConfigSpec.Builder clientBuilder = new ModConfigSpec.Builder();
        CLIENT = new Client(clientBuilder);
        CLIENT_SPEC = clientBuilder.build();
    }

    private NeoCinemaConfig() {
    }

    public static final class Common {
        public final ModConfigSpec.BooleanValue enableHttpServer;
        public final ModConfigSpec.ConfigValue<String> httpBindAddress;
        public final ModConfigSpec.IntValue httpPort;
        public final ModConfigSpec.ConfigValue<String> publicBaseUrl;
        public final ModConfigSpec.ConfigValue<String> localMediaDir;
        public final ModConfigSpec.BooleanValue requireStreamToken;

        public final ModConfigSpec.BooleanValue enableYtDlp;
        public final ModConfigSpec.ConfigValue<String> ytDlpExecutable;
        public final ModConfigSpec.ConfigValue<String> ytDlpFormat;
        public final ModConfigSpec.ConfigValue<String> ytDlpExtraArgs;
        public final ModConfigSpec.IntValue ytDlpTimeoutSeconds;

        public final ModConfigSpec.IntValue controlPermissionLevel;
        public final ModConfigSpec.BooleanValue allowSharedBiliCredential;
        public final ModConfigSpec.IntValue sharedBiliPermissionLevel;
        public final ModConfigSpec.IntValue maxScreenWidth;
        public final ModConfigSpec.IntValue maxScreenHeight;

        Common(ModConfigSpec.Builder builder) {
            builder.comment("Server Local Video HTTP Streaming Settings / 服务端本地视频 HTTP 流媒体设置").push("http_streaming");
            enableHttpServer = builder
                    .comment("Enable built-in HTTP Range streaming server for local video files")
                    .define("enableHttpServer", true);
            httpBindAddress = builder
                    .comment("Bind address for built-in HTTP server (0.0.0.0 listens on all interfaces)")
                    .define("httpBindAddress", "0.0.0.0");
            httpPort = builder
                    .comment("TCP port for built-in HTTP video streaming server (remember to open in firewall)")
                    .defineInRange("httpPort", 28566, 1024, 65535);
            publicBaseUrl = builder
                    .comment("Optional public base URL (e.g. 'http://play.example.com:28566'). Leave empty to auto-infer from the Minecraft server IP each player connected to.")
                    .define("publicBaseUrl", "");
            localMediaDir = builder
                    .comment("Folder name (relative to server root) where local video files are stored")
                    .define("localMediaDir", "cinema_videos");
            requireStreamToken = builder
                    .comment("Require signed session token on HTTP local file URLs to prevent unauthorized scraping")
                    .define("requireStreamToken", true);
            builder.pop();

            builder.comment("External Video Platform Parsing (yt-dlp) / 外链平台解析设置").push("external_resolver");
            enableYtDlp = builder
                    .comment("Enable server-side yt-dlp resolution for non-direct video URLs (Bilibili, YouTube, etc.)")
                    .define("enableYtDlp", true);
            ytDlpExecutable = builder
                    .comment("Path or command name for yt-dlp executable on the server")
                    .define("ytDlpExecutable", "yt-dlp");
            ytDlpFormat = builder
                    .comment("Format selector passed to yt-dlp (-f)")
                    .define("ytDlpFormat", "best[ext=mp4][height<=1080]/bestvideo[ext=mp4][height<=1080]+bestaudio[ext=m4a]/best[height<=1080]/best");
            ytDlpExtraArgs = builder
                    .comment("Optional extra arguments for yt-dlp (e.g. '--cookies cookies.txt')")
                    .define("ytDlpExtraArgs", "");
            ytDlpTimeoutSeconds = builder
                    .comment("Timeout in seconds when resolving external video URLs via yt-dlp")
                    .defineInRange("ytDlpTimeoutSeconds", 25, 5, 120);
            builder.pop();

            builder.comment("Screen Permissions & Limits / 幕布权限与尺寸上限").push("cinema_limits");
            controlPermissionLevel = builder
                    .comment("Minimum permission level required to control screens (0 = all players, 2 = OPs only)")
                    .defineInRange("controlPermissionLevel", 0, 0, 4);
            allowSharedBiliCredential = builder
                    .comment("Allow server owner/OPs to share a Bilibili login credential so all players enjoy 1080P/4K without scanning individually")
                    .define("allowSharedBiliCredential", true);
            sharedBiliPermissionLevel = builder
                    .comment("Permission level required to toggle/upload the server-wide shared Bilibili HD credential (2 = OPs/Host, 0 = anyone)")
                    .defineInRange("sharedBiliPermissionLevel", 2, 0, 4);
            maxScreenWidth = builder
                    .comment("Maximum allowed screen width in blocks")
                    .defineInRange("maxScreenWidth", 32, 1, 64);
            maxScreenHeight = builder
                    .comment("Maximum allowed screen height in blocks")
                    .defineInRange("maxScreenHeight", 18, 1, 36);
            builder.pop();
        }
    }

    public static final class Client {
        public final ModConfigSpec.BooleanValue enableRendering;
        public final ModConfigSpec.DoubleValue projectorBeamIntensity;
        public final ModConfigSpec.DoubleValue clientVolumeMultiplier;
        public final ModConfigSpec.ConfigValue<String> preferredQuality;
        public final ModConfigSpec.ConfigValue<String> danmakuMode;
        public final ModConfigSpec.DoubleValue danmakuOpacity;
        public final ModConfigSpec.EnumValue<DanmakuFontSize> danmakuFontSize;
        public final ModConfigSpec.ConfigValue<String> customLibVlcPath;
        public final ModConfigSpec.IntValue maxDecodeDistance;
        public final ModConfigSpec.IntValue networkCachingMs;
        public final ModConfigSpec.IntValue softSyncDriftMs;
        public final ModConfigSpec.IntValue hardSeekDriftMs;

        Client(ModConfigSpec.Builder builder) {
            builder.comment("NeoCinema Client Playback & Sync Settings / 客户端播放与同步设置").push("playback");
            enableRendering = builder
                    .comment("Enable video decoding and 3D screen rendering on this client")
                    .define("enableRendering", true);
            projectorBeamIntensity = builder
                    .comment("Brightness of projector haze, lens glow and dust (0 disables the effect)")
                    .defineInRange("projectorBeamIntensity", 1.0D, 0.0D, 2.0D);
            clientVolumeMultiplier = builder
                    .comment("Personal client volume multiplier for all cinema screens (0.0 = mute, 1.0 = 100%, 2.0 = 200%)")
                    .defineInRange("clientVolumeMultiplier", 1.0D, 0.0D, 2.0D);
            preferredQuality = builder
                    .comment("Preferred stream resolution tier: '720P', '1080P', or '4K' (4K/1080P60 on Bilibili requires Bilibili login or server shared HD)")
                    .define("preferredQuality", "1080P");
            danmakuMode = builder
                    .comment("Danmaku display mode on 3D screens: 'HALF' (top 55%, subtitle-safe), 'FULL' (full screen), or 'OFF' (disabled)")
                    .define("danmakuMode", "HALF");
            danmakuOpacity = builder
                    .comment("Danmaku text opacity on 3D screens (0.20 ~ 1.00)")
                    .defineInRange("danmakuOpacity", 0.88D, 0.20D, 1.0D);
            danmakuFontSize = builder
                    .comment("Personal danmaku font size on cinema screens")
                    .defineEnum("danmakuFontSize", DanmakuFontSize.MEDIUM);
            customLibVlcPath = builder
                    .comment("Optional custom directory containing LibVLC native libraries (libvlc.dll / libvlc.so / libvlc.dylib). Leave empty for automatic VLC / WATERMeDIA detection.")
                    .define("customLibVlcPath", "");
            maxDecodeDistance = builder
                    .comment("Maximum distance in blocks within which screens actively decode video")
                    .defineInRange("maxDecodeDistance", 96, 16, 256);
            networkCachingMs = builder
                    .comment("LibVLC network caching buffer in milliseconds")
                    .defineInRange("networkCachingMs", 1000, 200, 10000);
            softSyncDriftMs = builder
                    .comment("Drift threshold (ms) above which playback rate smoothly adjusts (0.96x / 1.04x) to stay synced")
                    .defineInRange("softSyncDriftMs", 120, 40, 500);
            hardSeekDriftMs = builder
                    .comment("Drift threshold (ms) above which the player performs an immediate hard seek to resynchronize")
                    .defineInRange("hardSeekDriftMs", 1200, 400, 10000);
            builder.pop();
        }
    }
}
