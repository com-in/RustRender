package com.rustrender.mixin;

import com.rustrender.RustRenderMod;
import java.util.Map;
import java.util.Queue;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleManager;
import net.minecraft.client.particle.ParticleTextureSheet;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.LightmapTextureManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleManager.class)
public abstract class ParticleManagerMixin {
    @Shadow @Final private Map<ParticleTextureSheet, Queue<Particle>> particles;

    @Inject(method = "renderParticles", at = @At("HEAD"), cancellable = true)
    private void rustrender$skipEmptyParticles(
            LightmapTextureManager lightmapTextureManager, Camera camera, float tickDelta, CallbackInfo ci) {
        if (!RustRenderMod.isActive()) return;
        if (!RustRenderMod.config().particleAll || this.particles.isEmpty()) {
            ci.cancel();
        }
    }

    @Inject(method = "addParticle(Lnet/minecraft/client/particle/Particle;)V", at = @At("HEAD"), cancellable = true)
    private void rustrender$filterParticlesByType(Particle particle, CallbackInfo ci) {
        if (particle == null || !RustRenderMod.isEnabled()) return;
        var cfg = RustRenderMod.config();
        if (!cfg.particleAll) { ci.cancel(); return; }
        if (cfg.particleRainSplash && cfg.particleExplosion && cfg.particleWater && cfg.particleSmoke
                && cfg.particlePotion && cfg.particlePortal && cfg.particleBlockBreak
                && cfg.particleDamage && cfg.particleFire) {
            return;
        }
        String name = particle.getClass().getSimpleName();
        if (!cfg.particleRainSplash && name.contains("RainSplash")) { ci.cancel(); return; }
        if (!cfg.particleExplosion && name.contains("Explosion")) { ci.cancel(); return; }
        if (!cfg.particleWater && (name.contains("Bubble") || name.contains("Splash") || name.contains("Fishing"))) { ci.cancel(); return; }
        if (!cfg.particleSmoke && (name.contains("Smoke") || name.contains("Campfire"))) { ci.cancel(); return; }
        if (!cfg.particlePotion && name.contains("Spell")) { ci.cancel(); return; }
        if (!cfg.particlePortal && name.contains("Portal")) { ci.cancel(); return; }
        if (!cfg.particleBlockBreak && name.contains("BlockDust")) { ci.cancel(); return; }
        if (!cfg.particleDamage && (name.contains("Damage") || name.contains("Emotion") || name.contains("Sweep"))) { ci.cancel(); return; }
        if (!cfg.particleFire && (name.contains("Flame") || name.contains("Lava"))) { ci.cancel(); }
    }
}
