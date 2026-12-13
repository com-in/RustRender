package com.rustrender.render;

import com.rustrender.RustRenderMod;
import com.rustrender.config.RustRenderConfig;
import com.rustrender.nativebridge.NativeLoader;
import com.rustrender.nativebridge.NativeRenderer;
import com.rustrender.nativebridge.NativeWindowBridge;
import com.rustrender.shader.ExternalShaderPipeline;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import net.minecraft.client.MinecraftClient;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/**
 * Central client-side facade managing the Vulkan native handle, per-frame synchronization,
 * camera/fog uniform sync, and zero-allocation telemetry readback.
 */
public final class RustRenderBackend {
    private static final RustRenderBackend INSTANCE = new RustRenderBackend();

    private long nativeHandle = 0L;
    private String gpuInfoJson = "{}";

    // Reusable off-heap buffers (zero GC allocation per frame)
    private final FloatBuffer viewMatrixBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer projMatrixBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer telemetryBuf = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()).asFloatBuffer();

    private final long viewMatrixPtr = MemoryUtil.memAddress(viewMatrixBuf);
    private final long projMatrixPtr = MemoryUtil.memAddress(projMatrixBuf);
    private final long telemetryPtr = MemoryUtil.memAddress(telemetryBuf);

    private final ChunkRenderBridge chunkBridge = new ChunkRenderBridge();
    private final EntityRenderBridge entityBridge = new EntityRenderBridge();
    private final ParticleRenderBridge particleBridge = new ParticleRenderBridge();
    private final GuiRenderBridge guiBridge = new GuiRenderBridge();
    private final TextureBridge textureBridge = new TextureBridge();
    private final TerrainMdiRenderer terrainMdi = new TerrainMdiRenderer();
    private boolean initialized = false;

    // Cached latest telemetry for F3 / lightweight mobile HUD overlay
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
    private long frameCounter = 0L;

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

    public String getGpuInfoJson() {
        return gpuInfoJson;
    }

    public ChunkRenderBridge chunks() {
        return chunkBridge;
    }

    public EntityRenderBridge entities() {
        return entityBridge;
    }

    public ParticleRenderBridge particles() {
        return particleBridge;
    }

    public GuiRenderBridge gui() {
        return guiBridge;
    }

    public TextureBridge textures() {
        return textureBridge;
    }

    public synchronized void initialize(long glfwWindow, int width, int height) {
        if (initialized || !RustRenderMod.isEnabled()) {
            return;
        }
        // 1. Always initialize the zero-overhead Rust Native MDI Terrain Engine (zero swapchain fight!)
        terrainMdi.ensureNativeCreated();

        // 2. Attach direct VkSwapchainKHR ONLY on Android/PojavLauncher or when explicitly requested
        // via -Drustrender.vkSwapchain=true (prevents dual WGL+Vulkan swapchain contention on desktop GLFW).
        boolean wantDirectVkSwapchain = NativeLoader.isAndroidEnvironment()
                || Boolean.getBoolean("rustrender.vkSwapchain");
        if (wantDirectVkSwapchain) {
            Path runDir = MinecraftClient.getInstance().runDirectory.toPath();
            String cachePath = runDir.resolve("rustrender_vk_pipeline_cache.bin").toAbsolutePath().toString();

            nativeHandle = NativeWindowBridge.createRendererForWindow(
                    glfwWindow, width, height, cachePath, RustRenderMod.isGreedyMeshing());

            if (nativeHandle != 0L) {
                gpuInfoJson = NativeRenderer.nativeGetGpuInfo(nativeHandle);
                applyConfig(RustRenderMod.config());
                RustRenderMod.LOGGER.info("[RustRender] Direct Vulkan Swapchain initialized: {}", gpuInfoJson);
            } else {
                RustRenderMod.LOGGER.warn("[RustRender] Direct Vulkan Swapchain unavailable; using Rust MDI Terrain Engine.");
            }
        } else {
            RustRenderMod.LOGGER.info("[RustRender] Desktop Hybrid Mode active: Rust Native MDI Terrain Engine + Zero Swapchain Contention.");
        }
        initialized = terrainMdi.isReady() || nativeHandle != 0L;
    }

    public void applyConfig(RustRenderConfig cfg) {
        if (cfg == null) {
            return;
        }
        ExternalShaderPipeline.getInstance().requestReload();
        if (nativeHandle == 0L) {
            return;
        }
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
        if (nativeHandle == 0L) {
            return;
        }
        entityBridge.reset();
        particleBridge.reset();
        guiBridge.reset();
        NativeRenderer.nativeBeginFrame(nativeHandle);
    }

    public void syncCamera(
            double camX, double camY, double camZ,
            Matrix4f viewRotation, Matrix4f projection,
            float fogStart, float fogEnd,
            float fogR, float fogG, float fogB,
            float timeSec, float skyLight) {
        if (nativeHandle == 0L) {
            return;
        }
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
        if (nativeHandle == 0L) {
            return;
        }
        entityBridge.flush(nativeHandle);
        particleBridge.flush(nativeHandle);
        guiBridge.flush(nativeHandle);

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
            frameCounter++;
            if (frameCounter == 60 || frameCounter % 300 == 0) {
                RustRenderMod.LOGGER.info(
                        "[RustRender Telemetry] frame={} | VK_FPS={} (1%_Low={}) | Avg={}ms P99={}ms | Chunks={}/{} | Tris={} | VRAM={}MB ({} allocs)",
                        frameCounter,
                        String.format("%.1f", lastFps),
                        String.format("%.1f", lastOnePctLowFps),
                        String.format("%.3f", lastAvgMs),
                        String.format("%.3f", lastP99Ms),
                        lastDrawnChunks,
                        lastDrawnChunks + lastCulledChunks,
                        lastTriangles,
                        String.format("%.1f", lastVramMb),
                        lastVkAllocs);
            }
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
            RustRenderMod.LOGGER.info("[RustRender] Vulkan backend shut down cleanly.");
        }
    }
}
