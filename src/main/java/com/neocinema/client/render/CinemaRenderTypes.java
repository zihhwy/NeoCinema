package com.neocinema.client.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.neocinema.NeoCinemaMod;
import net.minecraft.Util;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

import java.util.function.Function;

public abstract class CinemaRenderTypes extends RenderType {
    private static final ResourceLocation VIDEO_SHADER_ID =
            ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "cinema_video");
    private static final ResourceLocation PROJECTION_SHADER_ID =
            ResourceLocation.fromNamespaceAndPath(NeoCinemaMod.MOD_ID, "projector_volume");
    private static @Nullable ShaderInstance videoShader;
    private static @Nullable ShaderInstance projectionShader;
    private static final ShaderStateShard VIDEO_SHADER = new ShaderStateShard(
            () -> videoShader != null ? videoShader : GameRenderer.getRendertypeEyesShader());
    private static final Function<ResourceLocation, RenderType> VIDEO = Util.memoize(texture -> create(
            "neocinema_video", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536,
            CompositeState.builder()
                    .setShaderState(VIDEO_SHADER)
                    .setTextureState(new TextureStateShard(texture, true, false))
                    .createCompositeState(false)));

    static final RenderType PROJECTION_VOLUME = create(
            "neocinema_projection_volume", DefaultVertexFormat.POSITION, VertexFormat.Mode.QUADS, 384,
            CompositeState.builder()
                    .setShaderState(new ShaderStateShard(CinemaRenderTypes::projectionShader))
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setDepthTestState(NO_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    static final RenderType PROJECTION_LIGHT = create(
            "neocinema_projection_light", DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 8192,
            CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    private static final RenderType COMPATIBLE_PROJECTION_LIGHT = create(
            "neocinema_projection_light_compatible", DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 4096,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_LIGHTNING_SHADER)
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    private CinemaRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                              boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
        super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
    }

    public static void registerShaders(RegisterShadersEvent event) {
        videoShader = null;
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(), VIDEO_SHADER_ID,
                    DefaultVertexFormat.NEW_ENTITY), shader -> videoShader = shader);
        } catch (IOException exception) {
            NeoCinemaMod.LOGGER.warn("[NeoCinema] Video resampling shader unavailable. Using bilinear filtering.", exception);
        }
        projectionShader = null;
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(), PROJECTION_SHADER_ID,
                    DefaultVertexFormat.POSITION), shader -> projectionShader = shader);
        } catch (IOException exception) {
            NeoCinemaMod.LOGGER.warn("[NeoCinema] Projector volume shader unavailable.", exception);
        }
    }

    static @Nullable ShaderInstance projectionShader() {
        return projectionShader;
    }

    static RenderType video(ResourceLocation texture) {
        return ShaderPackCompatibility.isActive() ? RenderType.entitySolid(texture) : VIDEO.apply(texture);
    }

    static RenderType projectionLight(boolean compatible) {
        return compatible ? COMPATIBLE_PROJECTION_LIGHT : PROJECTION_LIGHT;
    }
}
