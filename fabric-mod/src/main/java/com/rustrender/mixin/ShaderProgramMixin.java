package com.rustrender.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.rustrender.RustRenderMod;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.gl.GlProgramManager;
import net.minecraft.client.gl.GlUniform;
import net.minecraft.client.gl.ShaderProgram;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.util.Window;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ShaderProgram.class)
public abstract class ShaderProgramMixin {
    @Shadow private static ShaderProgram activeProgram;
    @Shadow private static int activeProgramGlRef;
    @Shadow @Final private Map<String, Object> samplers;
    @Shadow @Final private List<String> samplerNames;
    @Shadow @Final private List<Integer> loadedSamplerIds;
    @Shadow @Final private List<GlUniform> uniforms;
    @Shadow @Final private int glRef;
    @Shadow private boolean dirty;

    @Shadow @Final @Nullable public GlUniform modelViewMat;
    @Shadow @Final @Nullable public GlUniform projectionMat;
    @Shadow @Final @Nullable public GlUniform textureMat;
    @Shadow @Final @Nullable public GlUniform screenSize;
    @Shadow @Final @Nullable public GlUniform colorModulator;
    @Shadow @Final @Nullable public GlUniform glintAlpha;
    @Shadow @Final @Nullable public GlUniform fogStart;
    @Shadow @Final @Nullable public GlUniform fogEnd;
    @Shadow @Final @Nullable public GlUniform fogColor;
    @Shadow @Final @Nullable public GlUniform fogShape;
    @Shadow @Final @Nullable public GlUniform lineWidth;
    @Shadow @Final @Nullable public GlUniform gameTime;

    @Unique private boolean rustrender$samplersInitialized = false;
    @Unique private int[] rustrender$cachedSamplerLocs;
    @Unique private String[] rustrender$cachedSamplerNames;
    @Unique private int[] rustrender$cachedSamplerSlotIdx;
    @Unique private GlUniform[] rustrender$cachedUniforms;

    @Unique
    private void rustrender$ensureCaches() {
        int samplerCount = this.loadedSamplerIds.size();
        if (rustrender$cachedSamplerLocs == null || rustrender$cachedSamplerLocs.length != samplerCount) {
            rustrender$cachedSamplerLocs = new int[samplerCount];
            rustrender$cachedSamplerNames = new String[samplerCount];
            rustrender$cachedSamplerSlotIdx = new int[samplerCount];
            for (int i = 0; i < samplerCount; i++) {
                rustrender$cachedSamplerLocs[i] = this.loadedSamplerIds.get(i);
                String name = this.samplerNames.get(i);
                rustrender$cachedSamplerNames[i] = name;
                int slot = -1;
                if (name.startsWith("Sampler") && name.length() <= 9) {
                    try {
                        int parsed = Integer.parseInt(name.substring(7));
                        if (parsed >= 0 && parsed < 12) slot = parsed;
                    } catch (NumberFormatException ignored) {}
                }
                rustrender$cachedSamplerSlotIdx[i] = slot;
            }
            rustrender$samplersInitialized = false;
        }
    }

