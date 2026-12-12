package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.vertex.VertexSorting;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin {
    @Inject(method = "compile", at = @At("HEAD"))
    private void rustrender$onCompileSection(
            SectionPos sectionPos,
            RenderChunkRegion region,
            VertexSorting vertexSorting,
            SectionBufferBuilderPack buffers,
            CallbackInfoReturnable<SectionCompiler.Results> cir) {
        if (!RustRenderNeoForgeMod.isActive() || region == null) return;
        RustRenderBackend backend = RustRenderBackend.getInstance();
        backend.chunks().buildAndUploadSection(
                backend.handle(), region, sectionPos.x(), sectionPos.y(), sectionPos.z());
    }
}
