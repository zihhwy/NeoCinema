package com.neocinema.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.neocinema.NeoCinemaMod;
import com.neocinema.block.CinemaAmplifierBlockEntity;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.block.CinemaSpeakerBlockEntity;
import com.neocinema.item.AudioTunerItem;
import com.neocinema.registry.ModRegistries;
import com.neocinema.sync.CinemaPlaybackState;
import com.neocinema.sync.SpeakerBinding;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/**
 * Renders 3D color-coded acoustic signal lines (Screen -> AV Amplifier -> Main/Sub/Center/Surround Speakers)
 * and floating channel badges whenever the player holds the Audio Tuner ("音频调音线钳").
 */
@EventBusSubscriber(modid = NeoCinemaMod.MOD_ID, bus = EventBusSubscriber.Bus.GAME, value = Dist.CLIENT)
public final class AudioTopologyRenderer {
    private AudioTopologyRenderer() {
    }

    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) {
            return;
        }

        ItemStack main = player.getMainHandItem();
        ItemStack off = player.getOffhandItem();
        boolean holdingTuner = main.is(ModRegistries.AUDIO_TUNER_ITEM.get()) || off.is(ModRegistries.AUDIO_TUNER_ITEM.get());
        if (!holdingTuner) {
            return;
        }

        BlockPos selectedAmp = main.is(ModRegistries.AUDIO_TUNER_ITEM.get())
                ? AudioTunerItem.getSelectedAmp(main)
                : AudioTunerItem.getSelectedAmp(off);

        Camera cam = event.getCamera();
        Vec3 camPos = cam.getPosition();
        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();

        poseStack.pushPose();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);

        int pChunkX = player.chunkPosition().x;
        int pChunkZ = player.chunkPosition().z;

        // Pass 1: Draw all 3D signal lines first so VertexConsumer(RenderType.lines()) isn't invalidated by Font draws!
        VertexConsumer lineVc = bufferSource.getBuffer(RenderType.lines());
        Matrix4f worldPose = poseStack.last().pose();

        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                int cx = pChunkX + dx;
                int cz = pChunkZ + dz;
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be.getBlockPos().getCenter().distanceToSqr(camPos) > 68.0D * 68.0D) {
                        continue;
                    }
                    if (be instanceof CinemaScreenBlockEntity screenBe) {
                        CinemaPlaybackState st = screenBe.getSnapshot();
                        Vec3 scrPt = Vec3.atCenterOf(screenBe.getBlockPos()).add(0.0D, 0.5D, 0.0D);
                        Vec3 hubPt = scrPt;
                        if (st.amplifier().active() && st.amplifier().amplifierPos() != null) {
                            hubPt = Vec3.atCenterOf(st.amplifier().amplifierPos()).add(0.0D, 0.35D, 0.0D);
                            // Gold signal bus line: Screen -> AV Amplifier
                            drawLine(lineVc, worldPose, scrPt, hubPt, 0xFFFFCC33);
                        }
                        for (SpeakerBinding sb : st.speakers()) {
                            Vec3 spPt = Vec3.atCenterOf(sb.pos());
                            drawLine(lineVc, worldPose, hubPt, spPt, sb.channel().lineArgb());
                        }
                    } else if (be instanceof CinemaAmplifierBlockEntity ampBe) {
                        if (selectedAmp != null && selectedAmp.equals(ampBe.getBlockPos())) {
                            drawHighlightBox(lineVc, worldPose, ampBe.getBlockPos(), 0xFF44EEFF);
                        }
                    }
                }
            }
        }
        bufferSource.endBatch(RenderType.lines());

        // Pass 2: Draw floating 3D channel & device badges
        Quaternionf camRot = cam.rotation();
        Font font = mc.font;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                int cx = pChunkX + dx;
                int cz = pChunkZ + dz;
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be.getBlockPos().getCenter().distanceToSqr(camPos) > 52.0D * 52.0D) {
                        continue;
                    }
                    if (be instanceof CinemaAmplifierBlockEntity ampBe) {
                        boolean sel = selectedAmp != null && selectedAmp.equals(ampBe.getBlockPos());
                        String label = sel ? "§b§l[★ 当前选定 AV功放]" : "§e[AV功放主机]";
                        drawFloatingTag(poseStack, bufferSource, font, camRot,
                                Vec3.atCenterOf(ampBe.getBlockPos()).add(0.0D, 0.85D, 0.0D), label);
                    } else if (be instanceof CinemaSpeakerBlockEntity spBe) {
                        String tag = spBe.getChannel().coloredLabel() + " §f" + spBe.getSpeakerType().displayName();
                        drawFloatingTag(poseStack, bufferSource, font, camRot,
                                Vec3.atCenterOf(spBe.getBlockPos()).add(0.0D, 0.88D, 0.0D), tag);
                    }
                }
            }
        }

        poseStack.popPose();
    }

    private static void drawLine(VertexConsumer vc, Matrix4f pose, Vec3 a, Vec3 b, int argb) {
        Vec3 dir = b.subtract(a);
        double len = dir.length();
        if (len < 1.0E-4D) return;
        float nx = (float) (dir.x / len);
        float ny = (float) (dir.y / len);
        float nz = (float) (dir.z / len);
        int alpha = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int bl = argb & 0xFF;

        vc.addVertex(pose, (float) a.x, (float) a.y, (float) a.z)
                .setColor(r, g, bl, alpha).setNormal(nx, ny, nz);
        vc.addVertex(pose, (float) b.x, (float) b.y, (float) b.z)
                .setColor(r, g, bl, alpha).setNormal(nx, ny, nz);
    }

    private static void drawHighlightBox(VertexConsumer vc, Matrix4f pose, BlockPos p, int argb) {
        double x0 = p.getX() + 0.02D, y0 = p.getY() + 0.02D, z0 = p.getZ() + 0.02D;
        double x1 = p.getX() + 0.98D, y1 = p.getY() + 0.62D, z1 = p.getZ() + 0.98D;
        drawLine(vc, pose, new Vec3(x0, y0, z0), new Vec3(x1, y0, z0), argb);
        drawLine(vc, pose, new Vec3(x1, y0, z0), new Vec3(x1, y0, z1), argb);
        drawLine(vc, pose, new Vec3(x1, y0, z1), new Vec3(x0, y0, z1), argb);
        drawLine(vc, pose, new Vec3(x0, y0, z1), new Vec3(x0, y0, z0), argb);

        drawLine(vc, pose, new Vec3(x0, y1, z0), new Vec3(x1, y1, z0), argb);
        drawLine(vc, pose, new Vec3(x1, y1, z0), new Vec3(x1, y1, z1), argb);
        drawLine(vc, pose, new Vec3(x1, y1, z1), new Vec3(x0, y1, z1), argb);
        drawLine(vc, pose, new Vec3(x0, y1, z1), new Vec3(x0, y1, z0), argb);
    }

    private static void drawFloatingTag(PoseStack poseStack, MultiBufferSource bufferSource, Font font,
                                        Quaternionf camRot, Vec3 pos, String text) {
        poseStack.pushPose();
        poseStack.translate(pos.x, pos.y, pos.z);
        poseStack.mulPose(camRot);
        poseStack.scale(0.022F, -0.022F, 0.022F);
        float x = -font.width(text) * 0.5F;
        font.drawInBatch(text, x, 0.0F, 0xFFFFFFFF, false,
                poseStack.last().pose(), bufferSource, Font.DisplayMode.SEE_THROUGH, 0x880D131C, LightTexture.FULL_BRIGHT);
        poseStack.popPose();
    }
}
