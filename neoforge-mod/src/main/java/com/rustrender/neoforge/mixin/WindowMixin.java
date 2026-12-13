package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.platform.Window;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.bench.RealGameBench;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.render.RustRenderGlCompat;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Window.class)
public abstract class WindowMixin {
    @Shadow
    @Final
    private long window;

    @Shadow
    private int framebufferWidth;

    @Shadow
    private int framebufferHeight;

    @Unique
    private long rustrender$tSwapStart;

    @Inject(method = "updateDisplay", at = @At("HEAD"))
    private void rustrender$preSwap(CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tSwapStart = System.nanoTime();
    }

    @Inject(method = "updateDisplay", at = @At("TAIL"))
    private void rustrender$postSwap(CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.addSwapBuffersNs(System.nanoTime() - rustrender$tSwapStart);
    }

    @Inject(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/opengl/GL;createCapabilities()Lorg/lwjgl/opengl/GLCapabilities;",
                    shift = At.Shift.BEFORE))
    private void rustrender$installGlInterceptor(CallbackInfo ci) {
        RustRenderGlCompat.installInterceptor();
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void rustrender$onInit(CallbackInfo ci) {
        RustRenderBackend backend = RustRenderBackend.getInstance();
        backend.recordWindow(this.window, this.framebufferWidth, this.framebufferHeight);
        if (RustRenderNeoForgeMod.isEnabled()) {
            backend.ensureInitialized();
        }
    }

    @Inject(method = "onFramebufferResize", at = @At("TAIL"))
    private void rustrender$onResize(long win, int width, int height, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive()) {
            RustRenderBackend.getInstance().onResize(width, height);
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void rustrender$onClose(CallbackInfo ci) {
        RustRenderBackend.getInstance().shutdown();
    }
}
