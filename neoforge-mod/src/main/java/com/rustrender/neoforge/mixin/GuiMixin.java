package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public abstract class GuiMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$renderHud(GuiGraphics ctx, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive() || !RustRenderNeoForgeMod.isShowHudOverlay()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()) return;

        RustRenderBackend b = RustRenderBackend.getInstance();
        String shaderTag = RustRenderNeoForgeMod.config().shadersEnabled ? " [Shaders]" : "";
        String line = String.format(
                "RustRender VK (NeoForge)%s | %.0f FPS (1%% Low: %.0f) | P99: %.2fms | Chunks: %d/%d | VRAM: %.1fMB",
                shaderTag,
                b.lastFps, b.lastOnePctLowFps, b.lastP99Ms,
                b.lastDrawnChunks, b.lastDrawnChunks + b.lastCulledChunks,
                b.lastVramMb);
        ctx.drawString(mc.font, line, 6, 6, 0xFFE8F4FF, true);
    }
}
