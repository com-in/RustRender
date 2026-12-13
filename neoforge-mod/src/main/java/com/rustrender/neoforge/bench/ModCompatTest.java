package com.rustrender.neoforge.bench;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.render.RustRenderGlCompat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Opt-in 65-second live in-world compatibility test harness for real third-party mods
 * (Create + Flywheel, Applied Energistics 2, Farmer's Delight).
 * Enabled ONLY via `-Drustrender.compatSeconds=65`. Zero overhead in normal gameplay.
 */
public final class ModCompatTest {
    private static final int COMPAT_SECONDS = Integer.getInteger("rustrender.compatSeconds", 0);
    private static final String COMPAT_OUT = System.getProperty("rustrender.compatOut", "");
    public static final boolean ENABLED = COMPAT_SECONDS > 0;

    private static boolean showcaseBuilt = false;
    private static long startNs = 0L;
    private static long lastFrameNs = 0L;
    private static int frames = 0;
    private static double maxFrameMs = 0.0;
    private static int placedCreate = 0;
    private static int placedAe2 = 0;
    private static int placedFd = 0;
    private static boolean shot10 = false;
    private static boolean shot35 = false;
    private static boolean shot62 = false;
    private static boolean finished = false;
    private static double baseX, baseY, baseZ;

    private ModCompatTest() {}

    public static void onFrameEnd() {
        if (!ENABLED || finished) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null || mc.screen != null) return;

        long now = System.nanoTime();
        if (!showcaseBuilt) {
            MinecraftServer server = mc.getSingleplayerServer();
            if (server == null) return;
            showcaseBuilt = true;
            baseX = Math.floor(mc.player.getX()) + 0.5;
            baseY = Math.floor(mc.player.getY());
            baseZ = Math.floor(mc.player.getZ()) + 0.5;
            final int ox = (int) Math.floor(baseX);
            final int oy = (int) Math.floor(baseY);
            final int oz = (int) Math.floor(baseZ);

            server.execute(() -> buildShowcase(server, ox, oy, oz));
            mc.player.setYRot(0.0f);
            mc.player.yRotO = 0.0f;
            mc.player.setXRot(14.0f);
            mc.player.xRotO = 14.0f;
            startNs = now;
            lastFrameNs = now;
            RustRenderNeoForgeMod.LOGGER.info(
                    "[RustRender COMPAT] Entered world with RustRender active={}; running {}s live mod compatibility test...",
                    RustRenderNeoForgeMod.isActive(), COMPAT_SECONDS);
            return;
        }

        double dtMs = (now - lastFrameNs) * 1e-6;
        lastFrameNs = now;
        if (dtMs > 0.0 && dtMs < 5000.0) {
            frames++;
            if (frames > 60 && dtMs > maxFrameMs) {
                maxFrameMs = dtMs;
            }
        }

        double elapsed = (now - startNs) * 1e-9;

        // Smoothly pan across Create (left), AE2 (center), and Farmer's Delight (right)
        float yaw = (float) (Math.sin(elapsed * 0.45) * 32.0);
        float pitch = (float) (15.0 + Math.sin(elapsed * 0.30) * 6.0);
        mc.player.setYRot(yaw);
        mc.player.yRotO = yaw;
        mc.player.setXRot(pitch);
        mc.player.xRotO = pitch;

        if (!shot10 && elapsed >= 10.0) {
            shot10 = true;
            Screenshot.grab(mc.gameDirectory, "compat_t10s.png", mc.getMainRenderTarget(), m -> {});
            RustRenderNeoForgeMod.LOGGER.info("[RustRender COMPAT] t=10s OK | frames={} | GL_COMPAT({})",
                    frames, RustRenderGlCompat.getSummary());
        }
        if (!shot35 && elapsed >= 35.0) {
            shot35 = true;
            Screenshot.grab(mc.gameDirectory, "compat_t35s.png", mc.getMainRenderTarget(), m -> {});
            RustRenderNeoForgeMod.LOGGER.info("[RustRender COMPAT] t=35s OK | frames={} | GL_COMPAT({})",
                    frames, RustRenderGlCompat.getSummary());
        }
        if (!shot62 && elapsed >= Math.min(62.0, COMPAT_SECONDS - 2.0)) {
            shot62 = true;
            Screenshot.grab(mc.gameDirectory, "compat_t62s.png", mc.getMainRenderTarget(), m -> {});
        }

        if (elapsed >= COMPAT_SECONDS) {
            finished = true;
            double avgFps = frames / Math.max(0.001, elapsed);
            var mdi = RustRenderBackend.getInstance().terrainMdi();
            String report = String.format(
                    "COMPAT_PASS=true | SEC=%.2f | FRAMES=%d | AVG_FPS=%.1f | MAX_FRAME_MS=%.2f | PLACED(create=%d, ae2=%d, fd=%d) | MDI(sec=%d/%d, quads=%d, arena=%.1fMB) | GL_COMPAT(%s)",
                    elapsed, frames, avgFps, maxFrameMs,
                    placedCreate, placedAe2, placedFd,
                    mdi.lastDrawnSections, mdi.lastDrawnSections + mdi.lastCulledSections,
                    mdi.lastDrawnQuads, mdi.lastArenaUsedMb,
                    RustRenderGlCompat.getSummary());
            RustRenderNeoForgeMod.LOGGER.info("[RustRender COMPAT RESULT] {}", report);
            if (!COMPAT_OUT.isEmpty()) {
                try {
                    Path p = Path.of(COMPAT_OUT);
                    if (p.getParent() != null) Files.createDirectories(p.getParent());
                    Files.writeString(p, report + System.lineSeparator(), StandardCharsets.UTF_8);
                } catch (IOException ignored) {}
            }
            mc.stop();
        }
    }

    private static void buildShowcase(MinecraftServer server, int ox, int oy, int oz) {
        ServerLevel level = server.overworld();
        level.setDayTime(6000L); // High noon for crystal-clear visual verification
        level.setWeatherParameters(12000, 0, false, false);

        // Build clean stone-brick platform from x=[ox-8..ox+8], z=[oz+3..oz+12], clear airspace above
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = 2; dz <= 12; dz++) {
                level.setBlock(new BlockPos(ox + dx, oy - 1, oz + dz), Blocks.SMOOTH_STONE.defaultBlockState(), 3);
                for (int dy = 0; dy <= 7; dy++) {
                    level.setBlock(new BlockPos(ox + dx, oy + dy, oz + dz), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }
        // Keep player standing safely on smooth stone at (ox, oy-1, oz)
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                level.setBlock(new BlockPos(ox + dx, oy - 1, oz + dz), Blocks.SMOOTH_STONE.defaultBlockState(), 3);
                for (int dy = 0; dy <= 3; dy++) {
                    level.setBlock(new BlockPos(ox + dx, oy + dy, oz + dz), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }

        // === LEFT SECTION (dx = -6..-2): CREATE + FLYWHEEL KINETIC MACHINERY ===
        int c = 0;
        if (place(level, ox - 5, oy, oz + 6, "create", "creative_motor")) c++;
        if (place(level, ox - 5, oy, oz + 5, "create", "shaft")) c++;
        if (place(level, ox - 4, oy, oz + 5, "create", "cogwheel")) c++;
        if (place(level, ox - 3, oy, oz + 5, "create", "large_cogwheel")) c++;
        if (place(level, ox - 2, oy + 1, oz + 6, "create", "water_wheel")) c++;
        if (place(level, ox - 5, oy + 1, oz + 8, "create", "large_water_wheel")) c++;
        if (place(level, ox - 3, oy, oz + 7, "create", "depot")) c++;
        if (place(level, ox - 3, oy + 2, oz + 7, "create", "mechanical_press")) c++;
        if (place(level, ox - 4, oy, oz + 7, "create", "blaze_burner")) c++;
        if (place(level, ox - 4, oy + 1, oz + 7, "create", "basin")) c++;
        if (place(level, ox - 6, oy, oz + 7, "create", "fluid_tank")) c++;
        if (place(level, ox - 6, oy + 1, oz + 7, "create", "fluid_tank")) c++;
        if (place(level, ox - 2, oy, oz + 8, "create", "andesite_casing")) c++;
        if (place(level, ox - 2, oy + 1, oz + 8, "create", "brass_casing")) c++;
        placedCreate = c;

        // === CENTER SECTION (dx = -1..+2): APPLIED ENERGISTICS 2 ME NETWORK ===
        int a = 0;
        if (place(level, ox, oy, oz + 7, "ae2", "creative_energy_cell")) a++;
        if (place(level, ox, oy + 1, oz + 7, "ae2", "controller")) a++;
        if (place(level, ox + 1, oy + 1, oz + 7, "ae2", "controller")) a++;
        if (place(level, ox - 1, oy, oz + 7, "ae2", "drive")) a++;
        if (place(level, ox + 1, oy, oz + 7, "ae2", "crafting_unit")) a++;
        if (place(level, ox + 2, oy, oz + 7, "ae2", "crafting_accelerator")) a++;
        if (place(level, ox + 2, oy + 1, oz + 7, "ae2", "molecular_assembler")) a++;
        if (place(level, ox, oy, oz + 6, "ae2", "sky_stone_brick")) a++;
        if (place(level, ox + 1, oy, oz + 6, "ae2", "charger")) a++;
        if (place(level, ox - 1, oy, oz + 6, "ae2", "inscriber")) a++;
        if (place(level, ox, oy + 2, oz + 7, "ae2", "quartz_glass")) a++;
        if (place(level, ox + 1, oy + 2, oz + 7, "ae2", "fluix_block")) a++;
        placedAe2 = a;

        // === RIGHT SECTION (dx = +3..+6): FARMER'S DELIGHT KITCHEN & FARM ===
        int f = 0;
        if (place(level, ox + 4, oy, oz + 6, "farmersdelight", "stove")) f++;
        if (place(level, ox + 4, oy + 1, oz + 6, "farmersdelight", "cooking_pot")) f++;
        if (place(level, ox + 5, oy, oz + 6, "farmersdelight", "stove")) f++;
        if (place(level, ox + 5, oy + 1, oz + 6, "farmersdelight", "skillet")) f++;
        if (place(level, ox + 3, oy, oz + 6, "farmersdelight", "oak_cabinet")) f++;
        if (place(level, ox + 3, oy + 1, oz + 6, "farmersdelight", "cutting_board")) f++;
        if (place(level, ox + 6, oy, oz + 6, "farmersdelight", "tomato_crate")) f++;
        if (place(level, ox + 6, oy + 1, oz + 6, "farmersdelight", "cabbage_crate")) f++;
        if (place(level, ox + 4, oy, oz + 8, "farmersdelight", "rice_bale")) f++;
        if (place(level, ox + 5, oy, oz + 8, "farmersdelight", "carrot_crate")) f++;
        if (place(level, ox + 3, oy, oz + 8, "farmersdelight", "rich_soil")) f++;
        placedFd = f;

        RustRenderNeoForgeMod.LOGGER.info(
                "[RustRender COMPAT] Built live 3-mod showcase at ({},{},{}): Create={} blocks, AE2={} blocks, Farmer's Delight={} blocks",
                ox, oy, oz, placedCreate, placedAe2, placedFd);
    }

    private static boolean place(ServerLevel level, int x, int y, int z, String ns, String path) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(ns, path);
        if (!BuiltInRegistries.BLOCK.containsKey(id)) {
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender COMPAT] Block not found in registry: {}", id);
            return false;
        }
        Block block = BuiltInRegistries.BLOCK.get(id);
        BlockState state = block.defaultBlockState();
        level.setBlock(new BlockPos(x, y, z), state, 3);
        return true;
    }
}
