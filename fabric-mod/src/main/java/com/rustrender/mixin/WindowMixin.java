package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import com.rustrender.render.RustRenderGlCompat;
import net.minecraft.client.util.Window;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hooks Minecraft's GLFW / PojavLauncher Window lifecycle to initialize, resize, and cleanly
 * shut down the Rust + Vulkan swapchain & surface.
 */
@Mixin(Window.class)
public abstract class WindowMixin {
    @Shadow
    @Final
    private long handle;

    @Shadow
    private int framebufferWidth;

    @Shadow
    private int framebufferHeight;

    @Inject(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/opengl/GL;createCapabilities()Lorg/lwjgl/opengl/GLCapabilities;",
                    shift = At.Shift.BEFORE,
                    remap = false))
    private void rustrender$installGlInterceptor(CallbackInfo ci) {
        RustRenderGlCompat.installInterceptor();
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void rustrender$onWindowInit(CallbackInfo ci) {
        if (RustRenderMod.isEnabled()) {
            RustRenderBackend.getInstance().initialize(this.handle, this.framebufferWidth, this.framebufferHeight);
        }
    }

    @Inject(method = "onFramebufferSizeChanged", at = @At("TAIL"))
    private void rustrender$onResize(long window, int width, int height, CallbackInfo ci) {
        if (RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().onResize(width, height);
        }
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void rustrender$onClose(CallbackInfo ci) {
        RustRenderBackend.getInstance().shutdown();
    }
}
