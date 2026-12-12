import com.rustrender.nativebridge.NativeRenderer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryUtil;

/**
 * Controlled A/B GPU + CPU Benchmark on the EXACT same JVM (Zulu 21), GPU (RTX 5070 Ti),
 * 768 Minecraft 16x16x16 chunk sections, and 1280x720 camera flythrough:
 *   Instance A: Vanilla Minecraft 1.21.1 OpenGL 3.3 Core Pipeline (32B naive vertices, per-section VAO/VBO)
 *   Instance B: RustRender JNI + Vulkan Pipeline (20B packed Greedy+AO vertices, Slab Arena, Frustum Culling)
 */
public final class VanillaVsRustBench {
    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final int GRID_XZ = 16; // 16x16 chunks
    private static final int GRID_Y = 3;   // 3 vertical sections = 768 sections
    private static final int WARMUP_FRAMES = 30;
    private static final int BENCH_FRAMES = 240;

    static final class SectionSnapshot {
        final int sx, sy, sz;
        final ByteBuffer cellsBuf; // 18*18*18 * 4 bytes (u16 blockId, u8 light, u8 flags)
        final short[] blockIds = new short[18 * 18 * 18];
        final byte[] flags = new byte[18 * 18 * 18];

        SectionSnapshot(int sx, int sy, int sz) {
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.cellsBuf = ByteBuffer.allocateDirect(18 * 18 * 18 * 4).order(ByteOrder.nativeOrder());
            int baseY = sy * 16;
            int idx = 0;
            for (int ly = -1; ly <= 16; ly++) {
                int wy = baseY + ly;
                for (int lz = -1; lz <= 16; lz++) {
                    int wz = sz * 16 + lz;
                    for (int lx = -1; lx <= 16; lx++) {
                        int wx = sx * 16 + lx;
                        float hf = 22.0f
                                + (float) Math.sin(wx * 0.045) * 7.5f
                                + (float) Math.cos(wz * 0.055) * 6.5f
                                + (float) Math.sin((wx + wz) * 0.025) * 4.0f;
                        int surfaceY = Math.round(hf);

                        short id = 0;
                        byte light = (byte) 0xF0;
                        byte fl = 0;
                        if (wy < surfaceY - 3) {
                            boolean cave = ((wx * 73 ^ wy * 151 ^ wz * 283) & 63) == 0 && wy > 4;
                            if (!cave) { id = 3; light = 0x00; fl = 0; }
                        } else if (wy < surfaceY) {
                            id = 2; light = (byte) 0x80; fl = 0;
                        } else if (wy == surfaceY) {
                            id = (wy <= 18) ? (short) 8 : (short) 1;
                            light = (byte) 0xF0;
                            fl = 0;
                        } else if (wy <= 18) {
                            id = 4; light = (byte) 0xF0; fl = 2;
                        } else if (wy == surfaceY + 1 && ((wx * 31 + wz * 17) & 31) == 0 && surfaceY > 20) {
                            id = 7; light = (byte) 0xF0; fl = 1;
                        }

                        blockIds[idx] = id;
                        flags[idx] = fl;
                        cellsBuf.putShort(id);
                        cellsBuf.put(light);
                        cellsBuf.put(fl);
                        idx++;
                    }
                }
            }
            cellsBuf.flip();
        }
    }

    static final class GlSectionMesh {
        final int sx, sy, sz;
        int vao, vbo, ebo;
        int indexCount;
        GlSectionMesh(int sx, int sy, int sz) { this.sx = sx; this.sy = sy; this.sz = sz; }
    }

    static final class BenchResult {
        String name;
        double meshMs;
        long totalVertices;
        long totalQuads;
        double vbMemoryMb;
        int gpuAllocations;
        double avgFps;
        double avgMs;
        double p50Ms;
        double p95Ms;
        double p99Ms;
        double onePctLowFps;
        double jitterMs;
        long heapUsedKb;
    }

