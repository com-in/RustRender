package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void rustrender$beginFrame(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        if (RustRenderMod.isEnabled()) {
            RustRenderBackend backend = RustRenderBackend.getInstance();
            if (!backend.isInitialized()) backend.ensureInitialized();
            if (backend.isInitialized()) backend.beginFrame();
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$endFrame(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        if (RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().endFrameAndPresent();
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && !mc.isWindowActive()) {
                int cap = Math.max(5, RustRenderMod.config().unfocusedFpsLimit);
                long sleepMs = Math.max(10L, 1000L / cap);
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException ignored) {}
            }
        }
    }
}
