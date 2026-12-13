package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.render.VoxelOcclusionCuller;
import com.rustrender.neoforge.shader.ExternalShaderPipeline;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "allChanged", at = @At("HEAD"))
    private void rustrender$onAllChanged(CallbackInfo ci) {
        VoxelOcclusionCuller.clearCache();
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void rustrender$onSetLevel(ClientLevel level, CallbackInfo ci) {
        VoxelOcclusionCuller.clearCache();
    }

    @Inject(method = "renderLevel", at = @At("TAIL"))
    private void rustrender$afterRenderLevel(
            GraphicsResourceAllocator allocator,
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            Camera camera,
            Matrix4f frustumMatrix,
            Matrix4f projectionMatrix,
            Matrix4f cullingProjectionMatrix,
            GpuBufferSlice fogBuffer,
            Vector4f fogColor,
            boolean shouldRenderSky,
            CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isEnabled()) {
            float partial = deltaTracker.getGameTimeDeltaPartialTick(false);
            ExternalShaderPipeline.getInstance().executePostPasses(
                    camera, partial, frustumMatrix, projectionMatrix, fogColor);
        }
    }

    @Inject(method = "addSkyPass", at = @At("HEAD"), cancellable = true)
    private void rustrender$controlSkyPass(
            FrameGraphBuilder builder, Camera camera, GpuBufferSlice fogBuffer, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isEnabled() && !RustRenderNeoForgeMod.config().detailSky) {
            ci.cancel();
        }
    }

    @Inject(method = "addWeatherPass", at = @At("HEAD"), cancellable = true)
    private void rustrender$controlWeatherPass(
            FrameGraphBuilder builder, GpuBufferSlice fogBuffer, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isEnabled() && !RustRenderNeoForgeMod.config().detailRainSnow) {
            ci.cancel();
        }
    }
}
