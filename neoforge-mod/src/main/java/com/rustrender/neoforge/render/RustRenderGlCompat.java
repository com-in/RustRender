package com.rustrender.neoforge.render;

import com.rustrender.nativebridge.NativeLoader;
import com.rustrender.nativebridge.NativeRenderer;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.FunctionProvider;
import org.lwjgl.system.Library;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.NativeResource;
import org.lwjgl.system.SharedLibrary;

/**
 * Forces ALL direct OpenGL calls from Minecraft and third-party mods (Create/Flywheel, AE2,
 * Farmer's Delight, etc.) through RustRender's native C-ABI GL interception & translation layer
 * via LWJGL's public `GL.create(FunctionProvider)` API.
 *
 * Exposes zero-JNI (~1 ns) reads of Rust's canonical GL state (`activeProgram`, `activeVao`,
 * `activeTexUnit`, `boundTex2D[0..31]`, `stateEpoch`) so `GlStateManager` / `ShaderInstance`
 * caches stay 100% coherent even when external mods bypass Blaze3D and invoke raw LWJGL `GL*`.
 */
public final class RustRenderGlCompat {
    private static volatile boolean installed = false;
    private static volatile int wrappedCount = 0;
    private static ByteBuffer sharedStateBuf = null;

    // Must match GlCompatSharedState #[repr(C, align(64))] offsets in crates/rustrender-core/src/gl_compat.rs
    private static final int OFF_ACTIVE_PROGRAM = 0;
    private static final int OFF_ACTIVE_VAO = 4;
    private static final int OFF_ACTIVE_DRAW_FBO = 8;
    private static final int OFF_ACTIVE_READ_FBO = 12;
    private static final int OFF_ACTIVE_TEX_UNIT = 16;
    private static final int OFF_STATE_EPOCH = 20;
    private static final int OFF_UNSUPPORTED_CALLS = 24;
    private static final int OFF_TOTAL_CALLS = 56;
    private static final int OFF_TOTAL_DRAWS = 64;
    private static final int OFF_BOUND_TEX_2D_BASE = 96;

    private RustRenderGlCompat() {}

    public static boolean isInstalled() {
        return installed && sharedStateBuf != null && wrappedCount > 0;
    }

