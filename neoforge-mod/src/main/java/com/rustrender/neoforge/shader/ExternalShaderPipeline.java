package com.rustrender.neoforge.shader;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import com.rustrender.neoforge.config.RustRenderConfig;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

/**
 * External OptiFine / Iris Shader Pack Execution Pipeline.
 * Loads user-imported .zip / folder shader packs from <gameDir>/shaderpacks/,
 * compiles deferred / composite0..15 / final passes with Core-Profile translation,
 * manages ping-pong colortex0..7 + depthtex0 + noisetex + shadowtex0 FBOs,
 * and applies Iris ColorSpace output transforms. Zero overhead when disabled.
 */
public final class ExternalShaderPipeline {
    private static final ExternalShaderPipeline INSTANCE = new ExternalShaderPipeline();
    private static final int NUM_COLORTEX = 8;

    private static final class PassProgram {
        final String name;
        final int program;
        final int[] drawBuffers;
        final boolean isFinal;

        // Cached uniform locations
        final int uViewWidth, uViewHeight, uAspectRatio;
        final int uFrameTimeCounter, uFrameTime, uFrameCounter;
        final int uWorldTime, uWorldDay, uSunAngle, uShadowAngle;
        final int uSunPosition, uMoonPosition, uUpPosition;
        final int uCameraPosition, uPrevCameraPosition;
        final int uNear, uFar, uRainStrength, uWetness;
        final int uFogColor, uSkyColor, uEyeAltitude, uIsEyeInWater;
        final int uNightVision, uBlindness, uDarknessFactor, uScreenBrightness;
        final int uCenterDepthSmooth, uShadowMapRes, uShadowDistance;
        final int uGbufferMV, uGbufferMVInv, uGbufferProj, uGbufferProjInv;
        final int uGbufferPrevMV, uGbufferPrevProj;
        final int uRrMV, uRrProj, uRrMVP, uRrTexMat0, uRrTexMat1;
        final int uRrFogColor, uRrFogStart, uRrFogEnd, uRrFogScale, uRrFogDensity;

