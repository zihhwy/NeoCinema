package com.neocinema.client.gui;

import com.neocinema.network.ModNetwork;
import com.neocinema.sync.AmplifierProfile;
import com.neocinema.sync.DspPreset;
import com.neocinema.sync.SpeakerBinding;
import com.neocinema.sync.SpeakerChannel;
import com.neocinema.sync.SpeakerType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * Interactive AV Amplifier & DSP Crossover Mixer Console GUI (影院 AV 功放数字调音台).
 */
public class CinemaAmplifierScreen extends Screen {
    private static final int PANEL_W = 368;
    private static final int PANEL_H = 216;

    private final BlockPos ampPos;
    private boolean hasScreen;
    private BlockPos screenPos;
    private AmplifierProfile profile;
    private List<SpeakerBinding> speakers;

    private AmpButton dspBtn;
    private int panelLeft;
    private int panelTop;

    public CinemaAmplifierScreen(BlockPos ampPos, boolean hasScreen, BlockPos screenPos,
                                 AmplifierProfile profile, List<SpeakerBinding> speakers) {
        super(Component.literal("AV 功放数字调音台"));
        this.ampPos = ampPos;
        this.hasScreen = hasScreen;
        this.screenPos = screenPos;
        this.profile = profile == null ? AmplifierProfile.none() : profile;
        this.speakers = speakers == null ? new ArrayList<>() : new ArrayList<>(speakers);
    }

    public BlockPos getAmpPos() {
        return ampPos;
    }

    public void updateFromServer(boolean hasScreen, BlockPos screenPos,
                                 AmplifierProfile profile, List<SpeakerBinding> speakers) {
        this.hasScreen = hasScreen;
        this.screenPos = screenPos;
        this.profile = profile == null ? AmplifierProfile.none() : profile;
        this.speakers = speakers == null ? new ArrayList<>() : new ArrayList<>(speakers);
        refreshLabels();
    }

    @Override
    protected void init() {
        super.init();
        this.panelLeft = (this.width - PANEL_W) / 2;
        this.panelTop = (this.height - PANEL_H) / 2;

        int x = panelLeft + 14; // Inner width = 340px

        // DSP Preset Switcher Row (y = panelTop + 82)
        this.dspBtn = this.addRenderableWidget(new AmpButton(x + 110, panelTop + 80, 230, 20,
                Component.empty(), true, b -> {
            DspPreset next = profile.dspPreset().next();
            sendUpdate(profile.masterGain(), profile.subwooferGain(), profile.centerVocalGain(), next);
        }));

        // Master Gain Row (y = panelTop + 108)
        int r1Y = panelTop + 108;
        this.addRenderableWidget(new AmpButton(x + 150, r1Y, 44, 20, Component.literal("- 10%"), false,
                b -> sendUpdate(step(profile.masterGain(), -0.1f, 0.0f, 2.0f), profile.subwooferGain(), profile.centerVocalGain(), profile.dspPreset())));
        this.addRenderableWidget(new AmpButton(x + 252, r1Y, 44, 20, Component.literal("+ 10%"), false,
                b -> sendUpdate(step(profile.masterGain(), 0.1f, 0.0f, 2.0f), profile.subwooferGain(), profile.centerVocalGain(), profile.dspPreset())));
        this.addRenderableWidget(new AmpButton(x + 300, r1Y, 40, 20, Component.literal("重置"), false,
                b -> sendUpdate(1.0f, profile.subwooferGain(), profile.centerVocalGain(), profile.dspPreset())));

        // Subwoofer LFE Gain Row (y = panelTop + 134)
        int r2Y = panelTop + 134;
        this.addRenderableWidget(new AmpButton(x + 150, r2Y, 44, 20, Component.literal("- 10%"), false,
                b -> sendUpdate(profile.masterGain(), step(profile.subwooferGain(), -0.1f, 0.0f, 2.0f), profile.centerVocalGain(), profile.dspPreset())));
        this.addRenderableWidget(new AmpButton(x + 252, r2Y, 44, 20, Component.literal("+ 10%"), false,
                b -> sendUpdate(profile.masterGain(), step(profile.subwooferGain(), 0.1f, 0.0f, 2.0f), profile.centerVocalGain(), profile.dspPreset())));
        this.addRenderableWidget(new AmpButton(x + 300, r2Y, 40, 20, Component.literal("重置"), false,
                b -> sendUpdate(profile.masterGain(), 1.25f, profile.centerVocalGain(), profile.dspPreset())));

        // Center Vocal Clarity Row (y = panelTop + 160)
        int r3Y = panelTop + 160;
        this.addRenderableWidget(new AmpButton(x + 150, r3Y, 44, 20, Component.literal("- 10%"), false,
                b -> sendUpdate(profile.masterGain(), profile.subwooferGain(), step(profile.centerVocalGain(), -0.1f, 0.5f, 2.0f), profile.dspPreset())));
        this.addRenderableWidget(new AmpButton(x + 252, r3Y, 44, 20, Component.literal("+ 10%"), false,
                b -> sendUpdate(profile.masterGain(), profile.subwooferGain(), step(profile.centerVocalGain(), 0.1f, 0.5f, 2.0f), profile.dspPreset())));
        this.addRenderableWidget(new AmpButton(x + 300, r3Y, 40, 20, Component.literal("重置"), false,
                b -> sendUpdate(profile.masterGain(), profile.subwooferGain(), 1.15f, profile.dspPreset())));

        // Bottom Close Button
        this.addRenderableWidget(new AmpButton(x + 292, panelTop + 188, 48, 20, Component.literal("关闭"), false, b -> onClose()));

        refreshLabels();
    }

