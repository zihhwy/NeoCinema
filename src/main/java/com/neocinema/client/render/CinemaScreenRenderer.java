package com.neocinema.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.client.ClientCinemaManager;
import com.neocinema.client.video.ScreenVideoPlayer;
import com.neocinema.client.video.WaterMedia3Backend;
import com.neocinema.config.NeoCinemaConfig;
import com.neocinema.sync.CinemaPlaybackState;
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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import org.joml.Matrix4f;

/**
 * Renders the 3D full-bright projection screen in world space, supporting arbitrary W x H block dimensions,
 * aspect-ratio letterboxing, status overlays, and expanded frustum culling bounds.
 */
public class CinemaScreenRenderer implements BlockEntityRenderer<CinemaScreenBlockEntity> {
    private static final ResourceLocation WHITE_PIXEL = ResourceLocation.withDefaultNamespace("textures/misc/white.png");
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

        // Ensure client video player exists so ClientCinemaManager ticks it when screen is active
        ScreenVideoPlayer videoPlayer = null;
        ResourceLocation videoTex = null;
        if (NeoCinemaConfig.CLIENT.enableRendering.get() && (state.hasPlayableStream()
                || ClientCinemaManager.INSTANCE.getPlayer(blockEntity.getBlockPos()) != null)) {
            videoPlayer = ClientCinemaManager.INSTANCE.getOrCreatePlayer(blockEntity.getBlockPos());
            videoTex = videoPlayer.uploadAndGetTexture();
        }

        poseStack.pushPose();

        // Transform origin to bottom-center of the screen's front surface, facing +Z in local space!
        poseStack.translate(0.5F, 0.0F, 0.5F);
        float yawDegrees = switch (facing) {
            case SOUTH -> 0.0F;
            case WEST -> -90.0F;
            case NORTH -> 180.0F;
            case EAST -> 90.0F;
            default -> 0.0F;
        };
        poseStack.mulPose(Axis.YP.rotationDegrees(yawDegrees));
        // Push 0.51 blocks forward to clear the front face of the controller block and avoid Z-fighting with walls
        poseStack.translate(0.0F, 0.0F, 0.51F);

        float halfW = screenW * 0.5F;

        // 1. Render matte black cinema backdrop & subtle bezel
        Matrix4f pose = poseStack.last().pose();
        VertexConsumer backdropConsumer = bufferSource.getBuffer(RenderType.entitySolid(WHITE_PIXEL));
        drawColoredQuad(backdropConsumer, pose, -halfW - 0.04F, -0.04F, halfW + 0.04F, screenH + 0.04F, -0.005F,
                18, 20, 26, 255, packedLight);
        drawColoredQuad(backdropConsumer, pose, -halfW, 0.0F, halfW, screenH, 0.0F,
                6, 6, 8, 255, LightTexture.FULL_BRIGHT);

        // 2. Render live video texture if active and ready
        boolean renderedVideo = false;
        if (state.hasPlayableStream() && videoTex != null && videoPlayer != null
                && videoPlayer.getVideoWidth() > 0 && videoPlayer.getVideoHeight() > 0
                && !videoPlayer.isSuspendedByDistance()) {
            float vx0 = -halfW;
            float vy0 = 0.0F;
            float vx1 = halfW;
            float vy1 = screenH;

            if (state.keepAspectRatio()) {
                float screenAspect = screenW / screenH;
                float videoAspect = (float) videoPlayer.getVideoWidth() / (float) videoPlayer.getVideoHeight();
                if (videoAspect > screenAspect) {
                    // Letterbox (top/bottom black bars)
                    float fittedH = screenW / videoAspect;
                    float padY = (screenH - fittedH) * 0.5F;
                    vy0 = padY;
                    vy1 = screenH - padY;
                } else if (videoAspect < screenAspect) {
                    // Pillarbox (left/right black bars)
                    float fittedW = screenH * videoAspect;
                    vx0 = -fittedW * 0.5F;
                    vx1 = fittedW * 0.5F;
                }
            }

            VertexConsumer videoConsumer = bufferSource.getBuffer(RenderType.entityCutoutNoCull(videoTex));
            drawTexturedQuad(videoConsumer, pose, vx0, vy0, vx1, vy1, 0.003F, LightTexture.FULL_BRIGHT);
            renderedVideo = true;
        }

