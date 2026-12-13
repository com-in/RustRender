package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Wires Sodium Extra's Global Fog toggle cleanly to Minecraft 1.21.11's FogRenderer.getBuffer(FogMode).
 */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
    @ModifyVariable(method = "getBuffer", at = @At("HEAD"), argsOnly = true)
    private FogRenderer.FogMode rustrender$overrideFogMode(FogRenderer.FogMode mode) {
        if (RustRenderNeoForgeMod.isEnabled() && !RustRenderNeoForgeMod.config().renderFog && mode == FogRenderer.FogMode.WORLD) {
            return FogRenderer.FogMode.NONE;
        }
        return mode;
    }
}
