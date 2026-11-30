package com.neocinema.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.neocinema.block.CinemaProjectorBlock;
import com.neocinema.block.CinemaProjectorBlockEntity;
import com.neocinema.block.CinemaScreenBlock;
import com.neocinema.block.CinemaScreenBlockEntity;
import com.neocinema.client.ClientCinemaManager;
import com.neocinema.client.video.ScreenVideoPlayer;
import com.neocinema.config.NeoCinemaConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Map;
import java.util.WeakHashMap;

public final class CinemaProjectorRenderer implements BlockEntityRenderer<CinemaProjectorBlockEntity> {
    private static final double APERTURE = 0.075;
    private static final float[] FAN_EDGES = {0.0F, 0.22F, 0.5F, 0.78F, 1.0F};
    private static final float[] FAN_FALLOFF = {0.0F, 0.6F, 1.0F, 0.6F, 0.0F};
    private final Map<CinemaProjectorBlockEntity, Occlusion> occlusionCache = new WeakHashMap<>();

    public CinemaProjectorRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(CinemaProjectorBlockEntity projector, float partialTick, PoseStack poses,
                       MultiBufferSource buffers, int packedLight, int packedOverlay) {
        float intensity = NeoCinemaConfig.CLIENT.projectorBeamIntensity.get().floatValue();
        Level level = projector.getLevel();
        if (level == null || intensity <= 0.0F || !NeoCinemaConfig.CLIENT.enableRendering.get()) {
            return;
        }

        CinemaScreenBlockEntity screen = findScreen(projector);
        BlockPos projectorPos = projector.getBlockPos();
        Direction projectorFacing = projector.getBlockState().getValue(CinemaProjectorBlock.FACING);
        if (screen == null || !CinemaProjectorBlock.canAimAt(projectorPos, projectorFacing, screen)) {
            return;
        }

        var state = screen.getSnapshot();
        if (!state.hasPlayableStream()) {
            return;
        }
        ScreenVideoPlayer player = ClientCinemaManager.INSTANCE.getOrCreatePlayer(screen.getBlockPos());
        if (player.isSuspendedByDistance() || player.uploadAndGetTexture() == null) {
            return;
        }

        Direction screenFacing = screen.getBlockState().getValue(CinemaScreenBlock.FACING);
        CinemaScreenLayout picture = CinemaScreenLayout.canvas(state).fit(state, player.getVideoWidth(), player.getVideoHeight());
        Vec3 lens = CinemaProjectorBlock.lensPosition(projectorPos, projectorFacing);
        Vec3 bottomLeft = picture.worldPoint(screen.getBlockPos(), screenFacing, state.screenWidth(), 0, 0);
        Vec3 bottomRight = picture.worldPoint(screen.getBlockPos(), screenFacing, state.screenWidth(), 1, 0);
        Vec3 topLeft = picture.worldPoint(screen.getBlockPos(), screenFacing, state.screenWidth(), 0, 1);
        Vec3 right = bottomRight.subtract(bottomLeft);
        Vec3 up = topLeft.subtract(bottomLeft);
        Vec3 center = bottomLeft.add(right.scale(0.5)).add(up.scale(0.5));
        long tick = level.getGameTime();
        float end = visibleLength(projector, level, tick, lens, bottomLeft, right, up);
        if (end <= 0.005F) {
            return;
        }

        Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        Vec3 toViewer = camera.getPosition().subtract(lens);
        double distance = Math.min(toViewer.length(), camera.getPosition().distanceTo(center));
        float rangeFade = 1.0F - Mth.clamp((float) ((distance - 64.0) / 32.0), 0.0F, 1.0F);
        if (rangeFade <= 0.0F) {
            return;
        }
        double seconds = (tick % 19200L + partialTick) / 20.0;
        float flutter = 0.94F + 0.035F * Mth.sin((float) (seconds * 11.0))
                + 0.025F * Mth.sin((float) (seconds * 17.0));
        float haze = intensity * rangeFade * flutter;
        Vec3 origin = Vec3.atLowerCornerOf(projectorPos);
        VertexConsumer light = buffers.getBuffer(CinemaRenderTypes.PROJECTION_LIGHT);
        Matrix4f pose = poses.last().pose();

        // Crossed layers fill the volume from the side, above, and below with softly feathered edges.
        Projection projection = new Projection(lens.subtract(origin), bottomLeft.subtract(origin), right, up,
                Vec3.atLowerCornerOf(projectorFacing.getCounterClockWise().getNormal()).scale(APERTURE));
        for (int layer = -1; layer <= 1; layer++) {
            float cross = 0.5F + layer * 0.23F;
            float opacity = haze * (layer == 0 ? 0.034F : 0.020F);
            drawFan(light, pose, projection, cross, end, opacity, false);
            drawFan(light, pose, projection, cross, end, opacity, true);
        }

        Vector3f viewLeft = camera.getLeftVector();
        Vector3f viewUp = camera.getUpVector();
        float front = (float) toViewer.normalize().dot(Vec3.atLowerCornerOf(projectorFacing.getNormal()));
        float glow = haze * Mth.clamp(front * 1.6F, 0.0F, 1.0F);
        drawSpark(light, pose, projection.lens, viewLeft, viewUp, 0.18F, glow * 0.22F);
        drawSpark(light, pose, projection.lens, viewLeft, viewUp, 0.065F, glow * 0.52F);

        drawDust(light, pose, projection, viewLeft, viewUp, projectorPos.asLong(), seconds, end, haze);
    }

