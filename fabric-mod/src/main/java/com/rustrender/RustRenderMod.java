package com.rustrender;

import com.rustrender.nativebridge.NativeLoader;
import com.rustrender.render.RustRenderBackend;
import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * RustRender Client Entrypoint for Fabric 1.21.1.
 *
 * Designed for progressive replacement of Minecraft's OpenGL rendering pipeline with
 * a mobile-first Rust + Vulkan backend (Android ARM64 Adreno/Mali, PojavLauncher, Desktop).
 */
public final class RustRenderMod implements ClientModInitializer {
    public static final String MOD_ID = "rustrender";
    public static final Logger LOGGER = LoggerFactory.getLogger("RustRender");

    private static boolean enabled = Boolean.parseBoolean(System.getProperty("rustrender.enabled", "true"));
    private static boolean showHudOverlay = Boolean.parseBoolean(System.getProperty("rustrender.hud", "true"));
    private static boolean greedyMeshing = Boolean.parseBoolean(System.getProperty("rustrender.greedy", "true"));
    private static boolean nativeReady = false;

    @Override
    public void onInitializeClient() {
        LOGGER.info("[RustRender] Initializing Fabric 1.21.1 mobile Vulkan renderer (Android/Pojav={}, enabled={})",
                NativeLoader.isAndroidEnvironment(), enabled);

        if (!enabled) {
            LOGGER.info("[RustRender] Disabled via -Drustrender.enabled=false; running vanilla OpenGL.");
            return;
        }

        nativeReady = NativeLoader.loadNativeLibrary();
        if (!nativeReady) {
            LOGGER.warn("[RustRender] Native library unavailable; falling back safely to vanilla OpenGL.");
            enabled = false;
            return;
        }

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            RustRenderBackend.getInstance().shutdown();
        }, "RustRender-Shutdown"));
    }

    public static boolean isActive() {
        return enabled && nativeReady && RustRenderBackend.getInstance().isInitialized();
    }

    public static boolean isEnabled() {
        return enabled && nativeReady;
    }

    public static boolean isShowHudOverlay() {
        return showHudOverlay;
    }

    public static boolean isGreedyMeshing() {
        return greedyMeshing;
    }
}
