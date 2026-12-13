package com.rustrender.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.RustRenderMod;
import com.rustrender.bench.RealGameBench;
import com.rustrender.compat.SodiumCompat;
import com.rustrender.render.EntityBatchState;
import com.rustrender.render.RustRenderBackend;
import com.rustrender.shader.ExternalShaderPipeline;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.Frustum;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.Vec3d;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces Vanilla Minecraft 1.21.1's 1,200+ draw-call WorldRenderer.renderLayer loop with
 * RustRender's Rust-driven 6-face-culled Unified Multi-Draw Indirect (1 draw call per layer!).
 */
@Mixin(WorldRenderer.class)
public abstract class WorldRendererMixin {
    @Shadow @Final private ObjectArrayList<ChunkBuilder.BuiltChunk> builtChunks;
    @Shadow private ChunkBuilder chunkBuilder;
    @Unique private boolean rustrender$visSectionsDirty = true;
    @Unique private int rustrender$lastVisSize = -1;
    @Unique private int rustrender$visCheckCounter = 0;
    @Unique private long rustrender$tWorldStart;
    @Unique private long rustrender$tSetupStart;
    @Unique private long rustrender$tLayerStart;
    @Unique private long rustrender$tSkyStart;
    @Unique private long rustrender$tCloudStart;
    @Unique private float rustrender$frameTimeSec = 0.0f;
    @Unique private float rustrender$frameSkyLight = 1.0f;

    @Inject(method = "reload()V", at = @At("HEAD"))
    private void rustrender$onReload(CallbackInfo ci) {
        rustrender$visSectionsDirty = true;
        rustrender$lastVisSize = -1;
        if (RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().clearAll();
        }
    }

    @Inject(method = "setWorld", at = @At("HEAD"))
    private void rustrender$onSetWorld(@Nullable ClientWorld world, CallbackInfo ci) {
        rustrender$visSectionsDirty = true;
        rustrender$lastVisSize = -1;
        if (RustRenderMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().clearAll();
        }
    }

    @Inject(method = "applyFrustum", at = @At("TAIL"))
    private void rustrender$onApplyFrustum(Frustum frustum, CallbackInfo ci) {
        rustrender$visSectionsDirty = true;
    }

