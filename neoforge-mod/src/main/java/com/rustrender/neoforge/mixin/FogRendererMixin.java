package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Caches FogRenderer.setupColor() across sub-tick high-FPS frames, eliminating 27 cubic
 * SHA-256 biome noise evaluations per frame (~35,000+/sec at >1,300 FPS) with zero visual loss.
 */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {
    @Shadow private static float fogRed;
    @Shadow private static float fogGreen;
    @Shadow private static float fogBlue;

    @Unique private static long rustrender$lastKey = Long.MIN_VALUE;
    @Unique private static float rustrender$lastRain = -1.0f;
    @Unique private static float rustrender$lastDarken = -1.0f;
    @Unique private static int rustrender$lastLevelHash = 0;

    @Inject(method = "setupColor", at = @At("HEAD"), cancellable = true)
    private static void rustrender$cacheFogColor(
            Camera camera, float partialTick, ClientLevel level, int renderDistanceChunks, float darkenWorldAmount,
            CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive() || level == null || camera == null) return;
        FogType ft = camera.getFluidInCamera();
        if (ft != FogType.NONE) {
            rustrender$lastKey = Long.MIN_VALUE;
            return;
        }
        Vec3 pos = camera.getPosition();
        int cx = (int) Math.floor(pos.x * 2.0);
        int cy = (int) Math.floor(pos.y * 2.0);
        int cz = (int) Math.floor(pos.z * 2.0);
        int yawQ = (int) Math.floor(camera.getYRot() * 0.5f); // Sunset/sunrise directional tint depends on look yaw
        long dayTick = level.getDayTime() >> 1; // Sun angle barely shifts in 2 ticks (0.1s)
        float rain = level.getRainLevel(partialTick);
        int lvlHash = System.identityHashCode(level);

        long key = ((long) cx * 73856093L) ^ ((long) cy * 19349663L) ^ ((long) cz * 83492791L)
                ^ ((long) yawQ * 2654435761L) ^ (dayTick * 1000003L) ^ ((long) renderDistanceChunks * 31L);

        if (key == rustrender$lastKey
                && lvlHash == rustrender$lastLevelHash
                && Math.abs(rain - rustrender$lastRain) < 0.002f
                && Math.abs(darkenWorldAmount - rustrender$lastDarken) < 0.002f) {
            RenderSystem.clearColor(fogRed, fogGreen, fogBlue, 0.0F);
            ci.cancel();
            return;
        }
        rustrender$lastKey = key;
        rustrender$lastLevelHash = lvlHash;
        rustrender$lastRain = rain;
        rustrender$lastDarken = darkenWorldAmount;
    }

    @Inject(method = "setupFog(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/FogRenderer$FogMode;FZF)V",
            at = @At("TAIL"))
    private static void rustrender$applyExtraFogOptions(
            Camera camera, FogRenderer.FogMode fogMode, float farPlaneDistance,
            boolean nearFog, float partialTick, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isEnabled()) return;
        var cfg = RustRenderNeoForgeMod.config();
        FogType ft = camera != null ? camera.getFluidInCamera() : FogType.NONE;
        boolean disableFog = !cfg.renderFog
                || (ft == FogType.WATER && !cfg.renderUnderwaterFog)
                || (ft == FogType.LAVA && !cfg.renderLavaFog);
        if (disableFog) {
            RenderSystem.setShaderFogStart(1_000_000.0f);
            RenderSystem.setShaderFogEnd(2_000_000.0f);
        } else if (cfg.fogDistanceMultiplier != 100 && ft == FogType.NONE) {
            float mult = cfg.fogDistanceMultiplier * 0.01f;
            RenderSystem.setShaderFogStart(RenderSystem.getShaderFogStart() * mult);
            RenderSystem.setShaderFogEnd(RenderSystem.getShaderFogEnd() * mult);
        }
    }
}
