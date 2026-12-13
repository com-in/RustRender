package com.rustrender.neoforge.render;

import com.rustrender.nativebridge.NativeLoader;
import com.rustrender.nativebridge.NativeRenderer;
import com.rustrender.nativebridge.NativeWindowBridge;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.config.RustRenderConfig;
import com.rustrender.neoforge.shader.ExternalShaderPipeline;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

public final class RustRenderBackend {
    private static final RustRenderBackend INSTANCE = new RustRenderBackend();

    private long nativeHandle = 0L;
    private String gpuInfoJson = "{}";

    private final FloatBuffer viewMatrixBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer projMatrixBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer telemetryBuf = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()).asFloatBuffer();

    private final long viewMatrixPtr = MemoryUtil.memAddress(viewMatrixBuf);
    private final long projMatrixPtr = MemoryUtil.memAddress(projMatrixBuf);
    private final long telemetryPtr = MemoryUtil.memAddress(telemetryBuf);

    private final ChunkRenderBridge chunkBridge = new ChunkRenderBridge();
    private final TerrainMdiRenderer terrainMdi = new TerrainMdiRenderer();
    private volatile boolean initialized = false;
    private volatile long capturedWindow = 0L;
    private volatile int capturedWidth = 1280;
    private volatile int capturedHeight = 720;

    public volatile float lastFps;
    public volatile float lastAvgMs;
    public volatile float lastP95Ms;
    public volatile float lastP99Ms;
    public volatile float lastOnePctLowFps;
    public volatile float lastJitterMs;
    public volatile int lastDrawnChunks;
    public volatile int lastCulledChunks;
    public volatile int lastTriangles;
    public volatile float lastVramMb;
    public volatile int lastVkAllocs;

    private RustRenderBackend() {}

    public static RustRenderBackend getInstance() {
        return INSTANCE;
    }

    public boolean isInitialized() {
        return initialized && (terrainMdi.isReady() || nativeHandle != 0L);
    }

    public boolean hasVulkanSwapchain() {
        return nativeHandle != 0L;
    }

    public TerrainMdiRenderer terrainMdi() {
        return terrainMdi;
    }

    public long handle() {
        return nativeHandle;
    }

    public ChunkRenderBridge chunks() {
        return chunkBridge;
    }

    public void recordWindow(long glfwWindow, int width, int height) {
        this.capturedWindow = glfwWindow;
        if (width > 0) this.capturedWidth = width;
        if (height > 0) this.capturedHeight = height;
    }

    public void ensureInitialized() {
        if (!initialized && RustRenderNeoForgeMod.isEnabled()) {
            initialize(this.capturedWindow, this.capturedWidth, this.capturedHeight);
        }
    }

    public synchronized void initialize(long glfwWindow, int width, int height) {
        if (initialized || !RustRenderNeoForgeMod.isEnabled()) return;
        terrainMdi.ensureNativeCreated();

        boolean wantDirectVkSwapchain = NativeLoader.isAndroidEnvironment()
                || Boolean.getBoolean("rustrender.vkSwapchain");
        if (wantDirectVkSwapchain && glfwWindow != 0L) {
            Path runDir = Minecraft.getInstance().gameDirectory.toPath();
            String cachePath = runDir.resolve("rustrender_vk_pipeline_cache.bin").toAbsolutePath().toString();

            nativeHandle = NativeWindowBridge.createRendererForWindow(
                    glfwWindow, width, height, cachePath, RustRenderNeoForgeMod.isGreedyMeshing());
            if (nativeHandle != 0L) {
                gpuInfoJson = NativeRenderer.nativeGetGpuInfo(nativeHandle);
                applyConfig(RustRenderNeoForgeMod.config());
                RustRenderNeoForgeMod.LOGGER.info("[RustRender] NeoForge Vulkan swapchain initialized: {}", gpuInfoJson);
            }
        } else {
            RustRenderNeoForgeMod.LOGGER.info("[RustRender] NeoForge Desktop Hybrid Mode active: 16B Rust MDI Terrain Engine.");
        }
        initialized = terrainMdi.isReady() || nativeHandle != 0L;
    }

    public void applyConfig(RustRenderConfig cfg) {
        if (cfg == null) return;
        ExternalShaderPipeline.getInstance().requestReload();
        if (nativeHandle == 0L) return;
        NativeRenderer.nativeSetGreedyMeshing(nativeHandle, cfg.greedyMeshing);
        NativeRenderer.nativeSetShaderConfig(
                nativeHandle,
                cfg.hasActiveExternalShaderPack(),
                cfg.shadowsEnabled,
                cfg.shadowResolution,
                0.72f,
                cfg.maxShadowDistance * 16.0f,
                0.0f,
                0.0f,
                1.0f,
                1.0f,
                false);
    }

    public void onResize(int width, int height) {
        if (nativeHandle != 0L && width > 0 && height > 0) {
            NativeRenderer.nativeResize(nativeHandle, width, height);
        }
    }

    public void beginFrame() {
        terrainMdi.beginFrame();
        if (nativeHandle != 0L) {
            NativeRenderer.nativeBeginFrame(nativeHandle);
        }
    }

    public void syncCamera(
            double camX, double camY, double camZ,
            Matrix4f viewRotation, Matrix4f projection,
            float fogStart, float fogEnd,
            float fogR, float fogG, float fogB,
            float timeSec, float skyLight) {
        if (nativeHandle == 0L) return;
        viewRotation.get(0, viewMatrixBuf);
        projection.get(0, projMatrixBuf);
        NativeRenderer.nativeSetCameraState(
                nativeHandle,
                camX, camY, camZ,
                viewMatrixPtr, projMatrixPtr,
                fogStart, fogEnd,
                fogR, fogG, fogB,
                timeSec, skyLight);
    }

    public void endFrameAndPresent() {
        if (nativeHandle == 0L) return;
        if (NativeRenderer.nativeEndFrame(nativeHandle, telemetryPtr)) {
            lastFps = telemetryBuf.get(0);
            lastAvgMs = telemetryBuf.get(1);
            lastP95Ms = telemetryBuf.get(3);
            lastP99Ms = telemetryBuf.get(4);
            lastOnePctLowFps = telemetryBuf.get(5);
            lastJitterMs = telemetryBuf.get(6);
            lastDrawnChunks = (int) telemetryBuf.get(7);
            lastCulledChunks = (int) telemetryBuf.get(8);
            lastTriangles = (int) telemetryBuf.get(9);
            lastVramMb = telemetryBuf.get(10);
            lastVkAllocs = (int) telemetryBuf.get(11);
        }
    }

    public synchronized void shutdown() {
        initialized = false;
        ExternalShaderPipeline.getInstance().shutdown();
        terrainMdi.shutdown();
        if (nativeHandle != 0L) {
            long h = nativeHandle;
            nativeHandle = 0L;
            NativeRenderer.nativeDestroy(h);
        }
    }
}