    @Inject(method = "addBuiltChunk", at = @At("TAIL"))
    private void rustrender$onAddBuiltChunk(ChunkBuilder.BuiltChunk chunk, CallbackInfo ci) {
        rustrender$visSectionsDirty = true;
    }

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
        if (RealGameBench.ENABLED) {
            rustrender$tWorldStart = System.nanoTime();
        }
        if (!RustRenderMod.isActive()) {
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        float tickDelta = tickCounter.getTickDelta(false);
        rustrender$frameTimeSec = mc.world != null ? (mc.world.getTime() + tickDelta) * 0.05f : 0.0f;
        rustrender$frameSkyLight = mc.world != null ? mc.world.getSkyBrightness(tickDelta) : 1.0f;

        RustRenderBackend backend = RustRenderBackend.getInstance();
        if (backend.hasVulkanSwapchain()) {
            Vec3d pos = camera.getPos();
            float[] fogColor = RenderSystem.getShaderFogColor();
            float fogStart = RenderSystem.getShaderFogStart();
            float fogEnd = RenderSystem.getShaderFogEnd();
            backend.syncCamera(
                    pos.x, pos.y, pos.z,
                    positionMatrix, projectionMatrix,
                    fogStart, fogEnd,
                    fogColor[0], fogColor[1], fogColor[2],
                    rustrender$frameTimeSec, rustrender$frameSkyLight);
        }
        SodiumCompat.onWorldRenderFrame(mc);
    }

    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/ClientWorld;getEntities()Ljava/lang/Iterable;"))
    private void rustrender$beginEntityBatch(CallbackInfo ci) {
        EntityBatchState.inWorldEntityPass = true;
    }

    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/RenderLayer;getTranslucent()Lnet/minecraft/client/render/RenderLayer;"))
    private void rustrender$endEntityBatch(CallbackInfo ci) {
        EntityBatchState.inWorldEntityPass = false;
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void rustrender$afterWorldRender(
            RenderTickCounter tickCounter,
            boolean renderBlockOutline,
            Camera camera,
            GameRenderer gameRenderer,
            LightmapTextureManager lightmapTextureManager,
            Matrix4f positionMatrix,
            Matrix4f projectionMatrix,
            CallbackInfo ci) {
        EntityBatchState.inWorldEntityPass = false;
        if (RustRenderMod.isEnabled()) {
            float tickDelta = tickCounter.getTickDelta(false);
            ExternalShaderPipeline.getInstance().executePostPasses(camera, tickDelta, positionMatrix, projectionMatrix);
        }
        if (RealGameBench.ENABLED) {
            RealGameBench.addRenderWorldNs(System.nanoTime() - rustrender$tWorldStart);
        }
    }

    @Inject(method = "setupTerrain", at = @At("HEAD"))
    private void rustrender$preSetupTerrain(Camera c, Frustum f, boolean b1, boolean b2, CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tSetupStart = System.nanoTime();
    }

    @Inject(method = "setupTerrain", at = @At("TAIL"))
    private void rustrender$postSetupTerrain(Camera c, Frustum f, boolean b1, boolean b2, CallbackInfo ci) {
        if (RustRenderMod.isActive() && !SodiumCompat.isTakeoverActive()) {
            int curSize = this.builtChunks.size();
            if (rustrender$visSectionsDirty
                    || curSize != rustrender$lastVisSize
                    || (++rustrender$visCheckCounter & 7) == 0) {
                rustrender$visSectionsDirty = false;
                rustrender$lastVisSize = curSize;
                RustRenderBackend.getInstance().terrainMdi().syncVisibleSections(this.builtChunks);
            }
        }
        if (RealGameBench.ENABLED) RealGameBench.addSetupTerrainNs(System.nanoTime() - rustrender$tSetupStart);
    }

    @Inject(method = "updateChunks", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastSkipUpdateChunks(Camera camera, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;
        ObjectArrayList<ChunkBuilder.BuiltChunk> list = this.builtChunks;
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i).needsRebuild()) {
                return;
            }
        }
        if (this.chunkBuilder != null) {
            this.chunkBuilder.upload();
        }
        ci.cancel();
    }

    @Inject(method = "renderLayer", at = @At("HEAD"), cancellable = true)
    private void rustrender$renderLayerMdi(
            RenderLayer renderLayer,
            double x, double y, double z,
            Matrix4f modelViewMatrix,
            Matrix4f projectionMatrix,
            CallbackInfo ci) {
        if (RealGameBench.ENABLED) {
            rustrender$tLayerStart = System.nanoTime();
        }
        if (RustRenderMod.isActive() && !SodiumCompat.isTakeoverActive()) {
            boolean rendered = RustRenderBackend.getInstance().terrainMdi().renderLayer(
                    renderLayer, x, y, z, modelViewMatrix, projectionMatrix,
                    rustrender$frameTimeSec, rustrender$frameSkyLight);
            if (rendered) {
                if (RealGameBench.ENABLED) {
                    RealGameBench.addRenderLayerNs(System.nanoTime() - rustrender$tLayerStart);
                }
                ci.cancel();
            }
        }
    }

    @Inject(method = "renderLayer", at = @At("TAIL"))
    private void rustrender$postRenderLayer(RenderLayer l, double x, double y, double z, Matrix4f m1, Matrix4f m2, CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.addRenderLayerNs(System.nanoTime() - rustrender$tLayerStart);
    }

    @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
    private void rustrender$preSky(Matrix4f m1, Matrix4f m2, float f, Camera c, boolean b, Runnable r, CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tSkyStart = System.nanoTime();
        if (RustRenderMod.isEnabled() && !RustRenderMod.config().detailSky) {
            ci.cancel();
        }
    }

    @Inject(method = "renderSky", at = @At("TAIL"))
    private void rustrender$postSky(Matrix4f m1, Matrix4f m2, float f, Camera c, boolean b, Runnable r, CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.addRenderSkyNs(System.nanoTime() - rustrender$tSkyStart);
    }

    @Inject(method = "renderClouds", at = @At("HEAD"))
    private void rustrender$preClouds(MatrixStack ms, Matrix4f m1, Matrix4f m2, float f, double x, double y, double z, CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tCloudStart = System.nanoTime();
    }

    @Inject(method = "renderClouds", at = @At("TAIL"))
    private void rustrender$postClouds(MatrixStack ms, Matrix4f m1, Matrix4f m2, float f, double x, double y, double z, CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.addRenderCloudsNs(System.nanoTime() - rustrender$tCloudStart);
    }

    @Inject(method = "renderWeather", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipSunnyWeather(
            LightmapTextureManager manager, float tickDelta, double cameraX, double cameraY, double cameraZ, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;
        if (!RustRenderMod.config().detailRainSnow) {
            ci.cancel();
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world != null && mc.world.getRainGradient(tickDelta) <= 0.001f) {
            ci.cancel();
        }
    }

    @Inject(method = "renderWorldBorder", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipDistantWorldBorder(Camera camera, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;
        if (!RustRenderMod.config().renderWorldBorder) {
            ci.cancel();
            return;
        }
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world != null) {
            var wb = mc.world.getWorldBorder();
            Vec3d p = camera.getPos();
            double viewDist = (mc.options.getViewDistance().getValue() + 2) * 16.0;
            if (p.x - wb.getBoundWest() > viewDist && wb.getBoundEast() - p.x > viewDist
                    && p.z - wb.getBoundNorth() > viewDist && wb.getBoundSouth() - p.z > viewDist) {
                ci.cancel();
            }
        }
    }
}
