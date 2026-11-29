package com.neocinema.client.gui;

import com.neocinema.command.CinemaCommand;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Interactive Cinema Projection Console GUI.
 * Supports VOD & Live Broadcasts (Bilibili Live, YouTube Live, HLS), synchronized playback speed (0.5x ~ 2.0x),
 * server local video browsing, seeking, 3D screen geometry, and spatial audio controls.
 */
public class CinemaControlScreen extends Screen {
    private static final int PANEL_W = 360;
    private static final int PANEL_H = 236;
    private static final float[] SPEED_PRESETS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};

    private final BlockPos screenPos;
    private CinemaPlaybackState state;
    private List<String> localFiles;

    private EditBox sourceInput;
    private Button playPauseBtn;
    private Button stepBackBtn;
    private Button stepFwdBtn;
    private Button liveResyncBtn;
    private Button speedBtn;
    private Button loopBtn;
    private Button aspectBtn;
    private Button browseFilesBtn;

    private boolean showingFilePicker = false;
    private int fileScrollOffset = 0;
    private static final int VISIBLE_FILE_ROWS = 6;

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

    @Override
    protected void init() {
        super.init();
        this.panelLeft = (this.width - PANEL_W) / 2;
        this.panelTop = (this.height - PANEL_H) / 2;

        int x = panelLeft + 14;
        int y = panelTop + 28;

        // 1. URL / Live Room / Local File Input Box + Load Button
        String prevText = this.sourceInput != null ? this.sourceInput.getValue() : this.state.rawInput();
        this.sourceInput = new EditBox(this.font, x, y, 250, 20, Component.literal("视频/直播链接或本地文件"));
        this.sourceInput.setMaxLength(2048);
        this.sourceInput.setHint(Component.literal("§8支持 B站/油管视频与直播间 / 直链 / local:文件名"));
        this.sourceInput.setValue(prevText);
        this.addRenderableWidget(this.sourceInput);

        this.addRenderableWidget(Button.builder(Component.literal("§a放映"), btn -> {
            String src = this.sourceInput.getValue().trim();
            if (!src.isEmpty()) {
                showingFilePicker = false;
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.loadSource(screenPos, src));
            }
        }).bounds(x + 256, y, 76, 20).build());

        // 2. Local File Browser Toggle + Refresh
        y += 25;
        this.browseFilesBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn -> {
            this.showingFilePicker = !this.showingFilePicker;
            refreshButtonLabels();
        }).bounds(x, y, 250, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("刷新目录"), btn -> {
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.requestLocalFiles(screenPos));
        }).bounds(x + 256, y, 76, 18).build());

        this.seekBarX = x;
        this.seekBarY = panelTop + 95;
        this.seekBarW = PANEL_W - 28;

        // 3. Transport + Speed + Loop Controls Row (total width = 332px)
        int transportY = panelTop + 114;
        this.playPauseBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.togglePlayPause(screenPos))
        ).bounds(x, transportY, 58, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("⏹停止"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.stop(screenPos))
        ).bounds(x + 61, transportY, 44, 20).build());

        this.stepBackBtn = this.addRenderableWidget(Button.builder(Component.literal("-15s"), btn -> {
            long cur = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, Math.max(0L, cur - 15_000L)));
        }).bounds(x + 108, transportY, 36, 20).build());

        this.stepFwdBtn = this.addRenderableWidget(Button.builder(Component.literal("+15s"), btn -> {
            long cur = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, cur + 15_000L));
        }).bounds(x + 147, transportY, 36, 20).build());

        // Shown in place of -15s / +15s when watching a live broadcast!
        this.liveResyncBtn = this.addRenderableWidget(Button.builder(Component.literal("🔄 追上实时"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.resyncLive(screenPos))
        ).bounds(x + 108, transportY, 75, 20).build());

        this.speedBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn -> {
            if (!state.live()) {
                float next = nextSpeedPreset(state.effectiveSpeed());
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.setSpeed(screenPos, next));
            }
        }).bounds(x + 186, transportY, 72, 20).build());

        this.loopBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn -> {
            if (!state.live()) {
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), state.audioRange(), !state.loop()));
            }
        }).bounds(x + 261, transportY, 71, 20).build());

        // 4. Screen Size & Aspect Controls Row
        int geomY = panelTop + 150;
        this.addRenderableWidget(Button.builder(Component.literal("宽 -"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, Math.max(1, state.screenWidth() - 1), state.screenHeight(), state.keepAspectRatio()))
        ).bounds(x, geomY, 36, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("宽 +"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth() + 1, state.screenHeight(), state.keepAspectRatio()))
        ).bounds(x + 76, geomY, 36, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("高 -"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), Math.max(1, state.screenHeight() - 1), state.keepAspectRatio()))
        ).bounds(x + 120, geomY, 36, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("高 +"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), state.screenHeight() + 1, state.keepAspectRatio()))
        ).bounds(x + 196, geomY, 36, 20).build());

        this.aspectBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateScreen(
                        screenPos, state.screenWidth(), state.screenHeight(), !state.keepAspectRatio()))
        ).bounds(x + 240, geomY, 92, 20).build());

        // 5. Audio Volume & Range Controls Row
        int audioY = panelTop + 184;
        this.addRenderableWidget(Button.builder(Component.literal("音量 -"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, Mth.clamp(Math.round((state.volume() - 0.1f) * 10f) / 10f, 0.0f, 2.0f), state.audioRange(), state.loop()))
        ).bounds(x, audioY, 44, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("音量 +"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, Mth.clamp(Math.round((state.volume() + 0.1f) * 10f) / 10f, 0.0f, 2.0f), state.audioRange(), state.loop()))
        ).bounds(x + 96, audioY, 44, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("范围 -"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), Math.max(4, state.audioRange() - 4), state.loop()))
        ).bounds(x + 154, audioY, 44, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("范围 +"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), Math.min(128, state.audioRange() + 4), state.loop()))
        ).bounds(x + 252, audioY, 44, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("关闭"), btn -> onClose())
                .bounds(x + 300, audioY, 32, 20).build());

        refreshButtonLabels();
    }

    private static float nextSpeedPreset(float current) {
        // Default progression starting from 1.0x: 1.0 -> 1.25 -> 1.5 -> 2.0 -> 0.5 -> 0.75 -> 1.0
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
        boolean controlsVisible = !showingFilePicker;
        for (var child : children()) {
            if (child instanceof Button b && b != browseFilesBtn) {
                if (b.getY() >= panelTop + 80) {
                    b.visible = controlsVisible;
                }
            }
        }

        if (playPauseBtn != null) {
            playPauseBtn.visible = controlsVisible;
            playPauseBtn.setMessage(Component.literal(state.playing() ? "⏸暂停" : "▶播放"));
        }
        if (stepBackBtn != null) {
            stepBackBtn.visible = controlsVisible && !state.live();
        }
        if (stepFwdBtn != null) {
            stepFwdBtn.visible = controlsVisible && !state.live();
        }
        if (liveResyncBtn != null) {
            liveResyncBtn.visible = controlsVisible && state.live();
        }
        if (speedBtn != null) {
            speedBtn.visible = controlsVisible;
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
            loopBtn.visible = controlsVisible;
            loopBtn.active = !state.live();
            loopBtn.setMessage(Component.literal(state.live() ? "§c🔴 直播" : ("循环:" + (state.loop() ? "§a开" : "§7关"))));
        }
        if (aspectBtn != null) {
            aspectBtn.visible = controlsVisible;
            aspectBtn.setMessage(Component.literal(state.keepAspectRatio() ? "比例: 保持原比" : "比例: 铺满幕布"));
        }
        if (browseFilesBtn != null) {
            String arrow = showingFilePicker ? "▲ 收起服务端本地视频列表" : "▼ 浏览服务端本地视频 (" + localFiles.size() + " 个文件)";
            browseFilesBtn.setMessage(Component.literal(arrow));
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g, mouseX, mouseY, partialTick);

        g.fill(panelLeft - 2, panelTop - 2, panelLeft + PANEL_W + 2, panelTop + PANEL_H + 2, 0xFF334455);
        g.fill(panelLeft, panelTop, panelLeft + PANEL_W, panelTop + PANEL_H, 0xF012151C);

        g.drawString(this.font, "§b§l🎬 NeoCinema 多人同步放映台", panelLeft + 14, panelTop + 10, 0xFFFFFF, false);
        long rtt = ClientClockSync.getBestRttMs();
        String syncBadge = rtt >= 0 ? ("§a● 时钟已同步 (" + rtt + "ms)") : "§e● 正在校准时钟";
        g.drawString(this.font, syncBadge, panelLeft + PANEL_W - 14 - this.font.width(syncBadge), panelTop + 10, 0xFFFFFF, false);

        super.render(g, mouseX, mouseY, partialTick);

        if (showingFilePicker) {
            renderFilePickerOverlay(g, mouseX, mouseY);
        } else {
            renderPlaybackDetails(g, mouseX, mouseY);
        }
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
            statusLine = "当前空闲 — 支持 B站/油管点播与直播间、直链及本地文件";
            statusColor = 0x8899AA;
        }
        String clippedStatus = this.font.plainSubstrByWidth(statusLine, PANEL_W - 28);
        g.drawString(this.font, clippedStatus, x, panelTop + 78, statusColor, false);

        if (state.live()) {
            // Live Broadcast status bar
            g.fill(seekBarX, seekBarY, seekBarX + seekBarW, seekBarY + SEEK_BAR_H, state.playing() ? 0xFF7A1C24 : 0xFF3A2E28);
            String liveText = state.playing() ? "🔴 LIVE 实时直播流同步播放中" : "⏸ LIVE 直播已暂停（点“追上实时”恢复最新画面）";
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
                g.drawString(this.font, tip, seekBarX + seekBarW - this.font.width(tip), panelTop + 78, 0x66DDFF, false);
            }

            String timeText = CinemaCommand.formatTime(curMs) + " / " + (durMs > 0L ? CinemaCommand.formatTime(durMs) : "未知时长");
            g.drawCenteredString(this.font, timeText, seekBarX + seekBarW / 2, seekBarY + 1, 0xFFFFFF);
        }

        int geomY = panelTop + 156;
        g.drawCenteredString(this.font, state.screenWidth() + "格", x + 56, geomY, 0xFFFFFF);
        g.drawCenteredString(this.font, state.screenHeight() + "格", x + 176, geomY, 0xFFFFFF);

        int audioY = panelTop + 190;
        g.drawCenteredString(this.font, Math.round(state.volume() * 100) + "%", x + 70, audioY, 0xFFFFFF);
        g.drawCenteredString(this.font, state.audioRange() + "格", x + 225, audioY, 0xFFFFFF);

        g.drawString(this.font, "§8提示: 右键倍速按钮可一键恢复 1.0x 原速 · 进度与倍速对全服观众实时同步", x, panelTop + 216, 0x888888, false);
    }

    private void renderFilePickerOverlay(GuiGraphics g, int mouseX, int mouseY) {
        int listX = panelLeft + 14;
        int listY = panelTop + 76;
        int listW = PANEL_W - 28;
        int rowH = 22;
        int listH = VISIBLE_FILE_ROWS * rowH + 8;

        g.fill(listX - 1, listY - 1, listX + listW + 1, listY + listH + 1, 0xFF446688);
        g.fill(listX, listY, listX + listW, listY + listH, 0xFA161B24);

        if (localFiles.isEmpty()) {
            g.drawCenteredString(this.font, "§e服务端 cinema_videos 目录暂无视频文件", listX + listW / 2, listY + 46, 0xFFFFFF);
            g.drawCenteredString(this.font, "§7将 .mp4 / .mkv / .webm 放入服务端 cinema_videos 文件夹后点“刷新目录”",
                    listX + listW / 2, listY + 64, 0xAAAAAA);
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
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // Right-clicking the speed button resets playback speed directly back to 1.0x!
        if (button == 1 && speedBtn != null && speedBtn.visible && speedBtn.active && speedBtn.isMouseOver(mouseX, mouseY)) {
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.setSpeed(screenPos, 1.0f));
            return true;
        }
        if (button == 0) {
            if (showingFilePicker) {
                int listX = panelLeft + 14;
                int listY = panelTop + 76;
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
