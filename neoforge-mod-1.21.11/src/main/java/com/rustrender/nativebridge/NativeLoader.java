package com.rustrender.nativebridge;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

public final class NativeLoader {
    private static volatile boolean loaded = false;

    private NativeLoader() {}

    public static boolean isAndroidEnvironment() {
        String runtime = System.getProperty("java.runtime.name", "").toLowerCase(Locale.ROOT);
        String vendor = System.getProperty("java.vendor", "").toLowerCase(Locale.ROOT);
        return runtime.contains("android")
                || vendor.contains("android")
                || System.getenv("POJAV_RENDERER") != null
                || System.getenv("ANDROID_ROOT") != null;
    }

    public static synchronized boolean loadNativeLibrary() {
        if (loaded) return true;

        String explicit = System.getProperty("rustrender.nativePath");
        if (explicit != null && !explicit.isBlank()) {
            try {
                System.load(explicit);
                loaded = true;
                return true;
            } catch (UnsatisfiedLinkError e) {
                RustRenderNeoForgeMod.LOGGER.error("[RustRender] Failed to load explicit native path {}", explicit, e);
            }
        }

        try {
            System.loadLibrary("rustrender_jni");
            loaded = true;
            RustRenderNeoForgeMod.LOGGER.info("[RustRender] Loaded rustrender_jni from java.library.path");
            return true;
        } catch (UnsatisfiedLinkError ignored) {}

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String resourcePath;
        String fileName;

        if (isAndroidEnvironment() || arch.contains("aarch64") || arch.contains("arm64")) {
            fileName = "librustrender_jni.so";
            resourcePath = "/natives/android-arm64/" + fileName;
        } else if (os.contains("win")) {
            fileName = "rustrender_jni.dll";
            resourcePath = "/natives/desktop/" + fileName;
        } else {
            fileName = "librustrender_jni.so";
            resourcePath = "/natives/desktop/" + fileName;
        }

        try (InputStream is = NativeLoader.class.getResourceAsStream(resourcePath)) {
            if (is == null) {
                RustRenderNeoForgeMod.LOGGER.error("[RustRender] Bundled native not found at {}", resourcePath);
                return false;
            }
            Path tempDir = Files.createTempDirectory("rustrender-native-");
            tempDir.toFile().deleteOnExit();
            Path target = tempDir.resolve(fileName);
            Files.copy(is, target, StandardCopyOption.REPLACE_EXISTING);
            target.toFile().deleteOnExit();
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
