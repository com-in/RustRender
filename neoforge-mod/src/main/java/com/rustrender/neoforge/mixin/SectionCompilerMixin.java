package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.compat.SodiumCompat;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.render.TerrainMdiRenderer;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.client.renderer.RenderType;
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
    @Inject(method = "compile", at = @At("RETURN"))
    private void rustrender$onCompileSectionReturn(
            SectionPos sectionPos,
            RenderChunkRegion region,
            VertexSorting vertexSorting,
            SectionBufferBuilderPack buffers,
            CallbackInfoReturnable<SectionCompiler.Results> cir) {
        if (!RustRenderNeoForgeMod.isActive() || SodiumCompat.isTakeoverActive()) return;
        SectionCompiler.Results res = cir.getReturnValue();
        if (res == null) return;

        RustRenderBackend backend = RustRenderBackend.getInstance();
        int sx = sectionPos.x();
        int sy = sectionPos.y();
        int sz = sectionPos.z();

        if (backend.hasVulkanSwapchain() && region != null) {
            backend.chunks().buildAndUploadSection(backend.handle(), region, sx, sy, sz);
        }

        TerrainMdiRenderer mdi = backend.terrainMdi();
        if (!mdi.isReady()) return;

        boolean[] seen = new boolean[5];
        boolean allStaged = true;
        Iterator<Map.Entry<RenderType, MeshData>> it = res.renderedLayers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<RenderType, MeshData> entry = it.next();
            int layerId = TerrainMdiRenderer.mapLayerId(entry.getKey());
            if (layerId < 0) continue;
            seen[layerId] = true;
            MeshData md = entry.getValue();
            int quadCount = md.drawState().vertexCount() / 4;
            ByteBuffer vbuf = md.vertexBuffer();
            if (mdi.stageSectionLayer(sx, sy, sz, layerId, vbuf, quadCount)) {
                md.close();
                it.remove();
            } else {
                allStaged = false;
            }
        }
        for (int lid = 0; lid < 5; lid++) {
            if (!seen[lid]) {
                mdi.stageSectionLayer(sx, sy, sz, lid, null, 0);
            }
        }
        if (allStaged) {
            res.transparencyState = null;
        }
    }
}
