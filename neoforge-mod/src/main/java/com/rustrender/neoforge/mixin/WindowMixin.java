package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.platform.Window;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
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
