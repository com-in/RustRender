package com.rustrender.neoforge.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.rustrender.nativebridge.NativeRenderer;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.config.RustRenderConfig;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import org.joml.Matrix4f;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.ARBInstancedArrays;
import org.lwjgl.opengl.ARBMultiDrawIndirect;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryUtil;

/**
 * RustRender v0.5.3 Real-Game Unified Terrain Multi-Draw Indirect (MDI) Renderer for NeoForge 1.21.1.
 */
public final class TerrainMdiRenderer {
    // 4,194,304 quads * 64 bytes/quad = 256 MiB GPU-local arena (supports 32-chunk dense lush-cave worlds!)
    private static final int ARENA_CAPACITY_QUADS = 4_194_304;
    private static final long ARENA_CAPACITY_BYTES = (long) ARENA_CAPACITY_QUADS * 64L;
    private static final int SHARED_IBO_QUADS = 16_384;
    private static final int MAX_DRAWS_PER_LAYER = 32_768;
    private static final int MAX_UPLOADS_PER_DRAIN = 32;
    private static final int MAX_VISIBLE_SECTIONS = 16_384;
    private static final int LAYER_SLOTS = 5;
    private static final int RING_SLOTS = 4;
    private static final int TOTAL_RING_SLOTS = LAYER_SLOTS * RING_SLOTS;

    private long mdiHandle = 0L;
    private boolean glInitialized = false;
    private boolean supported = false;
    private boolean hasMdi = false;
    private boolean useArbMdi = false;

    // 4-slot ring per layer: zero CPU-GPU glBufferSubData pipeline stalls when rotating/moving camera!
    private final int[] vaos = new int[TOTAL_RING_SLOTS];
    private int arenaVboId = 0;
    private int sharedIboId = 0;

    // Zero-memset generation-stamped O(1) visible section hash set (8192 slots = 64 KiB, fits in L1/L2)
    private static final int VIS_SET_MASK = 8_191;
    private final long[] visSectionKeys = new long[VIS_SET_MASK + 1];
    private final int[] visSectionGen = new int[VIS_SET_MASK + 1];
    private int visCurGen = 1;
    private volatile boolean visSetPopulated = false;

    private final int[] indirectBos = new int[TOTAL_RING_SLOTS];
    private final int[] offsetVbos = new int[TOTAL_RING_SLOTS];
    private final int[] activeRingSlot = new int[LAYER_SLOTS];
    private final long[] cachedRevs = new long[LAYER_SLOTS];
    private final int[] cachedCamCellX = new int[LAYER_SLOTS];
    private final int[] cachedCamCellY = new int[LAYER_SLOTS];
    private final int[] cachedCamCellZ = new int[LAYER_SLOTS];
    private final int[] cachedLookHash = new int[LAYER_SLOTS];
    private final int[] cachedAnchorX = new int[LAYER_SLOTS];
    private final int[] cachedAnchorY = new int[LAYER_SLOTS];
    private final int[] cachedAnchorZ = new int[LAYER_SLOTS];
    private final int[] cachedDrawCounts = new int[LAYER_SLOTS];
    private final int[] cachedDrawnSecs = new int[LAYER_SLOTS];
    private final int[] cachedCulledSecs = new int[LAYER_SLOTS];
    private final int[] cachedDrawnQuads = new int[LAYER_SLOTS];
    private final int[] cachedCulledQuads = new int[LAYER_SLOTS];

    private int anchorX = Integer.MIN_VALUE;
    private int anchorY = Integer.MIN_VALUE;
    private int anchorZ = Integer.MIN_VALUE;

    private int fastSolidProg = 0;
    private int fastCutoutProg = 0;
    private int shaderSolidProg = 0;
    private int shaderCutoutProg = 0;
    private final ShaderUniforms fastSolidUni = new ShaderUniforms();
    private final ShaderUniforms fastCutoutUni = new ShaderUniforms();
    private final ShaderUniforms shaderSolidUni = new ShaderUniforms();
    private final ShaderUniforms shaderCutoutUni = new ShaderUniforms();

    private final FloatBuffer mvpBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final ByteBuffer cmdsScratch = ByteBuffer.allocateDirect(MAX_DRAWS_PER_LAYER * 20).order(ByteOrder.nativeOrder());
    private final ByteBuffer offsetsScratch = ByteBuffer.allocateDirect(MAX_DRAWS_PER_LAYER * 16).order(ByteOrder.nativeOrder());
    private final IntBuffer statsBuf = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asIntBuffer();
    private final LongBuffer uploadMetaBuf = ByteBuffer.allocateDirect(MAX_UPLOADS_PER_DRAIN * 24).order(ByteOrder.nativeOrder()).asLongBuffer();
    private final IntBuffer visibleCoordsBuf = ByteBuffer.allocateDirect(MAX_VISIBLE_SECTIONS * 12).order(ByteOrder.nativeOrder()).asIntBuffer();

