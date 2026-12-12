package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.compat.SodiumCompat;
import com.rustrender.neoforge.render.RustRenderBackend;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import javax.annotation.Nullable;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow @Final private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;
    @Unique private float rustrender$frameTimeSec = 0.0f;
    @Unique private float rustrender$frameSkyLight = 1.0f;

    @Inject(method = "allChanged", at = @At("HEAD"))
    private void rustrender$onAllChanged(CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().clearAll();
        }
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void rustrender$onSetLevel(@Nullable ClientLevel level, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().clearAll();
        }
    }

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

        Minecraft mc = Minecraft.getInstance();
        float partial = deltaTracker.getGameTimeDeltaPartialTick(false);
        rustrender$frameTimeSec = mc.level != null ? (mc.level.getGameTime() + partial) * 0.05f : 0.0f;
        rustrender$frameSkyLight = mc.level != null ? mc.level.getSkyDarken(partial) : 1.0f;

        RustRenderBackend backend = RustRenderBackend.getInstance();
        if (backend.hasVulkanSwapchain()) {
            Vec3 pos = camera.getPosition();
            float[] fogColor = RenderSystem.getShaderFogColor();
            float fogStart = RenderSystem.getShaderFogStart();
            float fogEnd = RenderSystem.getShaderFogEnd();
            backend.syncCamera(
                    pos.x, pos.y, pos.z,
                    frustumMatrix, projectionMatrix,
                    fogStart, fogEnd,
                    fogColor[0], fogColor[1], fogColor[2],
                    rustrender$frameTimeSec, rustrender$frameSkyLight);
        }
        SodiumCompat.onLevelRenderFrame(mc);
    }

    @Inject(method = "setupRender", at = @At("TAIL"))
    private void rustrender$postSetupRender(Camera c, Frustum f, boolean b1, boolean b2, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive() && !SodiumCompat.isTakeoverActive()) {
            RustRenderBackend.getInstance().terrainMdi().syncVisibleSections(this.visibleSections);
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"), cancellable = true)
    private void rustrender$renderSectionLayerMdi(
            RenderType renderType,
            double x, double y, double z,
            Matrix4f frustumMatrix,
            Matrix4f projectionMatrix,
            CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive() && !SodiumCompat.isTakeoverActive()) {
            boolean rendered = RustRenderBackend.getInstance().terrainMdi().renderLayer(
                    renderType, x, y, z, frustumMatrix, projectionMatrix,
                    rustrender$frameTimeSec, rustrender$frameSkyLight);
            if (rendered) {
                ci.cancel();
            }
        }
    }
}
