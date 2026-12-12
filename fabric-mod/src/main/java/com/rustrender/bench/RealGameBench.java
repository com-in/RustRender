package com.rustrender.bench;

import com.rustrender.RustRenderMod;
import com.rustrender.render.RustRenderBackend;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.resource.DataConfiguration;
import net.minecraft.world.Difficulty;
import net.minecraft.world.GameMode;
import net.minecraft.world.GameRules;
import net.minecraft.world.gen.GeneratorOptions;
import net.minecraft.world.gen.WorldPresets;
import net.minecraft.world.level.LevelInfo;

/**
 * Opt-in real-game end-to-end frame time benchmark (enabled ONLY via -Drustrender.benchSeconds=N).
 * Measures true wall-clock MinecraftClient/GameRenderer frame deltas in-world after warmup,
 * writes a structured summary, and cleanly stops the client.
 */
public final class RealGameBench {
    private static final int BENCH_SECONDS = Integer.getInteger("rustrender.benchSeconds", 0);
    private static final int WARMUP_SECONDS = Integer.getInteger("rustrender.benchWarmup", 10);
    private static final String BENCH_TAG = System.getProperty("rustrender.benchTag", "default");
    private static final String BENCH_OUT = System.getProperty("rustrender.benchOut", "");
    private static final String AUTO_WORLD = System.getProperty("rustrender.autoWorld", "");

    public static final boolean ENABLED = BENCH_SECONDS > 0;

    private static boolean autoWorldTriggered = false;
    private static boolean screenshotSaved = false;

    private static long worldEnteredNs = 0L;
    private static long benchStartNs = 0L;
    private static long lastFrameNs = 0L;
    private static final double[] frameMs = new double[200_000];
    private static int frameCount = 0;
    private static boolean finished = false;
    private static long chunkBuildCount = 0L;
    private static long chunkBuildTotalNs = 0L;

    // Per-phase nanosecond accumulators during measurement window
    private static long tSetupTerrainNs = 0L;
    private static long tRenderLayerNs = 0L;
    private static long tRenderLayerCalls = 0L;
    private static long tRenderWorldNs = 0L;
    private static long tRenderSkyNs = 0L;
    private static long tRenderCloudsNs = 0L;
    private static long tRustEndFrameNs = 0L;

    private RealGameBench() {}

    public static boolean isMeasuring() {
        return ENABLED && !finished && benchStartNs != 0L;
    }

    public static void addSetupTerrainNs(long ns) { if (isMeasuring()) tSetupTerrainNs += ns; }
    public static void addRenderLayerNs(long ns) { if (isMeasuring()) { tRenderLayerNs += ns; tRenderLayerCalls++; } }
    public static void addRenderWorldNs(long ns) { if (isMeasuring()) tRenderWorldNs += ns; }
    public static void addRenderSkyNs(long ns) { if (isMeasuring()) tRenderSkyNs += ns; }
    public static void addRenderCloudsNs(long ns) { if (isMeasuring()) tRenderCloudsNs += ns; }
    public static void addRustEndFrameNs(long ns) { if (isMeasuring()) tRustEndFrameNs += ns; }

    public static void recordChunkBuild(long elapsedNs) {
        if (!ENABLED) return;
        chunkBuildCount++;
        chunkBuildTotalNs += elapsedNs;
    }

    public static void onFrameEnd() {
        if (!ENABLED || finished) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null) return;

        if (!AUTO_WORLD.isEmpty() && !autoWorldTriggered && mc.world == null && mc.currentScreen instanceof TitleScreen ts) {
            autoWorldTriggered = true;
            Path saveDir = mc.runDirectory.toPath().resolve("saves").resolve(AUTO_WORLD);
            if (Files.exists(saveDir.resolve("level.dat"))) {
                RustRenderMod.LOGGER.info("[RustRender BENCH] Auto-loading existing vanilla world '{}'", AUTO_WORLD);
                mc.createIntegratedServerLoader().start(AUTO_WORLD, () -> {});
            } else {
                RustRenderMod.LOGGER.info("[RustRender BENCH] Auto-creating pure vanilla 1.21.1 Overworld '{}'", AUTO_WORLD);
                LevelInfo info = new LevelInfo(
                        AUTO_WORLD, GameMode.CREATIVE, false, Difficulty.PEACEFUL,
                        true, new GameRules(), DataConfiguration.SAFE_MODE);
                GeneratorOptions genOpts = new GeneratorOptions(42424242L, true, false);
                mc.createIntegratedServerLoader().createAndStart(
                        AUTO_WORLD, info, genOpts, WorldPresets::createDemoOptions, ts);
            }
            return;
        }

        if (mc.world == null || mc.player == null) {
            return;
        }
        // Dismiss any initial screen if still open once world is loaded
        if (mc.currentScreen != null) {
            return;
        }

        long now = System.nanoTime();
        if (worldEnteredNs == 0L) {
            worldEnteredNs = now;
            lastFrameNs = now;
            RustRenderMod.LOGGER.info(
                    "[RustRender BENCH] Entered world (tag={}, rustActive={}, renderDist={}). Warming up for {}s...",
                    BENCH_TAG, RustRenderMod.isActive(), mc.options.getViewDistance().getValue(), WARMUP_SECONDS);
            return;
        }

