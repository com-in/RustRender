package com.rustrender.render;

import com.rustrender.nativebridge.NativeRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.system.MemoryUtil;

/**
 * Dynamic off-heap 2D GUI / HUD / Font batcher (24-byte GuiVertex layout) with scissor stack sync.
 */
public final class GuiRenderBridge {
    private static final int MAX_VERTICES = 16384;
    private static final int VERTEX_STRIDE = 24;
    private static final int MAX_INDICES = 24576;

    private final ByteBuffer vertexBuf = ByteBuffer.allocateDirect(MAX_VERTICES * VERTEX_STRIDE).order(ByteOrder.nativeOrder());
    private final ByteBuffer indexBuf = ByteBuffer.allocateDirect(MAX_INDICES * 4).order(ByteOrder.nativeOrder());

    private int activeTextureId = 0;
    private int vertexCount = 0;
    private int indexCount = 0;

    public void reset() {
        vertexBuf.clear();
        indexBuf.clear();
        vertexCount = 0;
        indexCount = 0;
        activeTextureId = 0;
    }

    public void pushScissor(long nativeHandle, int x, int y, int width, int height) {
        flush(nativeHandle);
        if (nativeHandle != 0L) {
            NativeRenderer.nativePushGuiScissor(nativeHandle, x, y, width, height);
        }
    }

    public void popScissor(long nativeHandle) {
        flush(nativeHandle);
        if (nativeHandle != 0L) {
            NativeRenderer.nativePopGuiScissor(nativeHandle);
        }
    }

    public void pushQuad(
            long nativeHandle,
            int textureId,
            float x0, float y0, float x1, float y1,
            float u0, float v0, float u1, float v1,
            int rgba, int modeFlags) {
        if (vertexCount > 0 && textureId != activeTextureId) {
            flush(nativeHandle);
        }
        if (vertexCount + 4 > MAX_VERTICES || indexCount + 6 > MAX_INDICES) {
            flush(nativeHandle);
        }
        activeTextureId = textureId;
        int base = vertexCount;
        putVertex(x0, y0, u0, v0, rgba, modeFlags);
        putVertex(x1, y0, u1, v0, rgba, modeFlags);
        putVertex(x1, y1, u1, v1, rgba, modeFlags);
        putVertex(x0, y1, u0, v1, rgba, modeFlags);

        indexBuf.putInt(base);
        indexBuf.putInt(base + 1);
        indexBuf.putInt(base + 2);
        indexBuf.putInt(base);
        indexBuf.putInt(base + 2);
        indexBuf.putInt(base + 3);
        indexCount += 6;
    }

    private void putVertex(float x, float y, float u, float v, int rgba, int mode) {
        vertexBuf.putFloat(x);
        vertexBuf.putFloat(y);
        vertexBuf.putFloat(u);
        vertexBuf.putFloat(v);
        vertexBuf.putInt(rgba);
        vertexBuf.putInt(mode);
        vertexCount++;
    }

    public void flush(long nativeHandle) {
        if (nativeHandle == 0L || vertexCount == 0 || indexCount == 0) {
            reset();
            return;
        }
        NativeRenderer.nativeSubmitGuiBatch(
                nativeHandle,
                activeTextureId,
                MemoryUtil.memAddress(vertexBuf), vertexCount,
                MemoryUtil.memAddress(indexBuf), indexCount);
        reset();
    }
}