        PassProgram(String name, int program, int[] drawBuffers, boolean isFinal) {
            this.name = name;
            this.program = program;
            this.drawBuffers = drawBuffers;
            this.isFinal = isFinal;

            uViewWidth = GL20.glGetUniformLocation(program, "viewWidth");
            uViewHeight = GL20.glGetUniformLocation(program, "viewHeight");
            uAspectRatio = GL20.glGetUniformLocation(program, "aspectRatio");
            uFrameTimeCounter = GL20.glGetUniformLocation(program, "frameTimeCounter");
            uFrameTime = GL20.glGetUniformLocation(program, "frameTime");
            uFrameCounter = GL20.glGetUniformLocation(program, "frameCounter");
            uWorldTime = GL20.glGetUniformLocation(program, "worldTime");
            uWorldDay = GL20.glGetUniformLocation(program, "worldDay");
            uSunAngle = GL20.glGetUniformLocation(program, "sunAngle");
            uShadowAngle = GL20.glGetUniformLocation(program, "shadowAngle");
            uSunPosition = GL20.glGetUniformLocation(program, "sunPosition");
            uMoonPosition = GL20.glGetUniformLocation(program, "moonPosition");
            uUpPosition = GL20.glGetUniformLocation(program, "upPosition");
            uCameraPosition = GL20.glGetUniformLocation(program, "cameraPosition");
            uPrevCameraPosition = GL20.glGetUniformLocation(program, "previousCameraPosition");
            uNear = GL20.glGetUniformLocation(program, "near");
            uFar = GL20.glGetUniformLocation(program, "far");
            uRainStrength = GL20.glGetUniformLocation(program, "rainStrength");
            uWetness = GL20.glGetUniformLocation(program, "wetness");
            uFogColor = GL20.glGetUniformLocation(program, "fogColor");
            uSkyColor = GL20.glGetUniformLocation(program, "skyColor");
            uEyeAltitude = GL20.glGetUniformLocation(program, "eyeAltitude");
            uIsEyeInWater = GL20.glGetUniformLocation(program, "isEyeInWater");
            uNightVision = GL20.glGetUniformLocation(program, "nightVision");
            uBlindness = GL20.glGetUniformLocation(program, "blindness");
            uDarknessFactor = GL20.glGetUniformLocation(program, "darknessFactor");
            uScreenBrightness = GL20.glGetUniformLocation(program, "screenBrightness");
            uCenterDepthSmooth = GL20.glGetUniformLocation(program, "centerDepthSmooth");
            uShadowMapRes = GL20.glGetUniformLocation(program, "shadowMapResolution");
            uShadowDistance = GL20.glGetUniformLocation(program, "shadowDistance");

            uGbufferMV = GL20.glGetUniformLocation(program, "gbufferModelView");
            uGbufferMVInv = GL20.glGetUniformLocation(program, "gbufferModelViewInverse");
            uGbufferProj = GL20.glGetUniformLocation(program, "gbufferProjection");
            uGbufferProjInv = GL20.glGetUniformLocation(program, "gbufferProjectionInverse");
            uGbufferPrevMV = GL20.glGetUniformLocation(program, "gbufferPreviousModelView");
            uGbufferPrevProj = GL20.glGetUniformLocation(program, "gbufferPreviousProjection");

            uRrMV = GL20.glGetUniformLocation(program, "rr_ModelViewMatrix");
            uRrProj = GL20.glGetUniformLocation(program, "rr_ProjectionMatrix");
            uRrMVP = GL20.glGetUniformLocation(program, "rr_ModelViewProjectionMatrix");
            uRrTexMat0 = GL20.glGetUniformLocation(program, "rr_TextureMatrix[0]");
            uRrTexMat1 = GL20.glGetUniformLocation(program, "rr_TextureMatrix[1]");
            uRrFogColor = GL20.glGetUniformLocation(program, "rr_Fog.color");
            uRrFogStart = GL20.glGetUniformLocation(program, "rr_Fog.start");
            uRrFogEnd = GL20.glGetUniformLocation(program, "rr_Fog.end");
            uRrFogScale = GL20.glGetUniformLocation(program, "rr_Fog.scale");
            uRrFogDensity = GL20.glGetUniformLocation(program, "rr_Fog.density");

            // Bind standard OptiFine/Iris sampler texture units permanently on this program
            GlStateManager._glUseProgram(program);
            bindSampler(program, "colortex0", 0);
            bindSampler(program, "gcolor", 0);
            bindSampler(program, "colortex1", 1);
            bindSampler(program, "gdepth", 1);
            bindSampler(program, "colortex2", 2);
            bindSampler(program, "gnormal", 2);
            bindSampler(program, "colortex3", 3);
            bindSampler(program, "composite", 3);
            bindSampler(program, "colortex4", 4);
            bindSampler(program, "gaux1", 4);
            bindSampler(program, "colortex5", 5);
            bindSampler(program, "gaux2", 5);
            bindSampler(program, "colortex6", 6);
            bindSampler(program, "gaux3", 6);
            bindSampler(program, "colortex7", 7);
            bindSampler(program, "gaux4", 7);
            bindSampler(program, "depthtex0", 8);
            bindSampler(program, "depthtex1", 8);
            bindSampler(program, "depthtex2", 8);
            bindSampler(program, "noisetex", 9);
            bindSampler(program, "shadowtex0", 10);
            bindSampler(program, "shadowtex1", 10);
            bindSampler(program, "shadow", 10);
            bindSampler(program, "watershadow", 10);
            bindSampler(program, "shadowcolor0", 11);
            bindSampler(program, "shadowcolor", 11);
            GlStateManager._glUseProgram(0);
        }

        private static void bindSampler(int prog, String name, int unit) {
            int loc = GL20.glGetUniformLocation(prog, name);
            if (loc >= 0) GL20.glUniform1i(loc, unit);
        }
    }

    private volatile boolean active = false;
    private volatile boolean reloadRequested = false;
    private volatile String activePackName = "";
    private volatile String lastStatusMessage = "未启用光影包";
    private volatile String lastError = "";
    private volatile ShaderPackManager.LoadedPack loadedPack = null;

    private final List<PassProgram> passes = new ArrayList<>();
    private int colorSpaceProg = 0;
    private int uCsColorSpace = -1;

    // GPU Resources
    private int quadVao = 0;
    private int quadVbo = 0;
    private int fboWidth = 0;
    private int fboHeight = 0;
    private final int[] fboPingPong = new int[2];
    private final int[] colorTexA = new int[NUM_COLORTEX];
    private final int[] colorTexB = new int[NUM_COLORTEX];
    private int depthTex0 = 0;
    private int noiseTex = 0;
    private int shadowTex = 0;

