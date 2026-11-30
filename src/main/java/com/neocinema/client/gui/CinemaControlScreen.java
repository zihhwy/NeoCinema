package com.neocinema.client.gui;

import com.neocinema.client.danmaku.ScreenDanmakuManager;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.client.video.ClientBiliAuthManager;
import com.neocinema.command.CinemaCommand;
import com.neocinema.network.ModNetwork;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
import com.neocinema.sync.SpeakerBinding;
import com.neocinema.sync.SpeakerChannel;
import com.neocinema.sync.SpeakerType;
import net.minecraft.client.Minecraft;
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
 * Scheme A — Tabbed Clean Cinema & Remote Console GUI ("样式 A：顶部三标签页清爽面板").
 * - Custom modern dark-slate button rendering (consistent across all clients regardless of resource packs!)
 * - Synchronized qualityTier & danmakuMode via CinemaPlaybackState so all players' remotes show identical settings
 * - Displays bound 3D Cinema Surround Speaker count & channel breakdown
 */
public class CinemaControlScreen extends Screen {
    private static final int PANEL_W = 384;
    private static final int PANEL_H = 228;
    private static final float[] SPEED_PRESETS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final String[] QUALITY_TIERS = {"1080P", "4K", "720P"};
    private static final String[] DANMAKU_MODES = {"HALF", "FULL", "OFF"};

    private static final int[] DANMAKU_COLOR_VALUES = {
            0xFFFFFF, 0x55EEFF, 0xFFE055, 0xFF88DD, 0x66FF88, 0xFF6666
    };
    private static final String[] DANMAKU_COLOR_LABELS = {
            "§f●白", "§b●蓝", "§e●黄", "§d●粉", "§a●绿", "§c●红"
    };
    private static int selectedDanmakuColorIdx = 1;

    private enum Tab {
        PLAYBACK,
        SETTINGS,
        BILI_ACCOUNT
    }

    private enum BtnTheme {
        SLATE,
        TAB_ACTIVE,
        TAB_IDLE,
        PRIMARY_BLUE,
        PLAY_GREEN,
        STOP_RED,
        TEAL_BADGE
    }

    private final BlockPos screenPos;
    private CinemaPlaybackState state;
    private List<String> localFiles;

    private Tab currentTab = Tab.PLAYBACK;
    private boolean showingFilePicker = false;
    private int fileScrollOffset = 0;
    private static final int VISIBLE_FILE_ROWS = 5;

    // Top Tab Bar buttons
    private StyledButton tabPlaybackBtn;
    private StyledButton tabSettingsBtn;
    private StyledButton tabBiliBtn;

    // Tab 1: Playback Home widgets
    private final List<Button> tabPlaybackButtons = new ArrayList<>();
    private EditBox sourceInput;
    private StyledButton browseFilesBtn;
    private StyledButton playSourceBtn;
    private StyledButton refreshFilesOverlayBtn;
    private StyledButton stepBackBtn;
    private StyledButton playPauseBtn;
    private StyledButton stepFwdBtn;
    private StyledButton liveResyncBtn;
    private StyledButton stopBtn;
    private StyledButton speedBtn;
    private StyledButton qualityBtn;
    private StyledButton danmakuModeBtn;
    private StyledButton danmakuColorBtn;
    private StyledButton danmakuSizeBtn;
    private EditBox danmakuInput;
    private StyledButton sendDanmakuBtn;

    // Tab 2: Screen & Speaker Audio Settings widgets
    private final List<Button> tabSettingsButtons = new ArrayList<>();
    private StyledButton aspectBtn;
    private StyledButton loopBtn;

    // Tab 3: Bilibili QR Account widgets
    private final List<Button> tabBiliButtons = new ArrayList<>();
    private StyledButton qrRefreshBtn;
    private StyledButton localLogoutBtn;
    private StyledButton serverShareToggleBtn;

    private StyledButton closeBtn;

    private int panelLeft;
    private int panelTop;
    private int seekBarX;
    private int seekBarY;
    private int seekBarW;
    private static final int SEEK_BAR_H = 10;

    public CinemaControlScreen(BlockPos screenPos, CinemaPlaybackState initialState, List<String> initialLocalFiles) {
        super(Component.literal("NeoCinema 放映控制台"));
        this.screenPos = screenPos;
        this.state = initialState;
        this.localFiles = initialLocalFiles == null ? new ArrayList<>() : new ArrayList<>(initialLocalFiles);
    }

    public BlockPos getScreenPos() {
        return screenPos;
    }

    public void onStateUpdated(CinemaPlaybackState newState) {
        this.state = newState;
        refreshWidgetsVisibilityAndLabels();
    }

    public void onLocalFilesUpdated(List<String> files) {
        this.localFiles = files == null ? new ArrayList<>() : new ArrayList<>(files);
        this.fileScrollOffset = 0;
        refreshWidgetsVisibilityAndLabels();
    }

    public void onAuthUpdated() {
        refreshWidgetsVisibilityAndLabels();
    }

