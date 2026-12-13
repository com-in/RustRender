package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderGlCompat;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Synchronizes Minecraft's GlStateManager caches with RustRender's live canonical OpenGL state
 * machine (via zero-JNI 1ns off-heap reads), so:
 * 1. Consecutive draws using the same program skip redundant glUseProgram() calls.
 * 2. External mods bypassing Blaze3D via direct LWJGL calls (e.g. Create/Flywheel, AE2) NEVER
 *    desync GlStateManager's activeTexture, bound texture, or program caches.
 */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
    @Shadow private static int activeTexture;

    @Unique
    private static int rustrender$boundProgram = -1;

    @Inject(method = "_glUseProgram", at = @At("HEAD"), cancellable = true)
    private static void rustrender$cacheUseProgram(int program, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) {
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

    @Inject(method = "glDeleteProgram", at = @At("HEAD"))
    private static void rustrender$onDeleteProgram(int program, CallbackInfo ci) {
        if (program == rustrender$boundProgram) {
            rustrender$boundProgram = -1;
        }
    }

    @Inject(method = "_activeTexture", at = @At("HEAD"))
    private static void rustrender$syncActiveTexture(int texture, CallbackInfo ci) {
        if (!RustRenderGlCompat.isInstalled()) return;
        int targetUnit = texture - 33984;
        int liveUnit = RustRenderGlCompat.getActiveTexUnit();
        if (liveUnit != targetUnit && activeTexture == targetUnit) {
            // An external mod changed GL_ACTIVE_TEXTURE directly; invalidate Vanilla's stale cache!
            activeTexture = liveUnit;
        }
    }

    @Inject(method = "_bindTexture", at = @At("TAIL"))
    private static void rustrender$ensureTextureSynced(int texture, CallbackInfo ci) {
        if (!RustRenderGlCompat.isInstalled()) return;
        int unit = activeTexture;
        if (RustRenderGlCompat.getBoundTex2D(unit) != texture) {
            // An external mod (e.g. Flywheel) directly bound a different texture on this unit!
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        }
    }
}
