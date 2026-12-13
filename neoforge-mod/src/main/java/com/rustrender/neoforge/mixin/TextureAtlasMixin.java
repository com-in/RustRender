package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Wires Sodium Extra's "All Texture Animations" master toggle to TextureAtlas.cycleAnimationFrames().
 */
@Mixin(TextureAtlas.class)
public abstract class TextureAtlasMixin {
    @Inject(method = "cycleAnimationFrames", at = @At("HEAD"), cancellable = true)
    private void rustrender$controlTextureAnimations(CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isEnabled() && !RustRenderNeoForgeMod.config().animAll) {
            ci.cancel();
        }
    }
}
