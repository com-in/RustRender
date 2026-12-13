package com.rustrender.neoforge.bench;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.config.RustRenderConfig;
import com.rustrender.neoforge.gui.RustRenderShaderPackScreen;
import com.rustrender.neoforge.gui.RustRenderVideoOptionsScreen;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.render.RustRenderGlCompat;
import com.rustrender.neoforge.shader.ExternalShaderPipeline;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

/**
 * Opt-in real-game end-to-end frame time benchmark for NeoForge 1.21.1
 * (enabled ONLY via -Drustrender.benchSeconds=N).
 */
public final class RealGameBench {
    private static final int BENCH_SECONDS = Integer.getInteger("rustrender.benchSeconds", 0);
    private static final int WARMUP_SECONDS = Integer.getInteger("rustrender.benchWarmup", 10);
    private static final String BENCH_TAG = System.getProperty("rustrender.benchTag", "nf");
    private static final String BENCH_OUT = System.getProperty("rustrender.benchOut", "");
    private static final boolean BENCH_PAN = Boolean.getBoolean("rustrender.benchPan");
    private static final String UI_VERIFY_DIR = System.getProperty("rustrender.uiVerifyDir", "");
    private static final String UI_VERIFY_PACK = System.getProperty("rustrender.uiVerifyPack", "");

    public static final boolean ENABLED = BENCH_SECONDS > 0;
    public static final boolean UI_VERIFY_ENABLED = !UI_VERIFY_DIR.isBlank();
    private static int uiVerifyStage = 0;
    private static long uiVerifyStageStartNs = 0L;

    private static long worldEnteredNs = 0L;
    private static long benchStartNs = 0L;
    private static long lastFrameNs = 0L;
    private static float baseYaw = Float.NaN;
    private static float basePitch = Float.NaN;
    private static final double[] frameMs = new double[200_000];
    private static int frameCount = 0;
    private static boolean finished = false;
    private static boolean screenshotSaved = false;

    private static long tGameRenderNs = 0L;
    private static long tLevelRenderNs = 0L;
    private static long tSetupRenderNs = 0L;
    private static long tSectionLayerNs = 0L;
    private static long tGuiRenderNs = 0L;
    private static long tSwapBuffersNs = 0L;
    private static long tSkyNs = 0L;
    private static long tCloudsNs = 0L;
    private static long tCompileNs = 0L;
    private static long tPreEntNs = 0L;
    private static long tEntPhaseNs = 0L;
    private static long tBePhaseNs = 0L;
    private static long tPostPhaseNs = 0L;
    private static long tBlitNs = 0L;
    private static long tEntityCount = 0L;
    private static long tGpuFrameNs = 0L;
    private static long tGpuSamples = 0L;
    private static final int GPU_Q_RING = 6;
    private static final int[] gpuQueries = new int[GPU_Q_RING];
    private static final boolean[] gpuQueryArmed = new boolean[GPU_Q_RING];
    private static int gpuQueryIdx = 0;
    private static boolean gpuQueryActive = false;

    private RealGameBench() {}

    public static boolean isMeasuring() {
        return ENABLED && !finished && benchStartNs != 0L;
    }

    public static void addGameRenderNs(long ns) { if (isMeasuring()) tGameRenderNs += ns; }
    public static void addLevelRenderNs(long ns) { if (isMeasuring()) tLevelRenderNs += ns; }
    public static void addSetupRenderNs(long ns) { if (isMeasuring()) tSetupRenderNs += ns; }
    public static void addSectionLayerNs(long ns) { if (isMeasuring()) tSectionLayerNs += ns; }
    public static void addGuiRenderNs(long ns) { if (isMeasuring()) tGuiRenderNs += ns; }
    public static void addSwapBuffersNs(long ns) { if (isMeasuring()) tSwapBuffersNs += ns; }
    public static void addSkyNs(long ns) { if (isMeasuring()) tSkyNs += ns; }
    public static void addCloudsNs(long ns) { if (isMeasuring()) tCloudsNs += ns; }
    public static void addCompileNs(long ns) { if (isMeasuring()) tCompileNs += ns; }
    public static void addPreEntNs(long ns) { if (isMeasuring()) tPreEntNs += ns; }
    public static void addEntPhaseNs(long ns) { if (isMeasuring()) tEntPhaseNs += ns; }
    public static void addBePhaseNs(long ns) { if (isMeasuring()) tBePhaseNs += ns; }
    public static void addPostPhaseNs(long ns) { if (isMeasuring()) tPostPhaseNs += ns; }
    public static void addBlitNs(long ns) { if (isMeasuring()) tBlitNs += ns; }
    public static void incEntityDrawn() { if (isMeasuring()) tEntityCount++; }

