package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import java.util.Map;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.TextureManager;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps RustRender's Vulkan texture registry synchronized when Minecraft destroys textures.
 */
@Mixin(TextureManager.class)
public abstract class TextureManagerMixin {
    @Shadow
    @Final
    private Map<Identifier, AbstractTexture> textures;

    @Inject(method = "destroyTexture", at = @At("HEAD"))
    private void rustrender$onDestroyTexture(Identifier id, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) {
            return;
        }
        AbstractTexture tex = this.textures.get(id);
        if (tex != null) {
            RustRenderBackend backend = RustRenderBackend.getInstance();
            backend.textures().removeTexture(backend.handle(), tex.getGlId());
        }
    }
}
