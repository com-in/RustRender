package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips redundant glBindTexture + glTexParameteri mutations when a texture's blur/mipmap filter
 * state is unchanged (prevents NVIDIA OpenGL sampler-descriptor revalidation stalls on the block atlas).
 */
@Mixin(AbstractTexture.class)
public abstract class AbstractTextureMixin {
    @Shadow protected int id;
    @Shadow protected boolean blur;
    @Shadow protected boolean mipmap;

    @Unique private int rustrender$cachedId = -1;
    @Unique private boolean rustrender$filterApplied = false;

    @Inject(method = "setFilter", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipRedundantFilter(boolean newBlur, boolean newMipmap, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;
        if (this.id != -1 && this.id == rustrender$cachedId && rustrender$filterApplied
                && this.blur == newBlur && this.mipmap == newMipmap) {
            ci.cancel();
        }
    }

    @Inject(method = "setFilter", at = @At("TAIL"))
    private void rustrender$recordFilter(boolean newBlur, boolean newMipmap, CallbackInfo ci) {
        if (this.id != -1) {
            rustrender$cachedId = this.id;
            rustrender$filterApplied = true;
        }
    }

    @Inject(method = "releaseId", at = @At("HEAD"))
    private void rustrender$onReleaseId(CallbackInfo ci) {
        rustrender$cachedId = -1;
        rustrender$filterApplied = false;
    }
}
