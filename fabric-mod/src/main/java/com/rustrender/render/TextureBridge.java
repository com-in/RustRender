package com.rustrender.render;

import com.rustrender.nativebridge.NativeRenderer;
import net.minecraft.client.texture.NativeImage;

/**
 * Mirrors Minecraft NativeImage / TextureAtlas / Lightmap uploads into Vulkan 2D images.
 */
public final class TextureBridge {
    public void uploadNativeImage(long nativeHandle, int glTextureId, NativeImage image) {
        if (nativeHandle == 0L || image == null) {
            return;
        }
        int w = image.getWidth();
        int h = image.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        // NativeImage stores RGBA8 pixels in native stb_image memory; pack into a direct buffer cleanly.
        int byteLen = w * h * 4;
        java.nio.ByteBuffer direct = java.nio.ByteBuffer.allocateDirect(byteLen);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int abgr = image.getColor(x, y);
                direct.put((byte) (abgr & 0xFF));
                direct.put((byte) ((abgr >>> 8) & 0xFF));
                direct.put((byte) ((abgr >>> 16) & 0xFF));
                direct.put((byte) ((abgr >>> 24) & 0xFF));
            }
        }
        NativeRenderer.nativeUploadTexture(
                nativeHandle, glTextureId, w, h,
                org.lwjgl.system.MemoryUtil.memAddress(direct), byteLen);
    }

    public void setActiveCoreTextures(long nativeHandle, int blockAtlasId, int lightmapId, int particleAtlasId) {
        if (nativeHandle != 0L) {
            NativeRenderer.nativeSetActiveTextures(nativeHandle, blockAtlasId, lightmapId, particleAtlasId);
        }
    }

    public void removeTexture(long nativeHandle, int glTextureId) {
        if (nativeHandle != 0L) {
            NativeRenderer.nativeRemoveTexture(nativeHandle, glTextureId);
        }
    }
}
