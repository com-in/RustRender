package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.bench.RealGameBench;
import com.rustrender.render.RustRenderBackend;
import net.minecraft.client.MinecraftClient;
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
            long t0 = RealGameBench.ENABLED ? System.nanoTime() : 0L;
            RustRenderBackend.getInstance().endFrameAndPresent();
            if (!RealGameBench.ENABLED) {
                var cfg = RustRenderMod.config();
                if (cfg.reduceFpsWhen > 0 && !MinecraftClient.getInstance().isWindowFocused()) {
                    long sleepMs = Math.max(10L, 1000L / Math.max(5, cfg.unfocusedFpsLimit));
                    try { Thread.sleep(sleepMs); } catch (InterruptedException ignored) {}
                }
            }
            if (RealGameBench.ENABLED) {
                RealGameBench.addRustEndFrameNs(System.nanoTime() - t0);
            }
        }
        if (RealGameBench.ENABLED) {
            RealGameBench.onFrameEnd();
        }
    }
}
