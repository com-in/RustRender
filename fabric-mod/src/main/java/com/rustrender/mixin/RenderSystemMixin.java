package com.rustrender.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.RustRenderMod;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSystem.class)
public abstract class RenderSystemMixin {
    @Unique
    private static long rustrender$lastPollNs = 0L;

    @Inject(method = "pollEvents", at = @At("HEAD"), cancellable = true, remap = false)
    private static void rustrender$throttleRedundantPollEvents(CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;
        long now = System.nanoTime();
        if (now - rustrender$lastPollNs < 1_000_000L) {
            ci.cancel();
            return;
        }
        rustrender$lastPollNs = now;
    }
}
