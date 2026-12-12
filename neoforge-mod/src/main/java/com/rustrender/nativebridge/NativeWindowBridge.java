package com.rustrender.nativebridge;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.lang.reflect.Method;
import java.util.Locale;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWNativeX11;

public final class NativeWindowBridge {
    private NativeWindowBridge() {}

    public static long createRendererForWindow(
            long glfwWindowHandle, int width, int height, String cachePath, boolean greedy) {
        if (NativeLoader.isAndroidEnvironment()) {
            long handle = tryCreatePojavAndroidRenderer(width, height, cachePath, greedy);
            if (handle != 0L) return handle;
            return NativeRenderer.nativeInitHeadless(width, height, cachePath, greedy);
        }

        String surfaceMode = System.getProperty("rustrender.surface", "auto").toLowerCase(Locale.ROOT);
        if ("headless".equals(surfaceMode) || "auto".equals(surfaceMode)) {
            RustRenderNeoForgeMod.LOGGER.info("[RustRender] Using conflict-free Vulkan offscreen target alongside desktop GLFW GL context (-Drustrender.surface={}).", surfaceMode);
            return NativeRenderer.nativeInitHeadless(width, height, cachePath, greedy);
        }

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            long hwnd = GLFWNativeWin32.glfwGetWin32Window(glfwWindowHandle);
            if (hwnd != 0L) return NativeRenderer.nativeInitWin32(hwnd, 0L, width, height, cachePath, greedy);
        }
        if (os.contains("nux") || os.contains("nix")) {
            long display = GLFWNativeX11.glfwGetX11Display();
            long window = GLFWNativeX11.glfwGetX11Window(glfwWindowHandle);
            if (display != 0L && window != 0L) return NativeRenderer.nativeInitXlib(display, window, width, height, cachePath, greedy);
        }
        return NativeRenderer.nativeInitHeadless(width, height, cachePath, greedy);
    }

    private static long tryCreatePojavAndroidRenderer(int width, int height, String cachePath, boolean greedy) {
        String[][] pointerProviders = {
            {"org.lwjgl.glfw.CallbackBridge", "nativeGetWindow"},
            {"net.kdt.pojavlaunch.utils.JREUtils", "getNativeWindow"},
            {"com.tungsten.fclcore.util.FCLBridge", "getNativeWindow"}
        };
        for (String[] provider : pointerProviders) {
            try {
                Class<?> cls = Class.forName(provider[0]);
                Method m = cls.getMethod(provider[1]);
                Object res = m.invoke(null);
                if (res instanceof Long ptr && ptr != 0L) {
                    return NativeRenderer.nativeInitAndroid(ptr, width, height, cachePath, greedy);
                }
            } catch (Throwable ignored) {}
        }
        String[][] surfaceProviders = {
            {"org.lwjgl.glfw.CallbackBridge", "getSurface"},
            {"net.kdt.pojavlaunch.MinecraftGLSurface", "getCurrentSurface"}
        };
        for (String[] provider : surfaceProviders) {
            try {
                Class<?> cls = Class.forName(provider[0]);
                Method m = cls.getMethod(provider[1]);
                Object surface = m.invoke(null);
                if (surface != null) {
                    return NativeRenderer.nativeInitAndroidSurface(surface, width, height, cachePath, greedy);
                }
            } catch (Throwable ignored) {}
        }
        return 0L;
    }
}
