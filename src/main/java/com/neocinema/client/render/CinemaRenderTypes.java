package com.neocinema.client.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.Util;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

import java.util.function.Function;

abstract class CinemaRenderTypes extends RenderType {
    private static final Function<ResourceLocation, RenderType> VIDEO = Util.memoize(texture -> create(
            "neocinema_video", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_EYES_SHADER)
                    .setTextureState(new TextureStateShard(texture, true, false))
                    .createCompositeState(false)));

    static final RenderType PROJECTION_LIGHT = create(
            "neocinema_projection_light", DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 8192,
            CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false));

    private CinemaRenderTypes(String name, VertexFormat format, VertexFormat.Mode mode, int bufferSize,
                              boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
        super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
    }

    static RenderType video(ResourceLocation texture) {
        return VIDEO.apply(texture);
    }
}
