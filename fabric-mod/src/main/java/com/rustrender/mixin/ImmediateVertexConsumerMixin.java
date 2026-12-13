package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.EntityBatchState;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.SequencedMap;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.BufferAllocator;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VertexConsumerProvider.Immediate.class)
public abstract class ImmediateVertexConsumerMixin {
    @Shadow @Final protected SequencedMap<RenderLayer, BufferAllocator> layerBuffers;
    @Shadow @Final protected Map<RenderLayer, BufferBuilder> pending;

    @Shadow public abstract void draw(RenderLayer layer);

    @Unique private final ArrayList<BufferAllocator> rustrender$poolFree = new ArrayList<>(16);
    @Unique private final HashMap<RenderLayer, BufferAllocator> rustrender$poolInUse = new HashMap<>(16);
    @Unique private boolean rustrender$flushingPool = false;

    @Inject(method = "getBuffer", at = @At("HEAD"), cancellable = true)
    private void rustrender$pooledEntityBuffer(RenderLayer layer, CallbackInfoReturnable<VertexConsumer> cir) {
        if (!RustRenderMod.isActive() || !EntityBatchState.inWorldEntityPass) return;
        if (layer == null || !layer.areVerticesNotShared() || layer.isTranslucent()) return;

        BufferBuilder existing = this.pending.get(layer);
        if (existing != null) {
            cir.setReturnValue(existing);
            return;
        }
        if (this.layerBuffers.containsKey(layer)) return;
        if (rustrender$poolInUse.size() >= 16) return;

        BufferAllocator alloc = rustrender$poolFree.isEmpty()
                ? new BufferAllocator(8192)
                : rustrender$poolFree.remove(rustrender$poolFree.size() - 1);
        rustrender$poolInUse.put(layer, alloc);
        BufferBuilder bb = new BufferBuilder(alloc, layer.getDrawMode(), layer.getVertexFormat());
        this.pending.put(layer, bb);
        cir.setReturnValue(bb);
    }

    @Inject(method = "draw(Lnet/minecraft/client/render/RenderLayer;Lnet/minecraft/client/render/BufferBuilder;)V", at = @At("TAIL"))
    private void rustrender$releasePooledBuffer(RenderLayer layer, BufferBuilder builder, CallbackInfo ci) {
        BufferAllocator alloc = rustrender$poolInUse.remove(layer);
        if (alloc != null) {
            alloc.clear();
            if (rustrender$poolFree.size() < 16) {
                rustrender$poolFree.add(alloc);
            } else {
                alloc.close();
            }
        }
    }

    @Inject(method = "drawCurrentLayer", at = @At("HEAD"))
    private void rustrender$flushPooledBuffers(CallbackInfo ci) {
        if (rustrender$flushingPool || rustrender$poolInUse.isEmpty()) return;
        rustrender$flushingPool = true;
        try {
            RenderLayer[] keys = rustrender$poolInUse.keySet().toArray(new RenderLayer[0]);
            for (int i = 0; i < keys.length; i++) {
                this.draw(keys[i]);
            }
        } finally {
            rustrender$flushingPool = false;
        }
    }

    @Inject(method = "draw()V", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipEmptyDrawAll(CallbackInfo ci) {
        if (RustRenderMod.isActive() && this.pending.isEmpty() && rustrender$poolInUse.isEmpty()) {
            ci.cancel();
        }
    }

    @Inject(method = "draw(Lnet/minecraft/client/render/RenderLayer;)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipEmptyDrawLayer(RenderLayer layer, CallbackInfo ci) {
        if (RustRenderMod.isActive() && this.pending.isEmpty()) {
            ci.cancel();
        }
    }
}
