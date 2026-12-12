package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Recycles Rust Unified Terrain Arena slots immediately when a BuiltChunk is moved or deleted.
 */
@Mixin(ChunkBuilder.BuiltChunk.class)
public abstract class BuiltChunkMixin {
    @Shadow
    @Final
    BlockPos.Mutable origin;

    @Unique
    private boolean rustrender$hasOrigin = false;

    @Inject(method = "setOrigin", at = @At("HEAD"))
    private void rustrender$onSetOrigin(int x, int y, int z, CallbackInfo ci) {
        if (rustrender$hasOrigin && RustRenderMod.isActive()) {
            if (this.origin.getX() != x || this.origin.getY() != y || this.origin.getZ() != z) {
                RustRenderBackend.getInstance().terrainMdi().removeSection(
                        this.origin.getX() >> 4, this.origin.getY() >> 4, this.origin.getZ() >> 4);
            }
        }
        rustrender$hasOrigin = true;
    }

    @Inject(method = "clear", at = @At("HEAD"))
    private void rustrender$onClear(CallbackInfo ci) {
        if (rustrender$hasOrigin && RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().removeSection(
                    this.origin.getX() >> 4, this.origin.getY() >> 4, this.origin.getZ() >> 4);
        }
    }

    @Inject(method = "delete", at = @At("HEAD"))
    private void rustrender$onDelete(CallbackInfo ci) {
        if (rustrender$hasOrigin && RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().removeSection(
                    this.origin.getX() >> 4, this.origin.getY() >> 4, this.origin.getZ() >> 4);
            rustrender$hasOrigin = false;
        }
    }
}
