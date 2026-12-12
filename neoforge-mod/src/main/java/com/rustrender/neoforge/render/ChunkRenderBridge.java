package com.rustrender.neoforge.render;

import com.rustrender.nativebridge.NativeRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.system.MemoryUtil;

public final class ChunkRenderBridge {
    private static final int PADDED_CELLS = 18 * 18 * 18;
    private static final ThreadLocal<ByteBuffer> SNAPSHOT_BUF = ThreadLocal.withInitial(() ->
            ByteBuffer.allocateDirect(PADDED_CELLS * 4).order(ByteOrder.nativeOrder()));

    @SuppressWarnings("deprecation")
    public long buildAndUploadSection(
            long nativeHandle, BlockAndTintGetter level, int sectionX, int sectionY, int sectionZ) {
        if (nativeHandle == 0L || level == null) return 0L;

        ByteBuffer buf = SNAPSHOT_BUF.get();
        buf.clear();

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int ox = sectionX << 4;
        int oy = sectionY << 4;
        int oz = sectionZ << 4;

        for (int ly = -1; ly <= 16; ly++) {
            int wy = oy + ly;
            for (int lz = -1; lz <= 16; lz++) {
                int wz = oz + lz;
                for (int lx = -1; lx <= 16; lx++) {
                    int wx = ox + lx;
                    pos.set(wx, wy, wz);
                    BlockState state = level.getBlockState(pos);

                    int blockLight = level.getBrightness(LightLayer.BLOCK, pos) & 0x0F;
                    int skyLight = level.getBrightness(LightLayer.SKY, pos) & 0x0F;
                    byte packedLight = (byte) (blockLight | (skyLight << 4));

                    short blockId = 0;
                    byte layerFlags = 0;
                    if (!state.isAir() && state.getRenderShape() != RenderShape.INVISIBLE) {
                        blockId = mapBlockToRenderId(state);
                        RenderType rt = ItemBlockRenderTypes.getChunkRenderType(state);
                        if (rt == RenderType.translucent()) {
                            layerFlags = 2;
                        } else if (rt == RenderType.cutout() || rt == RenderType.cutoutMipped()) {
                            layerFlags = 1;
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

    private static short mapBlockToRenderId(BlockState state) {
        if (state.is(Blocks.GRASS_BLOCK)) return 1;
        if (state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT)) return 2;
        if (state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE) || state.is(Blocks.COBBLESTONE)) return 3;
        if (state.is(Blocks.WATER)) return 4;
        if (state.is(Blocks.OAK_PLANKS) || state.is(Blocks.SPRUCE_PLANKS)) return 5;
        if (state.is(Blocks.OAK_LOG) || state.is(Blocks.SPRUCE_LOG)) return 6;
        if (state.is(Blocks.OAK_LEAVES) || state.is(Blocks.BIRCH_LEAVES) || state.is(Blocks.SPRUCE_LEAVES)) return 7;
        if (state.is(Blocks.SAND) || state.is(Blocks.GRAVEL)) return 8;
        int h = (state.getBlock().hashCode() & 0x7FFF);
        return (short) ((h % 16) + 1);
    }
}
