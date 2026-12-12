package com.rustrender.mixin;

import com.mojang.blaze3d.systems.VertexSorter;
import com.rustrender.RustRenderMod;
import com.rustrender.bench.RealGameBench;
import com.rustrender.compat.SodiumCompat;
import com.rustrender.render.RustRenderBackend;
import com.rustrender.render.TerrainMdiRenderer;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.client.render.BuiltBuffer;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.chunk.BlockBufferAllocatorStorage;
import net.minecraft.client.render.chunk.ChunkRendererRegion;
import net.minecraft.client.render.chunk.SectionBuilder;
import net.minecraft.util.math.ChunkSectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Intercepts Minecraft 1.21.1 chunk section rebuilds on background worker threads.
 * Stages exact baked-model vertices directly into Rust's lock-free 6-face bucketed
 * Unified Terrain Slab Arena and skips Vanilla's slow per-chunk OpenGL VAO/VBO allocations.
 */
@Mixin(SectionBuilder.class)
public abstract class SectionBuilderMixin {

    @Inject(method = "build", at = @At("RETURN"))
    private void rustrender$onBuildSectionReturn(
            ChunkSectionPos sectionPos,
            ChunkRendererRegion renderRegion,
            VertexSorter vertexSorter,
            BlockBufferAllocatorStorage allocatorStorage,
            CallbackInfoReturnable<SectionBuilder.RenderData> cir) {
        if (!RustRenderMod.isActive() || SodiumCompat.isTakeoverActive()) {
            return;
        }
        SectionBuilder.RenderData data = cir.getReturnValue();
        if (data == null) {
            return;
        }
        RustRenderBackend backend = RustRenderBackend.getInstance();
        int sx = sectionPos.getSectionX();
        int sy = sectionPos.getSectionY();
        int sz = sectionPos.getSectionZ();

        // Optional direct Vulkan mirror when Vulkan swapchain mode is active
        if (backend.hasVulkanSwapchain() && renderRegion != null) {
            backend.chunks().buildAndUploadSection(backend.handle(), renderRegion, sx, sy, sz);
        }

        TerrainMdiRenderer mdi = backend.terrainMdi();
        if (!mdi.isReady()) {
            return;
        }

        long t0 = RealGameBench.ENABLED ? System.nanoTime() : 0L;
        boolean[] seen = new boolean[5];
        boolean allStaged = true;

        Iterator<Map.Entry<RenderLayer, BuiltBuffer>> it = data.buffers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<RenderLayer, BuiltBuffer> entry = it.next();
            int layerId = TerrainMdiRenderer.mapLayerId(entry.getKey());
            if (layerId < 0) {
                continue;
            }
            seen[layerId] = true;
            BuiltBuffer bb = entry.getValue();
            int vertCount = bb.getDrawParameters().vertexCount();
            int quadCount = vertCount / 4;
            ByteBuffer vbuf = bb.getBuffer();
            if (mdi.stageSectionLayer(sx, sy, sz, layerId, vbuf, quadCount)) {
                // Free Minecraft's temporary BufferAllocator slice immediately & skip per-chunk GL VBO upload!
                bb.close();
                it.remove();
            } else {
                allStaged = false;
            }
        }

        // Clear any layers that became empty after block breaking/edits
        for (int lid = 0; lid < 5; lid++) {
            if (!seen[lid]) {
                mdi.stageSectionLayer(sx, sy, sz, lid, null, 0);
            }
        }
        if (allStaged) {
            data.translucencySortingData = null;
        }
        if (RealGameBench.ENABLED) {
            RealGameBench.recordChunkBuild(System.nanoTime() - t0);
        }
    }
}
