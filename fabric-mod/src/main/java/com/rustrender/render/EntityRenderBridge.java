package com.rustrender.render;

import com.rustrender.nativebridge.NativeRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.system.MemoryUtil;

/**
 * Dynamic off-heap vertex collector for Entities and BlockEntities (32-byte EntityVertex layout).
 */
public final class EntityRenderBridge {
    private static final int MAX_VERTICES = 32768;
    private static final int VERTEX_STRIDE = 32;
    private static final int MAX_INDICES = 49152;

    private final ByteBuffer vertexBuf = ByteBuffer.allocateDirect(MAX_VERTICES * VERTEX_STRIDE).order(ByteOrder.nativeOrder());
    private final ByteBuffer indexBuf = ByteBuffer.allocateDirect(MAX_INDICES * 4).order(ByteOrder.nativeOrder());

    private int activeTextureId = 0;
    private float offsetX, offsetY, offsetZ, alphaCutoff;
    private float ovR, ovG, ovB, ovA;
    private int vertexCount = 0;
    private int indexCount = 0;

    public void reset() {
        vertexBuf.clear();
        indexBuf.clear();
        vertexCount = 0;
        indexCount = 0;
    }

    public void beginBatch(
            long nativeHandle,
            int textureId,
            float ox, float oy, float oz,
            float alphaCutoff,
            float ovR, float ovG, float ovB, float ovA) {
        if (vertexCount > 0 && (textureId != activeTextureId || ox != offsetX || oy != offsetY || oz != offsetZ || ovA != this.ovA)) {
            flush(nativeHandle);
        }
        this.activeTextureId = textureId;
        this.offsetX = ox;
        this.offsetY = oy;
        this.offsetZ = oz;
        this.alphaCutoff = alphaCutoff;
        this.ovR = ovR;
        this.ovG = ovG;
        this.ovB = ovB;
        this.ovA = ovA;
    }

    public void pushQuad(
            long nativeHandle,
            float x0, float y0, float z0, float u0, float v0,
            float x1, float y1, float z1, float u1, float v1,
            float x2, float y2, float z2, float u2, float v2,
            float x3, float y3, float z3, float u3, float v3,
            int rgba, int packedNormal, int packedLight) {
        if (vertexCount + 4 > MAX_VERTICES || indexCount + 6 > MAX_INDICES) {
            flush(nativeHandle);
        }
        int base = vertexCount;
        putVertex(x0, y0, z0, u0, v0, rgba, packedNormal, packedLight);
        putVertex(x1, y1, z1, u1, v1, rgba, packedNormal, packedLight);
        putVertex(x2, y2, z2, u2, v2, rgba, packedNormal, packedLight);
        putVertex(x3, y3, z3, u3, v3, rgba, packedNormal, packedLight);

        indexBuf.putInt(base);
        indexBuf.putInt(base + 1);
        indexBuf.putInt(base + 2);
        indexBuf.putInt(base);
        indexBuf.putInt(base + 2);
        indexBuf.putInt(base + 3);
        indexCount += 6;
    }

    private void putVertex(float x, float y, float z, float u, float v, int rgba, int normal, int light) {
        vertexBuf.putFloat(x);
        vertexBuf.putFloat(y);
        vertexBuf.putFloat(z);
        vertexBuf.putFloat(u);
        vertexBuf.putFloat(v);
        vertexBuf.putInt(rgba);
        vertexBuf.putInt(normal);
        vertexBuf.putInt(light);
        vertexCount++;
    }

    public void flush(long nativeHandle) {
        if (nativeHandle == 0L || vertexCount == 0 || indexCount == 0) {
            reset();
            return;
        }
        NativeRenderer.nativeSubmitEntityBatch(
                nativeHandle,
                activeTextureId,
                offsetX, offsetY, offsetZ, alphaCutoff,
                ovR, ovG, ovB, ovA,
                MemoryUtil.memAddress(vertexBuf), vertexCount,
                MemoryUtil.memAddress(indexBuf), indexCount);
        reset();
    }
}
