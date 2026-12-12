package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import com.rustrender.render.TerrainMdiRenderer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Renders a lightweight performance overlay (FPS, 1% Low, MDI draws, culled geometry, Arena VRAM)
 * without opening Minecraft's heavy F3 debug graph.
 */
@Mixin(InGameHud.class)
public abstract class InGameHudMixin {
    @Unique private String rustrender$cachedHud = "RustRender Active";
    @Unique private long rustrender$lastHudUpdateMs = 0L;

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$renderTelemetryOverlay(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (!RustRenderMod.isActive() || !RustRenderMod.isShowHudOverlay()) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden || mc.getDebugHud().shouldShowDebugHud()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - rustrender$lastHudUpdateMs >= 250L) {
            rustrender$lastHudUpdateMs = now;
            RustRenderBackend b = RustRenderBackend.getInstance();
            String shaderTag = RustRenderMod.config().shadersEnabled ? " [Shaders]" : "";
            if (b.hasVulkanSwapchain()) {
                rustrender$cachedHud = String.format(
                        "RustRender VK%s | %.0f FPS (1%% Low: %.0f) | P99: %.2fms | Chunks: %d/%d | VRAM: %.1fMB",
                        shaderTag, b.lastFps, b.lastOnePctLowFps, b.lastP99Ms,
                        b.lastDrawnChunks, b.lastDrawnChunks + b.lastCulledChunks, b.lastVramMb);
            } else {
                TerrainMdiRenderer mdi = b.terrainMdi();
                int totalQ = Math.max(1, mdi.lastDrawnQuads + mdi.lastCulledQuads);
                int cullPct = (mdi.lastCulledQuads * 100) / totalQ;
                rustrender$cachedHud = String.format(
                        "RustRender MDI%s | %d FPS | Sec: %d/%d | Culled: %d%% | Arena: %.1fMB",
                        shaderTag, mc.getCurrentFps(),
                        mdi.lastDrawnSections, mdi.lastDrawnSections + mdi.lastCulledSections,
                        cullPct, mdi.lastArenaUsedMb);
            }
        }
        context.drawTextWithShadow(mc.textRenderer, rustrender$cachedHud, 6, 6, 0xFFE8F4FF);
    }
}