    // Frame state tracking for OptiFine/Iris uniforms
    private long startNanos = System.nanoTime();
    private long lastFrameNanos = System.nanoTime();
    private int frameCounter = 0;
    private double prevCamX = 0.0, prevCamY = 0.0, prevCamZ = 0.0;
    private final Matrix4f prevModelView = new Matrix4f();
    private final Matrix4f prevProjection = new Matrix4f();
    private final Matrix4f invModelView = new Matrix4f();
    private final Matrix4f invProjection = new Matrix4f();
    private final Matrix4f orthoMvp = new Matrix4f().ortho(0f, 1f, 0f, 1f, -1f, 1f);
    private final Matrix4f identityMat = new Matrix4f();
    private final float[] matScratch = new float[16];
    private float wetness = 0.0f;

    private ExternalShaderPipeline() {}

    public static ExternalShaderPipeline getInstance() {
        return INSTANCE;
    }

    public boolean isActive() {
        return active;
    }

    public String getActivePackName() {
        return activePackName;
    }

    public int getActivePassCount() {
        return passes.size();
    }

    public String getLastStatusMessage() {
        return lastStatusMessage;
    }

    public String getLastError() {
        return lastError;
    }

    public ShaderPackManager.LoadedPack getLoadedPack() {
        return loadedPack;
    }

    public void requestReload() {
        this.reloadRequested = true;
    }

    /**
     * Synchronizes pipeline state with config on the OpenGL render thread.
     */
    public void ensureSynced(RustRenderConfig cfg) {
        if (cfg == null || !cfg.hasActiveExternalShaderPack()) {
            if (active || !activePackName.isEmpty()) {
                unloadOnRenderThread();
            }
            return;
        }
        if (reloadRequested || !cfg.selectedShaderPack.equals(activePackName)) {
            reloadRequested = false;
            loadOnRenderThread(cfg);
        }
    }

    private void loadOnRenderThread(RustRenderConfig cfg) {
        unloadPassesOnly();
        active = false;
        lastError = "";
        activePackName = cfg.selectedShaderPack;

        try {
            ShaderPackManager.LoadedPack pack = ShaderPackManager.loadPack(cfg.selectedShaderPack);
            if (pack == null) {
                lastStatusMessage = "未找到光影包";
                return;
            }
            this.loadedPack = pack;

            ensureQuadAndAuxResources();

            // Discover and compile OptiFine / Iris passes in strict execution order
            List<String> candidateNames = new ArrayList<>();
            candidateNames.add("deferred");
            for (int i = 1; i <= 15; i++) candidateNames.add("deferred" + i);
            candidateNames.add("composite");
            for (int i = 1; i <= 15; i++) candidateNames.add("composite" + i);
            candidateNames.add("final");

            int compiled = 0;
            int failed = 0;
            StringBuilder errSummary = new StringBuilder();
            Map<String, String> overrides = cfg.shaderPackOptions;

            for (String passName : candidateNames) {
                String vsh = passName + ".vsh";
                String fsh = passName + ".fsh";
                if (!pack.files().containsKey(fsh)) continue;

                // If pack omitted a trivial vertex shader, synthesize standard OptiFine passthrough .vsh
                String vshSrc;
                if (pack.files().containsKey(vsh)) {
                    var pv = ShaderPackPreprocessor.preprocess(pack, vsh, false, overrides, cfg.maxShadowDistance, cfg.shadowResolution);
                    vshSrc = pv.source();
                } else {
                    vshSrc = defaultFullscreenVsh();
                }

                var pf = ShaderPackPreprocessor.preprocess(pack, fsh, true, overrides, cfg.maxShadowDistance, cfg.shadowResolution);
                int prog = compileAndLink(passName, vshSrc, pf.source(), errSummary);
                if (prog != 0) {
                    passes.add(new PassProgram(passName, prog, pf.drawBuffers(), "final".equals(passName)));
                    compiled++;
                } else {
                    failed++;
                }
            }

            if (compiled == 0) {
                active = false;
                if (failed > 0) {
                    lastError = errSummary.toString().trim();
                    lastStatusMessage = "光影包编译失败 (" + failed + " 个通道报错)，已安全回退原版渲染";
                    RustRenderNeoForgeMod.LOGGER.warn("[RustRender Shaders] Pack '{}' failed to compile: {}",
                            cfg.selectedShaderPack, lastError);
                } else {
                    lastError = "未在光影包中找到 deferred/composite/final 着色器通道";
                    lastStatusMessage = "光影包不含兼容的后处理通道";
                    RustRenderNeoForgeMod.LOGGER.warn("[RustRender Shaders] Pack '{}' has no composite/final passes.",
                            cfg.selectedShaderPack);
                }
                return;
            }

            active = true;
            lastError = failed > 0 ? errSummary.toString().trim() : "";
            lastStatusMessage = String.format("已加载: %s (%d 通道生效%s)",
                    cfg.selectedShaderPack, compiled, failed > 0 ? ", " + failed + " 跳过" : "");
            RustRenderNeoForgeMod.LOGGER.info("[RustRender Shaders] {}", lastStatusMessage);
        } catch (Throwable t) {
            active = false;
            lastError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            lastStatusMessage = "加载失败: " + lastError;
            RustRenderNeoForgeMod.LOGGER.warn("[RustRender Shaders] Failed to load '{}': {}",
                    cfg.selectedShaderPack, lastError);
        }
    }

