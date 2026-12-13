package com.rustrender.neoforge.render;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.config.RustRenderConfig;
import com.rustrender.nativebridge.NativeLoader;
import com.rustrender.nativebridge.NativeRenderer;
import com.rustrender.nativebridge.NativeWindowBridge;
import com.rustrender.neoforge.shader.ExternalShaderPipeline;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import org.lwjgl.system.MemoryUtil;

/**
 * Central client-side facade for RustRender 1.21.11 managing native Vulkan/JNI resources,
 * GL compatibility state, and external shader pipeline lifecycle.
 */
public final class RustRenderBackend {
    private static final RustRenderBackend INSTANCE = new RustRenderBackend();

    private long nativeHandle = 0L;
    private volatile boolean initialized = false;
    private volatile long capturedWindow = 0L;
    private volatile int capturedWidth = 1280;
    private volatile int capturedHeight = 720;

    private final FloatBuffer telemetryBuf = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final long telemetryPtr = MemoryUtil.memAddress(telemetryBuf);

    private RustRenderBackend() {}

    public static RustRenderBackend getInstance() {
        return INSTANCE;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public boolean hasVulkanSwapchain() {
        return nativeHandle != 0L;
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

        boolean wantDirectVkSwapchain = NativeLoader.isAndroidEnvironment()
                || Boolean.getBoolean("rustrender.vkSwapchain");
        if (wantDirectVkSwapchain && glfwWindow != 0L) {
            Path runDir = Minecraft.getInstance().gameDirectory.toPath();
            String cachePath = runDir.resolve("rustrender_vk_pipeline_cache.bin").toAbsolutePath().toString();
            nativeHandle = NativeWindowBridge.createRendererForWindow(
                    glfwWindow, width, height, cachePath, RustRenderNeoForgeMod.isGreedyMeshing());
            if (nativeHandle != 0L) {
                applyConfig(RustRenderNeoForgeMod.config());
                RustRenderNeoForgeMod.LOGGER.info("[RustRender 1.21.11] Direct Vulkan swapchain initialized.");
            }
        } else {
            RustRenderNeoForgeMod.LOGGER.info("[RustRender 1.21.11] Blaze3D Hybrid + Rust GL-Compat active ({}).",
                    RustRenderGlCompat.getSummary());
        }
        initialized = true;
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
        if (nativeHandle != 0L) {
            NativeRenderer.nativeBeginFrame(nativeHandle);
        }
    }

    public void endFrameAndPresent() {
        if (nativeHandle != 0L) {
            NativeRenderer.nativeEndFrame(nativeHandle, telemetryPtr);
        }
    }

    public synchronized void shutdown() {
        initialized = false;
        ExternalShaderPipeline.getInstance().shutdown();
        if (nativeHandle != 0L) {
            long h = nativeHandle;
            nativeHandle = 0L;
            NativeRenderer.nativeDestroy(h);
        }
    }
}
