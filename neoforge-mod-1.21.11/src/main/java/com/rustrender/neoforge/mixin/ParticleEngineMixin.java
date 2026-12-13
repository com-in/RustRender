package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleGroup;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.ParticlesRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Shadow @Final private Map<ParticleRenderType, ParticleGroup<?>> particles;

    @Inject(method = "extract", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipParticlesExtract(
            ParticlesRenderState state, Frustum frustum, Camera camera, float partialTick, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isEnabled()) return;
        if (!RustRenderNeoForgeMod.config().particleAll || this.particles.isEmpty()) {
            ci.cancel();
        }
    }

    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void rustrender$filterParticlesByType(Particle particle, CallbackInfo ci) {
        if (particle == null || !RustRenderNeoForgeMod.isEnabled()) return;
        var cfg = RustRenderNeoForgeMod.config();
        if (!cfg.particleAll) {
            ci.cancel();
            return;
        }
        if (cfg.particleRainSplash && cfg.particleExplosion && cfg.particleWater && cfg.particleSmoke
                && cfg.particlePotion && cfg.particlePortal && cfg.particleBlockBreak
                && cfg.particleDamage && cfg.particleFire) {
            return;
        }
        String name = particle.getClass().getSimpleName();
        if (!cfg.particleRainSplash && name.contains("WaterDrop")) { ci.cancel(); return; }
        if (!cfg.particleExplosion && (name.contains("Explode") || name.contains("HugeExplosion"))) { ci.cancel(); return; }
        if (!cfg.particleWater && (name.contains("Bubble") || name.contains("Splash") || name.contains("Wake"))) { ci.cancel(); return; }
        if (!cfg.particleSmoke && (name.contains("Smoke") || name.contains("Campfire"))) { ci.cancel(); return; }
        if (!cfg.particlePotion && name.contains("Spell")) { ci.cancel(); return; }
        if (!cfg.particlePortal && name.contains("Portal")) { ci.cancel(); return; }
        if (!cfg.particleBlockBreak && name.contains("Terrain")) { ci.cancel(); return; }
        if (!cfg.particleDamage && (name.contains("Crit") || name.contains("Heart") || name.contains("AttackSweep"))) { ci.cancel(); return; }
        if (!cfg.particleFire && (name.contains("Flame") || name.contains("Lava"))) { ci.cancel(); }
    }
}
