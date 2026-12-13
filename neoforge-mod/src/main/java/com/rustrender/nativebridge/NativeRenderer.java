package com.rustrender.nativebridge;

/**
 * Shared JNI binding to `rustrender-jni` (`librustrender_jni.so` / `rustrender_jni.dll`).
 * Identical class & method signature as Fabric so ONE native binary works across both loaders!
 */
public final class NativeRenderer {
    private NativeRenderer() {}

    public static native long nativeInitHeadless(int width, int height, String cachePath, boolean greedyMeshing);
    public static native long nativeInitWin32(long hwnd, long hinstance, int width, int height, String cachePath, boolean greedyMeshing);
    public static native long nativeInitAndroid(long aNativeWindowPtr, int width, int height, String cachePath, boolean greedyMeshing);
    public static native long nativeInitAndroidSurface(Object androidSurface, int width, int height, String cachePath, boolean greedyMeshing);
    public static native long nativeInitXlib(long displayPtr, long windowId, int width, int height, String cachePath, boolean greedyMeshing);
    public static native void nativeResize(long handle, int width, int height);
    public static native void nativeDestroy(long handle);
    public static native String nativeGetGpuInfo(long handle);

    public static native void nativeBeginFrame(long handle);
    public static native boolean nativeEndFrame(long handle, long outTelemetryFloatPtr);

    public static native void nativeSetCameraState(
            long handle,
            double camX, double camY, double camZ,
            long viewMat16Ptr, long projMat16Ptr,
            float fogStart, float fogEnd,
            float fogR, float fogG, float fogB,
            float timeSec, float skyLightFactor);

    public static native void nativeUploadTexture(long handle, int texId, int width, int height, long rgbaPtr, int byteLen);
    public static native void nativeRemoveTexture(long handle, int texId);
    public static native void nativeSetActiveTextures(long handle, int blockAtlasId, int lightmapId, int particleAtlasId);

    public static native void nativeUploadChunkMesh(
            long handle, int sx, int sy, int sz, int layer,
            long vertexPtr, int vertexCount, long indexPtr, int indexCount);
    public static native long nativeMeshAndUploadSection(
            long handle, int sx, int sy, int sz, long voxelCellsPtr, int cellCount);
    public static native long nativeMeshAndUploadBatch(
            long handle, long coordsIntPtr, long cellsPtrsLongPtr, int sectionCount);
    public static native void nativeRemoveChunkSection(long handle, int sx, int sy, int sz);

    public static native void nativeSubmitEntityBatch(
            long handle, int texId,
            float offsetX, float offsetY, float offsetZ, float alphaCutoff,
            float overlayR, float overlayG, float overlayB, float overlayA,
            long vertexPtr, int vertexCount, long indexPtr, int indexCount);
    public static native void nativeSubmitParticles(
            long handle, long vertexPtr, int vertexCount, long indexPtr, int indexCount);
    public static native void nativeSubmitGuiBatch(
            long handle, int texId, long vertexPtr, int vertexCount, long indexPtr, int indexCount);
    public static native void nativePushGuiScissor(long handle, int x, int y, int width, int height);
    public static native void nativePopGuiScissor(long handle);

    public static native void nativeSetShaderConfig(
            long handle,
            boolean enabled,
            boolean shadowsEnabled,
            int shadowResolution,
            float shadowStrength,
            float shadowDistance,
            float waterWaveAmp,
            float foliageWaveAmp,
            float exposure,
            float saturation,
            boolean acesTonemap);
    public static native void nativeSetGreedyMeshing(long handle, boolean enabled);

    // --- v0.5 Real-Game Rust Native MDI Terrain Engine ---
    public static native long nativeMdiCreate(int capacityQuads);
    public static native void nativeMdiDestroy(long mdiHandle);
    public static native int nativeMdiStageLayer(
            long mdiHandle, int sx, int sy, int sz, int layerId, long srcVertPtr, int quadCount);
    public static native void nativeMdiRemoveSection(long mdiHandle, int sx, int sy, int sz);
    public static native void nativeMdiClearAll(long mdiHandle);
    public static native void nativeMdiSetVisibleSections(long mdiHandle, long packedXyzPtr, int sectionCount);
    public static native int nativeMdiDrainUploads(
            long mdiHandle, long persistentArenaPtr, long arenaByteCapacity, long fallbackMetaPtr, int maxUploads);
    public static native int nativeMdiEvictOutOfRange(
            long mdiHandle, double camX, double camY, double camZ, double maxHorizDist);
    public static native long nativeMdiGetLayerRevision(long mdiHandle, int layerId);
    public static native int nativeMdiBuildDraws(
            long mdiHandle, int layerId,
            double camX, double camY, double camZ,
            int anchorX, int anchorY, int anchorZ,
            long mvpMatPtr, long outCmdsPtr, long outOffsetsPtr,
            int maxDraws, long outStatsPtr);

    // --- v0.8 Native OpenGL Interception, State Sync & Translation Layer ---
    public static native long nativeGlCompatSharedStatePtr();
    public static native long nativeGlCompatWrapProc(String symbolName, long realAddr);
    public static native void nativeGlCompatReportUnsupported(String symbolName);
    public static native String nativeGlCompatGetSummary();
}
