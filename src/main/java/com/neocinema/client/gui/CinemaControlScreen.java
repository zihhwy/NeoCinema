package com.neocinema.client.gui;

import com.neocinema.client.ClientCinemaManager;
import com.neocinema.client.danmaku.ScreenDanmakuManager;
import com.neocinema.client.video.ClientBiliAuthManager;
import com.neocinema.command.CinemaCommand;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.network.ModNetwork;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Interactive Cinema Projection Console GUI.
 * Features:
 * - In-game Bilibili Official QR Code Login modal (unlocks 1080P / 1080P60 / 4K without Chromium!)
 * - Server-Wide Shared HD Toggle ("服主全服共享高清开关")
 * - Bilibili VOD/Bangumi/Live Danmaku mode switcher (半屏防挡字幕 / 满屏 / 关闭) + Multiplayer Live Danmaku sender bar
 * - Resolution Quality Switcher (720P / 1080P / 原画4K)
 * - VOD & Live Broadcasts, Synchronized Speed (0.5x ~ 2.0x), Local File Browser, 3D Screen & Spatial Audio
 */
public class CinemaControlScreen extends Screen {
    private static final int PANEL_W = 376;
    private static final int PANEL_H = 268;
    private static final float[] SPEED_PRESETS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] QUALITY_TIERS = {"1080P", "4K", "720P"};
    private static final String[] DANMAKU_MODES = {"HALF", "FULL", "OFF"};

    private static final int[] DANMAKU_COLOR_VALUES = {
            0xFFFFFF, 0x55EEFF, 0xFFE055, 0xFF88DD, 0x66FF88, 0xFF6666
    };
    private static final String[] DANMAKU_COLOR_LABELS = {
            "§f●纯白", "§b●天蓝", "§e●亮黄", "§d●粉紫", "§a●翠绿", "§c●赤红"
    };
    private static int selectedDanmakuColorIdx = 1;

    private final BlockPos screenPos;
    private CinemaPlaybackState state;
    private List<String> localFiles;

    private EditBox sourceInput;
    private Button browseFilesBtn;
    private Button refreshFilesBtn;
    private Button qualityBtn;
    private Button danmakuModeBtn;
    private Button biliModalToggleBtn;

    // Main transport, geometry, audio & live danmaku controls
    private final List<Button> mainBodyButtons = new ArrayList<>();
    private Button playPauseBtn;
    private Button stepBackBtn;
    private Button stepFwdBtn;
    private Button liveResyncBtn;
    private Button speedBtn;
    private Button loopBtn;
    private Button aspectBtn;
    private Button danmakuColorBtn;
    private EditBox danmakuInput;
    private Button sendDanmakuBtn;

    // Bilibili QR Login & Server-Share Modal buttons
    private final List<Button> biliModalButtons = new ArrayList<>();
    private Button qrRefreshBtn;
    private Button localLogoutBtn;
    private Button serverShareToggleBtn;
    private Button closeBiliModalBtn;

    private boolean showingFilePicker = false;
    private boolean showingBiliModal = false;
    private int fileScrollOffset = 0;
    private static final int VISIBLE_FILE_ROWS = 7;

    private int panelLeft;
    private int panelTop;
    private int seekBarX;
    private int seekBarY;
    private int seekBarW;
    private static final int SEEK_BAR_H = 10;

    public CinemaControlScreen(BlockPos screenPos, CinemaPlaybackState initialState, List<String> initialLocalFiles) {
        super(Component.literal("NeoCinema 同步放映控制台"));
        this.screenPos = screenPos;
        this.state = initialState;
        this.localFiles = initialLocalFiles == null ? new ArrayList<>() : new ArrayList<>(initialLocalFiles);
    }

    public BlockPos getScreenPos() {
        return screenPos;
    }

    public void onStateUpdated(CinemaPlaybackState newState) {
        this.state = newState;
        refreshButtonLabels();
    }

    public void onLocalFilesUpdated(List<String> files) {
        this.localFiles = files == null ? new ArrayList<>() : new ArrayList<>(files);
        this.fileScrollOffset = 0;
        refreshButtonLabels();
    }

    public void onAuthUpdated() {
        refreshButtonLabels();
    }

    @Override
    protected void init() {
        super.init();
        this.mainBodyButtons.clear();
        this.biliModalButtons.clear();

        this.panelLeft = (this.width - PANEL_W) / 2;
        this.panelTop = (this.height - PANEL_H) / 2;

        int x = panelLeft + 14;
        int y = panelTop + 26;

        // Row 1: URL / Live Room / Local File Input Box + Play Button (total inner width = 348)
        String prevText = this.sourceInput != null ? this.sourceInput.getValue() : this.state.rawInput();
        this.sourceInput = new EditBox(this.font, x, y, 266, 20, Component.literal("视频/直播链接或本地文件"));
        this.sourceInput.setMaxLength(2048);
        this.sourceInput.setHint(Component.literal("§8支持 B站视频/电影/直播(含弹幕) / 油管 / 直链 / local:文件"));
        this.sourceInput.setValue(prevText);
        this.addRenderableWidget(this.sourceInput);

        this.addRenderableWidget(Button.builder(Component.literal("§a放映"), btn -> {
            String src = this.sourceInput.getValue().trim();
            if (!src.isEmpty()) {
                showingFilePicker = false;
                showingBiliModal = false;
                refreshButtonLabels();
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.loadSource(screenPos, src));
            }
        }).bounds(x + 272, y, 76, 20).build());

        // Row 2: Local Files (92) + Refresh (32) + Quality (64) + Danmaku Mode (68) + Bili QR HD (80) => 348px
        y += 24;
        this.browseFilesBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn -> {
            this.showingFilePicker = !this.showingFilePicker;
            if (this.showingFilePicker) {
                this.showingBiliModal = false;
            }
            refreshButtonLabels();
        }).bounds(x, y, 92, 18).build());

        this.refreshFilesBtn = this.addRenderableWidget(Button.builder(Component.literal("刷新"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.requestLocalFiles(screenPos))
        ).bounds(x + 95, y, 32, 18).build());

        this.qualityBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn -> {
            String nextTier = nextQualityTier(NeoCinemaConfig.CLIENT.preferredQuality.get());
            NeoCinemaConfig.CLIENT.preferredQuality.set(nextTier);
            NeoCinemaConfig.CLIENT.preferredQuality.save();
            ClientCinemaManager.INSTANCE.reloadAllActiveStreams();
            refreshButtonLabels();
        }).bounds(x + 130, y, 64, 18).build());

        this.danmakuModeBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn -> {
            String nextDm = nextDanmakuMode(NeoCinemaConfig.CLIENT.danmakuMode.get());
            NeoCinemaConfig.CLIENT.danmakuMode.set(nextDm);
            NeoCinemaConfig.CLIENT.danmakuMode.save();
            refreshButtonLabels();
        }).bounds(x + 197, y, 68, 18).build());

        this.biliModalToggleBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn -> {
            this.showingBiliModal = !this.showingBiliModal;
            if (this.showingBiliModal) {
                this.showingFilePicker = false;
                var qs = ClientBiliAuthManager.getQrState();
                if (!ClientBiliAuthManager.hasLocalLogin()
                        && qs != ClientBiliAuthManager.QrState.WAITING_SCAN
                        && qs != ClientBiliAuthManager.QrState.SCANNED_WAIT_CONFIRM
                        && qs != ClientBiliAuthManager.QrState.LOADING_QR) {
                    ClientBiliAuthManager.startNewQrLogin();
                }
            }
            refreshButtonLabels();
        }).bounds(x + 268, y, 80, 18).build());

        this.seekBarX = x;
        this.seekBarY = panelTop + 92;
        this.seekBarW = PANEL_W - 28;

        // --- Main Body Controls (hidden when File Picker or Bilibili QR Modal is open) ---
        int transportY = panelTop + 110;
        this.playPauseBtn = addMainBtn(Button.builder(Component.empty(), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.togglePlayPause(screenPos))
        ).bounds(x, transportY, 62, 20).build());

        addMainBtn(Button.builder(Component.literal("⏹停止"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.stop(screenPos))
        ).bounds(x + 65, transportY, 46, 20).build());

        this.stepBackBtn = addMainBtn(Button.builder(Component.literal("-15s"), btn -> {
            long cur = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, Math.max(0L, cur - 15_000L)));
        }).bounds(x + 114, transportY, 38, 20).build());

        this.stepFwdBtn = addMainBtn(Button.builder(Component.literal("+15s"), btn -> {
            long cur = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, cur + 15_000L));
        }).bounds(x + 155, transportY, 38, 20).build());

        this.liveResyncBtn = addMainBtn(Button.builder(Component.literal("🔄 追上实时"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.resyncLive(screenPos))
        ).bounds(x + 114, transportY, 79, 20).build());

        this.speedBtn = addMainBtn(Button.builder(Component.empty(), btn -> {
            if (!state.live()) {
                float next = nextSpeedPreset(state.effectiveSpeed());
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.setSpeed(screenPos, next));
            }
        }).bounds(x + 196, transportY, 76, 20).build());

        this.loopBtn = addMainBtn(Button.builder(Component.empty(), btn -> {
            if (!state.live()) {
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), state.audioRange(), !state.loop()));
            }
        }).bounds(x + 275, transportY, 73, 20).build());

        // Screen Size & Aspect Row
        int geomY = panelTop + 141;
        addMainBtn(Button.builder(Component.literal("宽 -"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, Math.max(1, state.screenWidth() - 1), state.screenHeight(), state.keepAspectRatio()))
        ).bounds(x, geomY, 38, 20).build());

        addMainBtn(Button.builder(Component.literal("宽 +"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth() + 1, state.screenHeight(), state.keepAspectRatio()))
        ).bounds(x + 80, geomY, 38, 20).build());

        addMainBtn(Button.builder(Component.literal("高 -"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), Math.max(1, state.screenHeight() - 1), state.keepAspectRatio()))
        ).bounds(x + 126, geomY, 38, 20).build());

        addMainBtn(Button.builder(Component.literal("高 +"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), state.screenHeight() + 1, state.keepAspectRatio()))
        ).bounds(x + 206, geomY, 38, 20).build());

        this.aspectBtn = addMainBtn(Button.builder(Component.empty(), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), state.screenHeight(), !state.keepAspectRatio()))
        ).bounds(x + 252, geomY, 96, 20).build());

        // Audio Volume & Range Row
        int audioY = panelTop + 172;
        addMainBtn(Button.builder(Component.literal("音量 -"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, Mth.clamp(Math.round((state.volume() - 0.1f) * 10f) / 10f, 0.0f, 2.0f), state.audioRange(), state.loop()))
        ).bounds(x, audioY, 44, 20).build());

        addMainBtn(Button.builder(Component.literal("音量 +"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, Mth.clamp(Math.round((state.volume() + 0.1f) * 10f) / 10f, 0.0f, 2.0f), state.audioRange(), state.loop()))
        ).bounds(x + 98, audioY, 44, 20).build());

        addMainBtn(Button.builder(Component.literal("范围 -"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), Math.max(4, state.audioRange() - 4), state.loop()))
        ).bounds(x + 156, audioY, 44, 20).build());

        addMainBtn(Button.builder(Component.literal("范围 +"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), Math.min(128, state.audioRange() + 4), state.loop()))
        ).bounds(x + 256, audioY, 44, 20).build());

        addMainBtn(Button.builder(Component.literal("关闭"), btn -> onClose())
                .bounds(x + 308, audioY, 40, 20).build());

        // Real-Time Multiplayer Danmaku Input Row (open to all players!)
        int dmY = panelTop + 204;
        this.danmakuColorBtn = addMainBtn(Button.builder(Component.empty(), btn -> {
            selectedDanmakuColorIdx = (selectedDanmakuColorIdx + 1) % DANMAKU_COLOR_VALUES.length;
            refreshButtonLabels();
        }).bounds(x, dmY, 46, 20).build());

        String prevDm = this.danmakuInput != null ? this.danmakuInput.getValue() : "";
        this.danmakuInput = new EditBox(this.font, x + 50, dmY, 226, 20, Component.literal("发送实时弹幕"));
        this.danmakuInput.setMaxLength(64);
        this.danmakuInput.setHint(Component.literal("§8输入实时弹幕吐槽，按回车发射上大银幕..."));
        this.danmakuInput.setValue(prevDm);
        this.addRenderableWidget(this.danmakuInput);

        this.sendDanmakuBtn = addMainBtn(Button.builder(Component.literal("§b💬发弹幕"), btn -> submitPlayerDanmaku())
                .bounds(x + 280, dmY, 68, 20).build());

        // --- Bilibili QR Login & Server-Share Modal Controls ---
        int rx = x + 140;
        int my = panelTop + 154;
        this.qrRefreshBtn = addBiliBtn(Button.builder(Component.literal("🔄 获取/刷新二维码"), btn -> {
            ClientBiliAuthManager.startNewQrLogin();
            refreshButtonLabels();
        }).bounds(rx, my, 122, 20).build());

        this.localLogoutBtn = addBiliBtn(Button.builder(Component.literal("退出本机"), btn -> {
            ClientBiliAuthManager.logoutLocal();
            refreshButtonLabels();
        }).bounds(rx + 126, my, 76, 20).build());

        this.serverShareToggleBtn = addBiliBtn(Button.builder(Component.empty(), btn -> {
            if (ClientBiliAuthManager.isServerSharedActive()) {
                PacketDistributor.sendToServer(new ModNetwork.UpdateSharedBiliCredentialPayload(false, "", "", ""));
            } else if (ClientBiliAuthManager.hasLocalLogin()) {
                PacketDistributor.sendToServer(new ModNetwork.UpdateSharedBiliCredentialPayload(
                        true,
                        ClientBiliAuthManager.getLocalAccountName(),
                        ClientBiliAuthManager.getLocalVipLabel(),
                        ClientBiliAuthManager.getLocalCookie()
                ));
            }
        }).bounds(rx, my + 25, 202, 20).build());

        this.closeBiliModalBtn = addBiliBtn(Button.builder(Component.literal("← 返回放映控制台"), btn -> {
            this.showingBiliModal = false;
            refreshButtonLabels();
        }).bounds(rx, my + 50, 202, 20).build());

        refreshButtonLabels();
    }

    private void submitPlayerDanmaku() {
        if (this.danmakuInput == null) return;
        String msg = this.danmakuInput.getValue().trim();
        if (msg.isEmpty()) return;
        int rgb = DANMAKU_COLOR_VALUES[selectedDanmakuColorIdx % DANMAKU_COLOR_VALUES.length];
        PacketDistributor.sendToServer(new ModNetwork.SendDanmakuPayload(screenPos, msg, rgb));
        this.danmakuInput.setValue("");
    }

    private Button addMainBtn(Button b) {
        this.mainBodyButtons.add(b);
        return this.addRenderableWidget(b);
    }

    private Button addBiliBtn(Button b) {
        this.biliModalButtons.add(b);
        return this.addRenderableWidget(b);
    }

    private static String nextQualityTier(String current) {
        for (int i = 0; i < QUALITY_TIERS.length; i++) {
            if (QUALITY_TIERS[i].equalsIgnoreCase(current)) {
                return QUALITY_TIERS[(i + 1) % QUALITY_TIERS.length];
            }
        }
        return "1080P";
    }

    private static String nextDanmakuMode(String current) {
        for (int i = 0; i < DANMAKU_MODES.length; i++) {
            if (DANMAKU_MODES[i].equalsIgnoreCase(current)) {
                return DANMAKU_MODES[(i + 1) % DANMAKU_MODES.length];
            }
        }
        return "HALF";
    }

    private static float nextSpeedPreset(float current) {
        for (int i = 0; i < SPEED_PRESETS.length; i++) {
            if (Math.abs(current - SPEED_PRESETS[i]) < 0.04f) {
                return SPEED_PRESETS[(i + 1) % SPEED_PRESETS.length];
            }
        }
        return 1.0f;
    }

    public static String formatSpeed(float speed) {
        if (Math.abs(speed - Math.round(speed * 10f) / 10f) < 0.01f) {
            return String.format(Locale.ROOT, "%.1fx", speed);
        }
        return String.format(Locale.ROOT, "%.2fx", speed);
    }

    private void refreshButtonLabels() {
        boolean mainVisible = !showingFilePicker && !showingBiliModal;
        for (Button b : mainBodyButtons) {
            b.visible = mainVisible;
        }
        if (danmakuInput != null) {
            danmakuInput.visible = mainVisible;
        }
        for (Button b : biliModalButtons) {
            b.visible = showingBiliModal;
        }

        if (playPauseBtn != null) {
            playPauseBtn.setMessage(Component.literal(state.playing() ? "⏸暂停" : "▶播放"));
        }
        if (stepBackBtn != null) {
            stepBackBtn.visible = mainVisible && !state.live();
        }
        if (stepFwdBtn != null) {
            stepFwdBtn.visible = mainVisible && !state.live();
        }
        if (liveResyncBtn != null) {
            liveResyncBtn.visible = mainVisible && state.live();
        }
        if (speedBtn != null) {
            speedBtn.active = !state.live();
            if (state.live()) {
                speedBtn.setMessage(Component.literal("§7实时 1.0x"));
            } else {
                float sp = state.effectiveSpeed();
                String color = Math.abs(sp - 1.0f) < 0.02f ? "§f" : "§b";
                speedBtn.setMessage(Component.literal("倍速:" + color + formatSpeed(sp)));
            }
        }
        if (loopBtn != null) {
            loopBtn.active = !state.live();
            loopBtn.setMessage(Component.literal(state.live() ? "§c🔴 直播" : ("循环:" + (state.loop() ? "§a开" : "§7关"))));
        }
        if (aspectBtn != null) {
            aspectBtn.setMessage(Component.literal(state.keepAspectRatio() ? "比例: 保持原比" : "比例: 铺满幕布"));
        }
        if (browseFilesBtn != null) {
            String arrow = showingFilePicker ? "▲ 收起列表" : ("▼ 本地(" + localFiles.size() + ")");
            browseFilesBtn.setMessage(Component.literal(arrow));
        }
        if (qualityBtn != null) {
            String q = NeoCinemaConfig.CLIENT.preferredQuality.get();
            String label = "4K".equalsIgnoreCase(q) ? "§d原画4K" : ("720P".equalsIgnoreCase(q) ? "§7720P" : "§b1080P");
            qualityBtn.setMessage(Component.literal("画质:" + label));
        }
        if (danmakuModeBtn != null) {
            String dm = NeoCinemaConfig.CLIENT.danmakuMode.get();
            String dmLabel = "OFF".equalsIgnoreCase(dm) ? "§7关" : ("FULL".equalsIgnoreCase(dm) ? "§e满屏" : "§a半屏");
            danmakuModeBtn.setMessage(Component.literal("弹幕:" + dmLabel));
        }
        if (danmakuColorBtn != null) {
            danmakuColorBtn.setMessage(Component.literal(DANMAKU_COLOR_LABELS[selectedDanmakuColorIdx % DANMAKU_COLOR_LABELS.length]));
        }
        if (biliModalToggleBtn != null) {
            String badge = ClientBiliAuthManager.hasLocalLogin()
                    ? "§a📱B站已登"
                    : (ClientBiliAuthManager.isServerSharedActive() ? "§b📱全服高清" : "§e📱B站扫码");
            biliModalToggleBtn.setMessage(Component.literal(showingBiliModal ? "▲ 收起登录" : badge));
        }
        if (localLogoutBtn != null) {
            localLogoutBtn.active = ClientBiliAuthManager.hasLocalLogin();
        }
        if (serverShareToggleBtn != null) {
            if (ClientBiliAuthManager.isServerSharedActive()) {
                serverShareToggleBtn.active = true;
                serverShareToggleBtn.setMessage(Component.literal("👑 全服共享高清: §a开启中 §7(点击关闭)"));
            } else if (ClientBiliAuthManager.hasLocalLogin()) {
                serverShareToggleBtn.active = true;
                serverShareToggleBtn.setMessage(Component.literal("👑 全服共享高清: §7关闭 §e(点此共享本号)"));
            } else {
                serverShareToggleBtn.active = false;
                serverShareToggleBtn.setMessage(Component.literal("👑 全服共享高清: §8请先在左侧扫码登录"));
            }
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (showingBiliModal) {
            ClientBiliAuthManager.pollQrIfNeeded();
            refreshButtonLabels();
        }

        this.renderBackground(g, mouseX, mouseY, partialTick);

        g.fill(panelLeft - 2, panelTop - 2, panelLeft + PANEL_W + 2, panelTop + PANEL_H + 2, 0xFF334455);
        g.fill(panelLeft, panelTop, panelLeft + PANEL_W, panelTop + PANEL_H, 0xF012151C);

        g.drawString(this.font, "§b§l🎬 NeoCinema 多人同步放映台", panelLeft + 14, panelTop + 9, 0xFFFFFF, false);
        long rtt = ClientClockSync.getBestRttMs();
        String syncBadge = rtt >= 0 ? ("§a● 时钟已同步 (" + rtt + "ms)") : "§e● 正在校准时钟";
        g.drawString(this.font, syncBadge, panelLeft + PANEL_W - 14 - this.font.width(syncBadge), panelTop + 9, 0xFFFFFF, false);

        super.render(g, mouseX, mouseY, partialTick);

        if (showingBiliModal) {
            renderBiliLoginModal(g);
        } else if (showingFilePicker) {
            renderFilePickerOverlay(g, mouseX, mouseY);
        } else {
            renderPlaybackDetails(g, mouseX, mouseY);
        }
    }

    private void renderBiliLoginModal(GuiGraphics g) {
        int boxX = panelLeft + 14;
        int boxY = panelTop + 74;
        int boxW = PANEL_W - 28;
        int boxH = 176;

        g.fill(boxX - 1, boxY - 1, boxX + boxW + 1, boxY + boxH + 1, 0xFF4477AA);
        g.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xFA141923);

        int qrCardSize = 126;
        int qrCardX = boxX + 6;
        int qrCardY = boxY + 24;
        g.fill(qrCardX - 1, qrCardY - 1, qrCardX + qrCardSize + 1, qrCardY + qrCardSize + 1, 0xFF2B3B4E);
        g.fill(qrCardX, qrCardY, qrCardX + qrCardSize, qrCardY + qrCardSize, 0xFFFFFFFF);

        boolean[][] matrix = ClientBiliAuthManager.getQrMatrix();
        if (matrix != null && matrix.length > 0 && ClientBiliAuthManager.getQrState() != ClientBiliAuthManager.QrState.SUCCESS) {
            int rows = matrix.length;
            int cols = matrix[0].length;
            int scale = Math.max(1, (qrCardSize - 8) / Math.max(rows, cols));
            int drawW = cols * scale;
            int drawH = rows * scale;
            int startX = qrCardX + (qrCardSize - drawW) / 2;
            int startY = qrCardY + (qrCardSize - drawH) / 2;

            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) {
                    if (matrix[r][c]) {
                        g.fill(startX + c * scale, startY + r * scale,
                                startX + (c + 1) * scale, startY + (r + 1) * scale, 0xFF000000);
                    }
                }
            }
        } else {
            g.fill(qrCardX + 2, qrCardY + 2, qrCardX + qrCardSize - 2, qrCardY + qrCardSize - 2, 0xFF1C2432);
            if (ClientBiliAuthManager.hasLocalLogin()) {
                g.drawCenteredString(this.font, "§a§l✔ 本机已登录", qrCardX + qrCardSize / 2, qrCardY + 46, 0xFFFFFF);
                g.drawCenteredString(this.font, "§7已解锁 B站高清流", qrCardX + qrCardSize / 2, qrCardY + 64, 0xCCCCCC);
            } else {
                g.drawCenteredString(this.font, "§e正在准备二维码", qrCardX + qrCardSize / 2, qrCardY + 54, 0xFFFFFF);
            }
        }

        int rx = boxX + 140;
        int maxTextW = boxW - 146;
        g.drawString(this.font, "§b§l📱 B站扫码解锁 1080P60 / 4K 超清", rx, boxY + 10, 0xFFFFFF, false);

        String qrMsg = this.font.plainSubstrByWidth(ClientBiliAuthManager.getQrStatusMessage(), maxTextW);
        g.drawString(this.font, qrMsg, rx, boxY + 26, 0xFFDD77, false);

        String localInfo = ClientBiliAuthManager.hasLocalLogin()
                ? ("§a● 本机: §f" + ClientBiliAuthManager.getLocalAccountName() + " §7[" + ClientBiliAuthManager.getLocalVipLabel() + "]")
                : "§7○ 本机: 未登录 (默认游客低清)";
        g.drawString(this.font, this.font.plainSubstrByWidth(localInfo, maxTextW), rx, boxY + 43, 0xFFFFFF, false);

        String sharedInfo = ClientBiliAuthManager.isServerSharedActive()
                ? ("§b● 全服共享: §a生效中 §7(" + ClientBiliAuthManager.getServerSharedAccountName() + ")")
                : "§7○ 全服共享: 未开启 (OP扫码后可一键开启)";
        g.drawString(this.font, this.font.plainSubstrByWidth(sharedInfo, maxTextW), rx, boxY + 58, 0xFFFFFF, false);
    }

    private void renderPlaybackDetails(GuiGraphics g, int mouseX, int mouseY) {
        int x = panelLeft + 14;

        String statusLine;
        int statusColor;
        if (state.resolving()) {
            statusLine = "⏳ 正在解析媒体源: " + state.rawInput();
            statusColor = 0xFFDD55;
        } else if (!state.errorMessage().isBlank()) {
            statusLine = "⚠ " + state.errorMessage();
            statusColor = 0xFF6666;
        } else if (!state.title().isBlank()) {
            if (state.live()) {
                statusLine = (state.playing() ? "🔴 正在直播: " : "⏸ 直播已暂停: ") + state.title();
                statusColor = state.playing() ? 0xFF7777 : 0xFFCC66;
            } else {
                String speedTag = Math.abs(state.effectiveSpeed() - 1.0f) > 0.02f
                        ? (" [" + formatSpeed(state.effectiveSpeed()) + "]") : "";
                statusLine = (state.playing() ? "▶ 正在放映" : "⏸ 已暂停") + speedTag + ": " + state.title();
                statusColor = state.playing() ? 0x77FF99 : 0xFFCC66;
            }
        } else {
            statusLine = "当前空闲 — 支持 B站视频/电影/直播原版弹幕及联机实时弹幕";
            statusColor = 0x8899AA;
        }
        String clippedStatus = this.font.plainSubstrByWidth(statusLine, PANEL_W - 28);
        g.drawString(this.font, clippedStatus, x, panelTop + 76, statusColor, false);

        if (state.live()) {
            g.fill(seekBarX, seekBarY, seekBarX + seekBarW, seekBarY + SEEK_BAR_H, state.playing() ? 0xFF7A1C24 : 0xFF3A2E28);
            String liveText = state.playing() ? "🔴 LIVE 实时直播流与弹幕同步播放中" : "⏸ LIVE 直播已暂停（点“追上实时”恢复最新画面）";
            g.drawCenteredString(this.font, liveText, seekBarX + seekBarW / 2, seekBarY + 1, 0xFFFFFF);
        } else {
            long curMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            long durMs = state.durationMs();
            float progress = (durMs > 0L) ? Mth.clamp((float) curMs / (float) durMs, 0.0f, 1.0f) : 0.0f;

            g.fill(seekBarX, seekBarY, seekBarX + seekBarW, seekBarY + SEEK_BAR_H, 0xFF282E3A);
            int filledW = Math.round(seekBarW * progress);
            if (filledW > 0) {
                g.fill(seekBarX, seekBarY, seekBarX + filledW, seekBarY + SEEK_BAR_H, 0xFF33AAFF);
            }

            boolean hoverSeek = mouseX >= seekBarX && mouseX <= seekBarX + seekBarW
                    && mouseY >= seekBarY - 2 && mouseY <= seekBarY + SEEK_BAR_H + 2;
            if (hoverSeek && durMs > 0L) {
                float hoverRatio = Mth.clamp((float) (mouseX - seekBarX) / (float) seekBarW, 0.0f, 1.0f);
                long hoverMs = Math.round(durMs * hoverRatio);
                g.fill(mouseX - 1, seekBarY - 1, mouseX + 1, seekBarY + SEEK_BAR_H + 1, 0xFFFFFFFF);
                String tip = "点击同步跳转至 " + CinemaCommand.formatTime(hoverMs);
                g.drawString(this.font, tip, seekBarX + seekBarW - this.font.width(tip), panelTop + 76, 0x66DDFF, false);
            }

            String timeText = CinemaCommand.formatTime(curMs) + " / " + (durMs > 0L ? CinemaCommand.formatTime(durMs) : "未知时长");
            g.drawCenteredString(this.font, timeText, seekBarX + seekBarW / 2, seekBarY + 1, 0xFFFFFF);
        }

        int geomY = panelTop + 147;
        g.drawCenteredString(this.font, state.screenWidth() + "格", x + 59, geomY, 0xFFFFFF);
        g.drawCenteredString(this.font, state.screenHeight() + "格", x + 185, geomY, 0xFFFFFF);

        int audioY = panelTop + 178;
        g.drawCenteredString(this.font, Math.round(state.volume() * 100) + "%", x + 71, audioY, 0xFFFFFF);
        g.drawCenteredString(this.font, state.audioRange() + "格", x + 228, audioY, 0xFFFFFF);

        int loadedDm = ScreenDanmakuManager.INSTANCE.getLoadedVodCount(screenPos);
        String footer = loadedDm > 0
                ? ("§7已同步加载 B站弹幕 §b" + loadedDm + " §7条 · 聊天栏输入 §f/cinema dm <内容> §7也可随时发弹幕")
                : "§8提示: 点上方“弹幕:半屏”可防遮挡字幕 · 聊天栏用 /cinema dm <内容> 可快捷发弹幕";
        g.drawString(this.font, this.font.plainSubstrByWidth(footer, PANEL_W - 28), x, panelTop + 232, 0x888888, false);
    }

    private void renderFilePickerOverlay(GuiGraphics g, int mouseX, int mouseY) {
        int listX = panelLeft + 14;
        int listY = panelTop + 74;
        int listW = PANEL_W - 28;
        int rowH = 22;
        int listH = VISIBLE_FILE_ROWS * rowH + 8;

        g.fill(listX - 1, listY - 1, listX + listW + 1, listY + listH + 1, 0xFF446688);
        g.fill(listX, listY, listX + listW, listY + listH, 0xFA161B24);

        if (localFiles.isEmpty()) {
            g.drawCenteredString(this.font, "§e服务端 cinema_videos 目录暂无视频文件", listX + listW / 2, listY + 56, 0xFFFFFF);
            g.drawCenteredString(this.font, "§7将 .mp4 / .mkv / .webm 放入服务端 cinema_videos 文件夹后点“刷新”",
                    listX + listW / 2, listY + 74, 0xAAAAAA);
            return;
        }

        int maxScroll = Math.max(0, localFiles.size() - VISIBLE_FILE_ROWS);
        fileScrollOffset = Mth.clamp(fileScrollOffset, 0, maxScroll);

        for (int i = 0; i < VISIBLE_FILE_ROWS; i++) {
            int idx = fileScrollOffset + i;
            if (idx >= localFiles.size()) break;
            String fileName = localFiles.get(idx);
            int ry = listY + 4 + i * rowH;
            boolean hovered = mouseX >= listX + 4 && mouseX <= listX + listW - 10 && mouseY >= ry && mouseY < ry + rowH - 2;
            g.fill(listX + 4, ry, listX + listW - 10, ry + rowH - 2, hovered ? 0xFF2B4C6F : 0xFF1F2633);
            String label = this.font.plainSubstrByWidth("🎞 " + fileName, listW - 70);
            g.drawString(this.font, label, listX + 10, ry + 6, hovered ? 0xFFFFAA : 0xE0E0E0, false);
            g.drawString(this.font, "§a[点击放映]", listX + listW - 64, ry + 6, 0xFFFFFF, false);
        }

        if (localFiles.size() > VISIBLE_FILE_ROWS) {
            String scrollHint = (fileScrollOffset + 1) + "-" + Math.min(localFiles.size(), fileScrollOffset + VISIBLE_FILE_ROWS)
                    + " / " + localFiles.size() + " (滚轮翻页)";
            g.drawString(this.font, "§7" + scrollHint, listX + 4, listY + listH + 4, 0xAAAAAA, false);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                && danmakuInput != null && danmakuInput.visible && danmakuInput.isFocused()) {
            submitPlayerDanmaku();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 1 && speedBtn != null && speedBtn.visible && speedBtn.active && speedBtn.isMouseOver(mouseX, mouseY)) {
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.setSpeed(screenPos, 1.0f));
            return true;
        }
        if (button == 0) {
            if (showingFilePicker) {
                int listX = panelLeft + 14;
                int listY = panelTop + 74;
                int listW = PANEL_W - 28;
                int rowH = 22;
                for (int i = 0; i < VISIBLE_FILE_ROWS; i++) {
                    int idx = fileScrollOffset + i;
                    if (idx >= localFiles.size()) break;
                    int ry = listY + 4 + i * rowH;
                    if (mouseX >= listX + 4 && mouseX <= listX + listW - 10 && mouseY >= ry && mouseY < ry + rowH - 2) {
                        String chosen = "local:" + localFiles.get(idx);
                        this.sourceInput.setValue(chosen);
                        this.showingFilePicker = false;
                        refreshButtonLabels();
                        PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.loadSource(screenPos, chosen));
                        return true;
                    }
                }
            } else if (!showingBiliModal && !state.live() && state.durationMs() > 0L
                    && mouseX >= seekBarX && mouseX <= seekBarX + seekBarW
                    && mouseY >= seekBarY - 2 && mouseY <= seekBarY + SEEK_BAR_H + 2) {
                float ratio = Mth.clamp((float) (mouseX - seekBarX) / (float) seekBarW, 0.0f, 1.0f);
                long targetMs = Math.round(state.durationMs() * ratio);
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, targetMs));
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (showingFilePicker && localFiles.size() > VISIBLE_FILE_ROWS) {
            int maxScroll = Math.max(0, localFiles.size() - VISIBLE_FILE_ROWS);
            int delta = scrollY > 0 ? -1 : (scrollY < 0 ? 1 : 0);
            fileScrollOffset = Mth.clamp(fileScrollOffset + delta, 0, maxScroll);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        guiGraphics.fill(0, 0, this.width, this.height, 0x70000000);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
