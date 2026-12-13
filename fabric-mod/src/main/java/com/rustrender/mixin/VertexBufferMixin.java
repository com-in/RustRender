package com.rustrender.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.rustrender.RustRenderMod;
import java.nio.ByteBuffer;
import net.minecraft.client.gl.VertexBuffer;
import net.minecraft.client.render.BuiltBuffer;
import net.minecraft.client.render.VertexFormat;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL15;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VertexBuffer.class)
public abstract class VertexBufferMixin {
    @Shadow @Final private VertexBuffer.Usage usage;
    @Shadow private int vertexBufferId;
    @Shadow @Nullable private VertexFormat vertexFormat;

    @Inject(method = "uploadVertexBuffer", at = @At("HEAD"), cancellable = true)
    private void rustrender$streamDynamicUpload(
            BuiltBuffer.DrawParameters parameters, @Nullable ByteBuffer buffer, CallbackInfoReturnable<VertexFormat> cir) {
        if (!RustRenderMod.isActive() || this.usage != VertexBuffer.Usage.DYNAMIC || buffer == null) return;

        boolean bound = false;
        VertexFormat newFormat = parameters.format();
        if (!newFormat.equals(this.vertexFormat)) {
            if (this.vertexFormat != null) {
                this.vertexFormat.clearState();
            }
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, this.vertexBufferId);
            newFormat.setupState();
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