        double sinceEnterSec = (now - worldEnteredNs) * 1e-9;
        if (sinceEnterSec < WARMUP_SECONDS) {
            lastFrameNs = now;
            return;
        }

        if (benchStartNs == 0L) {
            benchStartNs = now;
            lastFrameNs = now;
            RustRenderMod.LOGGER.info("[RustRender BENCH] Warmup complete. Measuring for {}s...", BENCH_SECONDS);
            return;
        }

        double dtMs = (now - lastFrameNs) * 1e-6;
        lastFrameNs = now;
        if (frameCount < frameMs.length && dtMs > 0.0 && dtMs < 5000.0) {
            frameMs[frameCount++] = dtMs;
        }
        if (!screenshotSaved && frameCount == 60) {
            screenshotSaved = true;
            ScreenshotRecorder.saveScreenshot(
                    mc.runDirectory,
                    "bench_" + BENCH_TAG + ".png",
                    mc.getFramebuffer(),
                    msg -> {});
        }

        double elapsedSec = (now - benchStartNs) * 1e-9;
        if (elapsedSec >= BENCH_SECONDS) {
            finished = true;
            emitReportAndStop(mc, elapsedSec);
        }
    }

    private static void emitReportAndStop(MinecraftClient mc, double elapsedSec) {
        int n = Math.max(1, frameCount);
        double[] sorted = Arrays.copyOf(frameMs, n);
        Arrays.sort(sorted);

        double sum = 0.0;
        for (int i = 0; i < n; i++) sum += sorted[i];
        double avgMs = sum / n;
        double avgFps = 1000.0 / Math.max(0.0001, avgMs);

        double varSum = 0.0;
        for (int i = 0; i < n; i++) {
            double d = sorted[i] - avgMs;
            varSum += d * d;
        }
        double jitterMs = Math.sqrt(varSum / n);

        double p50Ms = sorted[(int) ((n - 1) * 0.50)];
        double p95Ms = sorted[(int) ((n - 1) * 0.95)];
        double p99Ms = sorted[(int) ((n - 1) * 0.99)];

        // 1% Low: average of slowest 1% frames
        int lowStart = Math.max(0, n - Math.max(1, n / 100));
        double lowSum = 0.0;
        for (int i = lowStart; i < n; i++) lowSum += sorted[i];
        double lowAvgMs = lowSum / (n - lowStart);
        double onePctLowFps = 1000.0 / Math.max(0.0001, lowAvgMs);

        RustRenderBackend b = RustRenderBackend.getInstance();
        String chunksDbg = mc.worldRenderer != null ? mc.worldRenderer.getChunksDebugString() : "";
        var mdi = b.terrainMdi();
        String phases = String.format(
                "PHASES(ms/f): world=%.3f [setup=%.3f, layers=%.3f(%d/f), sky=%.3f, clouds=%.3f] rustEnd=%.3f | MDI(cmds=%d, sec=%d/%d, quads=%d, culledQ=%d, arena=%.1fMB) | %s",
                (tRenderWorldNs * 1e-6) / n,
                (tSetupTerrainNs * 1e-6) / n,
                (tRenderLayerNs * 1e-6) / n,
                tRenderLayerCalls / n,
                (tRenderSkyNs * 1e-6) / n,
                (tRenderCloudsNs * 1e-6) / n,
                (tRustEndFrameNs * 1e-6) / n,
                mdi.lastDrawCommands,
                mdi.lastDrawnSections,
                mdi.lastDrawnSections + mdi.lastCulledSections,
                mdi.lastDrawnQuads,
                mdi.lastCulledQuads,
                mdi.lastArenaUsedMb,
                chunksDbg);
        String report = String.format(
                "TAG=%s | RUST_ACTIVE=%s | FRAMES=%d | SEC=%.2f | AVG_FPS=%.1f | AVG_MS=%.3f | 1PCT_LOW_FPS=%.1f | P50=%.3f | P95=%.3f | P99=%.3f | JITTER=%.3f | CHUNK_BUILDS=%d (%.1fms) | VK_FPS=%.1f | VK_CHUNKS=%d/%d | RENDER_DIST=%d | %s",
                BENCH_TAG,
                RustRenderMod.isActive(),
                n, elapsedSec,
                avgFps, avgMs, onePctLowFps,
                p50Ms, p95Ms, p99Ms, jitterMs,
                chunkBuildCount, chunkBuildTotalNs * 1e-6,
                b.lastFps, b.lastDrawnChunks, b.lastDrawnChunks + b.lastCulledChunks,
                mc.options.getViewDistance().getValue(),
                phases);

        RustRenderMod.LOGGER.info("==================================================================");
        RustRenderMod.LOGGER.info("[RustRender REAL-GAME RESULT] {}", report);
        RustRenderMod.LOGGER.info("==================================================================");

        if (!BENCH_OUT.isEmpty()) {
            try {
                Path p = Path.of(BENCH_OUT);
                if (p.getParent() != null) Files.createDirectories(p.getParent());
                Files.writeString(p, report + System.lineSeparator(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                RustRenderMod.LOGGER.error("[RustRender BENCH] Failed to write result file", e);
            }
        }
        mc.scheduleStop();
    }
}
