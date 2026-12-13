package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.bench.RealGameBench;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.render.TerrainMdiRenderer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public abstract class GuiMixin {
    @Unique private String rustrender$cachedHud = "RustRender Active";
    @Unique private long rustrender$lastUpdateMs = 0L;
    @Unique private long rustrender$tGuiStart = 0L;

    @Inject(method = "render", at = @At("HEAD"))
    private void rustrender$preGui(GuiGraphics ctx, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tGuiStart = System.nanoTime();
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$renderHud(GuiGraphics ctx, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.addGuiRenderNs(System.nanoTime() - rustrender$tGuiStart);
        if (!RustRenderNeoForgeMod.isActive() || !RustRenderNeoForgeMod.isShowHudOverlay()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()) return;

        long now = System.currentTimeMillis();
        if (now - rustrender$lastUpdateMs >= 250L) {
            rustrender$lastUpdateMs = now;
            RustRenderBackend b = RustRenderBackend.getInstance();
            String shaderTag = RustRenderNeoForgeMod.config().shadersEnabled ? " [Shaders]" : "";
            if (b.hasVulkanSwapchain()) {
                rustrender$cachedHud = String.format(
                        "RustRender VK (NeoForge)%s | %.0f FPS (1%% Low: %.0f) | P99: %.2fms | Chunks: %d/%d | VRAM: %.1fMB",
                        shaderTag, b.lastFps, b.lastOnePctLowFps, b.lastP99Ms,
                        b.lastDrawnChunks, b.lastDrawnChunks + b.lastCulledChunks, b.lastVramMb);
            } else {
                TerrainMdiRenderer mdi = b.terrainMdi();
                int totalQ = Math.max(1, mdi.lastDrawnQuads + mdi.lastCulledQuads);
                int cullPct = (mdi.lastCulledQuads * 100) / totalQ;
                rustrender$cachedHud = String.format(
                        "RustRender MDI (NeoForge)%s | %d FPS | Sec: %d/%d | Culled: %d%% | Arena: %.1fMB",
                        shaderTag, mc.getFps(),
                        mdi.lastDrawnSections, mdi.lastDrawnSections + mdi.lastCulledSections,
                        cullPct, mdi.lastArenaUsedMb);
            }
        }
        ctx.drawString(mc.font, rustrender$cachedHud, 6, 6, 0xFFE8F4FF, true);
    }
}
