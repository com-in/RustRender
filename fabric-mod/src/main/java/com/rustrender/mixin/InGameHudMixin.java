package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Renders a lightweight mobile performance overlay (FPS, 1% Low, P99 frame time, culled chunks, VRAM)
 * without opening Minecraft's heavy F3 debug graph.
 */
@Mixin(InGameHud.class)
public abstract class InGameHudMixin {

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$renderTelemetryOverlay(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (!RustRenderMod.isActive() || !RustRenderMod.isShowHudOverlay()) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden || mc.getDebugHud().shouldShowDebugHud()) {
            return;
        }
        RustRenderBackend b = RustRenderBackend.getInstance();
        String line = String.format(
                "RustRender VK | %.0f FPS (1%% Low: %.0f) | P99: %.2fms | Chunks: %d/%d | VRAM: %.1fMB (%d allocs)",
                b.lastFps,
                b.lastOnePctLowFps,
                b.lastP99Ms,
                b.lastDrawnChunks,
                b.lastDrawnChunks + b.lastCulledChunks,
                b.lastVramMb,
                b.lastVkAllocs);
        context.drawTextWithShadow(mc.textRenderer, line, 6, 6, 0xFFE8F4FF);
    }
}
