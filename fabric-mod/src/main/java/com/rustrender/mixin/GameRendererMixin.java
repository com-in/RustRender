package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Brackets each Minecraft client frame with RustRender's beginFrame / single-submit endFrameAndPresent.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {

    @Inject(method = "render", at = @At("HEAD"))
    private void rustrender$beginFrame(RenderTickCounter tickCounter, boolean tick, CallbackInfo ci) {
        if (RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().beginFrame();
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$endFrame(RenderTickCounter tickCounter, boolean tick, CallbackInfo ci) {
        if (RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().endFrameAndPresent();
        }
    }
}
