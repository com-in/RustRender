package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import net.minecraft.client.gui.DrawContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mirrors Minecraft 1.21.1 2D GUI/HUD fill rectangles and scissor regions into RustRender's
 * batched Vulkan GUI pipeline (handling Android pre-rotation automatically).
 */
@Mixin(DrawContext.class)
public abstract class DrawContextMixin {

    @Inject(method = "fill(IIIII)V", at = @At("HEAD"))
    private void rustrender$onFillRect(int x1, int y1, int x2, int y2, int color, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) {
            return;
        }
        RustRenderBackend backend = RustRenderBackend.getInstance();
        if (!backend.hasVulkanSwapchain()) {
            return;
        }
        // Convert ARGB (Minecraft) -> RGBA (RustRender)
        int a = (color >>> 24) & 0xFF;
        int r = (color >>> 16) & 0xFF;
        int g = (color >>> 8) & 0xFF;
        int b = color & 0xFF;
        int rgba = (a << 24) | (b << 16) | (g << 8) | r;

        backend.gui().pushQuad(
                backend.handle(), 0,
                x1, y1, x2, y2,
                0f, 0f, 1f, 1f,
                rgba, 0);
    }

    @Inject(method = "enableScissor", at = @At("HEAD"))
    private void rustrender$onEnableScissor(int x1, int y1, int x2, int y2, CallbackInfo ci) {
        if (RustRenderMod.isActive()) {
            RustRenderBackend backend = RustRenderBackend.getInstance();
            if (backend.hasVulkanSwapchain()) {
                backend.gui().pushScissor(backend.handle(), x1, y1, Math.max(0, x2 - x1), Math.max(0, y2 - y1));
            }
        }
    }

    @Inject(method = "disableScissor", at = @At("HEAD"))
    private void rustrender$onDisableScissor(CallbackInfo ci) {
        if (RustRenderMod.isActive()) {
            RustRenderBackend backend = RustRenderBackend.getInstance();
            if (backend.hasVulkanSwapchain()) {
                backend.gui().popScissor(backend.handle());
            }
        }
    }
}
