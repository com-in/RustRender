package com.rustrender.render;

import com.rustrender.nativebridge.NativeRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.system.MemoryUtil;

/**
 * Dynamic off-heap vertex collector for Particles (28-byte ParticleVertex layout).
 */
public final class ParticleRenderBridge {
    private static final int MAX_VERTICES = 16384;
    private static final int VERTEX_STRIDE = 28;
    private static final int MAX_INDICES = 24576;

    private final ByteBuffer vertexBuf = ByteBuffer.allocateDirect(MAX_VERTICES * VERTEX_STRIDE).order(ByteOrder.nativeOrder());
    private final ByteBuffer indexBuf = ByteBuffer.allocateDirect(MAX_INDICES * 4).order(ByteOrder.nativeOrder());
    private int vertexCount = 0;
    private int indexCount = 0;

    public void reset() {
        vertexBuf.clear();
        indexBuf.clear();
        vertexCount = 0;
        indexCount = 0;
    }

    public void pushBillboardQuad(
            long nativeHandle,
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            int rgba, int packedLight) {
        if (vertexCount + 4 > MAX_VERTICES || indexCount + 6 > MAX_INDICES) {
            flush(nativeHandle);
        }
        int base = vertexCount;
        putVertex(x0, y0, z0, u0, v0, rgba, packedLight);
        putVertex(x1, y1, z1, u1, v1, rgba, packedLight);
        putVertex(x2, y2, z2, u2, v2, rgba, packedLight);
        putVertex(x3, y3, z3, u3, v3, rgba, packedLight);

        indexBuf.putInt(base);
        indexBuf.putInt(base + 1);
        indexBuf.putInt(base + 2);
        indexBuf.putInt(base);
        indexBuf.putInt(base + 2);
        indexBuf.putInt(base + 3);
        indexCount += 6;
    }

    private void putVertex(float x, float y, float z, float u, float v, int rgba, int light) {
        vertexBuf.putFloat(x);
        vertexBuf.putFloat(y);
        vertexBuf.putFloat(z);
        vertexBuf.putFloat(u);
        vertexBuf.putFloat(v);
        vertexBuf.putInt(rgba);
        vertexBuf.putInt(light);
        vertexCount++;
    }

    public void flush(long nativeHandle) {
        if (nativeHandle == 0L || vertexCount == 0 || indexCount == 0) {
            reset();
            return;
        }
        NativeRenderer.nativeSubmitParticles(
                nativeHandle,
                MemoryUtil.memAddress(vertexBuf), vertexCount,
                MemoryUtil.memAddress(indexBuf), indexCount);
        reset();
    }
}
