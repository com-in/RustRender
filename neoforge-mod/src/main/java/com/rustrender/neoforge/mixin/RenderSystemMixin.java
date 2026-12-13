package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates Minecraft's redundant double GLFW.glfwPollEvents() Win32 kernel syscall per frame.
 * Maintains full 1,000 Hz (1.0 ms) esports mouse/keyboard input polling while eliminating
 * thousands of wasted PeekMessageW syscalls/sec at high FPS (> 500 FPS).
 */
@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
    @Unique
    private static long rustrender$lastPollNs = 0L;

    @Inject(method = "pollEvents", at = @At("HEAD"), cancellable = true)
    private static void rustrender$throttleRedundantPollEvents(CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;
        long now = System.nanoTime();
        if (now - rustrender$lastPollNs < 1_000_000L) {
            ci.cancel();
            return;
        }
        rustrender$lastPollNs = now;
    }
}
