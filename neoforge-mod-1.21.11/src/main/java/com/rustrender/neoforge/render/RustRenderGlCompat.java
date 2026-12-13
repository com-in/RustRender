package com.rustrender.neoforge.render;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.nativebridge.NativeLoader;
import com.rustrender.nativebridge.NativeRenderer;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.FunctionProvider;
import org.lwjgl.system.Library;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;

/**
 * Native Rust C-ABI OpenGL Interception & Translation Layer for Minecraft 1.21.11.
 * Installs a custom LWJGL FunctionProvider right before GL.createCapabilities() in GlDevice.<init>
 * so Minecraft and every third-party mod's direct OpenGL calls route through Rust's
 * 85-symbol trampoline with zero-JNI 256B shared state sync.
 */
public final class RustRenderGlCompat {
    private static final int OFF_ACTIVE_PROGRAM = 0;
    private static final int OFF_ACTIVE_TEX_UNIT = 16;
    private static final int OFF_STATE_EPOCH = 20;
    private static final int OFF_BOUND_TEX_2D = 128;

    private static volatile boolean installed = false;
    private static volatile long sharedStatePtr = 0L;
    private static final AtomicInteger wrappedCount = new AtomicInteger(0);

    private RustRenderGlCompat() {}

    public static synchronized void installInterceptor() {
        if (installed) return;
        if ("false".equalsIgnoreCase(System.getProperty("rustrender.enabled", "true"))) return;
        if ("false".equalsIgnoreCase(System.getProperty("rustrender.glCompat", "true"))) return;
        if (!NativeLoader.loadNativeLibrary()) {
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender GL-Compat] Native library unavailable; skipping GL interception.");
            return;
        }

        try {
            sharedStatePtr = NativeRenderer.nativeGlCompatSharedStatePtr();
            if (sharedStatePtr == 0L) return;

            final SharedLibrary glFallbackLib = loadSystemGlLibrary();
            final FunctionProvider interceptingProvider = new FunctionProvider() {
                @Override
                public long getFunctionAddress(CharSequence functionName) {
                    long real = resolveRealProc(functionName, glFallbackLib);
                    if (real == 0L) return 0L;
                    String name = functionName.toString();
                    long wrapped = NativeRenderer.nativeGlCompatWrapProc(name, real);
                    if (wrapped != 0L && wrapped != real) {
                        wrappedCount.incrementAndGet();
                        return wrapped;
                    }
                    return real;
                }

                @Override
                public long getFunctionAddress(ByteBuffer functionName) {
                    long real = resolveRealProc(functionName, glFallbackLib);
                    if (real == 0L) return 0L;
                    String name = MemoryUtil.memASCII(MemoryUtil.memAddress(functionName));
                    long wrapped = NativeRenderer.nativeGlCompatWrapProc(name, real);
                    if (wrapped != 0L && wrapped != real) {
                        wrappedCount.incrementAndGet();
                        return wrapped;
                    }
                    return real;
                }
            };

            try {
                GL.destroy();
            } catch (Throwable ignored) {}
            GL.create(interceptingProvider);
            installed = true;
            RustRenderNeoForgeMod.LOGGER.info("[RustRender GL-Compat] Installed 1.21.11 LWJGL FunctionProvider interceptor (statePtr=0x{}).",
                    Long.toHexString(sharedStatePtr));
        } catch (Throwable t) {
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender GL-Compat] Failed to install LWJGL interceptor; using direct GL.", t);
        }
    }

    private static SharedLibrary loadSystemGlLibrary() {
        try {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.contains("win")) return Library.loadNative(GL.class, "org.lwjgl.opengl", "opengl32");
            if (os.contains("mac")) return Library.loadNative(GL.class, "org.lwjgl.opengl", "/System/Library/Frameworks/OpenGL.framework/OpenGL");
            return Library.loadNative(GL.class, "org.lwjgl.opengl", "libGL.so.1");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long resolveRealProc(CharSequence name, SharedLibrary fallbackLib) {
        long addr = GLFW.glfwGetProcAddress(name);
        if (addr == 0L && fallbackLib != null) addr = fallbackLib.getFunctionAddress(name);
        return addr;
    }

    private static long resolveRealProc(ByteBuffer name, SharedLibrary fallbackLib) {
        long addr = GLFW.glfwGetProcAddress(name);
        if (addr == 0L && fallbackLib != null) addr = fallbackLib.getFunctionAddress(name);
        return addr;
    }

    public static boolean isInstalled() {
        return installed && sharedStatePtr != 0L && wrappedCount.get() > 0;
    }

    public static int getActiveProgram() {
        return sharedStatePtr != 0L ? MemoryUtil.memGetInt(sharedStatePtr + OFF_ACTIVE_PROGRAM) : -1;
    }

    public static int getActiveTexUnit() {
        return sharedStatePtr != 0L ? MemoryUtil.memGetInt(sharedStatePtr + OFF_ACTIVE_TEX_UNIT) : -1;
    }

    public static int getBoundTex2D(int unit) {
        if (sharedStatePtr == 0L || unit < 0 || unit >= 32) return -1;
        return MemoryUtil.memGetInt(sharedStatePtr + OFF_BOUND_TEX_2D + ((long) unit << 2));
    }

    public static int getStateEpoch() {
        return sharedStatePtr != 0L ? MemoryUtil.memGetInt(sharedStatePtr + OFF_STATE_EPOCH) : 0;
    }

    public static String getSummary() {
        if (!installed) return "not-installed";
        return "wrapped=" + wrappedCount.get() + " " + NativeRenderer.nativeGlCompatGetSummary();
    }
}
