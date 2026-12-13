package com.rustrender.mixin;

import com.mojang.blaze3d.platform.Window;
import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Window.class)
public abstract class WindowMixin {
    @Shadow public abstract long handle();
    @Shadow public abstract int getScreenWidth();
    @Shadow public abstract int getScreenHeight();

    @Inject(method = "<init>", at = @At("TAIL"))
    private void rustrender$captureWindow(CallbackInfo ci) {
        RustRenderBackend.getInstance().recordWindow(this.handle(), this.getScreenWidth(), this.getScreenHeight());
        if (RustRenderMod.isEnabled()) {
            RustRenderBackend.getInstance().ensureInitialized();
        }
    }

    @Inject(method = "onResize", at = @At("TAIL"))
    private void rustrender$onResize(long window, int width, int height, CallbackInfo ci) {
        if (RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().onResize(width, height);
        }
    }
}
