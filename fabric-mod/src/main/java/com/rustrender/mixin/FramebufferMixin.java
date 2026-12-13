package com.rustrender.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.rustrender.RustRenderMod;
import net.minecraft.client.gl.Framebuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Framebuffer.class)
public abstract class FramebufferMixin {
    @Shadow public int textureWidth;
    @Shadow public int textureHeight;
    @Shadow public int fbo;

    @Inject(method = "drawInternal", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastBlitToScreen(int width, int height, boolean disableBlend, CallbackInfo ci) {
        if (!RustRenderMod.isActive() || !disableBlend || this.fbo <= 0) return;

        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, this.fbo);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        int filter = (this.textureWidth == width && this.textureHeight == height) ? GL11.GL_NEAREST : GL11.GL_LINEAR;
        GL30.glBlitFramebuffer(0, 0, this.textureWidth, this.textureHeight, 0, 0, width, height,
                GL11.GL_COLOR_BUFFER_BIT, filter);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
        ci.cancel();
    }
}
