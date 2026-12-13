package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.bench.RealGameBench;
import com.rustrender.neoforge.compat.SodiumCompat;
import com.rustrender.neoforge.config.RustRenderConfig;
import com.rustrender.neoforge.render.EntityBatchState;
import com.rustrender.neoforge.render.RustRenderBackend;
import com.rustrender.neoforge.shader.ExternalShaderPipeline;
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
    @Shadow private SectionRenderDispatcher sectionRenderDispatcher;
    @Unique private boolean rustrender$visSectionsDirty = true;
    @Unique private int rustrender$lastVisSize = -1;
    @Unique private int rustrender$visCheckCounter = 0;
    @Unique private float rustrender$frameTimeSec = 0.0f;
    @Unique private float rustrender$frameSkyLight = 1.0f;
    @Unique private long rustrender$tLevelStart;
    @Unique private long rustrender$tSetupStart;
    @Unique private long rustrender$tLayerStart;
    @Unique private long rustrender$tSkyStart;
    @Unique private long rustrender$tCloudsStart;
    @Unique private long rustrender$tCompileStart;
    @Unique private long rustrender$tMarkEnt;
    @Unique private long rustrender$tMarkBe;
    @Unique private long rustrender$tMarkPost;

    @Inject(method = "allChanged", at = @At("HEAD"))
    private void rustrender$onAllChanged(CallbackInfo ci) {
        rustrender$visSectionsDirty = true;
        rustrender$lastVisSize = -1;
        if (RustRenderNeoForgeMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().clearAll();
        }
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void rustrender$onSetLevel(@Nullable ClientLevel level, CallbackInfo ci) {
        rustrender$visSectionsDirty = true;
        rustrender$lastVisSize = -1;
        if (RustRenderNeoForgeMod.isActive()) {
            RustRenderBackend.getInstance().terrainMdi().clearAll();
        }
    }

    @Inject(method = "applyFrustum", at = @At("TAIL"))
    private void rustrender$onApplyFrustum(Frustum frustum, CallbackInfo ci) {
        rustrender$visSectionsDirty = true;
    }

    @Inject(method = "addRecentlyCompiledSection", at = @At("TAIL"))
    private void rustrender$onSectionCompiled(SectionRenderDispatcher.RenderSection section, CallbackInfo ci) {
        rustrender$visSectionsDirty = true;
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
        if (RealGameBench.ENABLED) rustrender$tLevelStart = System.nanoTime();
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

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;entitiesForRendering()Ljava/lang/Iterable;"))
    private void rustrender$markEntitiesStart(CallbackInfo ci) {
        EntityBatchState.inWorldEntityPass = true;
        if (RealGameBench.ENABLED) {
            long now = System.nanoTime();
            rustrender$tMarkEnt = now;
            RealGameBench.addPreEntNs(now - rustrender$tLevelStart);
        }
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/objects/ObjectArrayList;iterator()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
    private void rustrender$markBlockEntitiesStart(CallbackInfo ci) {
        if (RealGameBench.ENABLED) {
            long now = System.nanoTime();
            rustrender$tMarkBe = now;
            RealGameBench.addEntPhaseNs(now - rustrender$tMarkEnt);
        }
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/RenderType;translucent()Lnet/minecraft/client/renderer/RenderType;"))
    private void rustrender$markPostStart(CallbackInfo ci) {
        EntityBatchState.inWorldEntityPass = false;
        if (RealGameBench.ENABLED) {
            long now = System.nanoTime();
            rustrender$tMarkPost = now;
            RealGameBench.addBePhaseNs(now - rustrender$tMarkBe);
        }
    }

    @Inject(method = "renderLevel", at = @At("TAIL"))
    private void rustrender$postRenderLevel(
            DeltaTracker deltaTracker,
            boolean renderBlockOutline,
            Camera camera,
            GameRenderer gameRenderer,
            LightTexture lightTexture,
            Matrix4f frustumMatrix,
            Matrix4f projectionMatrix,
            CallbackInfo ci) {
        EntityBatchState.inWorldEntityPass = false;
        if (RustRenderNeoForgeMod.isEnabled()) {
            float partial = deltaTracker.getGameTimeDeltaPartialTick(false);
            ExternalShaderPipeline.getInstance().executePostPasses(camera, partial, frustumMatrix, projectionMatrix);
        }
        if (RealGameBench.ENABLED) {
            long now = System.nanoTime();
            RealGameBench.addPostPhaseNs(now - rustrender$tMarkPost);
            RealGameBench.addLevelRenderNs(now - rustrender$tLevelStart);
        }
    }

    @Inject(method = "setupRender", at = @At("HEAD"))
    private void rustrender$preSetupRender(Camera c, Frustum f, boolean b1, boolean b2, CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tSetupStart = System.nanoTime();
    }

    @Inject(method = "setupRender", at = @At("TAIL"))
    private void rustrender$postSetupRender(Camera c, Frustum f, boolean b1, boolean b2, CallbackInfo ci) {
        if (RustRenderNeoForgeMod.isActive() && !SodiumCompat.isTakeoverActive()) {
            int curSize = this.visibleSections.size();
            if (rustrender$visSectionsDirty
                    || curSize != rustrender$lastVisSize
                    || (++rustrender$visCheckCounter & 7) == 0) {
                rustrender$visSectionsDirty = false;
                rustrender$lastVisSize = curSize;
                RustRenderBackend.getInstance().terrainMdi().syncVisibleSections(this.visibleSections);
            }
        }
        if (RealGameBench.ENABLED) RealGameBench.addSetupRenderNs(System.nanoTime() - rustrender$tSetupStart);
    }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"), cancellable = true)
    private void rustrender$renderSectionLayerMdi(
            RenderType renderType,
            double x, double y, double z,
            Matrix4f frustumMatrix,
            Matrix4f projectionMatrix,
            CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tLayerStart = System.nanoTime();
        if (RustRenderNeoForgeMod.isActive() && !SodiumCompat.isTakeoverActive()) {
            boolean rendered = RustRenderBackend.getInstance().terrainMdi().renderLayer(
                    renderType, x, y, z, frustumMatrix, projectionMatrix,
                    rustrender$frameTimeSec, rustrender$frameSkyLight);
            if (rendered) {
                if (RealGameBench.ENABLED) RealGameBench.addSectionLayerNs(System.nanoTime() - rustrender$tLayerStart);
                ci.cancel();
            }
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("TAIL"))
    private void rustrender$postRenderSectionLayer(CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.addSectionLayerNs(System.nanoTime() - rustrender$tLayerStart);
    }

    @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
    private void rustrender$preSky(CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tSkyStart = System.nanoTime();
        if (RustRenderNeoForgeMod.isEnabled() && !RustRenderNeoForgeMod.config().detailSky) {
            ci.cancel();
        }
    }
    @Inject(method = "renderSky", at = @At("TAIL"))
    private void rustrender$postSky(CallbackInfo ci) { if (RealGameBench.ENABLED) RealGameBench.addSkyNs(System.nanoTime() - rustrender$tSkyStart); }

    @Inject(method = "renderClouds", at = @At("HEAD"))
    private void rustrender$preClouds(CallbackInfo ci) { if (RealGameBench.ENABLED) rustrender$tCloudsStart = System.nanoTime(); }
    @Inject(method = "renderClouds", at = @At("TAIL"))
    private void rustrender$postClouds(CallbackInfo ci) { if (RealGameBench.ENABLED) RealGameBench.addCloudsNs(System.nanoTime() - rustrender$tCloudsStart); }

    @Inject(method = "compileSections", at = @At("HEAD"), cancellable = true)
    private void rustrender$preCompile(Camera camera, CallbackInfo ci) {
        if (RealGameBench.ENABLED) rustrender$tCompileStart = System.nanoTime();
        if (!RustRenderNeoForgeMod.isActive()) return;

        // Zero-allocation fast-scan: avoid allocating RenderRegionCache + 2,000 SectionPos objects/frame
        // when no visible section is dirty!
        ObjectArrayList<SectionRenderDispatcher.RenderSection> list = this.visibleSections;
        boolean anyDirty = false;
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i).isDirty()) {
                anyDirty = true;
                break;
            }
        }
        if (!anyDirty) {
            if (this.sectionRenderDispatcher != null) {
                this.sectionRenderDispatcher.uploadAllPendingUploads();
            }
            if (RealGameBench.ENABLED) RealGameBench.addCompileNs(System.nanoTime() - rustrender$tCompileStart);
            ci.cancel();
        }
    }
    @Inject(method = "compileSections", at = @At("TAIL"))
    private void rustrender$postCompile(Camera camera, CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.addCompileNs(System.nanoTime() - rustrender$tCompileStart);
    }

    @Inject(method = "renderEntity", at = @At("HEAD"))
    private void rustrender$onRenderEntity(CallbackInfo ci) {
        if (RealGameBench.ENABLED) RealGameBench.incEntityDrawn();
    }

    @Inject(method = "renderSnowAndRain", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipSunnyWeather(
            LightTexture lightTexture, float partialTick, double camX, double camY, double camZ, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;
        if (!RustRenderNeoForgeMod.config().detailRainSnow) {
            ci.cancel();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && mc.level.getRainLevel(partialTick) <= 0.001f) {
            ci.cancel();
        }
    }

    @Inject(method = "renderWorldBorder", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipDistantWorldBorder(Camera camera, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;
        RustRenderConfig cfg = RustRenderNeoForgeMod.config();
        if (!cfg.renderWorldBorder) {
            ci.cancel();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null) {
            var wb = mc.level.getWorldBorder();
            Vec3 p = camera.getPosition();
            double viewDist = (mc.options.renderDistance().get() + 2) * 16.0;
            if (p.x - wb.getMinX() > viewDist && wb.getMaxX() - p.x > viewDist
                    && p.z - wb.getMinZ() > viewDist && wb.getMaxZ() - p.z > viewDist) {
                ci.cancel();
            }
        }
    }
}
