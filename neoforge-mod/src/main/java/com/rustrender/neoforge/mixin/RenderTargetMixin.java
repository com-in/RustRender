package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.bench.RealGameBench;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces Minecraft's fullscreen-quad shader + Tesselator + glBufferData blit with a single
 * hardware DMA GL30.glBlitFramebuffer call (zero shader bind, zero VBO upload, zero Java alloc).
 */
@Mixin(RenderTarget.class)
public abstract class RenderTargetMixin {
    @Shadow public int width;
    @Shadow public int height;
    @Shadow public int frameBufferId;

    @Unique private long rustrender$tBlitStart;

    @Inject(method = "_blitToScreen", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastBlitToScreen(int targetWidth, int targetHeight, boolean disableBlend, CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tBlitStart = System.nanoTime();
        if (!RustRenderNeoForgeMod.isActive() || !disableBlend || this.frameBufferId <= 0) return;

        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, this.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        int filter = (this.width == targetWidth && this.height == targetHeight) ? GL11.GL_NEAREST : GL11.GL_LINEAR;
        GL30.glBlitFramebuffer(0, 0, this.width, this.height, 0, 0, targetWidth, targetHeight,
                GL11.GL_COLOR_BUFFER_BIT, filter);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
        if (RealGameBench.ENABLED) {
            RealGameBench.addBlitNs(System.nanoTime() - rustrender$tBlitStart);
            RealGameBench.endGpuFrameTimer();
        }
        ci.cancel();
    }

    @Inject(method = "_blitToScreen", at = @At("TAIL"))
    private void rustrender$postBlitToScreen(int targetWidth, int targetHeight, boolean disableBlend, CallbackInfo ci) {
        if (RealGameBench.ENABLED) {
            RealGameBench.addBlitNs(System.nanoTime() - rustrender$tBlitStart);
            RealGameBench.endGpuFrameTimer();
        }
    }
}