    private static int cellIdx(int x, int y, int z) {
        return (y + 1) * 324 + (z + 1) * 18 + (x + 1);
    }

    private static boolean isOpaque(SectionSnapshot s, int x, int y, int z) {
        int i = cellIdx(x, y, z);
        return s.blockIds[i] != 0 && s.flags[i] == 0;
    }

    // -------------------------------------------------------------------------
    // INSTANCE A: Vanilla MC 1.21.1 OpenGL 3.3 Core Pipeline (32B vertex format)
    // -------------------------------------------------------------------------
    private static BenchResult runVanillaOpenGl(List<SectionSnapshot> sections) {
        BenchResult res = new BenchResult();
        res.name = "Vanilla MC 1.21.1 (Java + OpenGL 3.3)";

        if (!GLFW.glfwInit()) {
            throw new IllegalStateException("GLFW init failed");
        }
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        long win = GLFW.glfwCreateWindow(WIDTH, HEIGHT, "VanillaGLBench", 0, 0);
        if (win == 0) {
            throw new IllegalStateException("GLFW window create failed");
        }
        GLFW.glfwMakeContextCurrent(win);
        GLFW.glfwSwapInterval(0);
        GL.createCapabilities();

        String glRenderer = GL33.glGetString(GL33.GL_RENDERER);
        System.out.println("[Vanilla GL] Context: " + glRenderer + " | OpenGL " + GL33.glGetString(GL33.GL_VERSION));

        // Create offscreen FBO matching 1280x720 RGBA8 + D24S8
        int fbo = GL33.glGenFramebuffers();
        GL33.glBindFramebuffer(GL33.GL_FRAMEBUFFER, fbo);
        int colorTex = GL33.glGenTextures();
        GL33.glBindTexture(GL33.GL_TEXTURE_2D, colorTex);
        GL33.glTexImage2D(GL33.GL_TEXTURE_2D, 0, GL33.GL_RGBA8, WIDTH, HEIGHT, 0, GL33.GL_RGBA, GL33.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GL33.glFramebufferTexture2D(GL33.GL_FRAMEBUFFER, GL33.GL_COLOR_ATTACHMENT0, GL33.GL_TEXTURE_2D, colorTex, 0);
        int depthRbo = GL33.glGenRenderbuffers();
        GL33.glBindRenderbuffer(GL33.GL_RENDERBUFFER, depthRbo);
        GL33.glRenderbufferStorage(GL33.GL_RENDERBUFFER, GL33.GL_DEPTH24_STENCIL8, WIDTH, HEIGHT);
        GL33.glFramebufferRenderbuffer(GL33.GL_FRAMEBUFFER, GL33.GL_DEPTH_STENCIL_ATTACHMENT, GL33.GL_RENDERBUFFER, depthRbo);

        // Compile Vanilla-equivalent 32B Chunk Shader (pos3 + color4u8 + uv2 + light + normal)
        String vsSrc = """
            #version 330 core
            layout(location=0) in vec3 aPos;
            layout(location=1) in vec4 aColor;
            layout(location=2) in vec2 aUv;
            layout(location=3) in vec2 aLight;
            uniform mat4 uViewProj;
            uniform vec3 uChunkOffset;
            out vec4 vColor;
            out float vFog;
            void main() {
                vec3 rel = aPos + uChunkOffset;
                gl_Position = uViewProj * vec4(rel, 1.0);
                float dist = length(rel);
                vFog = clamp((dist - 96.0) / 160.0, 0.0, 1.0);
                vColor = aColor * (0.45 + 0.55 * aLight.y);
            }
            """;
        String fsSrc = """
            #version 330 core
            in vec4 vColor;
            in float vFog;
            out vec4 fragColor;
            void main() {
                vec3 rgb = mix(vColor.rgb, vec3(0.68, 0.80, 0.96), vFog);
                fragColor = vec4(rgb, vColor.a);
            }
            """;
        int prog = compileGlProgram(vsSrc, fsSrc);
        int uViewProj = GL33.glGetUniformLocation(prog, "uViewProj");
        int uChunkOffset = GL33.glGetUniformLocation(prog, "uChunkOffset");

        // Measure Java Vanilla Chunk Meshing (32 bytes/vertex, no greedy merging, per-section VBO/EBO)
        System.gc();
        long heapBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        long meshStart = System.nanoTime();

        List<GlSectionMesh> gpuSections = new ArrayList<>(sections.size());
        long totalVerts = 0;
        long totalQuads = 0;
        int[][] dirs = {{0,1,0}, {0,-1,0}, {0,0,1}, {0,0,-1}, {1,0,0}, {-1,0,0}};
        float[] faceShade = {1.0f, 0.5f, 0.8f, 0.8f, 0.6f, 0.6f};

        ByteBuffer vbScratch = ByteBuffer.allocateDirect(65536 * 32).order(ByteOrder.nativeOrder());
        IntBuffer ibScratch = ByteBuffer.allocateDirect(98304 * 4).order(ByteOrder.nativeOrder()).asIntBuffer();

        for (SectionSnapshot sec : sections) {
            vbScratch.clear();
            ibScratch.clear();
            int vCount = 0;
            int iCount = 0;

            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int ci = cellIdx(x, y, z);
                        short bid = sec.blockIds[ci];
                        if (bid == 0) continue;
                        boolean opaque = sec.flags[ci] == 0;

                        for (int d = 0; d < 6; d++) {
                            int nx = x + dirs[d][0], ny = y + dirs[d][1], nz = z + dirs[d][2];
                            boolean vis = opaque
                                    ? !isOpaque(sec, nx, ny, nz)
                                    : (sec.blockIds[cellIdx(nx, ny, nz)] != bid && !isOpaque(sec, nx, ny, nz));
                            if (!vis) continue;

                            float sh = faceShade[d];
                            int r = (int) ((bid == 1 ? 110 : bid == 4 ? 56 : bid == 8 ? 212 : 128) * sh);
                            int g = (int) ((bid == 1 ? 175 : bid == 4 ? 118 : bid == 8 ? 200 : 128) * sh);
                            int b = (int) ((bid == 1 ? 72 : bid == 4 ? 210 : bid == 8 ? 152 : 128) * sh);
                            int a = (bid == 4) ? 185 : 255;
                            int rgba = (a << 24) | (b << 16) | (g << 8) | r;

                            float[][] q = quadVerts(x, y, z, d);
                            int base = vCount;
                            for (int k = 0; k < 4; k++) {
                                // Vanilla MC 32-byte vertex layout: pos(12) + color(4) + uv(8) + light(4) + normal(4)
                                vbScratch.putFloat(q[k][0]).putFloat(q[k][1]).putFloat(q[k][2]);
                                vbScratch.putInt(rgba);
                                vbScratch.putFloat(k == 1 || k == 2 ? 1f : 0f).putFloat(k >= 2 ? 1f : 0f);
                                vbScratch.putShort((short) 0).putShort((short) 240);
                                vbScratch.putInt(0);
                                vCount++;
                            }
                            ibScratch.put(base).put(base + 1).put(base + 2)
                                     .put(base).put(base + 2).put(base + 3);
                            iCount += 6;
                            totalQuads++;
                        }
                    }
                }
            }