    private float visibleLength(CinemaProjectorBlockEntity projector, Level level, long tick,
                                Vec3 lens, Vec3 bottomLeft, Vec3 right, Vec3 up) {
        Occlusion cached = occlusionCache.get(projector);
        if (cached != null && tick >= cached.tick && tick - cached.tick < 5
                && cached.lens.equals(lens) && cached.corner.equals(bottomLeft)
                && cached.right.equals(right) && cached.up.equals(up)) {
            return cached.length;
        }

        float end = unobstructedFraction(level, lens, bottomLeft.add(right.scale(0.5)).add(up.scale(0.5)));
        for (int x = 0; x <= 1; x++) {
            for (int y = 0; y <= 1; y++) {
                Vec3 corner = bottomLeft.add(right.scale(x)).add(up.scale(y));
                end = Math.min(end, unobstructedFraction(level, lens, corner));
            }
        }
        occlusionCache.put(projector, new Occlusion(tick, lens, bottomLeft, right, up, end));
        return end;
    }

    private static float unobstructedFraction(Level level, Vec3 lens, Vec3 target) {
        HitResult hit = level.clip(new ClipContext(lens, target, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, CollisionContext.empty()));
        return hit.getType() == HitResult.Type.MISS ? 1.0F
                : (float) (lens.distanceTo(hit.getLocation()) / lens.distanceTo(target));
    }

    private static void drawFan(VertexConsumer light, Matrix4f pose, Projection projection, float cross,
                                float end, float opacity, boolean vertical) {
        float shoulder = Math.min(0.20F, end * 0.42F);
        float tail = end * 0.76F;
        for (int edge = 0; edge < FAN_EDGES.length - 1; edge++) {
            float u0 = FAN_EDGES[edge];
            float u1 = FAN_EDGES[edge + 1];
            float a0 = opacity * FAN_FALLOFF[edge];
            float a1 = opacity * FAN_FALLOFF[edge + 1];
            Vec3 start0 = projection.point(vertical ? cross : u0, vertical ? u0 : cross, 0.0);
            Vec3 start1 = projection.point(vertical ? cross : u1, vertical ? u1 : cross, 0.0);
            Vec3 finish0 = projection.point(vertical ? cross : u0, vertical ? u0 : cross, 1.0);
            Vec3 finish1 = projection.point(vertical ? cross : u1, vertical ? u1 : cross, 1.0);
            Vec3 shoulder0 = start0.lerp(finish0, shoulder);
            Vec3 shoulder1 = start1.lerp(finish1, shoulder);
            Vec3 tail0 = start0.lerp(finish0, tail);
            Vec3 tail1 = start1.lerp(finish1, tail);
            vertex(light, pose, start0, a0 * 0.3F);
            vertex(light, pose, start1, a1 * 0.3F);
            vertex(light, pose, shoulder1, a1);
            vertex(light, pose, shoulder0, a0);
            vertex(light, pose, shoulder0, a0);
            vertex(light, pose, shoulder1, a1);
            vertex(light, pose, tail1, a1 * 0.45F);
            vertex(light, pose, tail0, a0 * 0.45F);
            vertex(light, pose, tail0, a0 * 0.45F);
            vertex(light, pose, tail1, a1 * 0.45F);
            vertex(light, pose, start1.lerp(finish1, end), 0.0F);
            vertex(light, pose, start0.lerp(finish0, end), 0.0F);
        }
    }