    private final long mvpPtr = MemoryUtil.memAddress(mvpBuf);
    private final long cmdsScratchPtr = MemoryUtil.memAddress(cmdsScratch);
    private final long offsetsScratchPtr = MemoryUtil.memAddress(offsetsScratch);
    private final long statsPtr = MemoryUtil.memAddress(statsBuf);
    private final long uploadMetaPtr = MemoryUtil.memAddress(uploadMetaBuf);
    private final long visibleCoordsPtr = MemoryUtil.memAddress(visibleCoordsBuf);

    private final Matrix4f tmpMvp = new Matrix4f();
    private final float[] tmpMvpArr = new float[16];
    private long uploadsDrainedFrame = -1L;
    private long frameSeq = 0L;
    private int lastVisibleHash = 0;
    private int lastVisibleCount = -1;

    public volatile int lastDrawCommands;
    public volatile int lastDrawnSections;
    public volatile int lastCulledSections;
    public volatile int lastDrawnQuads;
    public volatile int lastCulledQuads;
    public volatile float lastArenaUsedMb;

    private static final class ShaderUniforms {
        int uMvp, uCamRelAnchor, uColorModulator, uFogParams, uFogColor, uFogShape;
        int uSampler0, uSampler2, uShaderParams, uToneParams, uFallbackOffset;

        void resolve(int prog) {
            uMvp = GL20.glGetUniformLocation(prog, "uMvp");
            uCamRelAnchor = GL20.glGetUniformLocation(prog, "uCamRelAnchor");
            uColorModulator = GL20.glGetUniformLocation(prog, "uColorModulator");
            uFogParams = GL20.glGetUniformLocation(prog, "uFogParams");
            uFogColor = GL20.glGetUniformLocation(prog, "uFogColor");
            uFogShape = GL20.glGetUniformLocation(prog, "uFogShape");
            uSampler0 = GL20.glGetUniformLocation(prog, "uSampler0");
            uSampler2 = GL20.glGetUniformLocation(prog, "uSampler2");
            GlStateManager._glUseProgram(prog);
            if (uSampler0 >= 0) GL20.glUniform1i(uSampler0, 0);
            if (uSampler2 >= 0) GL20.glUniform1i(uSampler2, 2);
            uShaderParams = GL20.glGetUniformLocation(prog, "uShaderParams");
            uToneParams = GL20.glGetUniformLocation(prog, "uToneParams");
            uFallbackOffset = GL20.glGetUniformLocation(prog, "uFallbackOffset");
        }
    }

    public synchronized void ensureNativeCreated() {
        if (mdiHandle == 0L && RustRenderNeoForgeMod.isEnabled()) {
            mdiHandle = NativeRenderer.nativeMdiCreate(ARENA_CAPACITY_QUADS);
            RustRenderNeoForgeMod.LOGGER.info("[RustRender MDI] Created 16B-compact native Rust terrain arena ({} MiB)",
                    ARENA_CAPACITY_BYTES / (1024 * 1024));
        }
    }

    public boolean isReady() {
        return mdiHandle != 0L && (!glInitialized || supported);
    }

    public static int mapLayerId(RenderType layer) {
        if (layer == RenderType.solid()) return 0;
        if (layer == RenderType.cutoutMipped()) return 1;
        if (layer == RenderType.cutout()) return 2;
        if (layer == RenderType.translucent()) return 3;
        if (layer == RenderType.tripwire()) return 4;
        return -1;
    }

    public boolean stageSectionLayer(int sx, int sy, int sz, int layerId, ByteBuffer vertexBuf, int quadCount) {
        if (mdiHandle == 0L || layerId < 0) return false;
        long ptr = (vertexBuf != null && quadCount > 0) ? MemoryUtil.memAddress(vertexBuf) : 0L;
        return NativeRenderer.nativeMdiStageLayer(mdiHandle, sx, sy, sz, layerId, ptr, quadCount) >= 0;
    }

    public void removeSection(int sx, int sy, int sz) {
        if (mdiHandle != 0L) {
            NativeRenderer.nativeMdiRemoveSection(mdiHandle, sx, sy, sz);
        }
    }

    public void clearAll() {
        lastVisibleCount = -1;
        lastVisibleHash = 0;
        visSetPopulated = false;
        java.util.Arrays.fill(visSectionKeys, Long.MIN_VALUE);
        for (int i = 0; i < LAYER_SLOTS; i++) {
            cachedRevs[i] = -1L;
            cachedDrawCounts[i] = 0;
        }
        if (mdiHandle != 0L) {
            NativeRenderer.nativeMdiClearAll(mdiHandle);
        }
    }

