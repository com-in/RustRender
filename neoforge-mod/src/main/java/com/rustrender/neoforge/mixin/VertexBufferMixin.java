package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.nio.ByteBuffer;
import javax.annotation.Nullable;
import org.lwjgl.opengl.GL15;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Optimizes dynamic immediate-mode VertexBuffer uploads with power-of-2 GL_STREAM_DRAW orphaning
 * + glBufferSubData so NVIDIA/AMD drivers recycle pre-allocated stream pool blocks instead of
 * allocating/freeing odd-sized VRAM blocks on every entity/sky/GUI draw call.
 */
@Mixin(VertexBuffer.class)
public abstract class VertexBufferMixin {
    @Shadow @Final private VertexBuffer.Usage usage;
    @Shadow private int vertexBufferId;
    @Shadow @Nullable private VertexFormat format;

    @Inject(method = "uploadVertexBuffer", at = @At("HEAD"), cancellable = true)
    private void rustrender$streamDynamicUpload(
            MeshData.DrawState drawState, @Nullable ByteBuffer buffer, CallbackInfoReturnable<VertexFormat> cir) {
        if (!RustRenderNeoForgeMod.isActive() || this.usage != VertexBuffer.Usage.DYNAMIC || buffer == null) return;

        boolean bound = false;
        VertexFormat newFormat = drawState.format();
        if (!newFormat.equals(this.format)) {
            if (this.format != null) {
                this.format.clearBufferState();
            }
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, this.vertexBufferId);
            newFormat.setupBufferState();
            bound = true;
        }
        if (!bound) {
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, this.vertexBufferId);
        }
        int needed = buffer.remaining();
        int bucket = needed <= 4096 ? 4096 : (Integer.highestOneBit(needed - 1) << 1);
        GL15.nglBufferData(GL15.GL_ARRAY_BUFFER, bucket, 0L, GL15.GL_STREAM_DRAW);
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, buffer);
        cir.setReturnValue(newFormat);
    }
}
