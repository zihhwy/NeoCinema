package com.neocinema.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL30C;

import java.util.LinkedHashMap;
import java.util.Map;

public final class CinemaProjectorVolume {
    static final double APERTURE = 0.075;
    private static final Map<BlockPos, Beam> VISIBLE = new LinkedHashMap<>();
    private static TextureTarget sceneDepth;

    private CinemaProjectorVolume() {
    }

    static void queue(BlockPos projector, Vec3 lens, Vec3 corner, Vec3 width, Vec3 height,
                      Direction screenFacing, float lengthFraction, float intensity) {
        VISIBLE.put(projector, new Beam(lens, corner, width, height, screenFacing, lengthFraction, intensity));
    }

    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES || VISIBLE.isEmpty()) {
            return;
        }
        try {
            ShaderInstance shader = CinemaRenderTypes.projectionShader();
            RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
            // Shader packs own their framebuffer. The depth copy below is for Minecraft's main target.
            if (shader == null || ShaderPackCompatibility.isActive() || main.getDepthTextureId() <= 0
                    || GlStateManager._getInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING) != main.frameBufferId) {
                return;
            }

            copySceneDepth(main);
            shader.setSampler("SceneDepth", sceneDepth.getDepthTextureId());
            shader.safeGetUniform("ViewportSize").set((float) main.viewWidth, (float) main.viewHeight);
            shader.safeGetUniform("InverseProjection").set(new Matrix4f(RenderSystem.getProjectionMatrix()).invert());

            Vec3 camera = event.getCamera().getPosition();
            try (ByteBufferBuilder storage = new ByteBufferBuilder(384)) {
                for (Beam beam : VISIBLE.values()) {
                    draw(shader, storage, beam, camera);
                }
            }
        } finally {
            VISIBLE.clear();
        }
    }

    private static void copySceneDepth(RenderTarget main) {
        int readFramebuffer = GlStateManager._getInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        try {
            if (sceneDepth == null) {
                sceneDepth = new TextureTarget(main.width, main.height, true, Minecraft.ON_OSX);
            } else if (sceneDepth.width != main.width || sceneDepth.height != main.height) {
                sceneDepth.resize(main.width, main.height, Minecraft.ON_OSX);
            }
            if (main.isStencilEnabled() && !sceneDepth.isStencilEnabled()) {
                sceneDepth.enableStencil();
            }
            sceneDepth.copyDepthFrom(main);
        } finally {
            main.bindWrite(true);
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFramebuffer);
        }
    }

    public static void clear() {
        VISIBLE.clear();
        if (sceneDepth != null) {
            sceneDepth.destroyBuffers();
            sceneDepth = null;
        }
    }

    private static void draw(ShaderInstance shader, ByteBufferBuilder storage, Beam beam, Vec3 camera) {
        Vec3 right = Vec3.atLowerCornerOf(beam.screenFacing.getCounterClockWise().getNormal());
        Vec3 forward = Vec3.atLowerCornerOf(beam.screenFacing.getOpposite().getNormal());
        Vec3 centerFromLens = beam.corner.add(beam.width.scale(0.5)).add(beam.height.scale(0.5)).subtract(beam.lens);
        Vec3 lens = beam.lens.subtract(camera);
        setVector(shader, "LensPosition", lens);
        setVector(shader, "RightAxis", right);
        setVector(shader, "ForwardAxis", forward);
        shader.safeGetUniform("ScreenCenter").set((float) centerFromLens.dot(right),
                (float) centerFromLens.y, (float) centerFromLens.dot(forward));
        shader.safeGetUniform("BeamShape").set((float) (beam.width.length() * 0.5),
                (float) (beam.height.length() * 0.5), (float) APERTURE, beam.lengthFraction);
        shader.safeGetUniform("BeamStrength").set(beam.intensity);

        Vec3 halfLensWidth = right.scale(APERTURE);
        Vec3 bottom = lens.add(0.0, -APERTURE, 0.0);
        Vec3 top = lens.add(0.0, APERTURE, 0.0);
        Vec3 screenCorner = beam.corner.subtract(camera);
        Vec3[] near = {bottom.subtract(halfLensWidth), bottom.add(halfLensWidth),
                top.add(halfLensWidth), top.subtract(halfLensWidth)};
        Vec3[] far = {screenCorner, screenCorner.add(beam.width),
                screenCorner.add(beam.width).add(beam.height), screenCorner.add(beam.height)};
        for (int i = 0; i < far.length; i++) {
            far[i] = near[i].lerp(far[i], beam.lengthFraction);
        }

        // Inward winding draws just the ray's exit face, even with the camera inside the beam.
        BufferBuilder vertices = new BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        quad(vertices, near[0], near[3], near[2], near[1]);
        quad(vertices, far[0], far[1], far[2], far[3]);
        for (int i = 0; i < near.length; i++) {
            int next = (i + 1) % near.length;
            quad(vertices, near[i], near[next], far[next], far[i]);
        }
        CinemaRenderTypes.PROJECTION_VOLUME.draw(vertices.buildOrThrow());
    }

    private static void setVector(ShaderInstance shader, String name, Vec3 vector) {
        shader.safeGetUniform(name).set((float) vector.x, (float) vector.y, (float) vector.z);
    }

    private static void quad(BufferBuilder vertices, Vec3 a, Vec3 b, Vec3 c, Vec3 d) {
        vertices.addVertex((float) a.x, (float) a.y, (float) a.z);
        vertices.addVertex((float) b.x, (float) b.y, (float) b.z);
        vertices.addVertex((float) c.x, (float) c.y, (float) c.z);
        vertices.addVertex((float) d.x, (float) d.y, (float) d.z);
    }

    private record Beam(Vec3 lens, Vec3 corner, Vec3 width, Vec3 height, Direction screenFacing,
                        float lengthFraction, float intensity) {
    }
}
