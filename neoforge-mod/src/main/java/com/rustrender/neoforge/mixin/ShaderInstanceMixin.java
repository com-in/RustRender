package com.rustrender.neoforge.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.shaders.ProgramManager;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates Vanilla Minecraft 1.21.1's massive per-draw ShaderInstance overhead:
 * 1. Eliminates 12x ("Sampler" + i) String + Integer + HashMap allocations in setDefaultUniforms().
 * 2. Never calls glGetUniformLocation() on every draw (reuses link-time samplerLocations).
 * 3. Uploads immutable sampler unit indices (Sampler0->0, Sampler1->1, ...) only ONCE per shader.
 * 4. Skips glUseProgram(0) and glBindTexture(0) thrashing in clear() (only unbinds RenderTarget FBOs).
 */
@Mixin(ShaderInstance.class)
public abstract class ShaderInstanceMixin {
    @Shadow private static ShaderInstance lastAppliedShader;
    @Shadow private static int lastProgramId;
    @Shadow @Final private Map<String, Object> samplerMap;
    @Shadow @Final private List<String> samplerNames;
    @Shadow @Final private List<Integer> samplerLocations;
    @Shadow @Final private List<Uniform> uniforms;
    @Shadow @Final private int programId;
    @Shadow private boolean dirty;

    @Shadow @Final @Nullable public Uniform MODEL_VIEW_MATRIX;
    @Shadow @Final @Nullable public Uniform PROJECTION_MATRIX;
    @Shadow @Final @Nullable public Uniform TEXTURE_MATRIX;
    @Shadow @Final @Nullable public Uniform SCREEN_SIZE;
    @Shadow @Final @Nullable public Uniform COLOR_MODULATOR;
    @Shadow @Final @Nullable public Uniform GLINT_ALPHA;
    @Shadow @Final @Nullable public Uniform FOG_START;
    @Shadow @Final @Nullable public Uniform FOG_END;
    @Shadow @Final @Nullable public Uniform FOG_COLOR;
    @Shadow @Final @Nullable public Uniform FOG_SHAPE;
    @Shadow @Final @Nullable public Uniform LINE_WIDTH;
    @Shadow @Final @Nullable public Uniform GAME_TIME;

    @Unique private boolean rustrender$samplersInitialized = false;
    @Unique private int[] rustrender$cachedSamplerLocs;
    @Unique private String[] rustrender$cachedSamplerNames;
    @Unique private int[] rustrender$cachedSamplerSlotIdx;
    @Unique private Uniform[] rustrender$cachedUniforms;

    @Unique
    private void rustrender$ensureCaches() {
        int samplerCount = this.samplerLocations.size();
        if (rustrender$cachedSamplerLocs == null || rustrender$cachedSamplerLocs.length != samplerCount) {
            rustrender$cachedSamplerLocs = new int[samplerCount];
            rustrender$cachedSamplerNames = new String[samplerCount];
            rustrender$cachedSamplerSlotIdx = new int[samplerCount];
            for (int i = 0; i < samplerCount; i++) {
                rustrender$cachedSamplerLocs[i] = this.samplerLocations.get(i);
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

    @Inject(method = "setDefaultUniforms", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastSetDefaultUniforms(
            VertexFormat.Mode mode, Matrix4f modelView, Matrix4f projection, Window window, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;

        rustrender$ensureCaches();
        String[] names = rustrender$cachedSamplerNames;
        int[] slots = rustrender$cachedSamplerSlotIdx;
        for (int i = 0, n = names.length; i < n; i++) {
            int slot = slots[i];
            if (slot >= 0) {
                this.samplerMap.put(names[i], RenderSystem.getShaderTexture(slot));
            }
        }

        if (this.MODEL_VIEW_MATRIX != null) this.MODEL_VIEW_MATRIX.set(modelView);
        if (this.PROJECTION_MATRIX != null) this.PROJECTION_MATRIX.set(projection);
        if (this.COLOR_MODULATOR != null) this.COLOR_MODULATOR.set(RenderSystem.getShaderColor());
        if (this.GLINT_ALPHA != null) this.GLINT_ALPHA.set(RenderSystem.getShaderGlintAlpha());
        if (this.FOG_START != null) this.FOG_START.set(RenderSystem.getShaderFogStart());
        if (this.FOG_END != null) this.FOG_END.set(RenderSystem.getShaderFogEnd());
        if (this.FOG_COLOR != null) this.FOG_COLOR.set(RenderSystem.getShaderFogColor());
        if (this.FOG_SHAPE != null) this.FOG_SHAPE.set(RenderSystem.getShaderFogShape().getIndex());
        if (this.TEXTURE_MATRIX != null) this.TEXTURE_MATRIX.set(RenderSystem.getTextureMatrix());
        if (this.GAME_TIME != null) this.GAME_TIME.set(RenderSystem.getShaderGameTime());
        if (this.SCREEN_SIZE != null) this.SCREEN_SIZE.set((float) window.getWidth(), (float) window.getHeight());
        if (this.LINE_WIDTH != null && (mode == VertexFormat.Mode.LINES || mode == VertexFormat.Mode.LINE_STRIP)) {
            this.LINE_WIDTH.set(RenderSystem.getShaderLineWidth());
        }
        RenderSystem.setupShaderLights((ShaderInstance) (Object) this);
        ci.cancel();
    }

    @Inject(method = "apply", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastApply(CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;

        this.dirty = false;
        lastAppliedShader = (ShaderInstance) (Object) this;
        ProgramManager.glUseProgram(this.programId);
        lastProgramId = this.programId;

        rustrender$ensureCaches();
        int samplerCount = rustrender$cachedSamplerLocs.length;
        if (samplerCount > 0) {
            int prevActive = GlStateManager._getActiveTexture();
            boolean changedActive = false;
            boolean uploadUnits = !rustrender$samplersInitialized;
            for (int i = 0; i < samplerCount; i++) {
                String name = rustrender$cachedSamplerNames[i];
                Object obj = this.samplerMap.get(name);
                if (obj != null) {
                    if (uploadUnits) {
                        int loc = rustrender$cachedSamplerLocs[i];
                        if (loc >= 0) {
                            Uniform.uploadInteger(loc, i);
                        }
                    }
                    int texId = -1;
                    if (obj instanceof Integer iv) {
                        texId = iv;
                    } else if (obj instanceof AbstractTexture at) {
                        texId = at.getId();
                    } else if (obj instanceof RenderTarget rt) {
                        texId = rt.getColorTextureId();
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
            rustrender$cachedUniforms = this.uniforms.toArray(new Uniform[0]);
        }
        Uniform[] unis = rustrender$cachedUniforms;
        for (int i = 0, n = unis.length; i < n; i++) {
            unis[i].upload();
        }
        ci.cancel();
    }

    @Inject(method = "clear", at = @At("HEAD"), cancellable = true)
    private void rustrender$fastClear(CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;

        String[] names = rustrender$cachedSamplerNames;
        if (names != null) {
            int prevActive = -1;
            for (int i = 0, n = names.length; i < n; i++) {
                Object obj = this.samplerMap.get(names[i]);
                if (obj instanceof RenderTarget) {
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