    @Override
    protected void init() {
        super.init();
        this.tabPlaybackButtons.clear();
        this.tabSettingsButtons.clear();
        this.tabBiliButtons.clear();

        this.panelLeft = (this.width - PANEL_W) / 2;
        this.panelTop = (this.height - PANEL_H) / 2;

        int x = panelLeft + 14; // Inner content width = 356px

        // ==================== Top Tab Bar ====================
        int tabY = panelTop + 9;
        this.tabPlaybackBtn = this.addRenderableWidget(new StyledButton(x, tabY, 96, 20,
                Component.empty(), BtnTheme.TAB_ACTIVE, b -> switchTab(Tab.PLAYBACK)));
        this.tabSettingsBtn = this.addRenderableWidget(new StyledButton(x + 100, tabY, 102, 20,
                Component.empty(), BtnTheme.TAB_IDLE, b -> switchTab(Tab.SETTINGS)));
        this.tabBiliBtn = this.addRenderableWidget(new StyledButton(x + 206, tabY, 96, 20,
                Component.empty(), BtnTheme.TAB_IDLE, b -> switchTab(Tab.BILI_ACCOUNT)));

        // ==================== TAB 1: PLAYBACK HOME ====================
        int r1Y = panelTop + 40;
        String prevSrc = this.sourceInput != null ? this.sourceInput.getValue() : this.state.rawInput();
        this.sourceInput = new EditBox(this.font, x, r1Y, 218, 20, Component.literal("视频/直播链接或本地文件"));
        this.sourceInput.setMaxLength(2048);
        this.sourceInput.setHint(Component.literal("§8粘贴 B站视频/电影/直播/直链 或 local:文件"));
        this.sourceInput.setValue(prevSrc);
        this.addRenderableWidget(this.sourceInput);

        this.browseFilesBtn = addPlaybackBtn(new StyledButton(x + 222, r1Y, 72, 20,
                Component.empty(), BtnTheme.SLATE, b -> {
            this.showingFilePicker = !this.showingFilePicker;
            refreshWidgetsVisibilityAndLabels();
        }));

        this.playSourceBtn = addPlaybackBtn(new StyledButton(x + 298, r1Y, 58, 20,
                Component.literal("§a放映"), BtnTheme.PLAY_GREEN, b -> {
            String src = this.sourceInput.getValue().trim();
            if (!src.isEmpty()) {
                this.showingFilePicker = false;
                refreshWidgetsVisibilityAndLabels();
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.loadSource(screenPos, src));
            }
        }));