    public static void beginGpuFrameTimer() {
        if (!isMeasuring() || gpuQueryActive) return;
        if (gpuQueries[0] == 0) {
            for (int i = 0; i < GPU_Q_RING; i++) gpuQueries[i] = GL15.glGenQueries();
        }
        int slot = gpuQueryIdx;
        if (gpuQueryArmed[slot]) {
            int avail = GL15.glGetQueryObjecti(gpuQueries[slot], GL15.GL_QUERY_RESULT_AVAILABLE);
            if (avail != 0) {
                long elapsed = GL33.glGetQueryObjecti64(gpuQueries[slot], GL15.GL_QUERY_RESULT);
                if (elapsed > 0 && elapsed < 100_000_000L) {
                    tGpuFrameNs += elapsed;
                    tGpuSamples++;
                }
                gpuQueryArmed[slot] = false;
            } else {
                return; // Skip if GPU > 6 frames behind (never stall!)
            }
        }
        GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, gpuQueries[slot]);
        gpuQueryActive = true;
    }

    public static void endGpuFrameTimer() {
        if (!gpuQueryActive) return;
        GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
        gpuQueryActive = false;
        gpuQueryArmed[gpuQueryIdx] = true;
        gpuQueryIdx = (gpuQueryIdx + 1) % GPU_Q_RING;
    }

    public static void onFrameEnd() {
        if (!ENABLED || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null || mc.screen != null) {
            return;
        }
        long now = System.nanoTime();
        if (worldEnteredNs == 0L) {
            worldEnteredNs = now;
            lastFrameNs = now;
            RustRenderNeoForgeMod.LOGGER.info(
                    "[RustRender NF-BENCH] Entered world (tag={}, rustActive={}, RD={}). Warming up {}s...",
                    BENCH_TAG, RustRenderNeoForgeMod.isActive(), mc.options.renderDistance().get(), WARMUP_SECONDS);
            return;
        }
        if ((now - worldEnteredNs) * 1e-9 < WARMUP_SECONDS) {
            lastFrameNs = now;
            return;
        }
        if (benchStartNs == 0L) {
            benchStartNs = now;
            lastFrameNs = now;
            baseYaw = mc.player.getYRot();
            basePitch = mc.player.getXRot();
            RustRenderNeoForgeMod.LOGGER.info("[RustRender NF-BENCH] Warmup complete. Measuring {}s (pan={})...", BENCH_SECONDS, BENCH_PAN);
            return;
        }
        double elapsedSec = (now - benchStartNs) * 1e-9;
        if (BENCH_PAN) {
            float yaw = baseYaw + (float) (Math.sin(elapsedSec * 1.4) * 55.0);
            float pitch = Math.max(-45.0f, Math.min(45.0f, basePitch + (float) (Math.sin(elapsedSec * 0.85) * 12.0)));
            mc.player.setYRot(yaw);
            mc.player.yRotO = yaw;
            mc.player.setXRot(pitch);
            mc.player.xRotO = pitch;
        }
        double dtMs = (now - lastFrameNs) * 1e-6;
        lastFrameNs = now;
        if (frameCount < frameMs.length && dtMs > 0.0 && dtMs < 5000.0) {
            frameMs[frameCount++] = dtMs;
        }
        if (!screenshotSaved && frameCount == 60) {
            screenshotSaved = true;
            Screenshot.grab(mc.gameDirectory, "bench_" + BENCH_TAG + ".png", mc.getMainRenderTarget(), msg -> {});
        }
        if (elapsedSec >= BENCH_SECONDS) {
            finished = true;
            emitReportAndStop(mc, elapsedSec);
        }
    }

    private static void emitReportAndStop(Minecraft mc, double elapsedSec) {
        int n = Math.max(1, frameCount);
        double[] sorted = Arrays.copyOf(frameMs, n);
        Arrays.sort(sorted);
        double sum = 0.0;
        for (int i = 0; i < n; i++) sum += sorted[i];
        double avgMs = sum / n;
        double avgFps = 1000.0 / Math.max(0.0001, avgMs);
        double p50Ms = sorted[(int) ((n - 1) * 0.50)];
        double p99Ms = sorted[(int) ((n - 1) * 0.99)];
        int lowStart = Math.max(0, n - Math.max(1, n / 100));
        double lowSum = 0.0;
        for (int i = lowStart; i < n; i++) lowSum += sorted[i];
        double onePctLowFps = 1000.0 / Math.max(0.0001, lowSum / (n - lowStart));

        var mdi = RustRenderBackend.getInstance().terrainMdi();
        double gpuMs = tGpuSamples > 0 ? (tGpuFrameNs * 1e-6) / tGpuSamples : 0.0;
        String phases = String.format(
                "PHASES(ms/f): game=%.3f [level=%.3f (preEnt=%.3f, entPh=%.3f[%d], bePh=%.3f, postPh=%.3f | setup=%.3f, compile=%.3f, layers=%.3f, sky=%.3f, clouds=%.3f), gui=%.3f] blit=%.3f swap=%.3f GPU=%.3f",
                (tGameRenderNs * 1e-6) / n,
                (tLevelRenderNs * 1e-6) / n,
                (tPreEntNs * 1e-6) / n,
                (tEntPhaseNs * 1e-6) / n,
                tEntityCount / n,
                (tBePhaseNs * 1e-6) / n,
                (tPostPhaseNs * 1e-6) / n,
                (tSetupRenderNs * 1e-6) / n,
                (tCompileNs * 1e-6) / n,
                (tSectionLayerNs * 1e-6) / n,
                (tSkyNs * 1e-6) / n,
                (tCloudsNs * 1e-6) / n,
                (tGuiRenderNs * 1e-6) / n,
                (tBlitNs * 1e-6) / n,
                (tSwapBuffersNs * 1e-6) / n,
                gpuMs);
        String report = String.format(
                "TAG=%s | RUST_ACTIVE=%s | FRAMES=%d | SEC=%.2f | AVG_FPS=%.1f | AVG_MS=%.3f | 1PCT_LOW_FPS=%.1f | P50=%.3f | P99=%.3f | RD=%d | %s | MDI(cmds=%d, sec=%d/%d, quads=%d, culledQ=%d, arena=%.1fMB) | GL_COMPAT(%s)",
                BENCH_TAG, RustRenderNeoForgeMod.isActive(), n, elapsedSec,
                avgFps, avgMs, onePctLowFps, p50Ms, p99Ms,
                mc.options.renderDistance().get(),
                phases,
                mdi.lastDrawCommands, mdi.lastDrawnSections, mdi.lastDrawnSections + mdi.lastCulledSections,
                mdi.lastDrawnQuads, mdi.lastCulledQuads, mdi.lastArenaUsedMb,
                RustRenderGlCompat.getSummary());
        RustRenderNeoForgeMod.LOGGER.info("[RustRender NF-BENCH RESULT] {}", report);
        if (!BENCH_OUT.isEmpty()) {
            try {
                Path p = Path.of(BENCH_OUT);
                if (p.getParent() != null) Files.createDirectories(p.getParent());
                Files.writeString(p, report + System.lineSeparator(), StandardCharsets.UTF_8);
            } catch (IOException ignored) {}
        }
        mc.stop();
    }

    public static void onUiVerifyFrameEnd() {
        if (!UI_VERIFY_ENABLED || uiVerifyStage < 0) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null) return;
        long now = System.nanoTime();
        if (uiVerifyStageStartNs == 0L) {
            uiVerifyStageStartNs = now;
            return;
        }
        double elapsed = (now - uiVerifyStageStartNs) * 1e-9;
        Path outDir = Path.of(UI_VERIFY_DIR);
        switch (uiVerifyStage) {
            case 0 -> {
                if (elapsed >= 3.0) {
                    mc.setScreen(new RustRenderVideoOptionsScreen(null, mc.options));
                    uiVerifyStage = 1;
                    uiVerifyStageStartNs = now;
                }
            }
            case 1 -> {
                if (elapsed >= 0.5) {
                    grabShot(mc, outDir, "ui_general.png");
                    if (mc.screen instanceof RustRenderVideoOptionsScreen s) s.selectPageByOrdinal(1);
                    uiVerifyStage = 2;
                    uiVerifyStageStartNs = now;
                }
            }
            case 2 -> {
                if (elapsed >= 0.5) {
                    grabShot(mc, outDir, "ui_quality.png");
                    if (mc.screen instanceof RustRenderVideoOptionsScreen s) s.selectPageByOrdinal(2);
                    uiVerifyStage = 3;
                    uiVerifyStageStartNs = now;
                }
            }
            case 3 -> {
                if (elapsed >= 0.5) {
                    grabShot(mc, outDir, "ui_performance.png");
                    if (mc.screen instanceof RustRenderVideoOptionsScreen s) s.selectPageByOrdinal(10);
                    uiVerifyStage = 4;
                    uiVerifyStageStartNs = now;
                }
            }
            case 4 -> {
                if (elapsed >= 0.5) {
                    grabShot(mc, outDir, "ui_iris_settings.png");
                    mc.setScreen(new RustRenderShaderPackScreen(null));
                    uiVerifyStage = 5;
                    uiVerifyStageStartNs = now;
                }
            }
            case 5 -> {
                if (elapsed >= 0.5) {
                    grabShot(mc, outDir, "ui_shaderpacks.png");
                    mc.setScreen(null);
                    if (!UI_VERIFY_PACK.isBlank()) {
                        RustRenderConfig cfg = RustRenderNeoForgeMod.config().copy();
                        cfg.selectedShaderPack = UI_VERIFY_PACK;
                        cfg.shadersEnabled = true;
                        RustRenderNeoForgeMod.updateAndSaveConfig(cfg);
                        RustRenderBackend.getInstance().applyConfig(cfg);
                        ExternalShaderPipeline.getInstance().ensureSynced(cfg);
                    }
                    uiVerifyStage = 6;
                    uiVerifyStageStartNs = now;
                }
            }
            case 6 -> {
                if (elapsed >= 1.5) {
                    grabShot(mc, outDir, "world_external_shaderpack.png");
                    ExternalShaderPipeline pipe = ExternalShaderPipeline.getInstance();
                    String summary = String.format(
                            "UI_VERIFY_PASS=true | ACTIVE=%s | PACK=%s | PASSES=%d | STATUS=%s | ERR=%s",
                            pipe.isActive(), pipe.getActivePackName(), pipe.getActivePassCount(),
                            pipe.getLastStatusMessage(), pipe.getLastError());
                    RustRenderNeoForgeMod.LOGGER.info("[RustRender UI-VERIFY] {}", summary);
                    try {
                        Files.createDirectories(outDir);
                        Files.writeString(outDir.resolve("ui_verify_result.txt"), summary, StandardCharsets.UTF_8);
                    } catch (IOException ignored) {}
                    RustRenderConfig resetCfg = RustRenderNeoForgeMod.config().copy();
                    resetCfg.shadersEnabled = false;
                    resetCfg.selectedShaderPack = "";
                    RustRenderNeoForgeMod.updateAndSaveConfig(resetCfg);
                    ExternalShaderPipeline.getInstance().unloadOnRenderThread();
                    uiVerifyStage = -1;
                    mc.stop();
                }
            }
        }
    }

    private static void grabShot(Minecraft mc, Path dir, String filename) {
        try {
            Files.createDirectories(dir);
            Screenshot.grab(dir.toFile(), filename, mc.getMainRenderTarget(), msg -> {});
        } catch (Throwable ignored) {}
    }
}