    private static float step(float cur, float delta, float min, float max) {
        return Mth.clamp(Math.round((cur + delta) * 20f) / 20f, min, max);
    }

    private void sendUpdate(float master, float sub, float vocal, DspPreset dsp) {
        this.profile = new AmplifierProfile(true, ampPos, master, sub, vocal, dsp);
        refreshLabels();
        PacketDistributor.sendToServer(new ModNetwork.UpdateAmplifierActionPayload(ampPos, master, sub, vocal, dsp));
    }

    private void refreshLabels() {
        if (dspBtn != null) {
            dspBtn.setMessage(Component.literal("切换声场: §b" + profile.dspPreset().label()));
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g, mouseX, mouseY, partialTick);

        g.fill(panelLeft - 1, panelTop - 1, panelLeft + PANEL_W + 1, panelTop + PANEL_H + 1, 0xFF425C7A);
        g.fill(panelLeft, panelTop, panelLeft + PANEL_W, panelTop + PANEL_H, 0xF4131822);

        int x = panelLeft + 14;
        g.drawString(this.font, "§b§lAV 功放数字分频调音台", x, panelTop + 10, 0xFFFFFF, false);

        String linkBadge = hasScreen
                ? ("§a● 已接银幕 [" + screenPos.toShortString() + "]")
                : "§e○ 未接银幕 (请用调音线钳连接)";
        g.drawString(this.font, linkBadge, panelLeft + PANEL_W - 14 - this.font.width(linkBadge), panelTop + 10, 0xFFFFFF, false);

        // VFD Topology Display Box
        int vfdY = panelTop + 26;
        g.fill(x, vfdY, x + 340, vfdY + 46, 0xFF0C1118);
        g.fill(x, vfdY, x + 340, vfdY + 1, 0xFF283A4E);
        g.fill(x, vfdY + 45, x + 340, vfdY + 46, 0xFF283A4E);

        int mains = 0, subs = 0, centers = 0, surrounds = 0;
        for (SpeakerBinding sb : speakers) {
            if (sb.type() == SpeakerType.SUBWOOFER || sb.channel() == SpeakerChannel.SUBWOOFER) subs++;
            else if (sb.type() == SpeakerType.MAIN_TOWER) mains++;
            else if (sb.channel() == SpeakerChannel.CENTER) centers++;
            else surrounds++;
        }

        String topoLine = "接入设备 (" + speakers.size() + " 台):  §b主音箱×" + mains
                + "   §a中置人声×" + centers + "   §d环绕箱×" + surrounds + "   §c重低音炮×" + subs;
        g.drawString(this.font, topoLine, x + 8, vfdY + 9, 0xDDE6F0, false);

        String xoverStatus = subs > 0
                ? "§a● 有源高低通分频已激活: §7主箱高通滤波 + 低音炮 LFE (<140Hz) 独立低频输出"
                : "§7○ 全频输出模式 (接入【影院重低音炮】后自动激活主箱/低音炮有源高低通分频)";
        g.drawString(this.font, this.font.plainSubstrByWidth(xoverStatus, 326), x + 8, vfdY + 26, 0xFFFFFF, false);

        // Parameter Labels & Live Readouts
        g.drawString(this.font, "DSP 厅堂声场模式:", x, panelTop + 86, 0xCAD6E4, false);

        g.drawString(this.font, "功放总推力增益:", x, panelTop + 114, 0xCAD6E4, false);
        g.drawCenteredString(this.font, "§f" + Math.round(profile.masterGain() * 100) + "%", x + 223, panelTop + 114, 0xFFFFFF);

        g.drawString(this.font, "重低音炮独立推力:", x, panelTop + 140, 0xCAD6E4, false);
        g.drawCenteredString(this.font, "§c" + Math.round(profile.subwooferGain() * 100) + "%", x + 223, panelTop + 140, 0xFFFFFF);

        g.drawString(this.font, "中置人声对白增强:", x, panelTop + 166, 0xCAD6E4, false);
        g.drawCenteredString(this.font, "§a" + Math.round(profile.centerVocalGain() * 100) + "%", x + 223, panelTop + 166, 0xFFFFFF);

        g.drawString(this.font, "§8提示: 手持【音频调音线钳】可在世界内查看彩色声道连线图", x, panelTop + 194, 0x778899, false);

        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        guiGraphics.fill(0, 0, this.width, this.height, 0x66000000);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static final class AmpButton extends Button {
        private final boolean primary;

        AmpButton(int x, int y, int width, int height, Component message, boolean primary, OnPress onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.primary = primary;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int x0 = getX(), y0 = getY(), x1 = x0 + getWidth(), y1 = y0 + getHeight();
            boolean hov = isHoveredOrFocused() && this.active;
            int bg = primary ? (hov ? 0xFF3368A2 : 0xFF285280) : (hov ? 0xFF303C50 : 0xFF222B39);
            int border = primary ? (hov ? 0xFF64B2FF : 0xFF487EB6) : (hov ? 0xFF587296 : 0xFF3E5068);
            g.fill(x0, y0, x1, y1, border);
            g.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, bg);
            g.drawCenteredString(Minecraft.getInstance().font, getMessage(), x0 + getWidth() / 2, y0 + (getHeight() - 8) / 2, 0xFFFFFF);
        }
    }
}
