package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import net.minecraft.client.texture.SpriteAtlasTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Wires Sodium Extra's "All Texture Animations" master toggle to SpriteAtlasTexture.tickAnimatedSprites().
 */
@Mixin(SpriteAtlasTexture.class)
public abstract class SpriteAtlasTextureMixin {
    @Inject(method = "tickAnimatedSprites", at = @At("HEAD"), cancellable = true)
    private void rustrender$controlTextureAnimations(CallbackInfo ci) {
        if (RustRenderMod.isEnabled() && !RustRenderMod.config().animAll) {
            ci.cancel();
        }
    }
}
