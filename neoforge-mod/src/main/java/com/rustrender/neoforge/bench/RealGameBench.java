package com.rustrender.neoforge.bench;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/**
 * Opt-in real-game end-to-end frame time benchmark for NeoForge 1.21.1
 * (enabled ONLY via -Drustrender.benchSeconds=N).
 */
public final class RealGameBench {
    private static final int BENCH_SECONDS = Integer.getInteger("rustrender.benchSeconds", 0);
    private static final int WARMUP_SECONDS = Integer.getInteger("rustrender.benchWarmup", 10);
    private static final String BENCH_TAG = System.getProperty("rustrender.benchTag", "nf");
    private static final String BENCH_OUT = System.getProperty("rustrender.benchOut", "");

    public static final boolean ENABLED = BENCH_SECONDS > 0;

    private static long worldEnteredNs = 0L;
    private static long benchStartNs = 0L;
    private static long lastFrameNs = 0L;
    private static final double[] frameMs = new double[200_000];
    private static int frameCount = 0;
    private static boolean finished = false;
    private static boolean screenshotSaved = false;

    private RealGameBench() {}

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
            RustRenderNeoForgeMod.LOGGER.info("[RustRender NF-BENCH] Warmup complete. Measuring {}s...", BENCH_SECONDS);
            return;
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
        double elapsedSec = (now - benchStartNs) * 1e-9;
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
        String report = String.format(
                "TAG=%s | RUST_ACTIVE=%s | FRAMES=%d | SEC=%.2f | AVG_FPS=%.1f | AVG_MS=%.3f | 1PCT_LOW_FPS=%.1f | P50=%.3f | P99=%.3f | RD=%d | MDI(cmds=%d, sec=%d/%d, quads=%d, culledQ=%d, arena=%.1fMB)",
                BENCH_TAG, RustRenderNeoForgeMod.isActive(), n, elapsedSec,
                avgFps, avgMs, onePctLowFps, p50Ms, p99Ms,
                mc.options.renderDistance().get(),
                mdi.lastDrawCommands, mdi.lastDrawnSections, mdi.lastDrawnSections + mdi.lastCulledSections,
                mdi.lastDrawnQuads, mdi.lastCulledQuads, mdi.lastArenaUsedMb);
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
}
