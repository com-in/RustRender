package com.rustrender.render;

import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Zero-allocation 3D Amanatides-Woo voxel DDA occlusion culler for entities & block entities.
 *
 * Guarantees zero visual pop-in:
 * - Only full opaque solid cubes (isOpaque() && isOpaqueFullCube()) can occlude a ray
 *   (glass, leaves, fences, slabs, stairs, water, etc. are always transparent to rays).
 * - Tests 9 points (center + 8 padded AABB corners); if ANY ray reaches the target, it renders.
 * - Unloaded chunks and start/end voxels are conservatively treated as transparent.
 * - Caches results for 20 ms (50 Hz) with instant invalidation if camera or target moves >= 1 block.
 */
public final class VoxelOcclusionCuller {
    private static final int CACHE_SIZE = 2048;
    private static final int CACHE_MASK = CACHE_SIZE - 1;
    private static final long CACHE_TTL_NS = 20_000_000L; // 20 ms (50 Hz)

    private static final long[] cacheKey = new long[CACHE_SIZE];
    private static final long[] cacheCamBlk = new long[CACHE_SIZE];
    private static final long[] cacheEntBlk = new long[CACHE_SIZE];
    private static final long[] cacheExpireNs = new long[CACHE_SIZE];
    private static final byte[] cacheVisible = new byte[CACHE_SIZE];
    private static int cacheWorldHash = 0;

    private static final BlockPos.Mutable MUT_POS = new BlockPos.Mutable();

    private VoxelOcclusionCuller() {}

    public static void clearCache() {
        for (int i = 0; i < CACHE_SIZE; i++) {
            cacheExpireNs[i] = 0L;
        }
    }

    public static boolean isBoxVisible(
            ClientWorld world,
            long objectKey,
            double camX, double camY, double camZ,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ) {
        if (world == null) return true;

        int worldHash = System.identityHashCode(world);
        if (worldHash != cacheWorldHash) {
            cacheWorldHash = worldHash;
            clearCache();
        }

        int camBx = (int) Math.floor(camX);
        int camBy = (int) Math.floor(camY);
        int camBz = (int) Math.floor(camZ);
        long camPacked = packBlock(camBx, camBy, camBz);

        double cx = (minX + maxX) * 0.5;
        double cy = (minY + maxY) * 0.5;
        double cz = (minZ + maxZ) * 0.5;
        long entPacked = packBlock((int) Math.floor(cx), (int) Math.floor(cy), (int) Math.floor(cz));

        long now = System.nanoTime();
        int slot = ((int) (objectKey ^ (objectKey >>> 32))) & CACHE_MASK;
        if (cacheKey[slot] == objectKey
                && cacheCamBlk[slot] == camPacked
                && cacheEntBlk[slot] == entPacked
                && now < cacheExpireNs[slot]) {
            return cacheVisible[slot] != 0;
        }

        double x0 = minX - 0.35;
        double y0 = minY - 0.15;
        double z0 = minZ - 0.35;
        double x1 = maxX + 0.35;
        double y1 = maxY + 0.35;
        double z1 = maxZ + 0.35;

        boolean visible = isRayClear(world, camX, camY, camZ, cx, cy, cz)
                || isRayClear(world, camX, camY, camZ, x0, y1, z0)
                || isRayClear(world, camX, camY, camZ, x1, y1, z1)
                || isRayClear(world, camX, camY, camZ, x0, y1, z1)
                || isRayClear(world, camX, camY, camZ, x1, y1, z0)
                || isRayClear(world, camX, camY, camZ, x0, y0, z0)
                || isRayClear(world, camX, camY, camZ, x1, y0, z1)
                || isRayClear(world, camX, camY, camZ, x0, y0, z1)
                || isRayClear(world, camX, camY, camZ, x1, y0, z0);

        cacheKey[slot] = objectKey;
        cacheCamBlk[slot] = camPacked;
        cacheEntBlk[slot] = entPacked;
        cacheExpireNs[slot] = now + CACHE_TTL_NS;
        cacheVisible[slot] = (byte) (visible ? 1 : 0);
        return visible;
    }

    public static boolean isBoxVisible(
            ClientWorld world, long objectKey,
            double camX, double camY, double camZ, Box box) {
        return isBoxVisible(world, objectKey, camX, camY, camZ,
                box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
    }

    private static boolean isRayClear(
            ClientWorld world,
            double x0, double y0, double z0,
            double x1, double y1, double z1) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq < 1.0) return true;

        int bx = (int) Math.floor(x0);
        int by = (int) Math.floor(y0);
        int bz = (int) Math.floor(z0);
        int endX = (int) Math.floor(x1);
        int endY = (int) Math.floor(y1);
        int endZ = (int) Math.floor(z1);

        int stepX = dx > 0 ? 1 : (dx < 0 ? -1 : 0);
        int stepY = dy > 0 ? 1 : (dy < 0 ? -1 : 0);
        int stepZ = dz > 0 ? 1 : (dz < 0 ? -1 : 0);

        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : 1e30;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : 1e30;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : 1e30;

        double tMaxX = stepX > 0 ? (bx + 1.0 - x0) * tDeltaX : (stepX < 0 ? (x0 - bx) * tDeltaX : 1e30);
        double tMaxY = stepY > 0 ? (by + 1.0 - y0) * tDeltaY : (stepY < 0 ? (y0 - by) * tDeltaY : 1e30);
        double tMaxZ = stepZ > 0 ? (bz + 1.0 - z0) * tDeltaZ : (stepZ < 0 ? (z0 - bz) * tDeltaZ : 1e30);

        int minBuildY = world.getBottomY();
        int maxBuildY = world.getTopY();
        int minSecY = minBuildY >> 4;

        int cachedCx = Integer.MIN_VALUE;
        int cachedCz = Integer.MIN_VALUE;
        WorldChunk cachedChunk = null;

        int maxSteps = 220;
        for (int step = 0; step < maxSteps; step++) {
            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) {
                    bx += stepX;
                    tMaxX += tDeltaX;
                } else {
                    bz += stepZ;
                    tMaxZ += tDeltaZ;
                }
            } else {
                if (tMaxY < tMaxZ) {
                    by += stepY;
                    tMaxY += tDeltaY;
                } else {
                    bz += stepZ;
                    tMaxZ += tDeltaZ;
                }
            }

            if (bx == endX && by == endY && bz == endZ) {
                return true;
            }
            if (tMaxX > 1.001 && tMaxY > 1.001 && tMaxZ > 1.001) {
                return true;
            }
            if (by < minBuildY || by >= maxBuildY) {
                continue;
            }

            int cx = bx >> 4;
            int cz = bz >> 4;
            if (cx != cachedCx || cz != cachedCz) {
                cachedCx = cx;
                cachedCz = cz;
                cachedChunk = world.getChunkManager().getWorldChunk(cx, cz, false);
                if (cachedChunk == null) {
                    return true;
                }
            }

            int secIdx = (by >> 4) - minSecY;
            ChunkSection[] sections = cachedChunk.getSectionArray();
            if (secIdx < 0 || secIdx >= sections.length) continue;
            ChunkSection sec = sections[secIdx];
            if (sec == null || sec.isEmpty()) continue;

            BlockState state = sec.getBlockState(bx & 15, by & 15, bz & 15);
            if (state.isOpaque()) {
                MUT_POS.set(bx, by, bz);
                if (state.isOpaqueFullCube(world, MUT_POS)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static long packBlock(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }
}
