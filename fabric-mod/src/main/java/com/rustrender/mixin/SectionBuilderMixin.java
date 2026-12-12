package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import net.minecraft.client.render.chunk.BlockBufferAllocatorStorage;
import net.minecraft.client.render.chunk.ChunkRendererRegion;
import net.minecraft.client.render.chunk.SectionBuilder;
import net.minecraft.util.math.ChunkSectionPos;
import com.mojang.blaze3d.systems.VertexSorter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Intercepts Minecraft 1.21.1 chunk section rebuilds and dispatches the 18x18x18 padded voxel
 * region directly to RustRender's native greedy + smooth AO mesher & Vulkan GPU slab arena.
 */
@Mixin(SectionBuilder.class)
public abstract class SectionBuilderMixin {

    @Inject(method = "build", at = @At("HEAD"))
    private void rustrender$onBuildSection(
            ChunkSectionPos sectionPos,
            ChunkRendererRegion renderRegion,
            VertexSorter vertexSorter,
            BlockBufferAllocatorStorage allocatorStorage,
            CallbackInfoReturnable<SectionBuilder.RenderData> cir) {
        if (!RustRenderMod.isActive() || renderRegion == null) {
            return;
        }
        RustRenderBackend backend = RustRenderBackend.getInstance();
        backend.chunks().buildAndUploadSection(
                backend.handle(),
                renderRegion,
                sectionPos.getSectionX(),
                sectionPos.getSectionY(),
                sectionPos.getSectionZ());
    }
}
