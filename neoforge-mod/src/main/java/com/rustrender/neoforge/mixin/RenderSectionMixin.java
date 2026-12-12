package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionRenderDispatcher.RenderSection.class)
public abstract class RenderSectionMixin {
    @Shadow
    @Final
    BlockPos.MutableBlockPos origin;

    @Unique
    private boolean rustrender$hasOrigin = false;

    @Inject(method = "setOrigin", at = @At("HEAD"))
    private void rustrender$onSetOrigin(int x, int y, int z, CallbackInfo ci) {
        if (rustrender$hasOrigin && RustRenderNeoForgeMod.isActive()) {
            if (this.origin.getX() != x || this.origin.getY() != y || this.origin.getZ() != z) {
                RustRenderBackend.getInstance().terrainMdi().removeSection(
                        this.origin.getX() >> 4, this.origin.getY() >> 4, this.origin.getZ() >> 4);
            }
        }
        rustrender$hasOrigin = true;
    }

    @Inject(method = "reset", at = @At("HEAD"))
    private void rustrender$onReset(CallbackInfo ci) {
        if (rustrender$hasOrigin && RustRenderNeoForgeMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().removeSection(
                    this.origin.getX() >> 4, this.origin.getY() >> 4, this.origin.getZ() >> 4);
        }
    }

    @Inject(method = "releaseBuffers", at = @At("HEAD"))
    private void rustrender$onRelease(CallbackInfo ci) {
        if (rustrender$hasOrigin && RustRenderNeoForgeMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().removeSection(
                    this.origin.getX() >> 4, this.origin.getY() >> 4, this.origin.getZ() >> 4);
            rustrender$hasOrigin = false;
        }
    }
}
