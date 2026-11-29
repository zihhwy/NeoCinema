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

/**
 * Interactive Cinema Projection Console GUI.
 * Allows loading external URLs or browsing server local video files, seeking synchronously,
 * toggling playback/loop, and configuring 3D screen dimensions & spatial audio range.
 */
public class CinemaControlScreen extends Screen {
    private static final int PANEL_W = 360;
    private static final int PANEL_H = 236;

    private final BlockPos screenPos;
    private CinemaPlaybackState state;
    private List<String> localFiles;

    private EditBox sourceInput;
    private Button playPauseBtn;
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

        // 1. URL / Local File Input Box + Load Button
        String prevText = this.sourceInput != null ? this.sourceInput.getValue() : this.state.rawInput();
        this.sourceInput = new EditBox(this.font, x, y, 250, 20, Component.literal("视频链接或本地文件名"));
        this.sourceInput.setMaxLength(2048);
        this.sourceInput.setHint(Component.literal("§8输入直链 / B站链接 / local:视频.mp4"));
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

        // Seekbar coordinates (rendered & clicked when file picker is closed)
        this.seekBarX = x;
        this.seekBarY = panelTop + 95;
        this.seekBarW = PANEL_W - 28;

        // 3. Transport Controls Row
        int transportY = panelTop + 114;
        this.playPauseBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.togglePlayPause(screenPos))
        ).bounds(x, transportY, 76, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("⏹ 停止"), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.stop(screenPos))
        ).bounds(x + 80, transportY, 56, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("-15秒"), btn -> {
            long cur = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, Math.max(0L, cur - 15_000L)));
        }).bounds(x + 140, transportY, 48, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("+15秒"), btn -> {
            long cur = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
            PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.seek(screenPos, cur + 15_000L));
        }).bounds(x + 192, transportY, 48, 20).build());

        this.loopBtn = this.addRenderableWidget(Button.builder(Component.empty(), btn ->
                PacketDistributor.sendToServer(ModNetwork.CinemaControlActionPayload.updateAudioLoop(
                        screenPos, state.volume(), state.audioRange(), !state.loop()))
        ).bounds(x + 244, transportY, 88, 20).build());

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

    private void refreshButtonLabels() {
        boolean controlsVisible = !showingFilePicker;
        if (playPauseBtn != null) {
            playPauseBtn.visible = controlsVisible;
            playPauseBtn.setMessage(Component.literal(state.playing() ? "⏸ 暂停" : "▶ 播放"));
        }
        if (loopBtn != null) {
            loopBtn.visible = controlsVisible;
            loopBtn.setMessage(Component.literal("循环: " + (state.loop() ? "§a开启" : "§7关闭")));
        }
        if (aspectBtn != null) {
            aspectBtn.visible = controlsVisible;
            aspectBtn.setMessage(Component.literal(state.keepAspectRatio() ? "比例: 保持原比" : "比例: 铺满幕布"));
        }
        if (browseFilesBtn != null) {
            String arrow = showingFilePicker ? "▲ 收起服务端本地视频列表" : "▼ 浏览服务端本地视频 (" + localFiles.size() + " 个文件)";
            browseFilesBtn.setMessage(Component.literal(arrow));
        }

        // Toggle visibility of lower buttons when file picker dropdown is open so clicks go cleanly to the list
        for (var child : children()) {
            if (child instanceof Button b && b != browseFilesBtn) {
                int by = b.getY();
                if (by >= panelTop + 80) {
                    b.visible = controlsVisible;
                }
            }
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g, mouseX, mouseY, partialTick);

        // Panel frame
        g.fill(panelLeft - 2, panelTop - 2, panelLeft + PANEL_W + 2, panelTop + PANEL_H + 2, 0xFF334455);
        g.fill(panelLeft, panelTop, panelLeft + PANEL_W, panelTop + PANEL_H, 0xF012151C);

        // Title bar & sync latency badge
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

        // Current title / status line
        String statusLine;
        int statusColor = 0xDDDDDD;
        if (state.resolving()) {
            statusLine = "⏳ 正在解析外链: " + state.rawInput();
            statusColor = 0xFFDD55;
        } else if (!state.errorMessage().isBlank()) {
            statusLine = "⚠ " + state.errorMessage();
            statusColor = 0xFF6666;
        } else if (!state.title().isBlank()) {
            statusLine = (state.playing() ? "▶ 正在放映: " : "⏸ 已暂停: ") + state.title();
            statusColor = state.playing() ? 0x77FF99 : 0xFFCC66;
        } else {
            statusLine = "当前空闲 — 请输入视频链接或点击上方浏览本地视频";
            statusColor = 0x8899AA;
        }
        String clippedStatus = this.font.plainSubstrByWidth(statusLine, PANEL_W - 28);
        g.drawString(this.font, clippedStatus, x, panelTop + 78, statusColor, false);

        // Interactive Seek Bar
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

        String timeText = CinemaCommand.formatTime(curMs) + " / " + (durMs > 0L ? CinemaCommand.formatTime(durMs) : "直播/未知");
        g.drawCenteredString(this.font, timeText, seekBarX + seekBarW / 2, seekBarY + 1, 0xFFFFFF);

        // Geometry & Audio readouts between +/- buttons
        int geomY = panelTop + 156;
        g.drawCenteredString(this.font, state.screenWidth() + "格", x + 56, geomY, 0xFFFFFF);
        g.drawCenteredString(this.font, state.screenHeight() + "格", x + 176, geomY, 0xFFFFFF);

        int audioY = panelTop + 190;
        g.drawCenteredString(this.font, Math.round(state.volume() * 100) + "%", x + 70, audioY, 0xFFFFFF);
        g.drawCenteredString(this.font, state.audioRange() + "格", x + 225, audioY, 0xFFFFFF);

        g.drawString(this.font, "§8提示: 所有进度跳转与暂停均通过服务端时钟锚点同步至全体观众", x, panelTop + 216, 0x888888, false);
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
            } else if (state.durationMs() > 0L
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
        // Subtle translucent dim instead of heavy blur so players can still see the cinema screen behind the console!
        guiGraphics.fill(0, 0, this.width, this.height, 0x70000000);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