    /**
     * Installs the native Rust OpenGL proc-address interceptor immediately before
     * `Window.<init>` calls `GL.createCapabilities()`.
     */
    public static synchronized void installInterceptor() {
        if (installed) return;
        // Window.<init> executes BEFORE @Mod RustRenderNeoForgeMod() constructor on NeoForge,
        // so check system property directly instead of waiting for RustRenderNeoForgeMod.isEnabled().
        if ("false".equalsIgnoreCase(System.getProperty("rustrender.enabled", "true"))) return;
        if (!NativeLoader.loadNativeLibrary()) {
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender GL-Compat] Native library unavailable; skipping GL interceptor.");
            return;
        }
        try {
            long ptr = NativeRenderer.nativeGlCompatSharedStatePtr();
            if (ptr == 0L) {
                RustRenderNeoForgeMod.LOGGER.warn("[RustRender GL-Compat] Shared state pointer was null.");
                return;
            }
            sharedStateBuf = MemoryUtil.memByteBuffer(ptr, 256).order(ByteOrder.nativeOrder());

            // Cleanly replace LWJGL's FunctionProvider before GL.createCapabilities() resolves symbols
            if (GL.getFunctionProvider() != null) {
                GL.destroy();
            }
            GL.create(new InterceptingFunctionProvider());
            installed = true;
            RustRenderNeoForgeMod.LOGGER.info(
                    "[RustRender GL-Compat] Native C-ABI OpenGL interception & translation layer installed via LWJGL FunctionProvider.");
        } catch (Throwable t) {
            RustRenderNeoForgeMod.LOGGER.error("[RustRender GL-Compat] Failed to install GL interceptor; falling back to default GL provider.", t);
            try {
                if (GL.getFunctionProvider() == null) {
                    GL.create();
                }
            } catch (Throwable ignored) {}
            installed = false;
            sharedStateBuf = null;
        }
    }

    public static int getActiveProgram() {
        return sharedStateBuf != null ? sharedStateBuf.getInt(OFF_ACTIVE_PROGRAM) : -1;
    }

    public static int getActiveVao() {
        return sharedStateBuf != null ? sharedStateBuf.getInt(OFF_ACTIVE_VAO) : -1;
    }

    public static int getActiveDrawFbo() {
        return sharedStateBuf != null ? sharedStateBuf.getInt(OFF_ACTIVE_DRAW_FBO) : 0;
    }

    public static int getActiveReadFbo() {
        return sharedStateBuf != null ? sharedStateBuf.getInt(OFF_ACTIVE_READ_FBO) : 0;
    }

    public static int getActiveTexUnit() {
        return sharedStateBuf != null ? sharedStateBuf.getInt(OFF_ACTIVE_TEX_UNIT) : 0;
    }

    public static int getStateEpoch() {
        return sharedStateBuf != null ? sharedStateBuf.getInt(OFF_STATE_EPOCH) : 0;
    }

    public static int getBoundTex2D(int unit) {
        if (sharedStateBuf == null || unit < 0 || unit >= 32) return -1;
        return sharedStateBuf.getInt(OFF_BOUND_TEX_2D_BASE + (unit << 2));
    }

    public static int getUnsupportedCallCount() {
        return sharedStateBuf != null ? sharedStateBuf.getInt(OFF_UNSUPPORTED_CALLS) : 0;
    }

    public static long getTotalInterceptedCalls() {
        return sharedStateBuf != null ? sharedStateBuf.getLong(OFF_TOTAL_CALLS) : 0L;
    }

    public static long getTotalInterceptedDraws() {
        return sharedStateBuf != null ? sharedStateBuf.getLong(OFF_TOTAL_DRAWS) : 0L;
    }

    public static void reportUnsupported(String symbol) {
        if (installed) {
            NativeRenderer.nativeGlCompatReportUnsupported(symbol);
        } else {
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender GL-Compat UNSUPPORTED] {}", symbol);
        }
    }

    public static String getSummary() {
        return installed ? NativeRenderer.nativeGlCompatGetSummary() : "not-installed";
    }

    /**
     * LWJGL FunctionProvider that resolves real ICD OpenGL addresses (via GLFW + OS OpenGL library
     * fallback) and wraps intercepted symbols through RustRender's native C-ABI trampolines.
     */
    private static final class InterceptingFunctionProvider implements FunctionProvider, NativeResource {
        private final SharedLibrary fallbackGlLib;

        InterceptingFunctionProvider() {
            SharedLibrary lib = null;
            try {
                String os = System.getProperty("os.name", "").toLowerCase();
                String defaultName = os.contains("win") ? "opengl32" : (os.contains("mac") ? "/System/Library/Frameworks/OpenGL.framework/Versions/Current/OpenGL" : "libGL.so.1");
                String configured = Configuration.OPENGL_LIBRARY_NAME.get(defaultName);
                lib = Library.loadNative(GL.class, "org.lwjgl.opengl", configured);
            } catch (Throwable t) {
                RustRenderNeoForgeMod.LOGGER.debug("[RustRender GL-Compat] Fallback GL shared library load note: {}", t.getMessage());
            }
            this.fallbackGlLib = lib;
        }

        @Override
        public long getFunctionAddress(ByteBuffer functionName) {
            long realAddr = GLFW.glfwGetProcAddress(functionName);
            if (isInvalidProcAddr(realAddr) && fallbackGlLib != null) {
                realAddr = fallbackGlLib.getFunctionAddress(functionName);
            }
            if (isInvalidProcAddr(realAddr)) {
                return 0L;
            }
            String sym = MemoryUtil.memASCII(MemoryUtil.memAddress(functionName));
            long wrapped = NativeRenderer.nativeGlCompatWrapProc(sym, realAddr);
            if (wrapped != realAddr && wrapped != 0L) {
                wrappedCount++;
            }
            return wrapped;
        }

        private static boolean isInvalidProcAddr(long addr) {
            return addr == 0L || addr == 1L || addr == 2L || addr == 3L || addr == -1L;
        }

        @Override
        public void free() {
            if (fallbackGlLib != null) {
                fallbackGlLib.free();
            }
        }
    }
}