        this.refreshFilesOverlayBtn = this.addRenderableWidget(new StyledButton(x + 292, panelTop + 70, 58, 16,
                Component.literal("刷新目录"), BtnTheme.SLATE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.requestLocalFiles(screenPos))));

        this.seekBarX = x;
        this.seekBarY = panelTop + 82;
        this.seekBarW = 356;

        // Roomy Transport Controls Row (46+4+80+4+46+4+52+4+56+4+56 = 356px)
        int r2Y = panelTop + 102;
        this.stepBackBtn = addPlaybackBtn(new StyledButton(x, r2Y, 46, 22,
                Component.literal("-15s"), BtnTheme.SLATE, b -> {
            long cur = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, Math.max(0L, cur - 15_000L)));
        }));

        this.playPauseBtn = addPlaybackBtn(new StyledButton(x + 50, r2Y, 80, 22,
                Component.empty(), BtnTheme.PRIMARY_BLUE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.togglePlayPause(screenPos))));

        this.stepFwdBtn = addPlaybackBtn(new StyledButton(x + 134, r2Y, 46, 22,
                Component.literal("+15s"), BtnTheme.SLATE, b -> {
            long cur = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, cur + 15_000L));
        }));

        this.liveResyncBtn = addPlaybackBtn(new StyledButton(x + 134, r2Y, 46, 22,
                Component.literal("追实时"), BtnTheme.PRIMARY_BLUE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.resyncLive(screenPos))));

        this.stopBtn = addPlaybackBtn(new StyledButton(x + 184, r2Y, 52, 22,
                Component.literal("§c停止"), BtnTheme.STOP_RED, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.stop(screenPos))));

        this.speedBtn = addPlaybackBtn(new StyledButton(x + 240, r2Y, 56, 22,
                Component.empty(), BtnTheme.SLATE, b -> {
            if (!state.live()) {
                float next = nextSpeedPreset(state.effectiveSpeed());
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.setSpeed(screenPos, next));
            }
        }));

        // Synchronized Quality Switcher (syncs across all players' remotes via CinemaPlaybackState!)
        this.qualityBtn = addPlaybackBtn(new StyledButton(x + 300, r2Y, 56, 22,
                Component.empty(), BtnTheme.SLATE, b -> {
            String nextTier = nextQualityTier(state.qualityTier());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateDisplayPrefs(
                    screenPos, nextTier, state.danmakuMode()));
        }));

        // Danmaku mode, color, personal font size, and chat input
        int r3Y = panelTop + 138;
        this.danmakuModeBtn = addPlaybackBtn(new StyledButton(x, r3Y, 70, 20,
                Component.empty(), BtnTheme.TEAL_BADGE, b -> {
            String nextDm = nextDanmakuMode(state.danmakuMode());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateDisplayPrefs(
                    screenPos, state.qualityTier(), nextDm));
        }));

        this.danmakuColorBtn = addPlaybackBtn(new StyledButton(x + 74, r3Y, 42, 20,
                Component.empty(), BtnTheme.SLATE, b -> {
            selectedDanmakuColorIdx = (selectedDanmakuColorIdx + 1) % DANMAKU_COLOR_VALUES.length;
            refreshWidgetsVisibilityAndLabels();
        }));

        this.danmakuSizeBtn = addPlaybackBtn(new StyledButton(x + 120, r3Y, 68, 20,
                Component.empty(), BtnTheme.SLATE, b -> {
            var size = NeoCinemaConfig.CLIENT.danmakuFontSize;
            size.set(size.get().next());
            NeoCinemaConfig.CLIENT_SPEC.save();
            refreshWidgetsVisibilityAndLabels();
        }));

        String prevDm = this.danmakuInput != null ? this.danmakuInput.getValue() : "";
        this.danmakuInput = new EditBox(this.font, x + 192, r3Y, 104, 20, Component.literal("发送实时弹幕"));
        this.danmakuInput.setMaxLength(64);
        this.danmakuInput.setHint(Component.literal("§8输入实时弹幕回车发射..."));
        this.danmakuInput.setValue(prevDm);
        this.addRenderableWidget(this.danmakuInput);

        this.sendDanmakuBtn = addPlaybackBtn(new StyledButton(x + 300, r3Y, 56, 20,
                Component.literal("§b发弹幕"), BtnTheme.PRIMARY_BLUE, b -> submitPlayerDanmaku()));

        // ==================== TAB 2: SCREEN & SPEAKER AUDIO SETTINGS ====================
        int spY = panelTop + 52;
        addSettingsBtn(new StyledButton(x, spY, 84, 20,
                Component.literal("小屏 5×3"), BtnTheme.SLATE, b -> applySizePreset(5, 3)));
        addSettingsBtn(new StyledButton(x + 90, spY, 84, 20,
                Component.literal("中屏 8×5"), BtnTheme.SLATE, b -> applySizePreset(8, 5)));
        addSettingsBtn(new StyledButton(x + 180, spY, 86, 20,
                Component.literal("影院 12×7"), BtnTheme.SLATE, b -> applySizePreset(12, 7)));
        addSettingsBtn(new StyledButton(x + 272, spY, 84, 20,
                Component.literal("巨幕 16×9"), BtnTheme.SLATE, b -> applySizePreset(16, 9)));

        int geomY = panelTop + 78;
        addSettingsBtn(new StyledButton(x, geomY, 38, 20, Component.literal("宽 -"), BtnTheme.SLATE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, Math.max(1, state.screenWidth() - 1), state.screenHeight(), state.keepAspectRatio()))));
        addSettingsBtn(new StyledButton(x + 84, geomY, 38, 20, Component.literal("宽 +"), BtnTheme.SLATE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth() + 1, state.screenHeight(), state.keepAspectRatio()))));

        addSettingsBtn(new StyledButton(x + 132, geomY, 38, 20, Component.literal("高 -"), BtnTheme.SLATE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), Math.max(1, state.screenHeight() - 1), state.keepAspectRatio()))));
        addSettingsBtn(new StyledButton(x + 216, geomY, 38, 20, Component.literal("高 +"), BtnTheme.SLATE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), state.screenHeight() + 1, state.keepAspectRatio()))));

        this.aspectBtn = addSettingsBtn(new StyledButton(x + 264, geomY, 92, 20, Component.empty(), BtnTheme.SLATE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), state.screenHeight(), !state.keepAspectRatio()))));

        int audioY = panelTop + 124;
        addSettingsBtn(new StyledButton(x, audioY, 44, 20, Component.literal("音量 -"), BtnTheme.SLATE, b -> adjustVolume(-0.1f)));
        addSettingsBtn(new StyledButton(x + 92, audioY, 44, 20, Component.literal("音量 +"), BtnTheme.SLATE, b -> adjustVolume(0.1f)));

        addSettingsBtn(new StyledButton(x + 146, audioY, 44, 20, Component.literal("范围 -"), BtnTheme.SLATE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), Math.max(4, state.audioRange() - 4), state.loop()))));
        addSettingsBtn(new StyledButton(x + 238, audioY, 44, 20, Component.literal("范围 +"), BtnTheme.SLATE, b ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), Math.min(128, state.audioRange() + 4), state.loop()))));

        this.loopBtn = addSettingsBtn(new StyledButton(x + 290, audioY, 66, 20, Component.empty(), BtnTheme.SLATE, b -> {
            if (!state.live()) {
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), state.audioRange(), !state.loop()));
            }
        }));

        // ==================== TAB 3: BILIBILI QR ACCOUNT ====================
        int rx = x + 138;
        int my = panelTop + 118;
        this.qrRefreshBtn = addBiliBtn(new StyledButton(rx, my, 132, 20,
                Component.literal("获取/刷新二维码"), BtnTheme.PRIMARY_BLUE, b -> {
            ClientBiliAuthManager.startNewQrLogin();
            refreshWidgetsVisibilityAndLabels();
        }));

        this.localLogoutBtn = addBiliBtn(new StyledButton(rx + 138, my, 80, 20,
                Component.literal("退出本机"), BtnTheme.STOP_RED, b -> {
            ClientBiliAuthManager.logoutLocal();
            refreshWidgetsVisibilityAndLabels();
        }));

        this.serverShareToggleBtn = addBiliBtn(new StyledButton(rx, my + 26, 218, 20,
                Component.empty(), BtnTheme.SLATE, b -> {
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
        }));

        // Bottom-right Close Button
        this.closeBtn = this.addRenderableWidget(new StyledButton(x + 308, panelTop + 198, 48, 20,
                Component.literal("关闭"), BtnTheme.SLATE, b -> onClose()));

        refreshWidgetsVisibilityAndLabels();
    }

    private void switchTab(Tab target) {
        this.currentTab = target;
        this.showingFilePicker = false;
        if (target == Tab.BILI_ACCOUNT) {
            var qs = ClientBiliAuthManager.getQrState();
            if (!ClientBiliAuthManager.hasLocalLogin()
                    && qs != ClientBiliAuthManager.QrState.WAITING_SCAN
                    && qs != ClientBiliAuthManager.QrState.SCANNED_WAIT_CONFIRM
                    && qs != ClientBiliAuthManager.QrState.LOADING_QR) {
                ClientBiliAuthManager.startNewQrLogin();
            }
        }
        refreshWidgetsVisibilityAndLabels();
    }

    private void applySizePreset(int w, int h) {
        PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                screenPos, w, h, state.keepAspectRatio()));
    }

    private void adjustVolume(float delta) {
        float nextVol = Mth.clamp(Math.round((state.volume() + delta) * 20f) / 20f, 0.0f, 2.0f);
        PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                screenPos, nextVol, state.audioRange(), state.loop()));
    }

    private void submitPlayerDanmaku() {
        if (this.danmakuInput == null) return;
        String msg = this.danmakuInput.getValue().trim();
        if (msg.isEmpty()) return;
        int rgb = DANMAKU_COLOR_VALUES[selectedDanmakuColorIdx % DANMAKU_COLOR_VALUES.length];
        PacketDistributor.sendToServer(new ModNetwork.SendDanmakuPayload(screenPos, msg, rgb));
        this.danmakuInput.setValue("");
    }

    private StyledButton addPlaybackBtn(StyledButton b) {
        this.tabPlaybackButtons.add(b);
        return this.addRenderableWidget(b);
    }

    private StyledButton addSettingsBtn(StyledButton b) {
        this.tabSettingsButtons.add(b);
        return this.addRenderableWidget(b);
    }

    private StyledButton addBiliBtn(StyledButton b) {
        this.tabBiliButtons.add(b);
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

    private void refreshWidgetsVisibilityAndLabels() {
        boolean isPlayback = (currentTab == Tab.PLAYBACK);
        boolean isSettings = (currentTab == Tab.SETTINGS);
        boolean isBili = (currentTab == Tab.BILI_ACCOUNT);

        if (tabPlaybackBtn != null) {
            tabPlaybackBtn.setTheme(isPlayback ? BtnTheme.TAB_ACTIVE : BtnTheme.TAB_IDLE);
            tabPlaybackBtn.setMessage(Component.literal(isPlayback ? "§f▶ 放映主页" : "§7▶ 放映主页"));
        }
        if (tabSettingsBtn != null) {
            tabSettingsBtn.setTheme(isSettings ? BtnTheme.TAB_ACTIVE : BtnTheme.TAB_IDLE);
            int spCount = state.speakers().size();
            String spTag = spCount > 0 ? ("(" + spCount + ")") : "";
            tabSettingsBtn.setMessage(Component.literal((isSettings ? "§f⚙ 幕布与音响" : "§7⚙ 幕布与音响") + spTag));
        }
        if (tabBiliBtn != null) {
            tabBiliBtn.setTheme(isBili ? BtnTheme.TAB_ACTIVE : BtnTheme.TAB_IDLE);
            String biliTag = ClientBiliAuthManager.hasLocalLogin()
                    ? "B站已登"
                    : (ClientBiliAuthManager.isServerSharedActive() ? "全服高清" : "B站账号");
            String prefix = isBili ? "§f" : (ClientBiliAuthManager.hasLocalLogin() ? "§a● " : "§7");
            tabBiliBtn.setMessage(Component.literal(prefix + biliTag));
        }

        // Tab 1 widgets
        if (sourceInput != null) sourceInput.visible = isPlayback;
        if (browseFilesBtn != null) {
            browseFilesBtn.visible = isPlayback;
            browseFilesBtn.setMessage(Component.literal(showingFilePicker ? "▲ 收起片库" : ("本地片库(" + localFiles.size() + ")")));
        }
        if (playSourceBtn != null) playSourceBtn.visible = isPlayback;
        if (refreshFilesOverlayBtn != null) refreshFilesOverlayBtn.visible = isPlayback && showingFilePicker;

        boolean playbackMainBody = isPlayback && !showingFilePicker;
        for (Button b : tabPlaybackButtons) {
            if (b != browseFilesBtn && b != playSourceBtn) {
                b.visible = playbackMainBody;
            }
        }
        if (danmakuInput != null) danmakuInput.visible = playbackMainBody;

        if (playPauseBtn != null) {
            playPauseBtn.setMessage(Component.literal(state.playing() ? "⏸ 暂停" : "▶ 播放"));
        }
        if (stepBackBtn != null) {
            stepBackBtn.active = !state.live();
        }
        if (stepFwdBtn != null) {
            stepFwdBtn.visible = playbackMainBody && !state.live();
        }
        if (liveResyncBtn != null) {
            liveResyncBtn.visible = playbackMainBody && state.live();
        }
        if (speedBtn != null) {
            speedBtn.active = !state.live();
            if (state.live()) {
                speedBtn.setMessage(Component.literal("§7LIVE"));
            } else {
                float sp = state.effectiveSpeed();
                String col = Math.abs(sp - 1.0f) < 0.02f ? "§f" : "§b";
                speedBtn.setMessage(Component.literal(col + formatSpeed(sp)));
            }
        }
        if (qualityBtn != null) {
            String q = state.qualityTier();
            String label = "4K".equalsIgnoreCase(q) ? "§d原画4K" : ("720P".equalsIgnoreCase(q) ? "§7720P" : "§b1080P");
            qualityBtn.setMessage(Component.literal(label));
        }
        if (danmakuModeBtn != null) {
            String dm = state.danmakuMode();
            String dmLabel = "OFF".equalsIgnoreCase(dm) ? "§7关" : ("FULL".equalsIgnoreCase(dm) ? "§e满屏" : "§a半屏");
            danmakuModeBtn.setMessage(Component.literal("弹幕:" + dmLabel));
        }
        if (danmakuColorBtn != null) {
            danmakuColorBtn.setMessage(Component.literal(DANMAKU_COLOR_LABELS[selectedDanmakuColorIdx % DANMAKU_COLOR_VALUES.length]));
        }

        if (danmakuSizeBtn != null) {
            Component size = Component.translatable(NeoCinemaConfig.CLIENT.danmakuFontSize.get().translationKey());
            danmakuSizeBtn.setMessage(Component.translatable("gui.neocinema.danmaku.font_size", size));
        }

        // Tab 2 widgets
        for (Button b : tabSettingsButtons) {
            b.visible = isSettings;
        }
        if (aspectBtn != null) {
            aspectBtn.setMessage(Component.literal(state.keepAspectRatio() ? "比例: 保持原比" : "比例: 铺满幕布"));
        }
        if (loopBtn != null) {
            loopBtn.active = !state.live();
            loopBtn.setMessage(Component.literal(state.live() ? "§7直播中" : ("循环:" + (state.loop() ? "§a开" : "§7关"))));
        }

        // Tab 3 widgets
        for (Button b : tabBiliButtons) {
            b.visible = isBili;
        }
        if (localLogoutBtn != null) {
            localLogoutBtn.active = ClientBiliAuthManager.hasLocalLogin();
        }
        if (serverShareToggleBtn != null) {
            if (ClientBiliAuthManager.isServerSharedActive()) {
                serverShareToggleBtn.active = true;
                serverShareToggleBtn.setTheme(BtnTheme.TEAL_BADGE);
                serverShareToggleBtn.setMessage(Component.literal("全服共享高清: §a开启中 §7(点击关闭)"));
            } else if (ClientBiliAuthManager.hasLocalLogin()) {
                serverShareToggleBtn.active = true;
                serverShareToggleBtn.setTheme(BtnTheme.PRIMARY_BLUE);
                serverShareToggleBtn.setMessage(Component.literal("全服共享高清: §7关闭 §e(点此共享本号)"));
            } else {
                serverShareToggleBtn.active = false;
                serverShareToggleBtn.setTheme(BtnTheme.SLATE);
                serverShareToggleBtn.setMessage(Component.literal("全服共享高清: §8请先在左侧扫码登录"));
            }
        }

        if (closeBtn != null) {
            closeBtn.visible = !(isPlayback && showingFilePicker);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (currentTab == Tab.BILI_ACCOUNT) {
            ClientBiliAuthManager.pollQrIfNeeded();
            refreshWidgetsVisibilityAndLabels();
        }

        this.renderBackground(g, mouseX, mouseY, partialTick);

        // Sleek dark-slate outer panel card matching Scheme A mockup
        g.fill(panelLeft - 1, panelTop - 1, panelLeft + PANEL_W + 1, panelTop + PANEL_H + 1, 0xFF3E5470);
        g.fill(panelLeft, panelTop, panelLeft + PANEL_W, panelTop + PANEL_H, 0xF4141922);

        // Top tab bar divider line
        int x = panelLeft + 14;
        g.fill(x, panelTop + 32, panelLeft + PANEL_W - 14, panelTop + 33, 0xFF303E52);

        // Top-right compact RTT clock indicator
        long rtt = ClientClockSync.getBestRttMs();
        String syncBadge = rtt >= 0 ? ("§a● " + rtt + "ms") : "§e● 同步中";
        g.drawString(this.font, syncBadge, panelLeft + PANEL_W - 14 - this.font.width(syncBadge), panelTop + 15, 0xFFFFFF, false);

        super.render(g, mouseX, mouseY, partialTick);

        if (currentTab == Tab.PLAYBACK) {
            if (showingFilePicker) {
                renderFilePickerOverlay(g, mouseX, mouseY);
            } else {
                renderPlaybackTabContent(g, mouseX, mouseY);
            }
        } else if (currentTab == Tab.SETTINGS) {
            renderSettingsTabContent(g);
        } else if (currentTab == Tab.BILI_ACCOUNT) {
            renderBiliAccountTabContent(g);
        }
    }

    private void renderPlaybackTabContent(GuiGraphics g, int mouseX, int mouseY) {
        int x = panelLeft + 14;

        String statusLine;
        int statusColor;
        if (state.resolving()) {
            statusLine = "正在解析: " + state.rawInput();
            statusColor = 0xFFDD55;
        } else if (!state.errorMessage().isBlank()) {
            statusLine = "播放失败: " + state.errorMessage();
            statusColor = 0xFF6666;
        } else if (!state.title().isBlank()) {
            statusLine = (state.live() ? "直播中: " : (state.playing() ? "正在放映: " : "已暂停: ")) + state.title();
            statusColor = state.live() ? 0xFF7777 : (state.playing() ? 0x82F0A5 : 0xFFCC66);
        } else {
            statusLine = "当前空闲 — 粘贴视频或直播链接全服同步放映";
            statusColor = 0x8899AA;
        }

        if (state.live()) {
            String clipped = this.font.plainSubstrByWidth(statusLine, 356);
            g.drawString(this.font, clipped, x, panelTop + 69, statusColor, false);

            g.fill(seekBarX, seekBarY, seekBarX + seekBarW, seekBarY + SEEK_BAR_H, state.playing() ? 0xFF7A1C24 : 0xFF3A2E28);
            String liveText = state.playing() ? "LIVE 实时直播流与弹幕同步中" : "LIVE 直播已暂停（点“追实时”恢复最新画面）";
            g.drawCenteredString(this.font, liveText, seekBarX + seekBarW / 2, seekBarY + 1, 0xFFFFFF);
        } else {
            long curMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            long durMs = state.durationMs();
            float progress = (durMs > 0L) ? Mth.clamp((float) curMs / (float) durMs, 0.0f, 1.0f) : 0.0f;

            String rightTime = CinemaCommand.formatTime(curMs) + " / " + (durMs > 0L ? CinemaCommand.formatTime(durMs) : "--:--");
            boolean hoverSeek = mouseX >= seekBarX && mouseX <= seekBarX + seekBarW
                    && mouseY >= seekBarY - 2 && mouseY <= seekBarY + SEEK_BAR_H + 2;
            if (hoverSeek && durMs > 0L) {
                float hoverRatio = Mth.clamp((float) (mouseX - seekBarX) / (float) seekBarW, 0.0f, 1.0f);
                long hoverMs = Math.round(durMs * hoverRatio);
                rightTime = "§b跳转至 " + CinemaCommand.formatTime(hoverMs);
            }

            int rightW = this.font.width(rightTime);
            String clipped = this.font.plainSubstrByWidth(statusLine, Math.max(80, 348 - rightW));
            g.drawString(this.font, clipped, x, panelTop + 69, statusColor, false);
            g.drawString(this.font, rightTime, x + 356 - rightW, panelTop + 69, 0xAAB8CA, false);

            g.fill(seekBarX, seekBarY, seekBarX + seekBarW, seekBarY + SEEK_BAR_H, 0xFF262E3B);
            int filledW = Math.round(seekBarW * progress);
            if (filledW > 0) {
                g.fill(seekBarX, seekBarY, seekBarX + filledW, seekBarY + SEEK_BAR_H, 0xFF38ACFF);
            }
            if (hoverSeek && durMs > 0L) {
                g.fill(mouseX - 1, seekBarY - 1, mouseX + 1, seekBarY + SEEK_BAR_H + 1, 0xFFFFFFFF);
            }
        }

        // Subtle separator above Danmaku row
        g.fill(x, panelTop + 131, panelLeft + PANEL_W - 14, panelTop + 132, 0xFF263040);

        int loadedDm = ScreenDanmakuManager.INSTANCE.getLoadedVodCount(screenPos);
        int spCount = state.speakers().size();
        int volPct = Math.round(state.volume() * 100);
        String audioMode = spCount > 0 ? ("§a立体音响×" + spCount) : "幕布直出";
        String infoLine = (loadedDm > 0 ? ("B站弹幕 §b" + loadedDm + "§7 条  |  ") : "")
                + "声场: " + audioMode + "§7  |  音量: §f" + volPct + "% §8(滚轮微调)";
        g.drawString(this.font, this.font.plainSubstrByWidth(infoLine, 356), x, panelTop + 168, 0x99AABB, false);
        g.drawString(this.font, "§8聊天栏输入 /cinema dm <内容> 可快捷发弹幕", x, panelTop + 204, 0x778899, false);
    }

    private void renderSettingsTabContent(GuiGraphics g) {
        int x = panelLeft + 14;
        g.drawString(this.font, "§b幕布尺寸与画面比例", x, panelTop + 39, 0xFFFFFF, false);

        int geomTextY = panelTop + 84;
        g.drawCenteredString(this.font, state.screenWidth() + " 格", x + 61, geomTextY, 0xFFFFFF);
        g.drawCenteredString(this.font, state.screenHeight() + " 格", x + 193, geomTextY, 0xFFFFFF);

        g.fill(x, panelTop + 105, panelLeft + PANEL_W - 14, panelTop + 106, 0xFF263040);
        g.drawString(this.font, "§b影院音响阵列与空间隔音", x, panelTop + 111, 0xFFFFFF, false);

        int audioTextY = panelTop + 130;
        g.drawCenteredString(this.font, Math.round(state.volume() * 100) + "%", x + 68, audioTextY, 0xFFFFFF);
        g.drawCenteredString(this.font, state.audioRange() + " 格", x + 214, audioTextY, 0xFFFFFF);

        // Show live AV Amplifier & speaker array topology!
        List<SpeakerBinding> spList = state.speakers();
        String spSummary;
        if (spList.isEmpty()) {
            spSummary = "§7未接专业音响，默认幕布发声（可放置【AV功放主机】+【主音箱/重低音炮/环绕箱】组建影院声场）";
        } else {
            int mains = 0, subs = 0, centers = 0, surr = 0;
            for (SpeakerBinding sb : spList) {
                if (sb.type() == SpeakerType.SUBWOOFER || sb.channel() == SpeakerChannel.SUBWOOFER) subs++;
                else if (sb.type() == SpeakerType.MAIN_TOWER) mains++;
                else if (sb.channel() == SpeakerChannel.CENTER) centers++;
                else surr++;
            }
            String ampBadge = state.amplifier().active()
                    ? ("§b[功放:" + state.amplifier().dspPreset().label() + "] ")
                    : "§7[直连] ";
            spSummary = ampBadge + "§a音响×" + spList.size() + " §7— §b主箱×" + mains
                    + " §a中置×" + centers + " §d环绕×" + surr + " §c低音炮×" + subs;
        }
        g.drawString(this.font, this.font.plainSubstrByWidth(spSummary, 356), x, panelTop + 156, 0xFFFFFF, false);
        g.drawString(this.font, "§8提示: 右键【AV功放主机】可调重低音与厅堂混响；墙内夹 1 层羊毛可在室外完全静音", x, panelTop + 172, 0x7E90A4, false);
    }

    private void renderBiliAccountTabContent(GuiGraphics g) {
        int boxX = panelLeft + 14;
        int boxY = panelTop + 42;

        int qrCardSize = 124;
        int qrCardX = boxX;
        int qrCardY = boxY + 4;
        g.fill(qrCardX - 1, qrCardY - 1, qrCardX + qrCardSize + 1, qrCardY + qrCardSize + 1, 0xFF3A526E);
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
            g.fill(qrCardX + 2, qrCardY + 2, qrCardX + qrCardSize - 2, qrCardY + qrCardSize - 2, 0xFF1A2230);
            if (ClientBiliAuthManager.hasLocalLogin()) {
                g.drawCenteredString(this.font, "§a§l✔ 本机已登录", qrCardX + qrCardSize / 2, qrCardY + 46, 0xFFFFFF);
                g.drawCenteredString(this.font, "§7已解锁 B站高清流", qrCardX + qrCardSize / 2, qrCardY + 64, 0xCCCCCC);
            } else {
                g.drawCenteredString(this.font, "§e正在准备二维码", qrCardX + qrCardSize / 2, qrCardY + 54, 0xFFFFFF);
            }
        }

        int rx = boxX + 138;
        int maxTextW = 218;
        g.drawString(this.font, "§bB站扫码解锁 1080P60 / 4K / 大会员正片", rx, boxY + 6, 0xFFFFFF, false);

        String qrMsg = this.font.plainSubstrByWidth(ClientBiliAuthManager.getQrStatusMessage(), maxTextW);
        g.drawString(this.font, qrMsg, rx, boxY + 22, 0xFFDD77, false);

        String localInfo = ClientBiliAuthManager.hasLocalLogin()
                ? ("§a● 本机: §f" + ClientBiliAuthManager.getLocalAccountName() + " §7[" + ClientBiliAuthManager.getLocalVipLabel() + "]")
                : "§7○ 本机: 未登录 (若服主已开全服高清则无需单扫)";
        g.drawString(this.font, this.font.plainSubstrByWidth(localInfo, maxTextW), rx, boxY + 40, 0xFFFFFF, false);

        String sharedInfo = ClientBiliAuthManager.isServerSharedActive()
                ? ("§b● 全服共享: §a生效中 §7(" + ClientBiliAuthManager.getServerSharedAccountName() + ")")
                : "§7○ 全服共享: 未开启 (OP扫码后可一键开启)";
        g.drawString(this.font, this.font.plainSubstrByWidth(sharedInfo, maxTextW), rx, boxY + 56, 0xFFFFFF, false);
    }

    private void renderFilePickerOverlay(GuiGraphics g, int mouseX, int mouseY) {
        int listX = panelLeft + 14;
        int listY = panelTop + 66;
        int listW = 356;
        int rowH = 22;
        int listH = 24 + VISIBLE_FILE_ROWS * rowH + 8;

        g.fill(listX - 1, listY - 1, listX + listW + 1, listY + listH + 1, 0xFF426282);
        g.fill(listX, listY, listX + listW, listY + listH, 0xFA161C26);

        g.drawString(this.font, "§b服务端 cinema_videos 视频片库 (" + localFiles.size() + ")", listX + 8, listY + 7, 0xFFFFFF, false);

        if (localFiles.isEmpty()) {
            g.drawCenteredString(this.font, "§e服务端 cinema_videos 目录暂无视频文件", listX + listW / 2, listY + 58, 0xFFFFFF);
            g.drawCenteredString(this.font, "§7将 .mp4 / .mkv / .webm 放入服务端目录后点击右上“刷新目录”",
                    listX + listW / 2, listY + 76, 0xAAAAAA);
            return;
        }

        int maxScroll = Math.max(0, localFiles.size() - VISIBLE_FILE_ROWS);
        fileScrollOffset = Mth.clamp(fileScrollOffset, 0, maxScroll);

        int rowsTop = listY + 24;
        for (int i = 0; i < VISIBLE_FILE_ROWS; i++) {
            int idx = fileScrollOffset + i;
            if (idx >= localFiles.size()) break;
            String fileName = localFiles.get(idx);
            int ry = rowsTop + i * rowH;
            boolean hovered = mouseX >= listX + 6 && mouseX <= listX + listW - 6 && mouseY >= ry && mouseY < ry + rowH - 2;
            g.fill(listX + 6, ry, listX + listW - 6, ry + rowH - 2, hovered ? 0xFF2B4C6F : 0xFF1F2735);
            String label = this.font.plainSubstrByWidth(fileName, listW - 76);
            g.drawString(this.font, label, listX + 12, ry + 6, hovered ? 0xFFFFAA : 0xE6ECF2, false);
            g.drawString(this.font, "§a[点击放映]", listX + listW - 60, ry + 6, 0xFFFFFF, false);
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
        if (button == 0 && currentTab == Tab.PLAYBACK) {
            if (showingFilePicker) {
                int listX = panelLeft + 14;
                int rowsTop = panelTop + 66 + 24;
                int listW = 356;
                int rowH = 22;
                for (int i = 0; i < VISIBLE_FILE_ROWS; i++) {
                    int idx = fileScrollOffset + i;
                    if (idx >= localFiles.size()) break;
                    int ry = rowsTop + i * rowH;
                    if (mouseX >= listX + 6 && mouseX <= listX + listW - 6 && mouseY >= ry && mouseY < ry + rowH - 2) {
                        String chosen = "local:" + localFiles.get(idx);
                        this.sourceInput.setValue(chosen);
                        this.showingFilePicker = false;
                        refreshWidgetsVisibilityAndLabels();
                        PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.loadSource(screenPos, chosen));
                        return true;
                    }
                }
            } else if (!state.live() && state.durationMs() > 0L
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
        if (currentTab == Tab.PLAYBACK && showingFilePicker && localFiles.size() > VISIBLE_FILE_ROWS) {
            int maxScroll = Math.max(0, localFiles.size() - VISIBLE_FILE_ROWS);
            int delta = scrollY > 0 ? -1 : (scrollY < 0 ? 1 : 0);
            fileScrollOffset = Mth.clamp(fileScrollOffset + delta, 0, maxScroll);
            return true;
        }
        if (currentTab == Tab.PLAYBACK && !showingFilePicker && scrollY != 0) {
            adjustVolume(scrollY > 0 ? 0.05f : -0.05f);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        guiGraphics.fill(0, 0, this.width, this.height, 0x66000000);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /**
     * Resource-pack-independent Scheme A flat-modern dark-slate button widget.
     * Guarantees every player on the server sees the exact same clean Scheme A layout & colors!
     */
    private static final class StyledButton extends Button {
        private BtnTheme theme;

        StyledButton(int x, int y, int width, int height, Component message, BtnTheme theme, OnPress onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.theme = theme;
        }

        void setTheme(BtnTheme theme) {
            this.theme = theme;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x0 = getX();
            int y0 = getY();
            int x1 = x0 + getWidth();
            int y1 = y0 + getHeight();
            boolean hov = isHoveredOrFocused() && this.active;

            int bg;
            int border;
            if (!this.active) {
                bg = 0xFF1A202A;
                border = 0xFF2B3442;
            } else {
                switch (this.theme) {
                    case TAB_ACTIVE -> {
                        bg = hov ? 0xFF336298 : 0xFF2C5482;
                        border = 0xFF569CE0;
                    }
                    case TAB_IDLE -> {
                        bg = hov ? 0xFF252F40 : 0xFF1B222F;
                        border = hov ? 0xFF425672 : 0xFF2C384B;
                    }
                    case PRIMARY_BLUE -> {
                        bg = hov ? 0xFF356BA6 : 0xFF2B5687;
                        border = hov ? 0xFF68B4FF : 0xFF4A7EB5;
                    }
                    case PLAY_GREEN -> {
                        bg = hov ? 0xFF2B7A52 : 0xFF226242;
                        border = hov ? 0xFF5CE098 : 0xFF3C9668;
                    }
                    case STOP_RED -> {
                        bg = hov ? 0xFF64323A : 0xFF4A252C;
                        border = hov ? 0xFFCC6874 : 0xFF7A424B;
                    }
                    case TEAL_BADGE -> {
                        bg = hov ? 0xFF28524A : 0xFF20403A;
                        border = hov ? 0xFF56C8AE : 0xFF3B786C;
                    }
                    default -> {
                        bg = hov ? 0xFF303B4E : 0xFF232B39;
                        border = hov ? 0xFF587296 : 0xFF42546E;
                    }
                }
            }

            g.fill(x0, y0, x1, y1, border);
            g.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, bg);
            if (this.theme == BtnTheme.TAB_ACTIVE) {
                g.fill(x0, y1 - 2, x1, y1, 0xFF42B4FF);
            }

            int textColor = this.active ? 0xFFFFFF : 0x778290;
            var font = Minecraft.getInstance().font;
            g.drawCenteredString(font, getMessage(), x0 + getWidth() / 2, y0 + (getHeight() - 8) / 2, textColor);
        }
    }
}
