package com.rustrender.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.RustRenderMod;
import com.rustrender.compat.SodiumCompat;
import com.rustrender.render.RustRenderBackend;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Synchronizes Minecraft 1.21.1 camera, frustum matrices, fog parameters, and sky lighting
 * with RustRender's per-frame UBO before world geometry passes execute.
 */
@Mixin(WorldRenderer.class)
public abstract class WorldRendererMixin {

    @Inject(method = "render", at = @At("HEAD"))
    private void rustrender$syncWorldCamera(
            RenderTickCounter tickCounter,
            boolean renderBlockOutline,
            Camera camera,
            GameRenderer gameRenderer,
            LightmapTextureManager lightmapTextureManager,
            Matrix4f positionMatrix,
            Matrix4f projectionMatrix,
            CallbackInfo ci) {
        if (!RustRenderMod.isActive()) {
            return;
        }
        Vec3d pos = camera.getPos();
        float[] fogColor = RenderSystem.getShaderFogColor();
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();

        MinecraftClient mc = MinecraftClient.getInstance();
        float timeSec = mc.world != null ? (mc.world.getTime() + tickCounter.getTickDelta(false)) * 0.05f : 0.0f;
        float skyLight = mc.world != null ? mc.world.getSkyBrightness(tickCounter.getTickDelta(false)) : 1.0f;

        RustRenderBackend.getInstance().syncCamera(
                pos.x, pos.y, pos.z,
                positionMatrix, projectionMatrix,
                fogStart, fogEnd,
                fogColor[0], fogColor[1], fogColor[2],
                timeSec, skyLight);
        SodiumCompat.onWorldRenderFrame(mc);
    }
}
