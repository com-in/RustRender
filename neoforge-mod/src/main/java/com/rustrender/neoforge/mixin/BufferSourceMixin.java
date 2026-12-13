package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.EntityBatchState;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.SequencedMap;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 1. O(1) empty fast-path for endBatch() / endBatch(RenderType).
 * 2. 16-slot pooled ByteBufferBuilder batching during 3D world entity/block-entity rendering so
 *    entities with the same texture and entity shadows coalesce into minimal GPU draw calls
 *    instead of flushing on every entity/shadow switch.
 */
@Mixin(MultiBufferSource.BufferSource.class)
public abstract class BufferSourceMixin {
    @Shadow @Final protected SequencedMap<RenderType, ByteBufferBuilder> fixedBuffers;
    @Shadow @Final protected Map<RenderType, BufferBuilder> startedBuilders;

    @Shadow public abstract void endBatch(RenderType type);

    @Unique private final ArrayList<ByteBufferBuilder> rustrender$poolFree = new ArrayList<>(16);
    @Unique private final HashMap<RenderType, ByteBufferBuilder> rustrender$poolInUse = new HashMap<>(16);
    @Unique private boolean rustrender$flushingPool = false;

    @Inject(method = "getBuffer", at = @At("HEAD"), cancellable = true)
    private void rustrender$pooledEntityBuffer(RenderType type, CallbackInfoReturnable<VertexConsumer> cir) {
        if (!RustRenderNeoForgeMod.isActive() || !EntityBatchState.inWorldEntityPass) return;
        if (type == null || !type.canConsolidateConsecutiveGeometry() || type.sortOnUpload()) return;

        BufferBuilder existing = this.startedBuilders.get(type);
        if (existing != null) {
            cir.setReturnValue(existing);
            return;
        }
        if (this.fixedBuffers.containsKey(type)) return;
        if (rustrender$poolInUse.size() >= 16) return;

        ByteBufferBuilder bbb = rustrender$poolFree.isEmpty()
                ? new ByteBufferBuilder(8192)
                : rustrender$poolFree.remove(rustrender$poolFree.size() - 1);
        rustrender$poolInUse.put(type, bbb);
        BufferBuilder bb = new BufferBuilder(bbb, type.mode(), type.format());
        this.startedBuilders.put(type, bb);
        cir.setReturnValue(bb);
    }

    @Inject(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/BufferBuilder;)V", at = @At("TAIL"))
    private void rustrender$releasePooledBuffer(RenderType type, BufferBuilder builder, CallbackInfo ci) {
        ByteBufferBuilder bbb = rustrender$poolInUse.remove(type);
        if (bbb != null) {
            bbb.clear();
            if (rustrender$poolFree.size() < 16) {
                rustrender$poolFree.add(bbb);
            } else {
                bbb.close();
            }
        }
    }

    @Inject(method = "endLastBatch", at = @At("HEAD"))
    private void rustrender$flushPooledBuffers(CallbackInfo ci) {
        if (rustrender$flushingPool || rustrender$poolInUse.isEmpty()) return;
        rustrender$flushingPool = true;
        try {
            RenderType[] keys = rustrender$poolInUse.keySet().toArray(new RenderType[0]);
            for (int i = 0; i < keys.length; i++) {
                this.endBatch(keys[i]);
            }
        } finally {
            rustrender$flushingPool = false;
        }
    }

    @Inject(method = "endBatch()V", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipEmptyEndBatchAll(CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive() && this.startedBuilders.isEmpty() && rustrender$poolInUse.isEmpty()) {
            ci.cancel();
        }
    }

    @Inject(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipEmptyEndBatchType(RenderType type, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive() && this.startedBuilders.isEmpty()) {
            ci.cancel();
        }
    }
}
