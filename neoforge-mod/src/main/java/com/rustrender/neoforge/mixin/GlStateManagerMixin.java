package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Caches active OpenGL shader program ID in GlStateManager (matching its existing VAO/texture caches)
 * so consecutive draws with the same shader skip redundant glUseProgram() JNI/driver calls.
 */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
    @Unique
    private static int rustrender$boundProgram = -1;

    @Inject(method = "_glUseProgram", at = @At("HEAD"), cancellable = true)
    private static void rustrender$cacheUseProgram(int program, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) {
            rustrender$boundProgram = program;
            return;
        }
        if (program == rustrender$boundProgram) {
            ci.cancel();
            return;
        }
        rustrender$boundProgram = program;
    }

    @Inject(method = "glDeleteProgram", at = @At("HEAD"))
    private static void rustrender$onDeleteProgram(int program, CallbackInfo ci) {
        if (program == rustrender$boundProgram) {
            rustrender$boundProgram = -1;
        }
    }
}