    private static void drawDust(VertexConsumer light, Matrix4f pose, Projection projection, Vector3f viewLeft,
                                 Vector3f viewUp, long seed, double seconds, float end, float intensity) {
        RandomSource random = RandomSource.create(seed);
        int count = Mth.clamp((int) projection.lens.distanceTo(projection.point(0.5, 0.5, 1.0)) * 3, 12, 64);
        for (int i = 0; i < count; i++) {
            double t = 0.035 + random.nextFloat() * 0.9;
            double phase = random.nextFloat() * (2.0 * Math.PI);
            double u = 0.12 + random.nextFloat() * 0.76 + Math.sin(seconds * 0.38 + phase) * 0.045;
            double v = 0.12 + random.nextFloat() * 0.76 + Math.cos(seconds * 0.27 + phase) * 0.055;
            float size = 0.009F + random.nextFloat() * 0.015F;
            float sparkle = 0.07F + random.nextFloat() * 0.15F;
            if (t < end) {
                float twinkle = 0.65F + 0.35F * Mth.sin((float) (seconds * 1.6 + phase));
                drawSpark(light, pose, projection.point(u, v, t), viewLeft, viewUp, size,
                        intensity * sparkle * twinkle * (float) (1.0 - t));
            }
        }
    }

    private static void drawSpark(VertexConsumer light, Matrix4f pose, Vec3 point, Vector3f left, Vector3f up,
                                  float size, float opacity) {
        if (opacity < 1.0F / 255.0F) {
            return;
        }
        Vec3 horizontal = new Vec3(left.x() * size, left.y() * size, left.z() * size);
        Vec3 vertical = new Vec3(up.x() * size, up.y() * size, up.z() * size);
        Vec3[] edges = {point.add(horizontal), point.add(vertical), point.subtract(horizontal), point.subtract(vertical)};
        for (int i = 0; i < edges.length; i++) {
            vertex(light, pose, point, opacity);
            vertex(light, pose, edges[i], 0.0F);
            vertex(light, pose, edges[(i + 1) % edges.length], 0.0F);
            vertex(light, pose, point, opacity);
        }
    }

    private static void vertex(VertexConsumer light, Matrix4f pose, Vec3 pos, float alpha) {
        light.addVertex(pose, (float) pos.x, (float) pos.y, (float) pos.z)
                .setColor(255, 228, 186, Mth.clamp(Math.round(alpha * 255.0F), 0, 255));
    }

    private static @Nullable CinemaScreenBlockEntity findScreen(CinemaProjectorBlockEntity projector) {
        Level level = projector.getLevel();
        BlockPos pos = projector.getScreenPos();
        return level != null && pos != null && level.isLoaded(pos)
                && level.getBlockEntity(pos) instanceof CinemaScreenBlockEntity screen ? screen : null;
    }

    @Override
    public AABB getRenderBoundingBox(CinemaProjectorBlockEntity projector) {
        AABB bounds = new AABB(projector.getBlockPos());
        CinemaScreenBlockEntity screen = findScreen(projector);
        if (screen == null) {
            return bounds;
        }
        var state = screen.getSnapshot();
        Direction facing = screen.getBlockState().getValue(CinemaScreenBlock.FACING);
        CinemaScreenLayout canvas = CinemaScreenLayout.canvas(state);
        Vec3 low = canvas.worldPoint(screen.getBlockPos(), facing, state.screenWidth(), 0, 0);
        Vec3 high = canvas.worldPoint(screen.getBlockPos(), facing, state.screenWidth(), 1, 1);
        return bounds.minmax(new AABB(low, high)).inflate(0.2);
    }

    @Override
    public int getViewDistance() {
        return 160;
    }

    @Override
    public boolean shouldRenderOffScreen(CinemaProjectorBlockEntity projector) {
        return true;
    }

    private record Occlusion(long tick, Vec3 lens, Vec3 corner, Vec3 right, Vec3 up, float length) {
    }

    private record Projection(Vec3 lens, Vec3 corner, Vec3 right, Vec3 up, Vec3 lensRight) {
        Vec3 point(double u, double v, double t) {
            Vec3 start = lens.add(lensRight.scale(2.0 * u - 1.0)).add(0.0, APERTURE * (2.0 * v - 1.0), 0.0);
            return start.lerp(corner.add(right.scale(u)).add(up.scale(v)), t);
        }
    }
}
