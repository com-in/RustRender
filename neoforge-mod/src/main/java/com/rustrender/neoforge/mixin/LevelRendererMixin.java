package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.compat.SodiumCompat;
import com.rustrender.neoforge.render.RustRenderBackend;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void rustrender$syncCamera(
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            Camera camera,
            GameRenderer gameRenderer,
            LightTexture lightTexture,
            Matrix4f frustumMatrix,
            Matrix4f projectionMatrix,
            CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;

        Vec3 pos = camera.getPosition();
        float[] fogColor = RenderSystem.getShaderFogColor();
        float fogStart = RenderSystem.getShaderFogStart();
        float fogEnd = RenderSystem.getShaderFogEnd();

        Minecraft mc = Minecraft.getInstance();
        float partial = deltaTracker.getGameTimeDeltaPartialTick(false);
        float timeSec = mc.level != null ? (mc.level.getGameTime() + partial) * 0.05f : 0.0f;
        float skyLight = mc.level != null ? mc.level.getSkyDarken(partial) : 1.0f;

        RustRenderBackend.getInstance().syncCamera(
                pos.x, pos.y, pos.z,
                frustumMatrix, projectionMatrix,
                fogStart, fogEnd,
                fogColor[0], fogColor[1], fogColor[2],
                timeSec, skyLight);
        SodiumCompat.onLevelRenderFrame(mc);
    }
}
