package com.rustrender.neoforge.render;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Zero-allocation 3D Amanatides-Woo voxel DDA occlusion culler for Entities & BlockEntities (MC 1.21.11).
 */
public final class VoxelOcclusionCuller {
    private static final int CACHE_SIZE = 4096;
    private static final int CACHE_MASK = CACHE_SIZE - 1;
    private static final long CACHE_TTL_NS = 20_000_000L; // 50 Hz refresh

    private static final long[] cacheKeys = new long[CACHE_SIZE];
    private static final long[] cacheTimeNs = new long[CACHE_SIZE];
    private static final byte[] cacheVis = new byte[CACHE_SIZE];
    private static final BlockPos.MutableBlockPos MUT_POS = new BlockPos.MutableBlockPos();

    private VoxelOcclusionCuller() {}

    public static void clearCache() {
        java.util.Arrays.fill(cacheTimeNs, 0L);
    }

    public static boolean isAabbVisible(
            ClientLevel level, long entityKey,
            double camX, double camY, double camZ,
            AABB box) {
        double cx = (box.minX + box.maxX) * 0.5;
        double cy = (box.minY + box.maxY) * 0.5;
        double cz = (box.minZ + box.maxZ) * 0.5;
        double dx = cx - camX;
        double dy = cy - camY;
        double dz = cz - camZ;
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq <= 49.0 || distSq > 65536.0) return true;

        long now = System.nanoTime();
        int camQuant = (((int) Math.floor(camX * 2.0)) & 0x3FF)
                | ((((int) Math.floor(camY * 2.0)) & 0x3FF) << 10)
                | ((((int) Math.floor(camZ * 2.0)) & 0x3FF) << 20);
        long fullKey = entityKey ^ ((long) camQuant << 33);
        int slot = (int) ((fullKey ^ (fullKey >>> 32)) * 0x9E3779B97F4A7C15L >>> 52) & CACHE_MASK;

        if (cacheKeys[slot] == fullKey && (now - cacheTimeNs[slot]) < CACHE_TTL_NS) {
            return cacheVis[slot] != 0;
        }

        double pad = 0.25;
        double x0 = box.minX - pad, x1 = box.maxX + pad;
        double y0 = box.minY - pad, y1 = box.maxY + pad;
        double z0 = box.minZ - pad, z1 = box.maxZ + pad;

        boolean vis = isRayUnoccluded(level, camX, camY, camZ, cx, cy, cz)
                || isRayUnoccluded(level, camX, camY, camZ, x0, y1, z0)
                || isRayUnoccluded(level, camX, camY, camZ, x1, y1, z1)
                || isRayUnoccluded(level, camX, camY, camZ, x0, y1, z1)
                || isRayUnoccluded(level, camX, camY, camZ, x1, y1, z0)
                || isRayUnoccluded(level, camX, camY, camZ, x0, y0, z0)
                || isRayUnoccluded(level, camX, camY, camZ, x1, y0, z1)
                || isRayUnoccluded(level, camX, camY, camZ, x0, y0, z1)
                || isRayUnoccluded(level, camX, camY, camZ, x1, y0, z0);

        cacheKeys[slot] = fullKey;
        cacheTimeNs[slot] = now;
        cacheVis[slot] = (byte) (vis ? 1 : 0);
        return vis;
    }

    private static boolean isRayUnoccluded(
            ClientLevel level,
            double ox, double oy, double oz,
            double tx, double ty, double tz) {
        int x = (int) Math.floor(ox);
        int y = (int) Math.floor(oy);
        int z = (int) Math.floor(oz);
        int endX = (int) Math.floor(tx);
        int endY = (int) Math.floor(ty);
        int endZ = (int) Math.floor(tz);

        double dx = tx - ox, dy = ty - oy, dz = tz - oz;
        int stepX = dx >= 0.0 ? 1 : -1;
        int stepY = dy >= 0.0 ? 1 : -1;
        int stepZ = dz >= 0.0 ? 1 : -1;

        double tDeltaX = Math.abs(dx) > 1e-7 ? Math.abs(1.0 / dx) : 1e30;
        double tDeltaY = Math.abs(dy) > 1e-7 ? Math.abs(1.0 / dy) : 1e30;
        double tDeltaZ = Math.abs(dz) > 1e-7 ? Math.abs(1.0 / dz) : 1e30;

        double tMaxX = Math.abs(dx) > 1e-7 ? ((stepX > 0 ? (x + 1.0 - ox) : (ox - x)) * tDeltaX) : 1e30;
        double tMaxY = Math.abs(dy) > 1e-7 ? ((stepY > 0 ? (y + 1.0 - oy) : (oy - y)) * tDeltaY) : 1e30;
        double tMaxZ = Math.abs(dz) > 1e-7 ? ((stepZ > 0 ? (z + 1.0 - oz) : (oz - z)) * tDeltaZ) : 1e30;

        int maxSteps = Math.min(96, Math.abs(endX - x) + Math.abs(endY - y) + Math.abs(endZ - z));
        for (int i = 0; i < maxSteps; i++) {
            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) { x += stepX; tMaxX += tDeltaX; }
                else { z += stepZ; tMaxZ += tDeltaZ; }
            } else {
                if (tMaxY < tMaxZ) { y += stepY; tMaxY += tDeltaY; }
                else { z += stepZ; tMaxZ += tDeltaZ; }
            }
            if (x == endX && y == endY && z == endZ) return true;
            if (Math.abs(x - endX) + Math.abs(y - endY) + Math.abs(z - endZ) <= 1) continue;

            MUT_POS.set(x, y, z);
            BlockState state = level.getBlockState(MUT_POS);
            if (!state.isAir() && state.isSolidRender()) {
                return false;
            }
        }
        return true;
    }
}