    private static long packSecKey(int sx, int sy, int sz) {
        return (((long) sx & 0x3FFFFFL) << 42) | (((long) sz & 0x3FFFFFL) << 20) | ((long) sy & 0xFFFFFL);
    }

    private void visSetInsert(long key, int gen) {
        int slot = (int) ((key ^ (key >>> 32)) * 0x9E3779B97F4A7C15L >>> 51) & VIS_SET_MASK;
        while (true) {
            if (visSectionGen[slot] != gen) {
                visSectionGen[slot] = gen;
                visSectionKeys[slot] = key;
                return;
            }
            if (visSectionKeys[slot] == key) return;
            slot = (slot + 1) & VIS_SET_MASK;
        }
    }

    private boolean visSetContains(long key) {
        int gen = visCurGen;
        int slot = (int) ((key ^ (key >>> 32)) * 0x9E3779B97F4A7C15L >>> 51) & VIS_SET_MASK;
        while (true) {
            if (visSectionGen[slot] != gen) return false;
            if (visSectionKeys[slot] == key) return true;
            slot = (slot + 1) & VIS_SET_MASK;
        }
    }

    /**
     * O(1) cave-occlusion visibility check for entities & block entities (checks section + vertical neighbors).
     */
    public boolean isSectionVisibleForEntities(int sx, int sy, int sz) {
        if (!visSetPopulated) return true;
        return visSetContains(packSecKey(sx, sy, sz))
                || visSetContains(packSecKey(sx, sy - 1, sz))
                || visSetContains(packSecKey(sx, sy + 1, sz));
    }

    public void syncVisibleSections(ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections) {
        if (mdiHandle == 0L || visibleSections == null) return;
        int n = Math.min(visibleSections.size(), MAX_VISIBLE_SECTIONS);
        int hash = n;
        for (int i = 0; i < n; i++) {
            BlockPos org = visibleSections.get(i).getOrigin();
            hash = hash * 31 + org.getX() + org.getY() * 17 + org.getZ() * 257;
        }
        if (n == lastVisibleCount && hash == lastVisibleHash) return;
        lastVisibleCount = n;
        lastVisibleHash = hash;

        int nextGen = visCurGen + 1;
        if (nextGen == 0) {
            java.util.Arrays.fill(visSectionGen, 0);
            nextGen = 1;
        }
        visCurGen = nextGen;

        int insertCap = Math.min(n, VIS_SET_MASK - 512);
        for (int i = 0; i < n; i++) {
            BlockPos org = visibleSections.get(i).getOrigin();
            int sx = org.getX() >> 4;
            int sy = org.getY() >> 4;
            int sz = org.getZ() >> 4;
            int base = i * 3;
            visibleCoordsBuf.put(base, sx);
            visibleCoordsBuf.put(base + 1, sy);
            visibleCoordsBuf.put(base + 2, sz);
            if (i < insertCap) {
                visSetInsert(packSecKey(sx, sy, sz), nextGen);
            }
        }
        visSetPopulated = n > 0 && n <= insertCap;
        NativeRenderer.nativeMdiSetVisibleSections(mdiHandle, visibleCoordsPtr, n);
    }

    public void beginFrame() {
        frameSeq++;
        lastDrawCommands = 0;
        lastDrawnSections = 0;
        lastCulledSections = 0;
        lastDrawnQuads = 0;
        lastCulledQuads = 0;
    }

    private void ensureGlInitialized() {
        if (glInitialized) return;
        glInitialized = true;

        GLCapabilities caps = GL.getCapabilities();
        boolean hasBaseInst = caps.OpenGL42 || caps.GL_ARB_base_instance;
        hasMdi = (caps.OpenGL43 || caps.GL_ARB_multi_draw_indirect) && hasBaseInst
                && (caps.OpenGL33 || caps.GL_ARB_instanced_arrays);
        useArbMdi = !caps.OpenGL43 && caps.GL_ARB_multi_draw_indirect;

        if (!caps.OpenGL32) {
            supported = false;
            return;
        }

        try {
            fastSolidProg = compileTerrainProgram(false, false, hasMdi);
            fastCutoutProg = compileTerrainProgram(true, false, hasMdi);
            shaderSolidProg = compileTerrainProgram(false, true, hasMdi);
            shaderCutoutProg = compileTerrainProgram(true, true, hasMdi);
            fastSolidUni.resolve(fastSolidProg);
            fastCutoutUni.resolve(fastCutoutProg);
            shaderSolidUni.resolve(shaderSolidProg);
            shaderCutoutUni.resolve(shaderCutoutProg);
            GlStateManager._glUseProgram(0);

            arenaVboId = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arenaVboId);
            if (caps.OpenGL44) {
                GL44.glBufferStorage(GL15.GL_ARRAY_BUFFER, ARENA_CAPACITY_BYTES, GL44.GL_DYNAMIC_STORAGE_BIT);
            } else if (caps.GL_ARB_buffer_storage) {
                ARBBufferStorage.glBufferStorage(GL15.GL_ARRAY_BUFFER, ARENA_CAPACITY_BYTES, GL44.GL_DYNAMIC_STORAGE_BIT);
            } else {
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, ARENA_CAPACITY_BYTES, GL15.GL_STATIC_DRAW);
            }

