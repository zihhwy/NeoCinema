package com.neocinema.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.neocinema.NeoCinemaMod;
import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.client.ClientCinemaManager;
import com.neocinema.client.danmaku.ScreenDanmakuManager;
import com.neocinema.client.video.ScreenVideoPlayer;
import com.neocinema.client.video.WaterMedia3Backend;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.ClientClockSync;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import org.joml.Matrix4f;

import java.util.List;

/**
 * Renders a physicalized 3D industrial cinema screen structure:
 * - Thick 6-faced steel outer bezel frame & rear cabinet (no floating paper-thin video!)
 * - Rear vertical & horizontal structural truss ribs + grounded support feet
 * - Matte charcoal woven projection cloth canvas
 * - Front-face-only backface-culled video quad (zero reversed video visible from behind!)
 */
public class CinemaScreenRenderer implements BlockEntityRenderer<CinemaScreenBlockEntity> {
    private static final ResourceLocation FRAME_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "textures/entity/screen_frame.png");
    private static final ResourceLocation CANVAS_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "textures/entity/screen_canvas.png");

    private final Font font;

    public CinemaScreenRenderer(BlockEntityRendererProvider.Context context) {
        this.font = context.getFont();
    }

    @Override
    public void render(CinemaScreenBlockEntity blockEntity, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        if (ModList.get().isLoaded("watermedia")) {
            WaterMedia3Backend.recordRenderThread(Thread.currentThread());
        }

        CinemaPlaybackState state = blockEntity.getSnapshot();
        BlockState blockState = blockEntity.getBlockState();
        Direction facing = blockState.hasProperty(CinemaScreenBlock.FACING)
                ? blockState.getValue(CinemaScreenBlock.FACING)
                : Direction.NORTH;

        float screenW = Math.max(1, state.screenWidth());
        float screenH = Math.max(1, state.screenHeight());

        ScreenVideoPlayer videoPlayer = null;
        ResourceLocation videoTex = null;
        if (NeoCinemaConfig.CLIENT.enableRendering.get() && (state.hasPlayableStream()
                || ClientCinemaManager.INSTANCE.getPlayer(blockEntity.getBlockPos()) != null)) {
            videoPlayer = ClientCinemaManager.INSTANCE.getOrCreatePlayer(blockEntity.getBlockPos());
            videoTex = videoPlayer.uploadAndGetTexture();
        }

        poseStack.pushPose();

        // Align local space so origin is at bottom-center of the screen's front plane, facing +Z towards the audience
        poseStack.translate(0.5F, 0.0F, 0.5F);
        float yawDegrees = switch (facing) {
            case SOUTH -> 0.0F;
            case WEST -> -90.0F;
            case NORTH -> 180.0F;
            case EAST -> 90.0F;
            default -> 0.0F;
        };
        poseStack.mulPose(Axis.YP.rotationDegrees(yawDegrees));
        // Snap even-width screens cleanly onto whole Minecraft block boundaries to match CinemaScreenPartBlock collision
        if (state.screenWidth() % 2 == 0) {
            poseStack.translate(-0.5F, 0.0F, 0.0F);
        }
        // Place front screen surface near the front face of the controller block plane (z = +0.46 from block center)
        poseStack.translate(0.0F, 0.0F, 0.46F);

        float halfW = screenW * 0.5F;
        float border = 0.12F;
        Matrix4f pose = poseStack.last().pose();

        // 1. Render 3D Solid Industrial Steel Cabinet, Raised Bezel Frame, Rear Truss Ribs & Base Supports
        // Uses world lighting (packedLight) so it integrates physically into the environment, with backface culling enabled!
        int structLight = Math.max(packedLight, LightTexture.pack(4, 4));
        VertexConsumer frameConsumer = bufferSource.getBuffer(RenderType.entitySolid(FRAME_TEXTURE));

        // 1a. Solid opaque rear screen cabinet (blocks 100% of view from behind!)
        drawBox(frameConsumer, pose, -halfW, 0.0F, -0.22F, halfW, screenH, 0.0F, structLight);

        // 1b. Raised 3D outer bezel frame (4 structural beams protruding slightly forward around the canvas)
        // Bottom stage beam
        drawBox(frameConsumer, pose, -halfW - border, -border, -0.26F, halfW + border, 0.06F, 0.06F, structLight);
        // Top header beam
        drawBox(frameConsumer, pose, -halfW - border, screenH - 0.06F, -0.26F, halfW + border, screenH + border, 0.06F, structLight);
        // Left vertical pillar
        drawBox(frameConsumer, pose, -halfW - border, 0.06F, -0.26F, -halfW + 0.06F, screenH - 0.06F, 0.06F, structLight);
        // Right vertical pillar
        drawBox(frameConsumer, pose, halfW - 0.06F, 0.06F, -0.26F, halfW + border, screenH - 0.06F, 0.06F, structLight);

        // 1c. Rear vertical reinforcement ribs & horizontal cross-beams (visible when walking behind the screen!)
        int vRibCount = Math.max(2, Math.round(screenW / 3.0F));
        for (int i = 0; i <= vRibCount; i++) {
            float rx = -halfW + (screenW * i / (float) vRibCount);
            drawBox(frameConsumer, pose, rx - 0.06F, 0.0F, -0.32F, rx + 0.06F, screenH, -0.22F, structLight);
        }
        int hRibCount = Math.max(1, Math.round(screenH / 2.5F));
        for (int j = 1; j < hRibCount; j++) {
            float ry = screenH * j / (float) hRibCount;
            drawBox(frameConsumer, pose, -halfW, ry - 0.05F, -0.30F, halfW, ry + 0.05F, -0.22F, structLight);
        }

        // 1d. Heavy base support feet on left, center, and right so outdoor screens look firmly anchored
        float footY = -border;
        drawBox(frameConsumer, pose, -halfW - border, footY, -0.55F, -halfW + 0.22F, footY + 0.16F, 0.05F, structLight);
        drawBox(frameConsumer, pose, halfW - 0.22F, footY, -0.55F, halfW + border, footY + 0.16F, 0.05F, structLight);
        if (screenW >= 6.0F) {
            drawBox(frameConsumer, pose, -0.25F, footY, -0.55F, 0.25F, footY + 0.16F, 0.05F, structLight);
        }
        // Rear receiver junction box behind the controller block (strictly on the back z = -0.44..-0.22 so front canvas is 100% unobstructed!)
        float ctrlShiftX = (state.screenWidth() % 2 == 0) ? 0.5F : 0.0F;
        drawBox(frameConsumer, pose, ctrlShiftX - 0.30F, 0.15F, -0.44F, ctrlShiftX + 0.30F, 0.75F, -0.22F, structLight);

        // Inner viewable canvas bounds (inset inside the 3D steel bezel)
        float innerX0 = -halfW + 0.06F;
        float innerY0 = 0.06F;
        float innerX1 = halfW - 0.06F;
        float innerY1 = screenH - 0.06F;
        float innerW = Math.max(0.1F, innerX1 - innerX0);
        float innerH = Math.max(0.1F, innerY1 - innerY0);

        // 2. Render physical matte charcoal projection cloth on the front inner surface (front-facing CCW only!)
        VertexConsumer canvasConsumer = bufferSource.getBuffer(RenderType.entitySolid(CANVAS_TEXTURE));
        float uScale = Math.max(1.0F, innerW);
        float vScale = Math.max(1.0F, innerH);
        drawFrontQuad(canvasConsumer, pose, innerX0, innerY0, innerX1, innerY1, 0.004F,
                0.0F, vScale, uScale, 0.0F,
                state.hasPlayableStream() ? LightTexture.pack(2, 2) : Math.max(packedLight, LightTexture.pack(6, 6)));

        // 3. Render live video texture strictly on the FRONT face (RenderType.entitySolid enables Backface Culling!)
        boolean renderedVideo = false;
        if (state.hasPlayableStream() && videoTex != null && videoPlayer != null
                && videoPlayer.getVideoWidth() > 0 && videoPlayer.getVideoHeight() > 0
                && !videoPlayer.isSuspendedByDistance()) {
            float vx0 = innerX0;
            float vy0 = innerY0;
            float vx1 = innerX1;
            float vy1 = innerY1;

            if (state.keepAspectRatio()) {
                float screenAspect = innerW / innerH;
                float videoAspect = (float) videoPlayer.getVideoWidth() / (float) videoPlayer.getVideoHeight();
                if (videoAspect > screenAspect) {
                    float fittedH = innerW / videoAspect;
                    float padY = (innerH - fittedH) * 0.5F;
                    vy0 = innerY0 + padY;
                    vy1 = innerY1 - padY;
                } else if (videoAspect < screenAspect) {
                    float fittedW = innerH * videoAspect;
                    float padX = (innerW - fittedW) * 0.5F;
                    vx0 = innerX0 + padX;
                    vx1 = innerX1 - padX;
                }
            }

            // entitySolid enables OpenGL backface culling -> 100% invisible from behind the screen!
            VertexConsumer videoConsumer = bufferSource.getBuffer(RenderType.entitySolid(videoTex));
            drawFrontQuad(videoConsumer, pose, vx0, vy0, vx1, vy1, 0.009F,
                    0.0F, 1.0F, 1.0F, 0.0F, LightTexture.FULL_BRIGHT);
            renderedVideo = true;
        }

        boolean frontVisible = isCameraInFrontOfScreen(blockEntity.getBlockPos(), facing);

        // 4. Render Bilibili VOD / Live / Multiplayer Danmaku strictly clipped within [innerX0, innerX1]
        if (frontVisible && NeoCinemaConfig.CLIENT.enableRendering.get()) {
            String dmMode = NeoCinemaConfig.CLIENT.danmakuMode.get();
            if (!"OFF".equalsIgnoreCase(dmMode)) {
                boolean fullScreenDm = "FULL".equalsIgnoreCase(dmMode);
                long mediaNowMs = state.computePositionMs(ClientClockSync.estimatedServerTimeMs());
                List<ScreenDanmakuManager.RenderBullet> bullets = ScreenDanmakuManager.INSTANCE.collectVisibleBullets(
                        blockEntity.getBlockPos(), state, mediaNowMs, fullScreenDm
                );
                if (!bullets.isEmpty()) {
                    renderDanmakuLayer(poseStack, bufferSource, bullets, innerX0, innerY0, innerX1, innerY1,
                            fullScreenDm, renderedVideo);
                }
            }
        }

        // 5. Render status overlay on front face ONLY (skip if camera is behind the screen plane!)
        if (!renderedVideo && frontVisible) {
            String line1;
            String line2 = "";
            int color1 = 0xFFFFFF;

            if (!NeoCinemaConfig.CLIENT.enableRendering.get()) {
                line1 = "客户端已关闭视频渲染";
                line2 = "可在客户端配置 neocinema-client.toml 开启";
                color1 = 0xAAAAAA;
            } else if (state.resolving()) {
                line1 = "⏳ 正在解析视频源...";
                line2 = state.rawInput();
                color1 = 0xFFDD55;
            } else if (!state.errorMessage().isBlank()) {
                line1 = "⚠ 播放失败";
                line2 = state.errorMessage();
                color1 = 0xFF6666;
            } else if (state.hasPlayableStream() && !ScreenVideoPlayer.isAnyBackendAvailable()) {
                line1 = "⚠ 缺少客户端视频解码前置模组";
                line2 = "请在客户端 mods 放入 WATERMeDIA 与 WATERMeDIA: Binaries";
                color1 = 0xFF8844;
            } else if (videoPlayer != null && videoPlayer.isSuspendedByDistance()) {
                line1 = "距离过远已暂停解码";
                line2 = "靠近幕布自动恢复同步画面";
                color1 = 0xAAAAAA;
            } else if (videoPlayer != null && videoPlayer.hasPlaybackError()) {
                String detail = videoPlayer.getErrorDetail();
                line1 = state.live() ? "⚠ 直播流连接失败" : "⚠ 视频流连接失败";
                if (detail != null && !detail.isBlank()) {
                    line2 = detail;
                } else if (state.streamUrl().startsWith("neocinema-local://")) {
                    line2 = "请检查服务端流媒体端口 (" + NeoCinemaConfig.COMMON.httpPort.get() + ") 是否可访问";
                } else {
                    line2 = state.live() ? "请确认主播已开播，或点“追上实时”重试" : "请检查视频链接是否有效";
                }
                color1 = 0xFF6666;
            } else if (state.hasPlayableStream()) {
                line1 = "⏳ 正在缓冲同步视频流...";
                line2 = state.title();
                color1 = 0x66CCFF;
            } else {
                line1 = "🎬 NeoCinema 同步放映幕布";
                line2 = "右键幕布打开控制台 · 手持放映遥控器右键可配对远程控制";
                color1 = 0x88CCFF;
            }

            renderCenteredOverlayText(poseStack, bufferSource, innerW, screenH, line1, line2, color1);
        }

        poseStack.popPose();
    }

    private static boolean isCameraInFrontOfScreen(BlockPos controllerPos, Direction facing) {
        var cam = net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera();
        var camPos = cam.getPosition();
        double screenPlaneX = controllerPos.getX() + 0.5D + facing.getStepX() * 0.46D;
        double screenPlaneZ = controllerPos.getZ() + 0.5D + facing.getStepZ() * 0.46D;
        double dot = (camPos.x - screenPlaneX) * facing.getStepX() + (camPos.z - screenPlaneZ) * facing.getStepZ();
        return dot >= 0.0D;
    }

    private void renderDanmakuLayer(PoseStack poseStack, MultiBufferSource bufferSource,
                                    List<ScreenDanmakuManager.RenderBullet> bullets,
                                    float innerX0, float innerY0, float innerX1, float innerY1,
                                    boolean fullScreenMode, boolean videoActive) {
        float innerW = innerX1 - innerX0;
        float innerH = innerY1 - innerY0;
        if (innerW <= 0.2F || innerH <= 0.2F) {
            return;
        }

        // Scale danmaku cleanly with screen height (~12 comfortable rows across full screen height)
        float fontScale = Mth.clamp((innerH * 0.072F) / 10.0F, 0.006F, 0.052F);
        float rowStepPx = 11.2F;

        int alpha = Mth.clamp((int) Math.round(NeoCinemaConfig.CLIENT.danmakuOpacity.get() * 255.0D), 55, 255);

        poseStack.pushPose();
        // Place danmaku at z = 0.013F: in front of video (0.009F), tucked behind raised outer steel bezel (0.06F)!
        poseStack.translate(0.0F, innerY1, 0.013F);
        poseStack.scale(fontScale, -fontScale, fontScale);

        float minPx = innerX0 / fontScale;
        float maxPx = innerX1 / fontScale;
        float totalHeightPx = innerH / fontScale;
        float spanPx = maxPx - minPx;
        Matrix4f textPose = poseStack.last().pose();

        int maxLanes = fullScreenMode ? ScreenDanmakuManager.FULL_SCREEN_LANES : ScreenDanmakuManager.HALF_SCREEN_LANES;

        for (ScreenDanmakuManager.RenderBullet b : bullets) {
            // Before video finishes buffering, only display in-game player chat danmaku
            if (!videoActive && !b.playerSent()) {
                continue;
            }
            String text = b.text();
            if (text == null || text.isEmpty()) {
                continue;
            }
            int fullTextW = this.font.width(text);
            if (fullTextW <= 0) {
                continue;
            }

            int lane = fullScreenMode ? b.laneFull() : b.laneHalf();
            lane = Mth.clamp(lane, 0, Math.max(0, maxLanes - 1));

            float py;
            float rawX;
            if (b.kind() == ScreenDanmakuManager.BulletKind.BOTTOM) {
                py = totalHeightPx - 14.0F - lane * rowStepPx;
                rawX = -fullTextW * 0.5F;
            } else if (b.kind() == ScreenDanmakuManager.BulletKind.TOP) {
                py = 4.0F + lane * rowStepPx;
                rawX = -fullTextW * 0.5F;
            } else {
                py = 4.0F + lane * rowStepPx;
                rawX = maxPx - b.progress() * (spanPx + fullTextW);
            }

            if (py < 0.0F || py + 9.0F > totalHeightPx) {
                continue;
            }

            int bulletAlpha = b.playerSent() ? Math.max(alpha, 235) : alpha;
            int argb = (bulletAlpha << 24) | (b.rgbColor() & 0xFFFFFF);
            int bgColor = b.playerSent() ? 0x55102030 : 0;

            drawClippedBulletString(text, rawX, py, minPx, maxPx, fullTextW, argb, bgColor, textPose, bufferSource);
        }

        poseStack.popPose();
    }

    private void drawClippedBulletString(String text, float rawX, float py, float minPx, float maxPx,
                                         int fullTextW, int argbColor, int bgColor,
                                         Matrix4f textPose, MultiBufferSource bufferSource) {
        if (rawX >= maxPx || rawX + fullTextW <= minPx) {
            return;
        }

        // Fast path when entire bullet lies inside [minPx, maxPx]
        if (rawX >= minPx && rawX + fullTextW <= maxPx) {
            this.font.drawInBatch(text, rawX, py, argbColor, true,
                    textPose, bufferSource, Font.DisplayMode.NORMAL, bgColor, LightTexture.FULL_BRIGHT);
            return;
        }

        // Left-edge codepoint clipping when bullet is exiting into the left bezel
        int startIdx = 0;
        float drawX = rawX;
        int len = text.length();
        if (drawX < minPx) {
            while (startIdx < len) {
                int cp = text.codePointAt(startIdx);
                int charCount = Character.charCount(cp);
                String chStr = text.substring(startIdx, startIdx + charCount);
                int cw = this.font.width(chStr);
                if (drawX + cw > minPx + 1.0F) {
                    // Wait until this glyph's left edge enters >= minPx - 2px (the 3D steel bezel overlaps 2px cleanly!)
                    if (drawX >= minPx - 3.0F) {
                        break;
                    }
                    drawX += cw;
                    startIdx += charCount;
                    break;
                }
                drawX += cw;
                startIdx += charCount;
            }
        }

        if (startIdx >= len || drawX >= maxPx) {
            return;
        }

        String visible = text.substring(startIdx);
        int availRightWidth = (int) Math.floor(maxPx - drawX + 2.0F);
        if (availRightWidth <= 2) {
            return;
        }
        if (this.font.width(visible) > availRightWidth) {
            visible = this.font.plainSubstrByWidth(visible, availRightWidth);
        }
        if (!visible.isEmpty()) {
            this.font.drawInBatch(visible, drawX, py, argbColor, true,
                    textPose, bufferSource, Font.DisplayMode.NORMAL, bgColor, LightTexture.FULL_BRIGHT);
        }
    }

    private void renderCenteredOverlayText(PoseStack poseStack, MultiBufferSource bufferSource,
                                           float innerW, float screenH, String line1, String line2, int color1) {
        poseStack.pushPose();
        poseStack.translate(0.0F, screenH * 0.5F, 0.014F);
        float maxTextScale = Math.min(innerW / 180.0F, screenH / 80.0F);
        float scale = Math.max(0.008F, Math.min(0.032F, maxTextScale));
        poseStack.scale(scale, -scale, scale);

        Matrix4f textPose = poseStack.last().pose();
        if (line1 != null && !line1.isBlank()) {
            String clipped1 = clipText(line1, (int) (innerW / scale * 0.9F));
            float x1 = -this.font.width(clipped1) * 0.5F;
            this.font.drawInBatch(clipped1, x1, line2.isBlank() ? -4.0F : -11.0F, color1, false,
                    textPose, bufferSource, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
        }
        if (line2 != null && !line2.isBlank()) {
            String clipped2 = clipText(line2, (int) (innerW / scale * 0.92F));
            float x2 = -this.font.width(clipped2) * 0.5F;
            this.font.drawInBatch(clipped2, x2, 3.0F, 0xCCCCCC, false,
                    textPose, bufferSource, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
        }
        poseStack.popPose();
    }

    private String clipText(String text, int maxPixelWidth) {
        if (maxPixelWidth <= 20 || this.font.width(text) <= maxPixelWidth) {
            return text;
        }
        return this.font.plainSubstrByWidth(text, Math.max(16, maxPixelWidth - 12)) + "...";
    }

    /**
     * Draws a single front-facing (+Z normal, CCW winding) textured quad. Invisible from behind when backface culling is active.
     */
    private static void drawFrontQuad(VertexConsumer vc, Matrix4f pose,
                                      float x0, float y0, float x1, float y1, float z,
                                      float u0, float v0, float u1, float v1, int light) {
        vc.addVertex(pose, x0, y0, z).setColor(255, 255, 255, 255).setUv(u0, v0)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x1, y0, z).setColor(255, 255, 255, 255).setUv(u1, v0)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x1, y1, z).setColor(255, 255, 255, 255).setUv(u1, v1)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x0, y1, z).setColor(255, 255, 255, 255).setUv(u0, v1)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
    }

    /**
     * Draws a solid 6-faced 3D axis-aligned box with outward CCW normals and tiled UVs.
     */
    private static void drawBox(VertexConsumer vc, Matrix4f pose,
                                float x0, float y0, float z0, float x1, float y1, float z1, int light) {
        float w = Math.max(0.125F, x1 - x0);
        float h = Math.max(0.125F, y1 - y0);
        float d = Math.max(0.125F, z1 - z0);

        // Front (+Z)
        putQuad(vc, pose,
                x0, y0, z1, 0, h,
                x1, y0, z1, w, h,
                x1, y1, z1, w, 0,
                x0, y1, z1, 0, 0,
                0, 0, 1, 245, 245, 250, light);
        // Back (-Z)
        putQuad(vc, pose,
                x1, y0, z0, 0, h,
                x0, y0, z0, w, h,
                x0, y1, z0, w, 0,
                x1, y1, z0, 0, 0,
                0, 0, -1, 210, 215, 225, light);
        // Left (-X)
        putQuad(vc, pose,
                x0, y0, z0, 0, h,
                x0, y0, z1, d, h,
                x0, y1, z1, d, 0,
                x0, y1, z0, 0, 0,
                -1, 0, 0, 195, 200, 210, light);
        // Right (+X)
        putQuad(vc, pose,
                x1, y0, z1, 0, h,
                x1, y0, z0, d, h,
                x1, y1, z0, d, 0,
                x1, y1, z1, 0, 0,
                1, 0, 0, 195, 200, 210, light);
        // Top (+Y)
        putQuad(vc, pose,
                x0, y1, z1, 0, d,
                x1, y1, z1, w, d,
                x1, y1, z0, w, 0,
                x0, y1, z0, 0, 0,
                0, 1, 0, 255, 255, 255, light);
        // Bottom (-Y)
        putQuad(vc, pose,
                x0, y0, z0, 0, d,
                x1, y0, z0, w, d,
                x1, y0, z1, w, 0,
                x0, y0, z1, 0, 0,
                0, -1, 0, 160, 165, 175, light);
    }

    private static void putQuad(VertexConsumer vc, Matrix4f pose,
                                float ax, float ay, float az, float au, float av,
                                float bx, float by, float bz, float bu, float bv,
                                float cx, float cy, float cz, float cu, float cv,
                                float dx, float dy, float dz, float du, float dv,
                                float nx, float ny, float nz,
                                int r, int g, int b, int light) {
        vc.addVertex(pose, ax, ay, az).setColor(r, g, b, 255).setUv(au, av)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(nx, ny, nz);
        vc.addVertex(pose, bx, by, bz).setColor(r, g, b, 255).setUv(bu, bv)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(nx, ny, nz);
        vc.addVertex(pose, cx, cy, cz).setColor(r, g, b, 255).setUv(cu, cv)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(nx, ny, nz);
        vc.addVertex(pose, dx, dy, dz).setColor(r, g, b, 255).setUv(du, dv)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(nx, ny, nz);
    }

    @Override
    public AABB getRenderBoundingBox(CinemaScreenBlockEntity blockEntity) {
        BlockPos pos = blockEntity.getBlockPos();
        CinemaPlaybackState state = blockEntity.getSnapshot();
        double halfSpan = Math.max(state.screenWidth(), 2) * 0.5D + 2.0D;
        double height = Math.max(state.screenHeight(), 2) + 2.0D;
        return new AABB(
                pos.getX() + 0.5D - halfSpan,
                pos.getY() - 1.0D,
                pos.getZ() + 0.5D - halfSpan,
                pos.getX() + 0.5D + halfSpan,
                pos.getY() + height,
                pos.getZ() + 0.5D + halfSpan
        );
    }

    @Override
    public int getViewDistance() {
        return 256;
    }

    @Override
    public boolean shouldRenderOffScreen(CinemaScreenBlockEntity blockEntity) {
        return true;
    }
}
