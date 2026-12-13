package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.config.RustRenderConfig;
import com.rustrender.render.RustRenderBackend;
import com.rustrender.render.TerrainMdiRenderer;
import com.rustrender.shader.ExternalShaderPipeline;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(InGameHud.class)
public abstract class InGameHudMixin {
    @Unique private String rustrender$cachedHud = "RustRender Active";
    @Unique private long rustrender$lastHudUpdateMs = 0L;

    @Inject(method = "renderVignetteOverlay", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipVignetteIfDisabled(DrawContext context, Entity entity, CallbackInfo ci) {
        if (RustRenderMod.isEnabled() && !RustRenderMod.config().vignette) {
            ci.cancel();
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$renderTelemetryOverlay(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;
        RustRenderConfig cfg = RustRenderMod.config();
        if (!cfg.showHudOverlay && !cfg.showCoords) return;

        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden || mc.getDebugHud().shouldShowDebugHud()) return;

        long now = System.currentTimeMillis();
        if (now - rustrender$lastHudUpdateMs >= 200L) {
            rustrender$lastHudUpdateMs = now;
            StringBuilder sb = new StringBuilder(96);
            if (cfg.showHudOverlay) {
                RustRenderBackend b = RustRenderBackend.getInstance();
                ExternalShaderPipeline pipe = ExternalShaderPipeline.getInstance();
                String shaderTag = pipe.isActive() ? (" [" + pipe.getActivePackName() + "]") : "";
                if (!cfg.showExtendedFps) {
                    sb.append(mc.getCurrentFps()).append(" FPS").append(shaderTag);
                } else if (b.hasVulkanSwapchain()) {
                    sb.append(String.format(
                            "RustRender VK%s | %.0f FPS (1%% Low: %.0f) | P99: %.2fms | Chunks: %d/%d | VRAM: %.1fMB",
                            shaderTag, b.lastFps, b.lastOnePctLowFps, b.lastP99Ms,
                            b.lastDrawnChunks, b.lastDrawnChunks + b.lastCulledChunks, b.lastVramMb));
                } else {
                    TerrainMdiRenderer mdi = b.terrainMdi();
                    int totalQ = Math.max(1, mdi.lastDrawnQuads + mdi.lastCulledQuads);
                    int cullPct = (mdi.lastCulledQuads * 100) / totalQ;
                    sb.append(String.format(
                            "RustRender MDI%s | %d FPS | Sec: %d/%d | Culled: %d%% | Arena: %.1fMB",
                            shaderTag, mc.getCurrentFps(),
                            mdi.lastDrawnSections, mdi.lastDrawnSections + mdi.lastCulledSections,
                            cullPct, mdi.lastArenaUsedMb));
                }
            }
            if (cfg.showCoords && mc.player != null) {
                if (!sb.isEmpty()) sb.append(" | ");
                sb.append(String.format("XYZ: %d, %d, %d",
                        (int) Math.floor(mc.player.getX()),
                        (int) Math.floor(mc.player.getY()),
                        (int) Math.floor(mc.player.getZ())));
            }
            rustrender$cachedHud = sb.toString();
        }
        if (rustrender$cachedHud.isEmpty()) return;

        int tw = mc.textRenderer.getWidth(rustrender$cachedHud);
        int sw = mc.getWindow().getScaledWidth();
        int sh = mc.getWindow().getScaledHeight();
        int x = switch (cfg.overlayCorner) { case 1, 3 -> sw - tw - 6; default -> 6; };
        int y = switch (cfg.overlayCorner) { case 2, 3 -> sh - 14; default -> 6; };
        if (cfg.hudTextBackground) {
            context.fill(x - 3, y - 2, x + tw + 3, y + 10, 0x88000000);
        }
        context.drawTextWithShadow(mc.textRenderer, rustrender$cachedHud, x, y, 0xFFE8F4FF);
    }
}
