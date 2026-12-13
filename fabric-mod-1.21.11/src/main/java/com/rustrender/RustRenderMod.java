package com.rustrender;

import com.rustrender.config.RustRenderConfig;
import com.rustrender.nativebridge.NativeLoader;
import com.rustrender.render.RustRenderBackend;
import java.nio.file.Path;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * RustRender Client Entrypoint for Fabric 1.21.11 (PC + Android ARM64).
 */
public final class RustRenderMod implements ClientModInitializer {
    public static final String MOD_ID = "rustrender";
    public static final Logger LOGGER = LoggerFactory.getLogger("RustRender");

    private static Path configPath;
    private static RustRenderConfig config = new RustRenderConfig();
    private static boolean nativeReady = false;

    @Override
    public void onInitializeClient() {
        configPath = FabricLoader.getInstance().getConfigDir().resolve("rustrender.json");
        config = RustRenderConfig.load(configPath);

        if (System.getProperty("rustrender.enabled") != null) {
            config.vulkanEnabled = Boolean.parseBoolean(System.getProperty("rustrender.enabled"));
        }
        if (System.getProperty("rustrender.greedy") != null) {
            config.greedyMeshing = Boolean.parseBoolean(System.getProperty("rustrender.greedy"));
        }

        LOGGER.info("[RustRender] Initializing Fabric 1.21.11 renderer (Android={}, ExternalShader={})",
                NativeLoader.isAndroidEnvironment(), config.selectedShaderPack);

        if (!config.vulkanEnabled) {
            return;
        }
        nativeReady = NativeLoader.loadNativeLibrary();
        if (!nativeReady) {
            LOGGER.warn("[RustRender] Native library unavailable; falling back safely to vanilla rendering.");
            return;
        }

        Runtime.getRuntime().addShutdownHook(new Thread(
                () -> RustRenderBackend.getInstance().shutdown(),
                "RustRender-1.21.11-Shutdown"));
    }

    public static RustRenderConfig config() {
        return config;
    }

    public static void updateAndSaveConfig(RustRenderConfig updated) {
        config = updated.copy();
        if (configPath != null) {
            config.save(configPath);
        }
    }

    public static boolean isActive() {
        return config.vulkanEnabled && nativeReady && RustRenderBackend.getInstance().isInitialized();
    }

    public static boolean isEnabled() {
        return config.vulkanEnabled && nativeReady;
    }

    public static boolean isGreedyMeshing() {
        return config.greedyMeshing;
    }
}