    /**
     * Executes all loaded external shader pack post/composite/final passes onto Minecraft's main RenderTarget
     * at the end of world rendering (right before GUI/HUD so UI remains crystal clear).
     */
    public void executePostPasses(
            Camera camera,
            float partialTick,
            Matrix4f modelView,
            Matrix4f projection) {
        RustRenderConfig cfg = RustRenderNeoForgeMod.config();
        ensureSynced(cfg);
        if (!active || passes.isEmpty()) return;

        Minecraft mc = Minecraft.getInstance();
        RenderTarget mainRt = mc.getMainRenderTarget();
        if (mainRt == null || mainRt.width <= 0 || mainRt.height <= 0) return;

        int w = mainRt.width;
        int h = mainRt.height;
        ensureFboSize(w, h);

        // Save current GL state cleanly
        int prevFbo = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        int prevVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int prevProg = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        boolean depthWasEnabled = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean blendWasEnabled = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean cullWasEnabled = GL11.glIsEnabled(GL11.GL_CULL_FACE);

        // Compute frame timing & world uniforms
        long nowNs = System.nanoTime();
        float frameTimeSec = Math.max(0.0001f, (nowNs - lastFrameNanos) * 1e-9f);
        lastFrameNanos = nowNs;
        float frameTimeCounter = (float) ((nowNs - startNanos) * 1e-9 % 3600.0);
        frameCounter++;

        ClientLevel level = mc.level;
        int worldTime = level != null ? (int) (level.getDayTime() % 24000L) : 6000;
        int worldDay = level != null ? (int) (level.getDayTime() / 24000L) : 0;
        float sunAngle = level != null ? level.getTimeOfDay(partialTick) : 0.25f;
        float shadowAngle = sunAngle < 0.5f ? sunAngle : sunAngle - 0.5f;
        float rain = level != null ? level.getRainLevel(partialTick) : 0.0f;
        wetness += (rain - wetness) * Math.min(1.0f, frameTimeSec * 0.2f);

        Vec3 camPos = camera != null ? camera.getPosition() : Vec3.ZERO;
        float near = 0.05f;
        float far = mc.options.renderDistance().get() * 16.0f * 4.0f;
        float[] fogCol = RenderSystem.getShaderFogColor();
        int inWater = (camera != null && camera.getFluidInCamera() == FogType.WATER) ? 1
                : (camera != null && camera.getFluidInCamera() == FogType.LAVA ? 2 : 0);

        modelView.invert(invModelView);
        projection.invert(invProjection);

        // Step 1: Blit Minecraft's main color & depth buffer into ping-pong buffer 0 (colortex0 + depthtex0)
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainRt.frameBufferId);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboPingPong[0]);
        GL30.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL20.glDrawBuffers(GL30.GL_COLOR_ATTACHMENT0);
        GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);

        // Prepare fullscreen pass state
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glViewport(0, 0, w, h);
        GlStateManager._glBindVertexArray(quadVao);

        int readIdx = 0;
        for (int i = 0; i < passes.size(); i++) {
            PassProgram pass = passes.get(i);
            int writeIdx = 1 - readIdx;

            boolean directToMain = pass.isFinal && cfg.colorSpace == 0;
            if (directToMain) {
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, mainRt.frameBufferId);
            } else {
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboPingPong[writeIdx]);
                if (pass.drawBuffers.length == 1) {
                    GL20.glDrawBuffers(GL30.GL_COLOR_ATTACHMENT0 + pass.drawBuffers[0]);
                } else {
                    IntBuffer bufs = ByteBuffer.allocateDirect(pass.drawBuffers.length * 4)
                            .order(ByteOrder.nativeOrder()).asIntBuffer();
                    for (int b : pass.drawBuffers) bufs.put(GL30.GL_COLOR_ATTACHMENT0 + b);
                    bufs.flip();
                    GL20.glDrawBuffers(bufs);
                }
            }

            // Bind current read textures (colortex0..7, depthtex0, noisetex, shadowtex0)
            int[] readTex = (readIdx == 0) ? colorTexA : colorTexB;
            for (int t = 0; t < NUM_COLORTEX; t++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + t);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, readTex[t]);
            }
            GL13.glActiveTexture(GL13.GL_TEXTURE8);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTex0);
            GL13.glActiveTexture(GL13.GL_TEXTURE9);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, noiseTex);
            GL13.glActiveTexture(GL13.GL_TEXTURE10);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, shadowTex);
            GL13.glActiveTexture(GL13.GL_TEXTURE11);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, readTex[0]);

            GlStateManager._glUseProgram(pass.program);
            uploadPassUniforms(pass, w, h, frameTimeCounter, frameTimeSec, worldTime, worldDay,
                    sunAngle, shadowAngle, camPos, near, far, rain, fogCol, inWater,
                    modelView, projection, cfg);

            GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);

            if (!directToMain) {
                readIdx = writeIdx;
            }
        }

        // If the final pass didn't write directly to mainRt (e.g. pack only has composite or ColorSpace != sRGB),
        // run ColorSpace output transform or blit final colortex0 back into mainRt
        PassProgram lastPass = passes.get(passes.size() - 1);
        boolean wroteDirectly = lastPass.isFinal && cfg.colorSpace == 0;
        if (!wroteDirectly) {
            int finalSrcTex = (readIdx == 0) ? colorTexA[0] : colorTexB[0];
            if (cfg.colorSpace != 0 && colorSpaceProg != 0) {
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, mainRt.frameBufferId);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, finalSrcTex);
                GlStateManager._glUseProgram(colorSpaceProg);
                GL20.glUniform1i(uCsColorSpace, cfg.colorSpace);
                GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
            } else {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fboPingPong[readIdx]);
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, mainRt.frameBufferId);
                GL30.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
            }
        }

        // Save previous frame camera/matrices for temporal effects (TAA / motion blur / reflections)
        prevCamX = camPos.x;
        prevCamY = camPos.y;
        prevCamZ = camPos.z;
        prevModelView.set(modelView);
        prevProjection.set(projection);

        // Restore GL state completely
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, prevFbo);
        GlStateManager._glBindVertexArray(prevVao);
        GlStateManager._glUseProgram(prevProg);
        GL13.glActiveTexture(prevActiveTex);
        GL11.glDepthMask(true);
        if (depthWasEnabled) GL11.glEnable(GL11.GL_DEPTH_TEST); else GL11.glDisable(GL11.GL_DEPTH_TEST);
        if (blendWasEnabled) GL11.glEnable(GL11.GL_BLEND); else GL11.glDisable(GL11.GL_BLEND);
        if (cullWasEnabled) GL11.glEnable(GL11.GL_CULL_FACE); else GL11.glDisable(GL11.GL_CULL_FACE);
    }

    private void uploadPassUniforms(
            PassProgram p, int w, int h, float timeCounter, float frameTimeSec,
            int worldTime, int worldDay, float sunAngle, float shadowAngle,
            Vec3 camPos, float near, float far, float rain, float[] fogCol, int inWater,
            Matrix4f mv, Matrix4f proj, RustRenderConfig cfg) {
        if (p.uViewWidth >= 0) GL20.glUniform1f(p.uViewWidth, w);
        if (p.uViewHeight >= 0) GL20.glUniform1f(p.uViewHeight, h);
        if (p.uAspectRatio >= 0) GL20.glUniform1f(p.uAspectRatio, (float) w / Math.max(1.0f, h));
        if (p.uFrameTimeCounter >= 0) GL20.glUniform1f(p.uFrameTimeCounter, timeCounter);
        if (p.uFrameTime >= 0) GL20.glUniform1f(p.uFrameTime, frameTimeSec);
        if (p.uFrameCounter >= 0) GL20.glUniform1i(p.uFrameCounter, frameCounter);
        if (p.uWorldTime >= 0) GL20.glUniform1i(p.uWorldTime, worldTime);
        if (p.uWorldDay >= 0) GL20.glUniform1i(p.uWorldDay, worldDay);
        if (p.uSunAngle >= 0) GL20.glUniform1f(p.uSunAngle, sunAngle);
        if (p.uShadowAngle >= 0) GL20.glUniform1f(p.uShadowAngle, shadowAngle);

        double rad = sunAngle * Math.PI * 2.0;
        float sx = (float) Math.cos(rad) * 100.0f;
        float sy = (float) Math.sin(rad) * 100.0f;
        if (p.uSunPosition >= 0) GL20.glUniform3f(p.uSunPosition, sx, sy, 20.0f);
        if (p.uMoonPosition >= 0) GL20.glUniform3f(p.uMoonPosition, -sx, -sy, -20.0f);
        if (p.uUpPosition >= 0) GL20.glUniform3f(p.uUpPosition, 0.0f, 100.0f, 0.0f);

        if (p.uCameraPosition >= 0) GL20.glUniform3f(p.uCameraPosition, (float) camPos.x, (float) camPos.y, (float) camPos.z);
        if (p.uPrevCameraPosition >= 0) GL20.glUniform3f(p.uPrevCameraPosition, (float) prevCamX, (float) prevCamY, (float) prevCamZ);
        if (p.uNear >= 0) GL20.glUniform1f(p.uNear, near);
        if (p.uFar >= 0) GL20.glUniform1f(p.uFar, far);
        if (p.uRainStrength >= 0) GL20.glUniform1f(p.uRainStrength, rain);
        if (p.uWetness >= 0) GL20.glUniform1f(p.uWetness, wetness);
        if (p.uFogColor >= 0) GL20.glUniform3f(p.uFogColor, fogCol[0], fogCol[1], fogCol[2]);
        if (p.uSkyColor >= 0) GL20.glUniform3f(p.uSkyColor, fogCol[0], fogCol[1], fogCol[2]);
        if (p.uEyeAltitude >= 0) GL20.glUniform1f(p.uEyeAltitude, (float) camPos.y);
        if (p.uIsEyeInWater >= 0) GL20.glUniform1i(p.uIsEyeInWater, inWater);
        if (p.uNightVision >= 0) GL20.glUniform1f(p.uNightVision, 0.0f);
        if (p.uBlindness >= 0) GL20.glUniform1f(p.uBlindness, 0.0f);
        if (p.uDarknessFactor >= 0) GL20.glUniform1f(p.uDarknessFactor, 0.0f);
        if (p.uScreenBrightness >= 0) GL20.glUniform1f(p.uScreenBrightness, Minecraft.getInstance().options.gamma().get().floatValue());
        if (p.uCenterDepthSmooth >= 0) GL20.glUniform1f(p.uCenterDepthSmooth, 0.5f);
        if (p.uShadowMapRes >= 0) GL20.glUniform1i(p.uShadowMapRes, cfg.shadowResolution);
        if (p.uShadowDistance >= 0) GL20.glUniform1f(p.uShadowDistance, cfg.maxShadowDistance * 16.0f);

        uploadMat(p.uGbufferMV, mv);
        uploadMat(p.uGbufferMVInv, invModelView);
        uploadMat(p.uGbufferProj, proj);
        uploadMat(p.uGbufferProjInv, invProjection);
        uploadMat(p.uGbufferPrevMV, prevModelView);
        uploadMat(p.uGbufferPrevProj, prevProjection);

        uploadMat(p.uRrMV, identityMat);
        uploadMat(p.uRrProj, orthoMvp);
        uploadMat(p.uRrMVP, orthoMvp);
        uploadMat(p.uRrTexMat0, identityMat);
        uploadMat(p.uRrTexMat1, identityMat);

        if (p.uRrFogColor >= 0) GL20.glUniform4f(p.uRrFogColor, fogCol[0], fogCol[1], fogCol[2], fogCol[3]);
        float fs = RenderSystem.getShaderFogStart();
        float fe = RenderSystem.getShaderFogEnd();
        if (p.uRrFogStart >= 0) GL20.glUniform1f(p.uRrFogStart, fs);
        if (p.uRrFogEnd >= 0) GL20.glUniform1f(p.uRrFogEnd, fe);
        if (p.uRrFogScale >= 0) GL20.glUniform1f(p.uRrFogScale, 1.0f / Math.max(0.001f, fe - fs));
        if (p.uRrFogDensity >= 0) GL20.glUniform1f(p.uRrFogDensity, 1.0f);
    }

    private void uploadMat(int loc, Matrix4f mat) {
        if (loc >= 0) {
            mat.get(matScratch);
            GL20.glUniformMatrix4fv(loc, false, matScratch);
        }
    }

    private void ensureQuadAndAuxResources() {
        if (quadVao == 0) {
            // Fullscreen quad in [0,1] matching OptiFine/Iris ortho(0,1,0,1,-1,1) ftransform() convention
            float[] verts = {
                    // pos(x,y,z,w)     uv0(s,t,r,q)
                    0f, 0f, 0f, 1f,     0f, 0f, 0f, 1f,
                    1f, 0f, 0f, 1f,     1f, 0f, 0f, 1f,
                    0f, 1f, 0f, 1f,     0f, 1f, 0f, 1f,
                    1f, 1f, 0f, 1f,     1f, 1f, 0f, 1f
            };
            quadVao = GL30.glGenVertexArrays();
            quadVbo = GL15.glGenBuffers();
            GlStateManager._glBindVertexArray(quadVao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo);
            FloatBuffer fb = ByteBuffer.allocateDirect(verts.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            fb.put(verts).flip();
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, fb, GL15.GL_STATIC_DRAW);
            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(0, 4, GL11.GL_FLOAT, false, 32, 0L);
            GL20.glEnableVertexAttribArray(1);
            GL20.glVertexAttribPointer(1, 4, GL11.GL_FLOAT, false, 32, 16L);
            GlStateManager._glBindVertexArray(0);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        }

        if (noiseTex == 0) {
            noiseTex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, noiseTex);
            int n = 256;
            ByteBuffer data = ByteBuffer.allocateDirect(n * n * 4);
            Random rng = new Random(0x52555354L);
            for (int i = 0; i < n * n * 4; i++) data.put((byte) rng.nextInt(256));
            data.flip();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, n, n, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, data);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        }

        if (shadowTex == 0) {
            shadowTex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, shadowTex);
            FloatBuffer one = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            one.put(1.0f).flip();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL14.GL_DEPTH_COMPONENT24, 1, 1, 0,
                    GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, one);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        }

        if (colorSpaceProg == 0) {
            StringBuilder err = new StringBuilder();
            colorSpaceProg = compileAndLink("colorspace", defaultFullscreenVsh(), colorSpaceFsh(), err);
            if (colorSpaceProg != 0) {
                GlStateManager._glUseProgram(colorSpaceProg);
                int locTex = GL20.glGetUniformLocation(colorSpaceProg, "uTex");
                if (locTex >= 0) GL20.glUniform1i(locTex, 0);
                uCsColorSpace = GL20.glGetUniformLocation(colorSpaceProg, "uColorSpace");
                GlStateManager._glUseProgram(0);
            }
        }
    }

    private void ensureFboSize(int w, int h) {
        if (fboWidth == w && fboHeight == h && fboPingPong[0] != 0) return;
        destroyFbos();
        fboWidth = w;
        fboHeight = h;

        depthTex0 = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTex0);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_DEPTH24_STENCIL8, w, h, 0,
                GL30.GL_DEPTH_STENCIL, GL30.GL_UNSIGNED_INT_24_8, (ByteBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);

        for (int p = 0; p < 2; p++) {
            fboPingPong[p] = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboPingPong[p]);
            int[] arr = (p == 0) ? colorTexA : colorTexB;
            for (int c = 0; c < NUM_COLORTEX; c++) {
                arr[c] = GL11.glGenTextures();
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, arr[c]);
                int internalFmt = (c < 4) ? GL30.GL_RGBA16F : GL11.GL_RGBA8;
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFmt, w, h, 0,
                        GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + c,
                        GL11.GL_TEXTURE_2D, arr[c], 0);
            }
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT,
                    GL11.GL_TEXTURE_2D, depthTex0, 0);
        }
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private static int compileAndLink(String passName, String vshSrc, String fshSrc, StringBuilder errOut) {
        int vs = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
        GL20.glShaderSource(vs, vshSrc);
        GL20.glCompileShader(vs);
        if (GL20.glGetShaderi(vs, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(vs);
            errOut.append(passName).append(".vsh: ").append(firstLine(log)).append("; ");
            GL20.glDeleteShader(vs);
            return 0;
        }
        int fs = GL20.glCreateShader(GL20.GL_FRAGMENT_SHADER);
        GL20.glShaderSource(fs, fshSrc);
        GL20.glCompileShader(fs);
        if (GL20.glGetShaderi(fs, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(fs);
            errOut.append(passName).append(".fsh: ").append(firstLine(log)).append("; ");
            GL20.glDeleteShader(vs);
            GL20.glDeleteShader(fs);
            return 0;
        }
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(prog);
            errOut.append(passName).append(" link: ").append(firstLine(log)).append("; ");
            GL20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    private static String firstLine(String s) {
        if (s == null) return "unknown error";
        int nl = s.indexOf('\n');
        return (nl >= 0 ? s.substring(0, nl) : s).trim();
    }

    private static String defaultFullscreenVsh() {
        return "#version 330 core\n"
                + "layout(location = 0) in vec4 rr_Vertex;\n"
                + "layout(location = 1) in vec4 rr_MultiTexCoord0;\n"
                + "out vec2 texcoord;\n"
                + "out vec4 rr_TexCoord[8];\n"
                + "void main() {\n"
                + "    gl_Position = vec4(rr_Vertex.xy * 2.0 - 1.0, 0.0, 1.0);\n"
                + "    texcoord = rr_MultiTexCoord0.xy;\n"
                + "    rr_TexCoord[0] = rr_MultiTexCoord0;\n"
                + "}\n";
    }

    private static String colorSpaceFsh() {
        return "#version 330 core\n"
                + "in vec2 texcoord;\n"
                + "uniform sampler2D uTex;\n"
                + "uniform int uColorSpace;\n"
                + "out vec4 fragColor;\n"
                + "void main() {\n"
                + "    vec4 c = texture(uTex, texcoord);\n"
                + "    vec3 lin = pow(max(c.rgb, vec3(0.0)), vec3(2.2));\n"
                + "    if (uColorSpace == 1 || uColorSpace == 2) {\n"
                + "        // sRGB -> DCI-P3 / Display-P3 gamut matrix\n"
                + "        lin = mat3(0.8225, 0.0332, 0.0171, 0.1774, 0.9669, 0.0724, 0.0000, 0.0000, 0.9108) * lin;\n"
                + "    } else if (uColorSpace == 3) {\n"
                + "        // sRGB -> Rec.2020 gamut matrix\n"
                + "        lin = mat3(0.6274, 0.0691, 0.0164, 0.3293, 0.9195, 0.0880, 0.0433, 0.0114, 0.8956) * lin;\n"
                + "    } else if (uColorSpace == 4) {\n"
                + "        // sRGB -> Adobe RGB gamut matrix\n"
                + "        lin = mat3(0.7151, 0.0000, 0.0000, 0.2849, 1.0000, 0.0412, 0.0000, 0.0000, 0.9588) * lin;\n"
                + "    }\n"
                + "    fragColor = vec4(pow(max(lin, vec3(0.0)), vec3(1.0 / 2.2)), c.a);\n"
                + "}\n";
    }

    private void unloadPassesOnly() {
        for (PassProgram p : passes) {
            if (p.program != 0) GL20.glDeleteProgram(p.program);
        }
        passes.clear();
    }

    private void destroyFbos() {
        for (int p = 0; p < 2; p++) {
            if (fboPingPong[p] != 0) { GL30.glDeleteFramebuffers(fboPingPong[p]); fboPingPong[p] = 0; }
            int[] arr = (p == 0) ? colorTexA : colorTexB;
            for (int c = 0; c < NUM_COLORTEX; c++) {
                if (arr[c] != 0) { GL11.glDeleteTextures(arr[c]); arr[c] = 0; }
            }
        }
        if (depthTex0 != 0) { GL11.glDeleteTextures(depthTex0); depthTex0 = 0; }
        fboWidth = 0;
        fboHeight = 0;
    }

    public void unloadOnRenderThread() {
        active = false;
        activePackName = "";
        loadedPack = null;
        lastError = "";
        lastStatusMessage = "未启用光影包";
        unloadPassesOnly();
    }

    public void shutdown() {
        try {
            unloadOnRenderThread();
            destroyFbos();
            if (quadVao != 0) { GL30.glDeleteVertexArrays(quadVao); quadVao = 0; }
            if (quadVbo != 0) { GL15.glDeleteBuffers(quadVbo); quadVbo = 0; }
            if (noiseTex != 0) { GL11.glDeleteTextures(noiseTex); noiseTex = 0; }
            if (shadowTex != 0) { GL11.glDeleteTextures(shadowTex); shadowTex = 0; }
            if (colorSpaceProg != 0) { GL20.glDeleteProgram(colorSpaceProg); colorSpaceProg = 0; }
        } catch (Throwable ignored) {}
    }
}
