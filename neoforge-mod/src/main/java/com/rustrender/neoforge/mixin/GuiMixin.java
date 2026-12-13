package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.bench.RealGameBench;
import com.rustrender.neoforge.config.RustRenderConfig;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.render.TerrainMdiRenderer;
import com.rustrender.neoforge.shader.ExternalShaderPipeline;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.Entity;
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

    @Inject(method = "renderVignette", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipVignetteIfDisabled(GuiGraphics ctx, Entity entity, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isEnabled() && !RustRenderNeoForgeMod.config().vignette) {
            ci.cancel();
        }
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void rustrender$preGui(GuiGraphics ctx, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tGuiStart = System.nanoTime();
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$renderHud(GuiGraphics ctx, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.addGuiRenderNs(System.nanoTime() - rustrender$tGuiStart);
        if (!RustRenderNeoForgeMod.isActive()) return;
        RustRenderConfig cfg = RustRenderNeoForgeMod.config();
        if (!cfg.showHudOverlay && !cfg.showCoords) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()) return;

        long now = System.currentTimeMillis();
        if (now - rustrender$lastUpdateMs >= 200L) {
            rustrender$lastUpdateMs = now;
            StringBuilder sb = new StringBuilder(96);
            if (cfg.showHudOverlay) {
                RustRenderBackend b = RustRenderBackend.getInstance();
                ExternalShaderPipeline pipe = ExternalShaderPipeline.getInstance();
                String shaderTag = pipe.isActive() ? (" [" + pipe.getActivePackName() + "]") : "";
                if (!cfg.showExtendedFps) {
                    sb.append(mc.getFps()).append(" FPS").append(shaderTag);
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
                            shaderTag, mc.getFps(),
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
        int tw = mc.font.width(rustrender$cachedHud);
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        int x = switch (cfg.overlayCorner) {
            case 1, 3 -> sw - tw - 6;
            default -> 6;
        };
        int y = switch (cfg.overlayCorner) {
            case 2, 3 -> sh - 14;
            default -> 6;
        };
        if (cfg.hudTextBackground) {
            ctx.fill(x - 3, y - 2, x + tw + 3, y + 10, 0x88000000);
        }
        ctx.drawString(mc.font, rustrender$cachedHud, x, y, 0xFFE8F4FF, true);
    }
}
