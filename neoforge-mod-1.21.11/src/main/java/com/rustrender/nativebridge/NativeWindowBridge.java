package com.rustrender.nativebridge;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.lang.reflect.Method;
import java.util.Locale;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWNativeX11;

/**
 * Extracts the OS-native Vulkan surface handle from Minecraft's GLFW window or PojavLauncher's
 * Android Surface / ANativeWindow without introducing hard compile-time launcher dependencies.
 */
public final class NativeWindowBridge {
    private NativeWindowBridge() {}

    public static long createRendererForWindow(
            long glfwWindowHandle, int width, int height, String cachePath, boolean greedy) {

        // 1. Android / PojavLauncher / Zalith / FCL path
        if (NativeLoader.isAndroidEnvironment()) {
            long handle = tryCreatePojavAndroidRenderer(width, height, cachePath, greedy);
            if (handle != 0L) {
                return handle;
            }
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender] Could not acquire PojavLauncher ANativeWindow; falling back to headless verification surface.");
            return NativeRenderer.nativeInitHeadless(width, height, cachePath, greedy);
        }

        // 2. Desktop surface mode: default to "headless" when co-existing with GLFW OpenGL context
        //    to avoid WGL + Vulkan Swapchain conflict on the same HWND. Pass -Drustrender.surface=win32
        //    or xlib to attach directly to the OS window swapchain.
        String surfaceMode = System.getProperty("rustrender.surface", "auto").toLowerCase(Locale.ROOT);
        if ("headless".equals(surfaceMode) || "auto".equals(surfaceMode)) {
            RustRenderNeoForgeMod.LOGGER.info("[RustRender] Using conflict-free Vulkan offscreen target alongside desktop GLFW GL context (-Drustrender.surface={}).", surfaceMode);
            return NativeRenderer.nativeInitHeadless(width, height, cachePath, greedy);
        }

        // 3. Desktop Windows direct Win32 HWND swapchain
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            long hwnd = GLFWNativeWin32.glfwGetWin32Window(glfwWindowHandle);
            if (hwnd != 0L) {
                return NativeRenderer.nativeInitWin32(hwnd, 0L, width, height, cachePath, greedy);
            }
        }

        // 4. Desktop Linux X11 direct swapchain
        if (os.contains("nux") || os.contains("nix")) {
            long display = GLFWNativeX11.glfwGetX11Display();
            long window = GLFWNativeX11.glfwGetX11Window(glfwWindowHandle);
            if (display != 0L && window != 0L) {
                return NativeRenderer.nativeInitXlib(display, window, width, height, cachePath, greedy);
            }
        }

        // 5. Fallback headless target
        return NativeRenderer.nativeInitHeadless(width, height, cachePath, greedy);
    }

    /**
     * Attempts to obtain either a raw `ANativeWindow*` pointer or an `android.view.Surface`
     * exposed by PojavLauncher / ZalithLauncher / FoldCraftLauncher bridge classes.
     */
    private static long tryCreatePojavAndroidRenderer(
            int width, int height, String cachePath, boolean greedy) {
        // Method A: Check PojavLauncher native window pointer via CallbackBridge / JREUtils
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
                    RustRenderNeoForgeMod.LOGGER.info("[RustRender] Acquired Android ANativeWindow* via {}.{}", provider[0], provider[1]);
                    return NativeRenderer.nativeInitAndroid(ptr, width, height, cachePath, greedy);
                }
            } catch (Throwable ignored) {
                // Try next launcher provider
            }
        }

        // Method B: Check Java android.view.Surface provider -> ANativeWindow_fromSurface in Rust JNI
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
                    RustRenderNeoForgeMod.LOGGER.info("[RustRender] Acquired android.view.Surface via {}.{}", provider[0], provider[1]);
                    return NativeRenderer.nativeInitAndroidSurface(surface, width, height, cachePath, greedy);
                }
            } catch (Throwable ignored) {
                // Try next provider
            }
        }
        return 0L;
    }
}
