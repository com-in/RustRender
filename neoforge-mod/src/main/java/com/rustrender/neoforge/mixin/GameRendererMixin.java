package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.bench.ModCompatTest;
import com.rustrender.neoforge.bench.RealGameBench;
import com.rustrender.neoforge.render.RustRenderBackend;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Unique private long rustrender$tGameStart;

    @Inject(method = "render", at = @At("HEAD"))
    private void rustrender$beginFrame(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        if (RealGameBench.ENABLED) {
            rustrender$tGameStart = System.nanoTime();
            RealGameBench.beginGpuFrameTimer();
        }
        if (RustRenderNeoForgeMod.isEnabled()) {
            RustRenderBackend backend = RustRenderBackend.getInstance();
            if (!backend.isInitialized()) {
                backend.ensureInitialized();
            }
            if (backend.isInitialized()) {
                backend.beginFrame();
            }
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$endFrame(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive()) {
            RustRenderBackend.getInstance().endFrameAndPresent();
            // Sodium "Reduce FPS when minimized / unfocused" power-saving throttle
            if (!RealGameBench.ENABLED && !ModCompatTest.ENABLED) {
                var cfg = RustRenderNeoForgeMod.config();
                if (cfg.reduceFpsWhen > 0 && !Minecraft.getInstance().isWindowActive()) {
                    long sleepMs = Math.max(10L, 1000L / Math.max(5, cfg.unfocusedFpsLimit));
                    try { Thread.sleep(sleepMs); } catch (InterruptedException ignored) {}
                }
            }
        }
        if (RealGameBench.ENABLED) {
            RealGameBench.addGameRenderNs(System.nanoTime() - rustrender$tGameStart);
            RealGameBench.onFrameEnd();
        }
        if (ModCompatTest.ENABLED) {
            ModCompatTest.onFrameEnd();
        }
        if (RealGameBench.UI_VERIFY_ENABLED) {
            RealGameBench.onUiVerifyFrameEnd();
        }
    }
}
