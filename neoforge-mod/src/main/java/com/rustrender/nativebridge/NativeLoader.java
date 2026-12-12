package com.rustrender.nativebridge;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Cross-platform native loader for NeoForge 1.21.1 (Windows x64, Linux x64, Android ARM64 / PojavLauncher).
 */
public final class NativeLoader {
    private static volatile boolean loaded = false;

    private NativeLoader() {}

    public static boolean isAndroidEnvironment() {
        String vendor = System.getProperty("java.vendor", "").toLowerCase(Locale.ROOT);
        String vm = System.getProperty("java.vm.name", "").toLowerCase(Locale.ROOT);
        if (vendor.contains("android") || vm.contains("dalvik") || vm.contains("art")) {
            return true;
        }
        if (System.getenv("POJAV_RENDERER") != null
                || System.getenv("POJAV_NATIVEDIR") != null
                || System.getenv("FCL_NATIVEDIR") != null
                || System.getenv("ZALITH_DIR") != null) {
            return true;
        }
        return new File("/system/build.prop").exists();
    }

    public static synchronized boolean loadNativeLibrary() {
        if (loaded) return true;
        try {
            System.loadLibrary("rustrender_jni");
            loaded = true;
            RustRenderNeoForgeMod.LOGGER.info("[RustRender] Loaded rustrender_jni from java.library.path");
            return true;
        } catch (UnsatisfiedLinkError ignored) {}

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean android = isAndroidEnvironment();

        String resourcePath;
        String fileName;
        if (android || arch.contains("aarch64") || arch.contains("arm64")) {
            resourcePath = "/natives/android-arm64/librustrender_jni.so";
            fileName = "librustrender_jni.so";
        } else if (os.contains("win")) {
            resourcePath = "/natives/desktop/rustrender_jni.dll";
            fileName = "rustrender_jni.dll";
        } else {
            resourcePath = "/natives/desktop/librustrender_jni.so";
            fileName = "librustrender_jni.so";
        }

        try (InputStream in = NativeLoader.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                RustRenderNeoForgeMod.LOGGER.error("[RustRender] Bundled native not found at {}", resourcePath);
                return false;
            }
            Path extractDir = Path.of(System.getProperty("java.io.tmpdir"), "rustrender-natives");
            Files.createDirectories(extractDir);
            Path target = extractDir.resolve(fileName);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            target.toFile().setExecutable(true);
            System.load(target.toAbsolutePath().toString());
            loaded = true;
            RustRenderNeoForgeMod.LOGGER.info("[RustRender] Loaded extracted native library: {}", target);
            return true;
        } catch (IOException | UnsatisfiedLinkError e) {
            RustRenderNeoForgeMod.LOGGER.error("[RustRender] Failed to load native {}", resourcePath, e);
            return false;
        }
    }
}
