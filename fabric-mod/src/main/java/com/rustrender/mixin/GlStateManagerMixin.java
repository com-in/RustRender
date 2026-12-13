package com.rustrender.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderGlCompat;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
    @Shadow(remap = false) private static int activeTexture;

    @Unique
    private static int rustrender$boundProgram = -1;

    @Inject(method = "_glUseProgram", at = @At("HEAD"), cancellable = true, remap = false)
    private static void rustrender$cacheUseProgram(int program, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) {
            rustrender$boundProgram = program;
            return;
        }
        int live = RustRenderGlCompat.isInstalled() ? RustRenderGlCompat.getActiveProgram() : rustrender$boundProgram;
        if (program == live) {
            ci.cancel();
            return;
        }
        rustrender$boundProgram = program;
    }

    @Inject(method = "glDeleteProgram", at = @At("HEAD"), remap = false)
    private static void rustrender$onDeleteProgram(int program, CallbackInfo ci) {
        if (program == rustrender$boundProgram) {
            rustrender$boundProgram = -1;
        }
    }

    @Inject(method = "_activeTexture", at = @At("HEAD"), remap = false)
    private static void rustrender$syncActiveTexture(int texture, CallbackInfo ci) {
        if (!RustRenderGlCompat.isInstalled()) return;
        int targetUnit = texture - 33984;
        int liveUnit = RustRenderGlCompat.getActiveTexUnit();
        if (liveUnit != targetUnit && activeTexture == targetUnit) {
            activeTexture = liveUnit;
        }
    }

    @Inject(method = "_bindTexture", at = @At("TAIL"), remap = false)
    private static void rustrender$ensureTextureSynced(int texture, CallbackInfo ci) {
        if (!RustRenderGlCompat.isInstalled()) return;
        int unit = activeTexture;
        if (RustRenderGlCompat.getBoundTex2D(unit) != texture) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        }
    }
}
