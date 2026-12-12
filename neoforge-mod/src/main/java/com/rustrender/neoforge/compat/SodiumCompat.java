package com.rustrender.neoforge.compat;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.RustRenderBackend;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;

/**
 * Sodium / Embeddium 0.6.x compatibility & rendering pipeline takeover on NeoForge 1.21.1.
 */
public final class SodiumCompat {
    private static Boolean sodiumPresentCache = null;
    private static boolean takeoverInitialized = false;
    private static Method instanceMethod = null;
    private static long lastSyncTick = -1L;

    private SodiumCompat() {}

    public static boolean isSodiumPresent() {
        if (sodiumPresentCache == null) {
            ModList mods = ModList.get();
            sodiumPresentCache = mods != null && (mods.isLoaded("sodium") || mods.isLoaded("embeddium"));
        }
        return sodiumPresentCache;
    }

    public static boolean isTakeoverActive() {
        return isSodiumPresent() && RustRenderNeoForgeMod.config().sodiumTakeoverMode != 2;
    }

    public static String getStatusLabel() {
        if (!isSodiumPresent()) {
            return "未检测到 Sodium (NeoForge 直连)";
        }
        return isTakeoverActive()
                ? "已接管 Sodium/Embeddium 管线 (Vulkan)"
                : "Sodium 旁路共存模式";
    }

    public static void initializeTakeoverIfPresent() {
        if (takeoverInitialized || !isTakeoverActive()) return;
        takeoverInitialized = true;

        String[] candidates = {
            "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer",
            "me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer",
            "org.embeddedt.embeddium.impl.render.SodiumWorldRenderer"
        };
        for (String clsName : candidates) {
            try {
                Class<?> cls = Class.forName(clsName);
                instanceMethod = cls.getMethod("instanceNullable");
                RustRenderNeoForgeMod.LOGGER.info("[RustRender] Detected {} on NeoForge — taking over chunk & shader pipeline!", clsName);
                return;
            } catch (Throwable ignored) {}
        }
    }

    public static void onLevelRenderFrame(Minecraft mc) {
        if (!isTakeoverActive() || mc.level == null || mc.player == null) return;
        initializeTakeoverIfPresent();

        Level level = mc.level;
        long tick = level.getGameTime();
        if (tick == lastSyncTick || (tick % 10 != 0)) return;
        lastSyncTick = tick;

        RustRenderBackend backend = RustRenderBackend.getInstance();
        if (!backend.isInitialized()) return;

        BlockPos p = mc.player.blockPosition();
        int csx = p.getX() >> 4;
        int csy = p.getY() >> 4;
        int csz = p.getZ() >> 4;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    backend.chunks().buildAndUploadSection(
                            backend.handle(), level, csx + dx, csy + dy, csz + dz);
                }
            }
        }
    }

    public static boolean isSodiumWorldRendererActive() {
        if (instanceMethod == null) return false;
        try {
            return instanceMethod.invoke(null) != null;
        } catch (Throwable t) {
            return false;
        }
    }
}
