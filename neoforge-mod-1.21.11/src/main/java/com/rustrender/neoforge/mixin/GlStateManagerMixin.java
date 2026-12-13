package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.opengl.GlStateManager;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderGlCompat;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps Minecraft 1.21.11's GlStateManager synchronized with RustRenderGlCompat's
 * live 256B off-heap GL state so direct-GL mods (Flywheel/Create) never desync bindings.
 */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
    @Unique private static int rustrender$boundProgram = -1;

    @Inject(method = "_glUseProgram", at = @At("HEAD"), cancellable = true)
    private static void rustrender$syncProgramBind(int program, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isEnabled()) return;
        if (RustRenderGlCompat.isInstalled()) {
            int live = RustRenderGlCompat.getActiveProgram();
            if (live == program) {
                rustrender$boundProgram = program;
                ci.cancel();
                return;
            }
            rustrender$boundProgram = program;
            return;
        }
        if (program == rustrender$boundProgram) {
            ci.cancel();
            return;
        }
        rustrender$boundProgram = program;
    }

    @Inject(method = "_activeTexture", at = @At("HEAD"), cancellable = true)
    private static void rustrender$syncActiveTexture(int textureUnit, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isEnabled() || !RustRenderGlCompat.isInstalled()) return;
        int unitIdx = textureUnit - GL13.GL_TEXTURE0;
        if (unitIdx >= 0 && unitIdx < 32 && RustRenderGlCompat.getActiveTexUnit() != unitIdx) {
            GL13.glActiveTexture(textureUnit);
        }
    }

    @Inject(method = "_bindTexture", at = @At("HEAD"))
    private static void rustrender$syncBindTexture(int textureId, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isEnabled() || !RustRenderGlCompat.isInstalled()) return;
        int liveUnit = RustRenderGlCompat.getActiveTexUnit();
        if (liveUnit >= 0 && liveUnit < 32 && RustRenderGlCompat.getBoundTex2D(liveUnit) != textureId) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
        }
    }

    @Inject(method = "_glUseProgram", at = @At("TAIL"))
    private static void rustrender$verifyProgramAfter(int program, CallbackInfo ci) {
        if (RustRenderGlCompat.isInstalled() && RustRenderGlCompat.getActiveProgram() != program) {
            GL20.glUseProgram(program);
        }
    }
}
