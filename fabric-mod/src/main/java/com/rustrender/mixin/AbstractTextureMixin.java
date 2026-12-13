package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import net.minecraft.client.texture.AbstractTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractTexture.class)
public abstract class AbstractTextureMixin {
    @Shadow protected int glId;
    @Shadow protected boolean bilinear;
    @Shadow protected boolean mipmap;

    @Unique private int rustrender$cachedId = -1;
    @Unique private boolean rustrender$filterApplied = false;

    @Inject(method = "setFilter", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipRedundantFilter(boolean newBilinear, boolean newMipmap, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;
        if (this.glId != -1 && this.glId == rustrender$cachedId && rustrender$filterApplied
                && this.bilinear == newBilinear && this.mipmap == newMipmap) {
            ci.cancel();
        }
    }

    @Inject(method = "setFilter", at = @At("TAIL"))
    private void rustrender$recordFilter(boolean newBilinear, boolean newMipmap, CallbackInfo ci) {
        if (this.glId != -1) {
            rustrender$cachedId = this.glId;
            rustrender$filterApplied = true;
        }
    }

    @Inject(method = "clearGlId", at = @At("HEAD"))
    private void rustrender$onClearGlId(CallbackInfo ci) {
        rustrender$cachedId = -1;
        rustrender$filterApplied = false;
    }
}
