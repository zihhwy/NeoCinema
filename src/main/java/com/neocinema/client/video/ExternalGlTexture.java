package com.neocinema.client.video;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Lightweight zero-copy TextureManager wrapper around an OpenGL texture ID owned by an external engine
 * (such as WATERMeDIA 3.0's GLEngine). Avoids CPU readback and avoids deleting the external engine's GL texture.
 */
public final class ExternalGlTexture extends AbstractTexture {
    public void bindExternalId(int glTextureId) {
        this.id = glTextureId;
    }

    @Override
    public void load(ResourceManager resourceManager) {
        // No-op: OpenGL texture is allocated and updated directly by WATERMeDIA GLEngine
    }

    @Override
    public int getId() {
        return this.id;
    }

    @Override
    public void releaseId() {
        // Do not call glDeleteTextures; lifecycle belongs to WATERMeDIA GLEngine
        this.id = -1;
    }

    @Override
    public void close() {
        this.id = -1;
    }
}