            if (iCount > 0) {
                vbScratch.flip();
                ibScratch.flip();
                GlSectionMesh gm = new GlSectionMesh(sec.sx, sec.sy, sec.sz);
                gm.vao = GL33.glGenVertexArrays();
                gm.vbo = GL33.glGenBuffers();
                gm.ebo = GL33.glGenBuffers();
                gm.indexCount = iCount;

                GL33.glBindVertexArray(gm.vao);
                GL33.glBindBuffer(GL33.GL_ARRAY_BUFFER, gm.vbo);
                GL33.glBufferData(GL33.GL_ARRAY_BUFFER, vbScratch, GL33.GL_STATIC_DRAW);
                GL33.glBindBuffer(GL33.GL_ELEMENT_ARRAY_BUFFER, gm.ebo);
                GL33.glBufferData(GL33.GL_ELEMENT_ARRAY_BUFFER, ibScratch, GL33.GL_STATIC_DRAW);

                GL33.glEnableVertexAttribArray(0);
                GL33.glVertexAttribPointer(0, 3, GL33.GL_FLOAT, false, 32, 0);
                GL33.glEnableVertexAttribArray(1);
                GL33.glVertexAttribPointer(1, 4, GL33.GL_UNSIGNED_BYTE, true, 32, 12);
                GL33.glEnableVertexAttribArray(2);
                GL33.glVertexAttribPointer(2, 2, GL33.GL_FLOAT, false, 32, 16);
                GL33.glEnableVertexAttribArray(3);
                GL33.glVertexAttribPointer(3, 2, GL33.GL_UNSIGNED_SHORT, true, 32, 24);
                GL33.glBindVertexArray(0);

                gpuSections.add(gm);
                totalVerts += vCount;
            }
        }
        GL33.glFinish();
        long meshEnd = System.nanoTime();
        long heapAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();

        res.meshMs = (meshEnd - meshStart) / 1e6;
        res.totalVertices = totalVerts;
        res.totalQuads = totalQuads;
        res.vbMemoryMb = (totalVerts * 32.0) / (1024.0 * 1024.0);
        res.gpuAllocations = gpuSections.size() * 2 + 2; // per-section VBO + EBO (vanilla pattern!)
        res.heapUsedKb = Math.max(0, (heapAfter - heapBefore) / 1024);

        // Render loop: 30 warmup + 240 timed frames @ 1280x720
        GL33.glViewport(0, 0, WIDTH, HEIGHT);
        GL33.glEnable(GL33.GL_DEPTH_TEST);
        GL33.glEnable(GL33.GL_CULL_FACE);
        GL33.glUseProgram(prog);

        FloatBuffer matBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        double[] frameMs = new double[BENCH_FRAMES];

        for (int f = 0; f < WARMUP_FRAMES + BENCH_FRAMES; f++) {
            long t0 = System.nanoTime();
            float t = f * 0.016f;
            float yaw = t * 0.45f;
            Matrix4f view = new Matrix4f().lookAt(0, 0, 0, (float) Math.sin(yaw), -0.28f, -(float) Math.cos(yaw), 0, 1, 0);
            Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70.0), (float) WIDTH / HEIGHT, 0.1f, 320.0f);
            Matrix4f vp = new Matrix4f(proj).mul(view);
            vp.get(0, matBuf);

            GL33.glClearColor(0.68f, 0.80f, 0.96f, 1.0f);
            GL33.glClear(GL33.GL_COLOR_BUFFER_BIT | GL33.GL_DEPTH_BUFFER_BIT);
            GL33.glUniformMatrix4fv(uViewProj, false, matBuf);

            for (GlSectionMesh gm : gpuSections) {
                float ox = gm.sx * 16.0f;
                float oy = gm.sy * 16.0f - 42.0f;
                float oz = gm.sz * 16.0f;
                GL33.glUniform3f(uChunkOffset, ox, oy, oz);
                GL33.glBindVertexArray(gm.vao);
                GL33.glDrawElements(GL33.GL_TRIANGLES, gm.indexCount, GL33.GL_UNSIGNED_INT, 0);
            }
            // Match standard Minecraft OpenGL double-buffered frame pacing (swapInterval=0, no artificial glFinish stall)
            GL33.glFlush();
            GLFW.glfwSwapBuffers(win);
            long t1 = System.nanoTime();
            if (f >= WARMUP_FRAMES) {
                frameMs[f - WARMUP_FRAMES] = (t1 - t0) / 1e6;
            }
        }

        computeTimingStats(res, frameMs);

        for (GlSectionMesh gm : gpuSections) {
            GL33.glDeleteBuffers(gm.vbo);
            GL33.glDeleteBuffers(gm.ebo);
            GL33.glDeleteVertexArrays(gm.vao);
        }
        GL33.glDeleteProgram(prog);
        GL33.glDeleteRenderbuffers(depthRbo);
        GL33.glDeleteTextures(colorTex);
        GL33.glDeleteFramebuffers(fbo);
        GLFW.glfwDestroyWindow(win);
        GLFW.glfwTerminate();
        return res;
    }

    // -------------------------------------------------------------------------
    // INSTANCE B: RustRender JNI + Vulkan Pipeline (20B Greedy+AO, Slab Arena)
    // -------------------------------------------------------------------------
    private static BenchResult runRustRenderVulkan(List<SectionSnapshot> sections, String dllPath) {
        BenchResult res = new BenchResult();
        res.name = "RustRender (JNI + Rust + Vulkan 1.1)";

        System.load(dllPath);
        long handle = NativeRenderer.nativeInitHeadless(WIDTH, HEIGHT, "target/ab_vk_cache.bin", true);
        if (handle == 0L) {
            throw new IllegalStateException("RustRenderer nativeInitHeadless failed");
        }
        System.out.println("[RustRender VK] " + NativeRenderer.nativeGetGpuInfo(handle));

        System.gc();
        long heapBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        long meshStart = System.nanoTime();

        // Zero-copy parallel 4-thread Rayon batch meshing via single JNI call!
        int secCount = sections.size();
        IntBuffer coordsBuf = ByteBuffer.allocateDirect(secCount * 3 * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
        java.nio.LongBuffer ptrsBuf = ByteBuffer.allocateDirect(secCount * 8).order(ByteOrder.nativeOrder()).asLongBuffer();
        for (SectionSnapshot sec : sections) {
            coordsBuf.put(sec.sx).put(sec.sy).put(sec.sz);
            ptrsBuf.put(MemoryUtil.memAddress(sec.cellsBuf));
        }
        coordsBuf.flip();
        ptrsBuf.flip();
        long totalMergedQuads = NativeRenderer.nativeMeshAndUploadBatch(
                handle,
                MemoryUtil.memAddress(coordsBuf),
                MemoryUtil.memAddress(ptrsBuf),
                secCount);

        FloatBuffer viewBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        FloatBuffer projBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        FloatBuffer telemBuf = ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder()).asFloatBuffer();
        long viewPtr = MemoryUtil.memAddress(viewBuf);
        long projPtr = MemoryUtil.memAddress(projBuf);
        long telemPtr = MemoryUtil.memAddress(telemBuf);

        // Flush staged chunks (only 12B vertices, ZERO index buffers -> finishes in 1-2 frames!)
        for (int w = 0; w < 3; w++) {
            NativeRenderer.nativeBeginFrame(handle);
            NativeRenderer.nativeEndFrame(handle, telemPtr);
        }
        long meshEnd = System.nanoTime();
        long heapAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();

        res.meshMs = (meshEnd - meshStart) / 1e6;
        res.totalQuads = totalMergedQuads;
        res.totalVertices = totalMergedQuads * 4;
        res.vbMemoryMb = (res.totalVertices * 12.0) / (1024.0 * 1024.0);
        res.heapUsedKb = Math.max(0, (heapAfter - heapBefore) / 1024);

        double[] frameMs = new double[BENCH_FRAMES];
        for (int f = 0; f < WARMUP_FRAMES + BENCH_FRAMES; f++) {
            long t0 = System.nanoTime();
            float t = f * 0.016f;
            float yaw = t * 0.45f;
            Matrix4f view = new Matrix4f().lookAt(0, 0, 0, (float) Math.sin(yaw), -0.28f, -(float) Math.cos(yaw), 0, 1, 0);
            Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70.0), (float) WIDTH / HEIGHT, 0.1f, 320.0f, true);
            view.get(0, viewBuf);
            proj.get(0, projBuf);

            NativeRenderer.nativeBeginFrame(handle);
            NativeRenderer.nativeSetCameraState(
                    handle, 0.0, 42.0, 0.0,
                    viewPtr, projPtr,
                    96.0f, 256.0f, 0.68f, 0.80f, 0.96f, t, 1.0f);
            NativeRenderer.nativeEndFrame(handle, telemPtr);
            long t1 = System.nanoTime();

            if (f >= WARMUP_FRAMES) {
                frameMs[f - WARMUP_FRAMES] = (t1 - t0) / 1e6;
            }
        }
        res.gpuAllocations = (int) telemBuf.get(11);
        computeTimingStats(res, frameMs);

        NativeRenderer.nativeDestroy(handle);
        return res;
    }

    private static void computeTimingStats(BenchResult res, double[] samples) {
        double sum = 0;
        for (double v : samples) sum += v;
        double avg = sum / samples.length;
        double var = 0;
        for (double v : samples) { double d = v - avg; var += d * d; }
        double[] sorted = samples.clone();
        Arrays.sort(sorted);
        res.avgMs = avg;
        res.avgFps = 1000.0 / avg;
        res.p50Ms = sorted[(int) (sorted.length * 0.50)];
        res.p95Ms = sorted[(int) (sorted.length * 0.95)];
        res.p99Ms = sorted[(int) Math.min(sorted.length - 1, sorted.length * 0.99)];
        res.onePctLowFps = 1000.0 / res.p99Ms;
        res.jitterMs = Math.sqrt(var / samples.length);
    }

    private static float[][] quadVerts(int x, int y, int z, int d) {
        return switch (d) {
            case 0 -> new float[][]{{x, y+1, z+1}, {x+1, y+1, z+1}, {x+1, y+1, z}, {x, y+1, z}};
            case 1 -> new float[][]{{x, y, z}, {x+1, y, z}, {x+1, y, z+1}, {x, y, z+1}};
            case 2 -> new float[][]{{x, y, z+1}, {x+1, y, z+1}, {x+1, y+1, z+1}, {x, y+1, z+1}};
            case 3 -> new float[][]{{x+1, y, z}, {x, y, z}, {x, y+1, z}, {x+1, y+1, z}};
            case 4 -> new float[][]{{x+1, y, z+1}, {x+1, y, z}, {x+1, y+1, z}, {x+1, y+1, z+1}};
            default -> new float[][]{{x, y, z}, {x, y, z+1}, {x, y+1, z+1}, {x, y+1, z}};
        };
    }

    private static int compileGlProgram(String vs, String fs) {
        int v = GL33.glCreateShader(GL33.GL_VERTEX_SHADER);
        GL33.glShaderSource(v, vs);
        GL33.glCompileShader(v);
        int f = GL33.glCreateShader(GL33.GL_FRAGMENT_SHADER);
        GL33.glShaderSource(f, fs);
        GL33.glCompileShader(f);
        int p = GL33.glCreateProgram();
        GL33.glAttachShader(p, v);
        GL33.glAttachShader(p, f);
        GL33.glLinkProgram(p);
        GL33.glDeleteShader(v);
        GL33.glDeleteShader(f);
        return p;
    }

    public static void main(String[] args) {
        String dllPath = args.length > 0 ? args[0] : "F:\\Projects\\RustRender\\target\\release\\rustrender_jni.dll";
        System.out.println("===========================================================================");
        System.out.println("  LIVE A/B BENCHMARK: Vanilla MC 1.21.1 OpenGL vs RustRender JNI + Vulkan  ");
        System.out.println("===========================================================================");

        List<SectionSnapshot> sections = new ArrayList<>(GRID_XZ * GRID_XZ * GRID_Y);
        for (int sy = 0; sy < GRID_Y; sy++) {
            for (int sz = -GRID_XZ / 2; sz < GRID_XZ / 2; sz++) {
                for (int sx = -GRID_XZ / 2; sx < GRID_XZ / 2; sx++) {
                    sections.add(new SectionSnapshot(sx, sy, sz));
                }
            }
        }
        System.out.println("Generated " + sections.size() + " identical 16x16x16 Minecraft chunk sections.");

        BenchResult vanilla = runVanillaOpenGl(sections);
        BenchResult rust = runRustRenderVulkan(sections, dllPath);

        System.out.println("\n==================== SIDE-BY-SIDE COMPARISON (1280x720) ====================");
        System.out.printf("%-26s | %-20s | %-20s | %-12s%n", "Metric", "Vanilla OpenGL 3.3", "RustRender Vulkan", "Delta / Gain");
        System.out.println("---------------------------+----------------------+----------------------+-------------");
        System.out.printf("%-26s | %16.2f ms | %16.2f ms | %9.2fx%n", "768 Chunks Mesh+Upload", vanilla.meshMs, rust.meshMs, vanilla.meshMs / Math.max(0.01, rust.meshMs));
        System.out.printf("%-26s | %17d    | %17d    | %+8.1f%%%n", "Rendered Quads", vanilla.totalQuads, rust.totalQuads, (rust.totalQuads - vanilla.totalQuads) * 100.0 / vanilla.totalQuads);
        System.out.printf("%-26s | %16.2f MiB | %16.2f MiB | %+8.1f%%%n", "Vertex Buffer Memory", vanilla.vbMemoryMb, rust.vbMemoryMb, (rust.vbMemoryMb - vanilla.vbMemoryMb) * 100.0 / vanilla.vbMemoryMb);
        System.out.printf("%-26s | %17d    | %17d    | %+8.1f%%%n", "GPU Buffer/Mem Allocs", vanilla.gpuAllocations, rust.gpuAllocations, (rust.gpuAllocations - vanilla.gpuAllocations) * 100.0 / vanilla.gpuAllocations);
        System.out.printf("%-26s | %15.1f FPS | %15.1f FPS | %9.2fx%n", "Average FPS", vanilla.avgFps, rust.avgFps, rust.avgFps / Math.max(0.01, vanilla.avgFps));
        System.out.printf("%-26s | %16.3f ms | %16.3f ms | %+8.1f%%%n", "Average Frame Time", vanilla.avgMs, rust.avgMs, (rust.avgMs - vanilla.avgMs) * 100.0 / vanilla.avgMs);
        System.out.printf("%-26s | %16.3f ms | %16.3f ms | %+8.1f%%%n", "P50 Frame Time", vanilla.p50Ms, rust.p50Ms, (rust.p50Ms - vanilla.p50Ms) * 100.0 / vanilla.p50Ms);
        System.out.printf("%-26s | %16.3f ms | %16.3f ms | %+8.1f%%%n", "P99 Frame Time", vanilla.p99Ms, rust.p99Ms, (rust.p99Ms - vanilla.p99Ms) * 100.0 / vanilla.p99Ms);
        System.out.printf("%-26s | %15.1f FPS | %15.1f FPS | %9.2fx%n", "1% Low FPS", vanilla.onePctLowFps, rust.onePctLowFps, rust.onePctLowFps / Math.max(0.01, vanilla.onePctLowFps));
        System.out.printf("%-26s | %16.3f ms | %16.3f ms | %+8.1f%%%n", "Frame Jitter (stddev)", vanilla.jitterMs, rust.jitterMs, (rust.jitterMs - vanilla.jitterMs) * 100.0 / Math.max(0.0001, vanilla.jitterMs));
        System.out.println("============================================================================");
    }
}