            sharedIboId = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, sharedIboId);
            ByteBuffer iboData = MemoryUtil.memAlloc(SHARED_IBO_QUADS * 6 * 2);
            ShortBuffer iboShort = iboData.asShortBuffer();
            for (int q = 0; q < SHARED_IBO_QUADS; q++) {
                int v = q * 4;
                iboShort.put((short) v);
                iboShort.put((short) (v + 1));
                iboShort.put((short) (v + 2));
                iboShort.put((short) (v + 2));
                iboShort.put((short) (v + 3));
                iboShort.put((short) v);
            }
            iboData.limit(SHARED_IBO_QUADS * 6 * 2);
            if (caps.OpenGL44) {
                GL44.glBufferStorage(GL15.GL_ELEMENT_ARRAY_BUFFER, iboData, 0);
            } else if (caps.GL_ARB_buffer_storage) {
                ARBBufferStorage.glBufferStorage(GL15.GL_ELEMENT_ARRAY_BUFFER, iboData, 0);
            } else {
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, iboData, GL15.GL_STATIC_DRAW);
            }
            MemoryUtil.memFree(iboData);

            if (hasMdi) {
                long cmdBytes = (long) MAX_DRAWS_PER_LAYER * 20L;
                long offBytes = (long) MAX_DRAWS_PER_LAYER * 16L;
                for (int i = 0; i < LAYER_SLOTS; i++) {
                    cachedRevs[i] = -1L;
                    activeRingSlot[i] = 0;
                }
                for (int s = 0; s < TOTAL_RING_SLOTS; s++) {
                    indirectBos[s] = GL15.glGenBuffers();
                    GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, indirectBos[s]);
                    GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, cmdBytes, GL15.GL_STREAM_DRAW);

                    offsetVbos[s] = GL15.glGenBuffers();
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, offsetVbos[s]);
                    GL15.glBufferData(GL15.GL_ARRAY_BUFFER, offBytes, GL15.GL_STREAM_DRAW);
                }
            }

            // Pre-bake 4 ring VAOs per layer so rotating camera NEVER stalls GPU or calls glVertexAttribPointer!
            for (int s = 0; s < TOTAL_RING_SLOTS; s++) {
                vaos[s] = GL30.glGenVertexArrays();
                GlStateManager._glBindVertexArray(vaos[s]);
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, sharedIboId);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arenaVboId);

                GL20.glEnableVertexAttribArray(0);
                GL20.glVertexAttribPointer(0, 3, GL11.GL_UNSIGNED_SHORT, false, 16, 0);
                GL20.glEnableVertexAttribArray(1);
                GL20.glVertexAttribPointer(1, 2, GL11.GL_UNSIGNED_BYTE, true, 16, 6);
                GL20.glEnableVertexAttribArray(2);
                GL20.glVertexAttribPointer(2, 4, GL11.GL_UNSIGNED_BYTE, true, 16, 8);
                GL20.glEnableVertexAttribArray(3);
                GL20.glVertexAttribPointer(3, 2, GL11.GL_UNSIGNED_SHORT, true, 16, 12);

                if (hasMdi) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, offsetVbos[s]);
                    GL20.glEnableVertexAttribArray(4);
                    GL20.glVertexAttribPointer(4, 4, GL11.GL_FLOAT, false, 16, 0);
                    if (caps.OpenGL33) {
                        GL33.glVertexAttribDivisor(4, 1);
                    } else {
                        ARBInstancedArrays.glVertexAttribDivisorARB(4, 1);
                    }
                }
            }

            GlStateManager._glBindVertexArray(0);
            GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            if (hasMdi) {
                GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
            }
            BufferUploader.reset();
            supported = true;
        } catch (Throwable t) {
            RustRenderNeoForgeMod.LOGGER.error("[RustRender MDI] Failed to initialize NeoForge GPU MDI engine.", t);
            supported = false;
        }
    }

    private void drainPendingUploadsOncePerFrame(double camX, double camY, double camZ) {
        if (mdiHandle == 0L) return;

        // Every 60 frames (once per frame), evict stale sections beyond (renderDistance + 5) chunks!
        if (uploadsDrainedFrame != frameSeq) {
            uploadsDrainedFrame = frameSeq;
            if ((frameSeq % 60L) == 0L) {
                Minecraft mc = Minecraft.getInstance();
                int rd = (mc != null && mc.options != null) ? mc.options.renderDistance().get() : 16;
                double maxDist = (rd + 5) * 16.0;
                NativeRenderer.nativeMdiEvictOutOfRange(mdiHandle, camX, camY, camZ, maxDist);
            }
        }

        // Always drain any pending worker-thread uploads before drawing this layer (lock-free atomic fast-path!)
        boolean bound = false;
        while (true) {
            int count = NativeRenderer.nativeMdiDrainUploads(
                    mdiHandle, 0L, ARENA_CAPACITY_BYTES, uploadMetaPtr, MAX_UPLOADS_PER_DRAIN);
            if (count <= 0) break;
            if (!bound) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arenaVboId);
                bound = true;
            }
            for (int i = 0; i < count; i++) {
                long dstOff = uploadMetaBuf.get(i * 3);
                long srcPtr = uploadMetaBuf.get(i * 3 + 1);
                long byteLen = uploadMetaBuf.get(i * 3 + 2);
                GL15.nglBufferSubData(GL15.GL_ARRAY_BUFFER, dstOff, byteLen, srcPtr);
            }
            if (count < MAX_UPLOADS_PER_DRAIN) break;
        }
        if (bound) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        }
    }

    public boolean renderLayer(
            RenderType layer,
            double camX, double camY, double camZ,
            Matrix4f modelView, Matrix4f projection,
            float timeSec, float skyLight) {
        if (mdiHandle == 0L) return false;
        int layerId = mapLayerId(layer);
        if (layerId < 0) return false;
        if (layerId == 2) return true; // Merged into CutoutMipped (1)

        ensureGlInitialized();
        if (!supported) return false;

        drainPendingUploadsOncePerFrame(camX, camY, camZ);

        if (anchorX == Integer.MIN_VALUE
                || Math.abs(camX - anchorX) > 128.0
                || Math.abs(camY - anchorY) > 128.0
                || Math.abs(camZ - anchorZ) > 128.0) {
            anchorX = ((int) Math.floor(camX)) & ~63;
            anchorY = ((int) Math.floor(camY)) & ~63;
            anchorZ = ((int) Math.floor(camZ)) & ~63;
        }

        int camCellX = ((int) Math.floor(camX)) >> 1;
        int camCellY = ((int) Math.floor(camY)) >> 1;
        int camCellZ = ((int) Math.floor(camZ)) >> 1;
        // Full 3D orientation hash quantized to ~4.8 deg (paired with +8-block conservative frustum pad in Rust)
        // so continuous mouse panning hits the 4-slot ring MDI cache ~80% of frames with zero edge pop-in!
        int lookHash = Math.round(modelView.m02() * 12.0f) * 29791
                + Math.round(modelView.m12() * 12.0f) * 961
                + Math.round(modelView.m22() * 12.0f) * 31
                + Math.round(modelView.m00() * 12.0f) * 7
                + Math.round(modelView.m20() * 12.0f);

        long rev = NativeRenderer.nativeMdiGetLayerRevision(mdiHandle, layerId);
        boolean cacheHit = hasMdi
                && rev == cachedRevs[layerId]
                && camCellX == cachedCamCellX[layerId]
                && camCellY == cachedCamCellY[layerId]
                && camCellZ == cachedCamCellZ[layerId]
                && lookHash == cachedLookHash[layerId]
                && anchorX == cachedAnchorX[layerId]
                && anchorY == cachedAnchorY[layerId]
                && anchorZ == cachedAnchorZ[layerId];

        projection.mul(modelView, tmpMvp);

        int drawCount;
        if (cacheHit) {
            drawCount = cachedDrawCounts[layerId];
        } else {
            tmpMvp.get(0, mvpBuf);
            drawCount = NativeRenderer.nativeMdiBuildDraws(
                    mdiHandle, layerId,
                    camX, camY, camZ,
                    anchorX, anchorY, anchorZ,
                    mvpPtr, cmdsScratchPtr, offsetsScratchPtr,
                    MAX_DRAWS_PER_LAYER, statsPtr);

            cachedRevs[layerId] = rev;
            cachedCamCellX[layerId] = camCellX;
            cachedCamCellY[layerId] = camCellY;
            cachedCamCellZ[layerId] = camCellZ;
            cachedLookHash[layerId] = lookHash;
            cachedAnchorX[layerId] = anchorX;
            cachedAnchorY[layerId] = anchorY;
            cachedAnchorZ[layerId] = anchorZ;
            cachedDrawCounts[layerId] = drawCount;
            cachedDrawnSecs[layerId] = statsBuf.get(1);
            cachedCulledSecs[layerId] = statsBuf.get(2);
            cachedDrawnQuads[layerId] = statsBuf.get(3);
            cachedCulledQuads[layerId] = statsBuf.get(4);
            lastArenaUsedMb = (statsBuf.get(5) * 64.0f) / (1024.0f * 1024.0f);

            if (hasMdi && drawCount > 0) {
                int nextRing = (activeRingSlot[layerId] + 1) & (RING_SLOTS - 1);
                activeRingSlot[layerId] = nextRing;
                int slotIdx = layerId * RING_SLOTS + nextRing;

                GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, indirectBos[slotIdx]);
                GL15.nglBufferSubData(GL40.GL_DRAW_INDIRECT_BUFFER, 0L, (long) drawCount * 20L, cmdsScratchPtr);
                GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);

                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, offsetVbos[slotIdx]);
                GL15.nglBufferSubData(GL15.GL_ARRAY_BUFFER, 0L, (long) drawCount * 16L, offsetsScratchPtr);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            }
        }

        lastDrawCommands += drawCount;
        lastDrawnSections += cachedDrawnSecs[layerId];
        lastCulledSections += cachedCulledSecs[layerId];
        lastDrawnQuads += cachedDrawnQuads[layerId];
        lastCulledQuads += cachedCulledQuads[layerId];

        if (drawCount <= 0) return true;

        layer.setupRenderState();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(RenderSystem.getShaderTexture(0));
        GlStateManager._activeTexture(GL13.GL_TEXTURE2);
        GlStateManager._bindTexture(RenderSystem.getShaderTexture(2));
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);

        RustRenderConfig cfg = RustRenderNeoForgeMod.config();
        boolean useCutout = (layerId == 1 || layerId == 4);
        boolean useShaders = cfg.shadersEnabled;

        int prog = useShaders
                ? (useCutout ? shaderCutoutProg : shaderSolidProg)
                : (useCutout ? fastCutoutProg : fastSolidProg);
        ShaderUniforms uni = useShaders
                ? (useCutout ? shaderCutoutUni : shaderSolidUni)
                : (useCutout ? fastCutoutUni : fastSolidUni);

        GlStateManager._glUseProgram(prog);
        tmpMvp.get(tmpMvpArr);
        GL20.glUniformMatrix4fv(uni.uMvp, false, tmpMvpArr);
        GL20.glUniform3f(uni.uCamRelAnchor,
                (float) (anchorX - camX),
                (float) (anchorY - camY),
                (float) (anchorZ - camZ));

        float[] colorMod = RenderSystem.getShaderColor();
        GL20.glUniform4f(uni.uColorModulator, colorMod[0], colorMod[1], colorMod[2], colorMod[3]);
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();
        float invFogRange = 1.0f / Math.max(0.001f, fogEnd - fogStart);
        GL20.glUniform2f(uni.uFogParams, invFogRange, -fogStart * invFogRange);
        float[] fogCol = RenderSystem.getShaderFogColor();
        GL20.glUniform4f(uni.uFogColor, fogCol[0], fogCol[1], fogCol[2], fogCol[3]);
        GL20.glUniform1i(uni.uFogShape, RenderSystem.getShaderFogShape().getIndex());

        if (useShaders) {
            GL20.glUniform4f(uni.uShaderParams, 1.0f, timeSec, cfg.waterWaveAmp, cfg.foliageWaveAmp);
            GL20.glUniform4f(uni.uToneParams, cfg.exposure, cfg.saturation, cfg.acesTonemap ? 1.0f : 0.0f, skyLight);
        }

        int slotIdx = layerId * RING_SLOTS + activeRingSlot[layerId];
        GlStateManager._glBindVertexArray(vaos[slotIdx]);
        if (hasMdi) {
            GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, indirectBos[slotIdx]);

            if (useArbMdi) {
                ARBMultiDrawIndirect.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_SHORT, 0L, drawCount, 20);
            } else {
                GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_SHORT, 0L, drawCount, 20);
            }
            GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        } else {
            int locOff = uni.uFallbackOffset;
            for (int i = 0; i < drawCount; i++) {
                int cBase = i * 20;
                int count = cmdsScratch.getInt(cBase);
                int baseVertex = cmdsScratch.getInt(cBase + 12);
                int oBase = i * 16;
                GL20.glUniform4f(locOff,
                        offsetsScratch.getFloat(oBase),
                        offsetsScratch.getFloat(oBase + 4),
                        offsetsScratch.getFloat(oBase + 8),
                        offsetsScratch.getFloat(oBase + 12));
                GL32.glDrawElementsBaseVertex(GL11.GL_TRIANGLES, count, GL11.GL_UNSIGNED_SHORT, 0L, baseVertex);
            }
        }

        GlStateManager._glBindVertexArray(0);
        GlStateManager._glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        BufferUploader.reset();
        layer.clearRenderState();
        return true;
    }

    public synchronized void shutdown() {
        if (mdiHandle != 0L) {
            long h = mdiHandle;
            mdiHandle = 0L;
            NativeRenderer.nativeMdiDestroy(h);
        }
        if (glInitialized && supported) {
            try {
                for (int s = 0; s < TOTAL_RING_SLOTS; s++) {
                    if (vaos[s] != 0) GL30.glDeleteVertexArrays(vaos[s]);
                    if (indirectBos[s] != 0) GL15.glDeleteBuffers(indirectBos[s]);
                    if (offsetVbos[s] != 0) GL15.glDeleteBuffers(offsetVbos[s]);
                }
                if (arenaVboId != 0) GL15.glDeleteBuffers(arenaVboId);
                if (sharedIboId != 0) GL15.glDeleteBuffers(sharedIboId);
                if (fastSolidProg != 0) GL20.glDeleteProgram(fastSolidProg);
                if (fastCutoutProg != 0) GL20.glDeleteProgram(fastCutoutProg);
                if (shaderSolidProg != 0) GL20.glDeleteProgram(shaderSolidProg);
                if (shaderCutoutProg != 0) GL20.glDeleteProgram(shaderCutoutProg);
            } catch (Throwable ignored) {}
        }
        glInitialized = false;
        supported = false;
    }

    private static int compileTerrainProgram(boolean cutout, boolean withShaders, boolean useInstancedOffset) {
        String offsetDecl = useInstancedOffset ? "in vec4 aChunkOffset;" : "uniform vec4 uFallbackOffset;";
        String offsetVec = useInstancedOffset ? "aChunkOffset" : "uFallbackOffset";
        String cutoffOut = cutout ? "out float vAlphaCutoff;\n" : "";
        String cutoffAssign = cutout ? "    vAlphaCutoff = " + offsetVec + ".w;\n" : "";
        String cutoffIn = cutout ? "in float vAlphaCutoff;\n" : "";
        String discardLine = cutout ? "    if (tex.a < vAlphaCutoff) discard;\n" : "";

        String vertSrc = !withShaders
                ? "#version 150 core\n"
                + "in vec3 aPos16; in vec2 aUV2; in vec4 aColor; in vec2 aUV0;\n"
                + offsetDecl + "\n"
                + "uniform mat4 uMvp; uniform vec3 uCamRelAnchor; uniform int uFogShape;\n"
                + "uniform sampler2D uSampler2; uniform vec4 uColorModulator; uniform vec2 uFogParams; uniform vec4 uFogColor;\n"
                + "out vec4 vColor; out vec2 vUV0; out float vFogFactor;\n" + cutoffOut
                + "void main() {\n"
                + "    vec3 localPos = aPos16 * 0.0009765625 - vec3(8.0);\n"
                + "    vec3 relPos = localPos + " + offsetVec + ".xyz + uCamRelAnchor;\n"
                + "    gl_Position = uMvp * vec4(relPos, 1.0);\n"
                + "    vec2 lmUv = clamp(aUV2 * 0.99609375 + vec2(0.03125), vec2(0.03125), vec2(0.96875));\n"
                + "    vColor = aColor * texture(uSampler2, lmUv) * uColorModulator;\n"
                + "    vUV0 = aUV0;\n"
                + "    float fogDist = (uFogShape == 0) ? length(relPos) : max(length(relPos.xz), abs(relPos.y));\n"
                + "    vFogFactor = clamp(fogDist * uFogParams.x + uFogParams.y, 0.0, 1.0) * uFogColor.a;\n"
                + cutoffAssign + "}\n"
                : "#version 150 core\n"
                + "in vec3 aPos16; in vec2 aUV2; in vec4 aColor; in vec2 aUV0;\n"
                + offsetDecl + "\n"
                + "uniform mat4 uMvp; uniform vec3 uCamRelAnchor; uniform int uFogShape; uniform vec4 uShaderParams;\n"
                + "uniform sampler2D uSampler2; uniform vec4 uColorModulator; uniform vec2 uFogParams; uniform vec4 uFogColor;\n"
                + "out vec4 vColor; out vec2 vUV0; out float vFogFactor; out vec3 vWorldRel;\n" + cutoffOut
                + "void main() {\n"
                + "    vec3 localPos = aPos16 * 0.0009765625 - vec3(8.0);\n"
                + "    vec3 relPos = localPos + " + offsetVec + ".xyz + uCamRelAnchor;\n"
                + "    if (uShaderParams.w > 0.01 && aColor.g > aColor.r * 1.05 && aColor.g > aColor.b * 1.05) {\n"
                + "        float phase = localPos.x * 0.7 + localPos.z * 0.9 + uShaderParams.y * 2.4;\n"
                + "        relPos.x += sin(phase) * 0.045 * uShaderParams.w;\n"
                + "        relPos.z += cos(phase * 0.85) * 0.035 * uShaderParams.w;\n"
                + "    }\n"
                + "    gl_Position = uMvp * vec4(relPos, 1.0);\n"
                + "    vec2 lmUv = clamp(aUV2 * 0.99609375 + vec2(0.03125), vec2(0.03125), vec2(0.96875));\n"
                + "    vColor = aColor * texture(uSampler2, lmUv) * uColorModulator;\n"
                + "    vUV0 = aUV0; vWorldRel = relPos;\n"
                + "    float fogDist = (uFogShape == 0) ? length(relPos) : max(length(relPos.xz), abs(relPos.y));\n"
                + "    vFogFactor = clamp(fogDist * uFogParams.x + uFogParams.y, 0.0, 1.0) * uFogColor.a;\n"
                + cutoffAssign + "}\n";

        String fragSrc = !withShaders
                ? "#version 150 core\n"
                + "in vec4 vColor; in vec2 vUV0; in float vFogFactor;\n" + cutoffIn
                + "uniform sampler2D uSampler0; uniform vec4 uFogColor;\n"
                + "out vec4 fragColor;\n"
                + "void main() {\n"
                + "    vec4 tex = texture(uSampler0, vUV0);\n" + discardLine
                + "    vec4 color = tex * vColor;\n"
                + "    fragColor = vec4(mix(color.rgb, uFogColor.rgb, vFogFactor), color.a);\n"
                + "}\n"
                : "#version 150 core\n"
                + "in vec4 vColor; in vec2 vUV0; in float vFogFactor; in vec3 vWorldRel;\n" + cutoffIn
                + "uniform sampler2D uSampler0; uniform vec4 uFogColor;\n"
                + "uniform vec4 uShaderParams; uniform vec4 uToneParams;\n"
                + "out vec4 fragColor;\n"
                + "vec3 acesFilm(vec3 x) { return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0); }\n"
                + "void main() {\n"
                + "    vec4 tex = texture(uSampler0, vUV0);\n" + discardLine
                + "    vec4 color = tex * vColor;\n"
                + "    vec3 n = normalize(cross(dFdx(vWorldRel), dFdy(vWorldRel)));\n"
                + "    vec3 sunDir = normalize(vec3(0.45, 0.82, 0.35));\n"
                + "    color.rgb *= mix(0.84, 1.20, max(dot(n, sunDir), 0.0)) * uToneParams.x;\n"
                + "    if (color.a < 0.95 && uShaderParams.z > 0.01 && abs(n.y) > 0.5) {\n"
                + "        float t = uShaderParams.y;\n"
                + "        float w = sin(vWorldRel.x * 1.9 + t * 2.5) * cos(vWorldRel.z * 1.7 - t * 2.1);\n"
                + "        vec3 wn = normalize(vec3(w * 0.14 * uShaderParams.z, 1.0, -w * 0.12 * uShaderParams.z));\n"
                + "        vec3 viewDir = normalize(-vWorldRel);\n"
                + "        float fresnel = pow(1.0 - max(dot(viewDir, wn), 0.0), 3.0);\n"
                + "        float spec = pow(max(dot(wn, normalize(sunDir + viewDir)), 0.0), 48.0);\n"
                + "        color.rgb = mix(color.rgb, uFogColor.rgb * 1.15, fresnel * 0.45) + vec3(1.0, 0.95, 0.85) * spec * 0.55;\n"
                + "    }\n"
                + "    float luma = dot(color.rgb, vec3(0.2126, 0.7152, 0.0722));\n"
                + "    color.rgb = mix(vec3(luma), color.rgb, uToneParams.y);\n"
                + "    if (uToneParams.z > 0.5) color.rgb = acesFilm(color.rgb);\n"
                + "    fragColor = vec4(mix(color.rgb, uFogColor.rgb, vFogFactor), color.a);\n"
                + "}\n";

        int vs = compileShader(GL20.GL_VERTEX_SHADER, vertSrc);
        int fs = compileShader(GL20.GL_FRAGMENT_SHADER, fragSrc);
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glBindAttribLocation(prog, 0, "aPos16");
        GL20.glBindAttribLocation(prog, 1, "aUV2");
        GL20.glBindAttribLocation(prog, 2, "aColor");
        GL20.glBindAttribLocation(prog, 3, "aUV0");
        if (useInstancedOffset) GL20.glBindAttribLocation(prog, 4, "aChunkOffset");
        GL30.glBindFragDataLocation(prog, 0, "fragColor");
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(prog);
            GL20.glDeleteProgram(prog);
            throw new IllegalStateException("NeoForge Terrain MDI shader link failed: " + log);
        }
        return prog;
    }

    private static int compileShader(int type, String src) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(id);
            GL20.glDeleteShader(id);
            throw new IllegalStateException("NeoForge Terrain MDI shader compile failed: " + log);
        }
        return id;
    }
}
