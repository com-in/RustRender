package com.rustrender.render;

import com.rustrender.nativebridge.NativeRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.block.BlockRenderType;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.LightType;
import org.lwjgl.system.MemoryUtil;

/**
 * Bridges Minecraft 1.21.1 chunk sections into RustRender's native 20-byte packed vertex arena
 * or offloads 18x18x18 padded voxel snapshots directly to Rust's greedy + AO mesher.
 */
public final class ChunkRenderBridge {
    private static final int PADDED_DIM = 18;
    private static final int PADDED_CELLS = PADDED_DIM * PADDED_DIM * PADDED_DIM; // 5832 cells
    private static final int CELL_STRIDE_BYTES = 4; // u16 block_id, u8 light, u8 flags

    // ThreadLocal off-heap snapshot buffer so Minecraft's chunk worker threads never allocate heap arrays
    private static final ThreadLocal<ByteBuffer> SNAPSHOT_BUF = ThreadLocal.withInitial(() ->
            ByteBuffer.allocateDirect(PADDED_CELLS * CELL_STRIDE_BYTES).order(ByteOrder.nativeOrder()));

    /**
     * Captures a padded 18x18x18 section snapshot from Minecraft's {@link BlockRenderView}
     * and dispatches it to Rust for greedy face merging, smooth AO, and Vulkan GPU arena upload.
     *
     * @return packed stats `(rawVisibleFaces << 32) | mergedQuads`
     */
    public long buildAndUploadSection(
            long nativeHandle,
            BlockRenderView world,
            int sectionX, int sectionY, int sectionZ) {
        if (nativeHandle == 0L || world == null) {
            return 0L;
        }
        ByteBuffer buf = SNAPSHOT_BUF.get();
        buf.clear();

        BlockPos.Mutable pos = new BlockPos.Mutable();
        int originX = sectionX << 4;
        int originY = sectionY << 4;
        int originZ = sectionZ << 4;

        for (int ly = -1; ly <= 16; ly++) {
            int wy = originY + ly;
            for (int lz = -1; lz <= 16; lz++) {
                int wz = originZ + lz;
                for (int lx = -1; lx <= 16; lx++) {
                    int wx = originX + lx;
                    pos.set(wx, wy, wz);
                    BlockState state = world.getBlockState(pos);

                    int blockLight = world.getLightLevel(LightType.BLOCK, pos) & 0x0F;
                    int skyLight = world.getLightLevel(LightType.SKY, pos) & 0x0F;
                    byte packedLight = (byte) (blockLight | (skyLight << 4));

                    short blockId = 0;
                    byte layerFlags = 0;

                    if (!state.isAir() && state.getRenderType() != BlockRenderType.INVISIBLE) {
                        blockId = mapBlockToRenderId(state);
                        RenderLayer rl = RenderLayers.getBlockLayer(state);
                        if (rl == RenderLayer.getTranslucent()) {
                            layerFlags = 2;
                        } else if (rl == RenderLayer.getCutout() || rl == RenderLayer.getCutoutMipped()) {
                            layerFlags = 1;
                        } else {
                            layerFlags = 0;
                        }
                    }

                    buf.putShort(blockId);
                    buf.put(packedLight);
                    buf.put(layerFlags);
                }
            }
        }

        return NativeRenderer.nativeMeshAndUploadSection(
                nativeHandle, sectionX, sectionY, sectionZ,
                MemoryUtil.memAddress(buf), PADDED_CELLS);
    }

    public void unloadSection(long nativeHandle, int sectionX, int sectionY, int sectionZ) {
        if (nativeHandle != 0L) {
            NativeRenderer.nativeRemoveChunkSection(nativeHandle, sectionX, sectionY, sectionZ);
        }
    }

    private static short mapBlockToRenderId(BlockState state) {
        if (state.isOf(Blocks.GRASS_BLOCK)) return 1;
        if (state.isOf(Blocks.DIRT) || state.isOf(Blocks.COARSE_DIRT)) return 2;
        if (state.isOf(Blocks.STONE) || state.isOf(Blocks.DEEPSLATE) || state.isOf(Blocks.COBBLESTONE)) return 3;
        if (state.isOf(Blocks.WATER)) return 4;
        if (state.isOf(Blocks.OAK_PLANKS) || state.isOf(Blocks.SPRUCE_PLANKS)) return 5;
        if (state.isOf(Blocks.OAK_LOG) || state.isOf(Blocks.SPRUCE_LOG)) return 6;
        if (state.isOf(Blocks.OAK_LEAVES) || state.isOf(Blocks.BIRCH_LEAVES) || state.isOf(Blocks.SPRUCE_LEAVES)) return 7;
        if (state.isOf(Blocks.SAND) || state.isOf(Blocks.GRAVEL)) return 8;
        // Stable deterministic non-zero hash for all other vanilla/modded blocks
        int h = (state.getBlock().hashCode() & 0x7FFF);
        return (short) ((h % 16) + 1);
    }
}