    @Inject(method = "initializeUniforms", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastInitializeUniforms(
            VertexFormat.DrawMode drawMode, Matrix4f viewMatrix, Matrix4f projectionMatrix, Window window, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;

        rustrender$ensureCaches();
        String[] names = rustrender$cachedSamplerNames;
        int[] slots = rustrender$cachedSamplerSlotIdx;
        for (int i = 0, n = names.length; i < n; i++) {
            int slot = slots[i];
            if (slot >= 0) {
                this.samplers.put(names[i], RenderSystem.getShaderTexture(slot));
            }
        }

        if (this.modelViewMat != null) this.modelViewMat.set(viewMatrix);
        if (this.projectionMat != null) this.projectionMat.set(projectionMatrix);
        if (this.colorModulator != null) this.colorModulator.set(RenderSystem.getShaderColor());
        if (this.glintAlpha != null) this.glintAlpha.set(RenderSystem.getShaderGlintAlpha());
        if (this.fogStart != null) this.fogStart.set(RenderSystem.getShaderFogStart());
        if (this.fogEnd != null) this.fogEnd.set(RenderSystem.getShaderFogEnd());
        if (this.fogColor != null) this.fogColor.set(RenderSystem.getShaderFogColor());
        if (this.fogShape != null) this.fogShape.set(RenderSystem.getShaderFogShape().getId());
        if (this.textureMat != null) this.textureMat.set(RenderSystem.getTextureMatrix());
        if (this.gameTime != null) this.gameTime.set(RenderSystem.getShaderGameTime());
        if (this.screenSize != null) this.screenSize.set((float) window.getFramebufferWidth(), (float) window.getFramebufferHeight());
        if (this.lineWidth != null && (drawMode == VertexFormat.DrawMode.LINES || drawMode == VertexFormat.DrawMode.LINE_STRIP)) {
            this.lineWidth.set(RenderSystem.getShaderLineWidth());
        }
        RenderSystem.setupShaderLights((ShaderProgram) (Object) this);
        ci.cancel();
    }

    @Inject(method = "bind", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastBind(CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;

        this.dirty = false;
        activeProgram = (ShaderProgram) (Object) this;
        GlProgramManager.useProgram(this.glRef);
        activeProgramGlRef = this.glRef;

        rustrender$ensureCaches();
        int samplerCount = rustrender$cachedSamplerLocs.length;
        if (samplerCount > 0) {
            int prevActive = GlStateManager._getActiveTexture();
            boolean changedActive = false;
            boolean uploadUnits = !rustrender$samplersInitialized;
            for (int i = 0; i < samplerCount; i++) {
                String name = rustrender$cachedSamplerNames[i];
                Object obj = this.samplers.get(name);
                if (obj != null) {
                    if (uploadUnits) {
                        int loc = rustrender$cachedSamplerLocs[i];
                        if (loc >= 0) {
                            GlUniform.uniform1(loc, i);
                        }
                    }
                    int texId = -1;
                    if (obj instanceof Integer iv) {
                        texId = iv;
                    } else if (obj instanceof AbstractTexture at) {
                        texId = at.getGlId();
                    } else if (obj instanceof Framebuffer fb) {
                        texId = fb.getColorAttachment();
                    }
                    if (texId != -1) {
                        int unit = 33984 + i;
                        if (unit != prevActive || changedActive) {
                            GlStateManager._activeTexture(unit);
                            changedActive = true;
                        }
                        GlStateManager._bindTexture(texId);
                    }
                }
            }
            if (uploadUnits) {
                rustrender$samplersInitialized = true;
            }
            if (changedActive) {
                GlStateManager._activeTexture(prevActive);
            }
        }

        if (rustrender$cachedUniforms == null || rustrender$cachedUniforms.length != this.uniforms.size()) {
            rustrender$cachedUniforms = this.uniforms.toArray(new GlUniform[0]);
        }
        GlUniform[] unis = rustrender$cachedUniforms;
        for (int i = 0, n = unis.length; i < n; i++) {
            unis[i].upload();
        }
        ci.cancel();
    }

    @Inject(method = "unbind", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastUnbind(CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;

        String[] names = rustrender$cachedSamplerNames;
        if (names != null) {
            int prevActive = -1;
            for (int i = 0, n = names.length; i < n; i++) {
                Object obj = this.samplers.get(names[i]);
                if (obj instanceof Framebuffer) {
                    if (prevActive == -1) {
                        prevActive = GlStateManager._getActiveTexture();
                    }
                    GlStateManager._activeTexture(33984 + i);
                    GlStateManager._bindTexture(0);
                }
            }
            if (prevActive != -1) {
                GlStateManager._activeTexture(prevActive);
            }
        }
        ci.cancel();
    }
}
