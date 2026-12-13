package com.rustrender.neoforge.mixin;

import com.rustrender.neoforge.RustRenderNeoForgeMod;
import java.util.Map;
import java.util.Queue;
import java.util.function.Predicate;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips lightmap/GL state setup in ParticleEngine.render() when zero particles are active.
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {
    @Shadow @Final private Map<ParticleRenderType, Queue<Particle>> particles;

    @Inject(
            method = "render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void rustrender$skipEmptyParticles(
            LightTexture lightTexture, Camera camera, float partialTick,
            Frustum frustum, Predicate<ParticleRenderType> predicate, CallbackInfo ci) {
        if (!RustRenderNeoForgeMod.isActive()) return;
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
        // Zero-allocation fast-path when all granular particle toggles are ON (default)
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