        // 3. Render status overlay when idle, resolving, errored, or missing VLC
        if (!renderedVideo) {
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
                line2 = "请在客户端 mods 放入 WATERMeDIA 与 WATERMeDIA: Binaries（无需安装 VLC）";
                color1 = 0xFF8844;
            } else if (videoPlayer != null && videoPlayer.isSuspendedByDistance()) {
                line1 = "距离过远已暂停解码";
                line2 = "靠近幕布自动恢复同步画面";
                color1 = 0xAAAAAA;
            } else if (videoPlayer != null && videoPlayer.hasPlaybackError()) {
                line1 = "⚠ 视频流连接失败";
                line2 = "请检查服务端流媒体端口 (" + NeoCinemaConfig.COMMON.httpPort.get() + ") 或视频链接";
                color1 = 0xFF6666;
            } else if (state.hasPlayableStream()) {
                line1 = "⏳ 正在缓冲同步视频流...";
                line2 = state.title();
                color1 = 0x66CCFF;
            } else {
                line1 = "🎬 NeoCinema 同步放映幕布";
                line2 = "右键控制器方块打开放映台 · 支持本地文件与外链";
                color1 = 0x88CCFF;
            }

            renderCenteredOverlayText(poseStack, bufferSource, screenW, screenH, line1, line2, color1);
        }

        poseStack.popPose();
    }

    private void renderCenteredOverlayText(PoseStack poseStack, MultiBufferSource bufferSource,
                                           float screenW, float screenH, String line1, String line2, int color1) {
        poseStack.pushPose();
        poseStack.translate(0.0F, screenH * 0.5F, 0.008F);
        // In Minecraft Font rendering, +Y is downward and +X is rightward when scaled by (-scale, -scale, scale) or rotated 180 around Z
        float maxTextScale = Math.min(screenW / 180.0F, screenH / 80.0F);
        float scale = Math.max(0.008F, Math.min(0.035F, maxTextScale));
        poseStack.scale(scale, -scale, scale);

        Matrix4f textPose = poseStack.last().pose();
        if (line1 != null && !line1.isBlank()) {
            String clipped1 = clipText(line1, (int) (screenW / scale * 0.9F));
            float x1 = -this.font.width(clipped1) * 0.5F;
            this.font.drawInBatch(clipped1, x1, line2.isBlank() ? -4.0F : -11.0F, color1, false,
                    textPose, bufferSource, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
        }
        if (line2 != null && !line2.isBlank()) {
            String clipped2 = clipText(line2, (int) (screenW / scale * 0.92F));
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

    private static void drawColoredQuad(VertexConsumer vc, Matrix4f pose,
                                        float x0, float y0, float x1, float y1, float z,
                                        int r, int g, int b, int a, int light) {
        // Counter-clockwise winding facing +Z: BL -> BR -> TR -> TL
        vc.addVertex(pose, x0, y0, z).setColor(r, g, b, a).setUv(0.0F, 1.0F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x1, y0, z).setColor(r, g, b, a).setUv(1.0F, 1.0F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x1, y1, z).setColor(r, g, b, a).setUv(1.0F, 0.0F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x0, y1, z).setColor(r, g, b, a).setUv(0.0F, 0.0F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
    }

    private static void drawTexturedQuad(VertexConsumer vc, Matrix4f pose,
                                         float x0, float y0, float x1, float y1, float z, int light) {
        vc.addVertex(pose, x0, y0, z).setColor(255, 255, 255, 255).setUv(0.0F, 1.0F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x1, y0, z).setColor(255, 255, 255, 255).setUv(1.0F, 1.0F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x1, y1, z).setColor(255, 255, 255, 255).setUv(1.0F, 0.0F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
        vc.addVertex(pose, x0, y1, z).setColor(255, 255, 255, 255).setUv(0.0F, 0.0F)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(0.0F, 0.0F, 1.0F);
    }

    @Override
    public AABB getRenderBoundingBox(CinemaScreenBlockEntity blockEntity) {
        BlockPos pos = blockEntity.getBlockPos();
        CinemaPlaybackState state = blockEntity.getSnapshot();
        double halfSpan = Math.max(state.screenWidth(), 2) * 0.5D + 1.5D;
        double height = Math.max(state.screenHeight(), 2) + 1.5D;
        return new AABB(
                pos.getX() + 0.5D - halfSpan,
                pos.getY() - 0.5D,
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
