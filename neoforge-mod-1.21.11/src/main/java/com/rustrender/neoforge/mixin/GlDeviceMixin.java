package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.opengl.GlDevice;
import com.rustrender.neoforge.render.RustRenderGlCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Installs RustRender's 85-symbol C-ABI OpenGL interception layer right before
 * GlDevice.<init> invokes LWJGL GL.createCapabilities() in Minecraft 1.21.11.
 */
@Mixin(GlDevice.class)
public abstract class GlDeviceMixin {
    @Inject(
            method = "<init>",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/opengl/GL;createCapabilities()Lorg/lwjgl/opengl/GLCapabilities;",
                    remap = false))
    private void rustrender$installGlCompat(CallbackInfo ci) {
        RustRenderGlCompat.installInterceptor();
    }
}
